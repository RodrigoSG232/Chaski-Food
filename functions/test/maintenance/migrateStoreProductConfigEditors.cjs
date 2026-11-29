#!/usr/bin/env node
/*
 * Vive en test/ (excluido del paquete de deploy), igual que inventoryStoreProductConfigEditors.cjs.
 * N1 (opción B aprobada) – migración de `updatedBy` (UID del editor) fuera del documento PÚBLICO
 * store_product_configs/{id} al registro PRIVADO store_product_config_editors/{configId}
 *   = { configId, storeId, businessId, lastEditorUid, updatedAt } (solo último editor, sin historial; mismo
 *   esquema que escribe Android y validan las reglas; lectura solo propietario y admin).
 *
 * Fase 1 (siempre, solo lectura): recorre el público y planifica cada documento que aún tiene `updatedBy`:
 *   - Se preserva el editor SOLO si `updatedBy` es string no vacío Y `updatedAt` es Timestamp; en otro caso solo
 *     se retira `updatedBy` (no aporta trazabilidad fiable).
 *   - Si editors/{id} ya existe: se sobrescribe solo si su `updatedAt` es Timestamp y ANTERIOR al `updatedAt` del
 *     público; si es igual, más reciente o no comparable, se conserva intacto (no se pisa un registro más reciente).
 *   - El privado recibe `updatedAt` = `updatedAt` comercial del público (la fecha de esa edición).
 * Fase 2 (solo --apply): respaldo JSON local de TODOS los candidatos (público + privado previo) ANTES de escribir;
 *   si el respaldo falla (o el archivo ya existe), no se escribe nada. Luego, por documento, un batch atómico:
 *   create (si no existía) o update con precondición lastUpdateTime (si era anterior) del privado +
 *   update del público con SOLO `updatedBy: FieldValue.delete()` (no toca updatedAt ni otros campos) y
 *   precondición lastUpdateTime == updateTime leído. Si algo cambió entre lectura y commit, el batch entero falla
 *   (CONFLICT) y el documento se reintenta en la próxima ejecución.
 *
 * Modo por defecto: dry-run (SOLO LECTURA).
 * --apply: solo contra el emulador (FIRESTORE_EMULATOR_HOST + demo-chaski-hu15). Este script NO escribe en un
 *          proyecto real; aplicarlo en Cloud exige otra revisión y autorización humana explícita.
 * --backup=<ruta>.backup.json: destino del respaldo (por defecto ./n1-store-product-config-editors-<fecha>.backup.json).
 *          `*.backup.json` está en .gitignore: contiene UID; no se sube ni se comparte y se borra al cerrar.
 * --read-real-project=<id>: dry-run de solo lectura contra un proyecto real, con autorización explícita.
 * --limit=<n>: procesa como máximo n candidatos.  --start-after=<configId>: reanuda tras un id (`lastScannedId`).
 *
 * Idempotente y reanudable: un documento migrado ya no tiene `updatedBy` y se omite; repetir no duplica ni pisa
 * el privado. El informe por consola solo imprime rutas, motivos y totales, nunca UID.
 *
 * Plan de recuperación:
 *   1. Un batch fallido no deja nada a medias (atómico); basta con volver a ejecutar.
 *   2. Revertir un documento: con Admin SDK, restaurar desde el respaldo `publicData.updatedBy` (solo ese campo,
 *      update con precondición) y el privado a `privateBefore` (o borrarlo si era null). Con las reglas N1 vigentes
 *      el cliente rechaza `updatedBy`, así que restaurarlo solo tiene sentido junto a un rollback de reglas y APK;
 *      si no, basta con conservar el respaldo como evidencia hasta cerrar la migración.
 *   3. Si el respaldo se perdió, el privado conserva `lastEditorUid` y `updatedAt` de cada configuración migrada.
 *
 * Uso (emulador, desde functions/):
 *   FIRESTORE_EMULATOR_HOST=127.0.0.1:8089 node test/maintenance/migrateStoreProductConfigEditors.cjs            # dry-run
 *   FIRESTORE_EMULATOR_HOST=127.0.0.1:8089 node test/maintenance/migrateStoreProductConfigEditors.cjs --apply \
 *     --backup=../.n1-local.backup.json                                                                      # aplica
 */
"use strict";

const fs = require("node:fs");
const { initializeApp, deleteApp } = require("firebase-admin/app");
const { getFirestore, FieldValue, Timestamp } = require("firebase-admin/firestore");

const DEMO_PROJECT = "demo-chaski-hu15";
const PUBLIC = "store_product_configs";
const PRIVATE = "store_product_config_editors";
const PAGE = 300;

function parseArgs(argv) {
  const value = name => { const arg = argv.find(a => a.startsWith(`--${name}=`)); return arg ? arg.slice(name.length + 3) : ""; };
  const limit = value("limit") ? Number(value("limit")) : Infinity;
  return { apply: argv.includes("--apply"), realProject: value("read-real-project"), startAfter: value("start-after"),
    limit: Number.isInteger(limit) && limit > 0 ? limit : Infinity,
    backupPath: value("backup") || `n1-store-product-config-editors-${new Date().toISOString().replace(/[:.]/g, "-")}.backup.json` };
}

/** Rechaza combinaciones peligrosas antes de abrir conexión alguna. Devuelve el projectId o un error. */
function resolveTarget(args, env) {
  const emulator = env.FIRESTORE_EMULATOR_HOST || "";
  if (args.realProject && emulator) return { error: "--read-real-project no puede combinarse con FIRESTORE_EMULATOR_HOST." };
  if (args.realProject && args.apply) return { error: "--apply contra un proyecto real no está permitido en este script." };
  if (!args.realProject && !emulator) return { error: "define FIRESTORE_EMULATOR_HOST o usa --read-real-project=<id> con autorización explícita." };
  if (args.apply && !/\.backup\.json$/.test(args.backupPath || "")) return { error: "--backup debe terminar en .backup.json (ignorado por Git)." };
  const projectId = args.realProject || env.GCLOUD_PROJECT || DEMO_PROJECT;
  if (!args.realProject && projectId !== DEMO_PROJECT) return { error: `en emulador solo se admite ${DEMO_PROJECT}.` };
  return { projectId, mode: args.realProject ? "REAL_READ_ONLY" : "EMULATOR" };
}

const validEditor = value => typeof value === "string" && value.trim().length > 0;

/** Decide qué hacer con un candidato (función pura, probada sin emulador). */
function planFor(publicData, privateData) {
  if (!validEditor(publicData.updatedBy) || !(publicData.updatedAt instanceof Timestamp)) return { writePrivate: false, reason: "INVALID_EDITOR" };
  if (!privateData) return { writePrivate: true, reason: "CREATE" };
  const existing = privateData.updatedAt;
  if (existing instanceof Timestamp && existing.toMillis() < publicData.updatedAt.toMillis()) return { writePrivate: true, reason: "OVERWRITE_OLDER" };
  return { writePrivate: false, reason: "PRIVATE_NEWER_OR_EQUAL" };
}

function privateRecord(doc) {
  return { configId: doc.id, storeId: doc.get("storeId"), businessId: doc.get("businessId"),
    lastEditorUid: doc.get("updatedBy"), updatedAt: doc.get("updatedAt") };
}

/** Respaldo local (Timestamps como {seconds,nanoseconds}); `wx` impide pisar un respaldo existente. */
function writeBackup(path, entries, writer = fs.writeFileSync) {
  const serialize = data => data == null ? null : JSON.parse(JSON.stringify(data, function (key, v) {
    const raw = this[key];
    return raw instanceof Timestamp ? { _timestamp: true, seconds: raw.seconds, nanoseconds: raw.nanoseconds } : v;
  }));
  const payload = { createdAt: new Date().toISOString(), collection: PUBLIC, privateCollection: PRIVATE,
    entries: entries.map(e => ({ configId: e.doc.id, publicUpdateTime: e.doc.updateTime.toDate().toISOString(),
      publicData: serialize(e.doc.data()), privateBefore: serialize(e.privateDoc.exists ? e.privateDoc.data() : null) })) };
  writer(path, JSON.stringify(payload, null, 2), { encoding: "utf8", flag: "wx" });
}

async function migrate(db, args, deps = {}) {
  const report = { scanned: 0, candidates: 0, migrated: 0, privateCreated: 0, privateOverwritten: 0, privateKept: 0,
    invalidEditor: 0, conflicts: 0, errors: 0, backupPath: null, lastScannedId: args.startAfter || null,
    planned: [], conflictPaths: [], errorPaths: [] };
  const entries = [];
  let cursor = args.startAfter || null; // id de documento: orderBy(__name__) admite startAfter(id) aunque no exista
  outer: for (;;) {
    let page = db.collection(PUBLIC).orderBy("__name__").limit(PAGE);
    if (cursor) page = page.startAfter(cursor);
    const snapshot = await page.get();
    if (snapshot.empty) break;
    for (const doc of snapshot.docs) {
      // idPrefix (uso interno de pruebas): acota la pasada a un rango de ids ordenados.
      if (args.idPrefix && !doc.id.startsWith(args.idPrefix)) break outer;
      report.scanned++; report.lastScannedId = doc.id; cursor = doc.id;
      if (doc.get("updatedBy") === undefined) continue;
      if (report.candidates >= args.limit) break outer;
      report.candidates++;
      const privateDoc = await db.collection(PRIVATE).doc(doc.id).get();
      const plan = planFor(doc.data(), privateDoc.exists ? privateDoc.data() : null);
      if (plan.reason === "INVALID_EDITOR") report.invalidEditor++;
      if (plan.reason === "PRIVATE_NEWER_OR_EQUAL") report.privateKept++;
      report.planned.push({ path: doc.ref.path, removeUpdatedBy: true, writePrivate: plan.writePrivate, reason: plan.reason });
      entries.push({ doc, privateDoc, plan });
    }
    if (snapshot.size < PAGE) break;
  }
  if (!args.apply || entries.length === 0) return report;
  if (!args.backupPath) throw new Error("--apply requiere un respaldo previo (--backup).");
  writeBackup(args.backupPath, entries, deps.writer); // si falla, la excepción se propaga y no se escribe nada
  report.backupPath = args.backupPath;
  for (const { doc, privateDoc, plan } of entries) {
    const batch = db.batch();
    if (plan.writePrivate && !privateDoc.exists) batch.create(privateDoc.ref, privateRecord(doc));
    else if (plan.writePrivate) batch.update(privateDoc.ref, privateRecord(doc), { lastUpdateTime: privateDoc.updateTime });
    batch.update(doc.ref, { updatedBy: FieldValue.delete() }, { lastUpdateTime: doc.updateTime });
    try {
      await batch.commit(); report.migrated++;
      if (plan.writePrivate) { if (privateDoc.exists) report.privateOverwritten++; else report.privateCreated++; }
    } catch (error) {
      // FAILED_PRECONDITION (9), ALREADY_EXISTS (6), ABORTED (10): algo cambió tras la lectura.
      if (error && (error.code === 9 || error.code === 6 || error.code === 10)) { report.conflicts++; report.conflictPaths.push(doc.ref.path); }
      else { report.errors++; report.errorPaths.push(doc.ref.path); }
    }
  }
  return report;
}

async function main() {
  const args = parseArgs(process.argv.slice(2));
  const target = resolveTarget(args, process.env);
  if (target.error) { console.error(`Abortado: ${target.error}`); process.exit(2); }
  const app = initializeApp({ projectId: target.projectId }, "n1-migration");
  try {
    const report = await migrate(getFirestore(app), args);
    console.log(JSON.stringify({ mode: target.mode, projectId: target.projectId, dryRun: !args.apply, ...report }, null, 2));
    if (report.errors > 0) process.exitCode = 1;
  } finally {
    await deleteApp(app);
  }
}

if (require.main === module) main().catch(error => { console.error(error instanceof Error ? error.message : error); process.exit(1); });
module.exports = { parseArgs, resolveTarget, planFor, writeBackup, migrate, PUBLIC, PRIVATE };
