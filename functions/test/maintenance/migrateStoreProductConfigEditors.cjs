#!/usr/bin/env node
/*
 * Vive en test/ (excluido del paquete de deploy), igual que inventoryStoreProductConfigEditors.cjs.
 * N1 (opción B aprobada) – migración de `updatedBy` (UID del editor) fuera del documento PÚBLICO
 * store_product_configs/{id} al registro PRIVADO store_product_config_editors/{configId}
 *   = { configId, storeId, businessId, lastEditorUid, updatedAt } (solo último editor, sin historial; mismo
 *   esquema que escribe Android y validan las reglas; lectura solo propietario y admin).
 *
 * Reglas de planificación (función pura planFor):
 *   - Se preserva el editor SOLO si `updatedBy` es string no vacío Y `updatedAt` es Timestamp; en otro caso solo
 *     se retira `updatedBy` (no aporta trazabilidad fiable). Nunca se inventa un editor.
 *   - Si editors/{id} ya existe: se sobrescribe solo si su `updatedAt` es Timestamp y ANTERIOR al `updatedAt` del
 *     público; si es igual, más reciente o no comparable, se conserva intacto.
 *   - El privado recibe `updatedAt` = `updatedAt` comercial del público (la fecha de esa edición).
 * Escritura, por documento, en un batch atómico: privado (create si no existía / update con precondición
 *   lastUpdateTime si era anterior / nada si es más reciente) + público con SOLO `updatedBy: FieldValue.delete()` y
 *   precondición lastUpdateTime == updateTime leído. updatedAt y demás campos no se tocan.
 *
 * MODALIDADES
 * A) Emulador (FIRESTORE_EMULATOR_HOST + demo-chaski-hu15): dry-run por defecto; --apply escribe con respaldo previo.
 *    Con --manifest también puede ejercitar el flujo de producción (mismo código que B).
 * B) PRODUCCIÓN (solo con autorización humana explícita para cada tanda):
 *    Requisitos comunes: --production --project=chaski-food-9adba (literal; cualquier otro se rechaza), ninguna
 *    variable de emulador definida, --limit=<1..25> obligatorio (primera tanda recomendada: 5) y
 *    --manifest=<ruta>.migration-manifest.json (ignorado por Git; sin UID en claro: guarda hashes con sal).
 *    1. Dry-run (por defecto, SOLO LECTURA): escribe el manifiesto revisable (configId, updateTime leído, hash del
 *       contenido y del updatedBy, estado del privado y plan). No toca Firestore.
 *    2. Escritura: añade --confirm-write=chaski-food-9adba y --backup=<ruta>.backup.json. Solo procesa documentos
 *       del manifiesto cuyo updateTime y hash coincidan con el estado actual (si no → CONFLICT, no escribe).
 *       Antes de escribir crea el respaldo privado, lo RELEE y valida (parse + recuento + checksum + ids); si algo
 *       falla, no escribe. Tras cada commit anota en <ruta>.applied.backup.json (diario) el updateTime resultante.
 *       Reanudable: los ya migrados (sin updatedBy) se omiten; --start-after=<configId> salta los anteriores.
 *       Parada: ante el primer error que no sea CONFLICT, o tras --max-conflicts (por defecto 3) conflictos seguidos.
 *    3. Recuperación: --recover --backup=<ruta>.backup.json --confirm-write=chaski-food-9adba --limit=<n>.
 *       Usa el respaldo y su diario. Por documento, SOLO si el estado actual coincide con el post-migración (público
 *       sin updatedBy y con el updateTime que dejó la migración; privado con el updateTime/hash escrito) restaura
 *       `updatedBy` y el privado previo (o lo borra si no existía), con precondiciones. Si hubo cambios posteriores,
 *       no toca y lo reporta (MODIFIED_AFTER_MIGRATION).
 *       IMPORTANTE: con las reglas N1 vigentes el cliente rechaza `updatedBy`; restaurarlo solo tiene sentido junto a
 *       un rollback de reglas y de APK. Sin ese rollback, basta conservar el respaldo como evidencia.
 *
 * Los respaldos (*.backup.json) contienen UID: no se suben ni se comparten y se borran al cerrar la migración.
 * El informe por consola solo imprime rutas, motivos y totales, nunca UID.
 *
 * Uso (emulador, desde functions/):
 *   FIRESTORE_EMULATOR_HOST=127.0.0.1:8089 node test/maintenance/migrateStoreProductConfigEditors.cjs              # dry-run
 *   FIRESTORE_EMULATOR_HOST=127.0.0.1:8089 node test/maintenance/migrateStoreProductConfigEditors.cjs --apply --backup=../.n1-local.backup.json
 * Uso (producción, con autorización):
 *   node test/maintenance/migrateStoreProductConfigEditors.cjs --production --project=chaski-food-9adba --limit=5 \
 *     --manifest=../n1-tanda1.migration-manifest.json                                                       # dry-run
 *   node test/maintenance/migrateStoreProductConfigEditors.cjs --production --project=chaski-food-9adba --limit=5 \
 *     --manifest=../n1-tanda1.migration-manifest.json --backup=../n1-tanda1.backup.json --confirm-write=chaski-food-9adba
 */
"use strict";

const fs = require("node:fs");
const crypto = require("node:crypto");
const nodePath = require("node:path");
const { initializeApp, deleteApp } = require("firebase-admin/app");
const { getFirestore, FieldValue, Timestamp } = require("firebase-admin/firestore");

const DEMO_PROJECT = "demo-chaski-hu15";
const PRODUCTION_PROJECT = "chaski-food-9adba";
const PRODUCTION_MAX_LIMIT = 25;
const DEFAULT_MAX_CONFLICTS = 3;
const EMULATOR_VARS = ["FIRESTORE_EMULATOR_HOST", "FIREBASE_AUTH_EMULATOR_HOST", "FIREBASE_STORAGE_EMULATOR_HOST",
  "STORAGE_EMULATOR_HOST", "FIREBASE_DATABASE_EMULATOR_HOST", "FIREBASE_EMULATOR_HUB", "PUBSUB_EMULATOR_HOST"];
const PUBLIC = "store_product_configs";
const PRIVATE = "store_product_config_editors";
const PAGE = 300;
const MANIFEST_KIND = "n1-store-product-config-editors-manifest/v1";
const BACKUP_KIND = "n1-store-product-config-editors-backup/v2";
const JOURNAL_KIND = "n1-store-product-config-editors-journal/v1";
const CONFLICT_CODES = new Set([9, 6, 10, 5]); // FAILED_PRECONDITION, ALREADY_EXISTS, ABORTED, NOT_FOUND

// ---------------------------------------------------------------- argumentos y destino (antes de conectar)

function parseArgs(argv) {
  const value = name => { const arg = argv.find(a => a.startsWith(`--${name}=`)); return arg ? arg.slice(name.length + 3) : ""; };
  const rawLimit = value("limit");
  const limit = rawLimit ? Number(rawLimit) : Infinity;
  const maxConflicts = value("max-conflicts") ? Number(value("max-conflicts")) : DEFAULT_MAX_CONFLICTS;
  return { apply: argv.includes("--apply"), production: argv.includes("--production"), recover: argv.includes("--recover"),
    project: value("project"), confirmWrite: value("confirm-write"), manifestPath: value("manifest"),
    realProject: value("read-real-project"), startAfter: value("start-after"), rawLimit,
    limit: Number.isInteger(limit) && limit > 0 ? limit : Infinity,
    maxConflicts: Number.isInteger(maxConflicts) && maxConflicts > 0 ? maxConflicts : DEFAULT_MAX_CONFLICTS,
    backupPath: value("backup") || (argv.includes("--production") ? "" :
      `n1-store-product-config-editors-${new Date().toISOString().replace(/[:.]/g, "-")}.backup.json`) };
}

/** Rechaza combinaciones peligrosas antes de abrir conexión alguna. Devuelve { projectId, mode, action } o { error }. */
function resolveTarget(args, env) {
  const emulatorVars = EMULATOR_VARS.filter(name => env[name]);
  if (args.production) return resolveProduction(args, env, emulatorVars);
  if (args.project || args.confirmWrite || args.recover) return { error: "--project, --confirm-write y --recover solo se admiten con --production." };
  const emulator = env.FIRESTORE_EMULATOR_HOST || "";
  if (args.realProject && emulator) return { error: "--read-real-project no puede combinarse con FIRESTORE_EMULATOR_HOST." };
  if (args.realProject && args.apply) return { error: "--apply contra un proyecto real no está permitido; usa --production." };
  if (args.realProject && args.manifestPath) return { error: "--manifest con un proyecto real exige --production." };
  if (!args.realProject && !emulator) return { error: "define FIRESTORE_EMULATOR_HOST o usa --read-real-project=<id> con autorización explícita." };
  if (args.apply && !/\.backup\.json$/.test(args.backupPath || "")) return { error: "--backup debe terminar en .backup.json (ignorado por Git)." };
  if (args.manifestPath && !/\.migration-manifest\.json$/.test(args.manifestPath)) return { error: "--manifest debe terminar en .migration-manifest.json (ignorado por Git)." };
  const projectId = args.realProject || env.GCLOUD_PROJECT || DEMO_PROJECT;
  if (!args.realProject && projectId !== DEMO_PROJECT) return { error: `en emulador solo se admite ${DEMO_PROJECT}.` };
  const action = args.manifestPath ? (args.apply ? "APPLY_MANIFEST" : "PLAN") : (args.apply ? "LEGACY_APPLY" : "LEGACY_DRY_RUN");
  return { projectId, mode: args.realProject ? "REAL_READ_ONLY" : "EMULATOR", action };
}

function resolveProduction(args, env, emulatorVars) {
  if (args.project !== PRODUCTION_PROJECT) return { error: `--production solo admite --project=${PRODUCTION_PROJECT} (literal).` };
  if (emulatorVars.length) return { error: `--production no puede combinarse con variables de emulador (${emulatorVars.join(", ")}).` };
  if (env.GCLOUD_PROJECT && env.GCLOUD_PROJECT !== PRODUCTION_PROJECT) return { error: "GCLOUD_PROJECT apunta a otro proyecto." };
  if (args.realProject) return { error: "--read-real-project no se combina con --production." };
  if (args.apply) return { error: "en producción la escritura se confirma con --confirm-write, no con --apply." };
  if (!args.rawLimit || !Number.isInteger(args.limit) || args.limit < 1 || args.limit > PRODUCTION_MAX_LIMIT) {
    return { error: `--limit es obligatorio en producción (entero 1..${PRODUCTION_MAX_LIMIT}; primera tanda recomendada 5).` };
  }
  if (args.confirmWrite && args.confirmWrite !== PRODUCTION_PROJECT) return { error: `--confirm-write debe ser exactamente ${PRODUCTION_PROJECT}.` };
  if (args.recover) {
    if (!args.confirmWrite) return { error: "--recover escribe: exige --confirm-write." };
    if (!/\.backup\.json$/.test(args.backupPath || "")) return { error: "--recover exige --backup=<ruta>.backup.json." };
    return { projectId: PRODUCTION_PROJECT, mode: "PRODUCTION", action: "RECOVER" };
  }
  if (!/\.migration-manifest\.json$/.test(args.manifestPath || "")) return { error: "--manifest=<ruta>.migration-manifest.json es obligatorio en producción." };
  if (!args.confirmWrite) {
    if (args.backupPath) return { error: "--backup solo aplica a la escritura (falta --confirm-write); el dry-run no escribe respaldos." };
    return { projectId: PRODUCTION_PROJECT, mode: "PRODUCTION", action: "PLAN" };
  }
  if (!/\.backup\.json$/.test(args.backupPath || "")) return { error: "la escritura exige --backup=<ruta>.backup.json." };
  return { projectId: PRODUCTION_PROJECT, mode: "PRODUCTION", action: "APPLY_MANIFEST" };
}

// ---------------------------------------------------------------- utilidades puras

const validEditor = value => typeof value === "string" && value.trim().length > 0;

/** Decide qué hacer con un candidato (función pura, probada sin emulador). */
function planFor(publicData, privateData) {
  // Sin ámbito fiable (storeId/businessId) no se migra: ni privado ni retirada de updatedBy; solo se reporta.
  if (!validEditor(publicData.storeId) || !validEditor(publicData.businessId)) return { writePrivate: false, migrate: false, reason: "INVALID_SCOPE" };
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

/** JSON canónico (claves ordenadas; Timestamp → {_timestamp,seconds,nanoseconds}) para hashes estables. */
function canonical(value) {
  if (value instanceof Timestamp) return { _timestamp: true, seconds: value.seconds, nanoseconds: value.nanoseconds };
  if (Array.isArray(value)) return value.map(canonical);
  if (value && typeof value === "object") {
    if (typeof value.toJSON === "function" && !(value.constructor === Object)) return value.toJSON();
    return Object.keys(value).sort().reduce((out, key) => { out[key] = canonical(value[key]); return out; }, {});
  }
  return value;
}
const sha256 = text => crypto.createHash("sha256").update(text).digest("hex");
const saltedHash = (salt, value) => sha256(`${salt}\u0000${JSON.stringify(canonical(value === undefined ? null : value))}`);
const stamp = t => (t ? { seconds: t.seconds, nanoseconds: t.nanoseconds } : null);
const toTimestamp = s => (s ? new Timestamp(s.seconds, s.nanoseconds) : null);
const sameStamp = (t, s) => (!t && !s) || (!!t && !!s && t.seconds === s.seconds && t.nanoseconds === s.nanoseconds);

/** Revive {_timestamp} serializados del respaldo. */
function revive(data) {
  if (Array.isArray(data)) return data.map(revive);
  if (data && typeof data === "object") {
    if (data._timestamp === true) return new Timestamp(data.seconds, data.nanoseconds);
    return Object.keys(data).reduce((out, key) => { out[key] = revive(data[key]); return out; }, {});
  }
  return data;
}

const isConflict = error => !!error && CONFLICT_CODES.has(error.code);

// ---------------------------------------------------------------- lectura (común a dry-run y legado)

async function scanCandidates(db, args) {
  const report = { scanned: 0, candidates: 0, lastScannedId: args.startAfter || null };
  const entries = [];
  let cursor = args.startAfter || null; // orderBy(__name__) admite startAfter(id) aunque no exista
  outer: for (;;) {
    let page = db.collection(PUBLIC).orderBy("__name__").limit(PAGE);
    if (cursor) page = page.startAfter(cursor);
    const snapshot = await page.get();
    if (snapshot.empty) break;
    for (const doc of snapshot.docs) {
      // idPrefix (uso interno de pruebas, no expuesto en la CLI): acota la pasada a un rango de ids ordenados.
      if (args.idPrefix && !doc.id.startsWith(args.idPrefix)) break outer;
      report.scanned++; report.lastScannedId = doc.id; cursor = doc.id;
      if (doc.get("updatedBy") === undefined) continue;
      if (report.candidates >= args.limit) break outer;
      report.candidates++;
      const privateDoc = await db.collection(PRIVATE).doc(doc.id).get();
      entries.push({ doc, privateDoc, plan: planFor(doc.data(), privateDoc.exists ? privateDoc.data() : null) });
    }
    if (snapshot.size < PAGE) break;
  }
  return { report, entries };
}

// ---------------------------------------------------------------- respaldo: escritura, relectura y validación

function serialize(data) {
  return data == null ? null : JSON.parse(JSON.stringify(data, function (key, v) {
    const raw = this[key];
    return raw instanceof Timestamp ? { _timestamp: true, seconds: raw.seconds, nanoseconds: raw.nanoseconds } : v;
  }));
}

function backupEntries(entries) {
  return entries.map(e => ({ configId: e.doc.id, publicUpdateTime: stamp(e.doc.updateTime),
    publicData: serialize(e.doc.data()), privateBefore: serialize(e.privateDoc.exists ? e.privateDoc.data() : null),
    privateBeforeUpdateTime: e.privateDoc.exists ? stamp(e.privateDoc.updateTime) : null,
    writePrivate: e.plan.writePrivate, reason: e.plan.reason }));
}

/** Respaldo local; `wx` impide pisar un respaldo existente. */
function writeBackup(path, entries, writer = fs.writeFileSync, meta = {}) {
  const list = backupEntries(entries);
  const payload = { kind: BACKUP_KIND, createdAt: new Date().toISOString(), collection: PUBLIC, privateCollection: PRIVATE,
    ...meta, entryCount: list.length, checksum: sha256(JSON.stringify(canonical(list))), entries: list };
  writer(path, JSON.stringify(payload, null, 2), { encoding: "utf8", flag: "wx" });
  return payload;
}

/** Relee y valida el respaldo: parse, tipo, recuento, checksum e ids esperados. Lanza si algo no cuadra. */
function readValidBackup(path, reader = fs.readFileSync, expectedIds = null) {
  let payload;
  try { payload = JSON.parse(reader(path, "utf8")); } catch (error) { throw new Error(`respaldo ilegible o no es JSON: ${path}`); }
  if (!payload || payload.kind !== BACKUP_KIND || !Array.isArray(payload.entries)) throw new Error("respaldo con formato inesperado.");
  if (payload.entries.length !== payload.entryCount) throw new Error("respaldo con recuento inconsistente.");
  if (sha256(JSON.stringify(canonical(payload.entries))) !== payload.checksum) throw new Error("respaldo con checksum inválido.");
  if (expectedIds) {
    const ids = payload.entries.map(e => e.configId);
    if (ids.length !== expectedIds.length || ids.some((id, i) => id !== expectedIds[i])) throw new Error("respaldo no cubre exactamente los documentos a escribir.");
  }
  return payload;
}

const journalPathFor = backupPath => backupPath.replace(/\.backup\.json$/, ".applied.backup.json");

// ---------------------------------------------------------------- commit atómico por documento (común)

async function commitMigration(db, { doc, privateDoc, plan }) {
  const batch = db.batch();
  let privateAction = "KEPT";
  if (plan.writePrivate && !privateDoc.exists) { batch.create(privateDoc.ref, privateRecord(doc)); privateAction = "CREATED"; }
  else if (plan.writePrivate) { batch.update(privateDoc.ref, privateRecord(doc), { lastUpdateTime: privateDoc.updateTime }); privateAction = "OVERWRITTEN"; }
  batch.update(doc.ref, { updatedBy: FieldValue.delete() }, { lastUpdateTime: doc.updateTime });
  const results = await batch.commit();
  const publicResult = results[results.length - 1];
  return { privateAction, publicUpdateTimeAfter: stamp(publicResult.writeTime),
    privateUpdateTimeAfter: privateAction === "KEPT" ? null : stamp(results[0].writeTime) };
}

// ---------------------------------------------------------------- modo legado (emulador, sin manifiesto)

async function migrate(db, args, deps = {}) {
  const { report: scan, entries } = await scanCandidates(db, args);
  const report = { ...scan, migrated: 0, privateCreated: 0, privateOverwritten: 0, privateKept: 0,
    invalidEditor: 0, conflicts: 0, errors: 0, backupPath: null, planned: [], conflictPaths: [], errorPaths: [] };
  for (const { doc, plan } of entries) {
    if (plan.reason === "INVALID_EDITOR") report.invalidEditor++;
    if (plan.reason === "PRIVATE_NEWER_OR_EQUAL") report.privateKept++;
    report.planned.push({ path: doc.ref.path, removeUpdatedBy: true, writePrivate: plan.writePrivate, reason: plan.reason });
  }
  report.invalidScope = entries.filter(e => e.plan.migrate === false).length;
  const writable = entries.filter(e => e.plan.migrate !== false);
  if (!args.apply || writable.length === 0) return report;
  if (!args.backupPath) throw new Error("--apply requiere un respaldo previo (--backup).");
  writeBackup(args.backupPath, writable, deps.writer); // si falla, la excepción se propaga y no se escribe nada
  readValidBackup(args.backupPath, deps.reader, writable.map(e => e.doc.id));
  report.backupPath = args.backupPath;
  for (const entry of writable) {
    try {
      const result = await commitMigration(db, entry); report.migrated++;
      if (result.privateAction === "CREATED") report.privateCreated++;
      if (result.privateAction === "OVERWRITTEN") report.privateOverwritten++;
    } catch (error) {
      if (isConflict(error)) { report.conflicts++; report.conflictPaths.push(entry.doc.ref.path); }
      else { report.errors++; report.errorPaths.push(entry.doc.ref.path); }
    }
  }
  return report;
}

// ---------------------------------------------------------------- manifiesto (dry-run revisable)

function manifestEntry(salt, { doc, privateDoc, plan }) {
  return { configId: doc.id, updateTime: stamp(doc.updateTime), contentHash: saltedHash(salt, doc.data()),
    updatedByHash: saltedHash(salt, doc.get("updatedBy")), privateExists: privateDoc.exists,
    privateUpdateTime: privateDoc.exists ? stamp(privateDoc.updateTime) : null,
    privateHash: privateDoc.exists ? saltedHash(salt, privateDoc.data()) : null,
    reason: plan.reason, writePrivate: plan.writePrivate };
}

async function planManifest(db, options, deps = {}) {
  const { report: scan, entries } = await scanCandidates(db, options);
  const salt = (deps.randomSalt || (() => crypto.randomBytes(16).toString("hex")))();
  const list = entries.map(e => manifestEntry(salt, e));
  const manifest = { kind: MANIFEST_KIND, projectId: options.projectId, createdAt: new Date().toISOString(), salt,
    limit: Number.isFinite(options.limit) ? options.limit : null, startAfter: options.startAfter || null,
    lastScannedId: scan.lastScannedId, entryCount: list.length, inventoryHash: inventoryHash(list), entries: list };
  manifest.checksum = sha256(JSON.stringify(canonical(list)));
  (deps.writer || fs.writeFileSync)(options.manifestPath, JSON.stringify(manifest, null, 2), { encoding: "utf8", flag: "wx" });
  const byReason = list.reduce((acc, e) => { acc[e.reason] = (acc[e.reason] || 0) + 1; return acc; }, {});
  return { action: "PLAN", dryRun: true, scanned: scan.scanned, candidates: list.length, byReason,
    lastScannedId: scan.lastScannedId, manifestPath: options.manifestPath, planned: list.map(e => ({ path: `${PUBLIC}/${e.configId}`, reason: e.reason })) };
}

/** Hash del inventario (configIds ordenados): vincula el manifiesto con el conjunto exacto revisado. */
const inventoryHash = list => sha256(list.map(e => e.configId).sort().join("\n"));

/** Escritura atómica del diario: archivo temporal + rename (nunca queda un JSON a medias). */
function writeJsonAtomic(target, data) {
  const tmp = `${target}.${process.pid}.tmp`;
  fs.writeFileSync(tmp, JSON.stringify(data, null, 2), { encoding: "utf8", flag: "w" });
  fs.renameSync(tmp, target);
}

function readManifest(path, projectId, reader = fs.readFileSync) {
  let manifest;
  try { manifest = JSON.parse(reader(path, "utf8")); } catch (error) { throw new Error(`manifiesto ilegible: ${path}`); }
  if (!manifest || manifest.kind !== MANIFEST_KIND || !Array.isArray(manifest.entries)) throw new Error("manifiesto con formato inesperado.");
  if (manifest.projectId !== projectId) throw new Error("el manifiesto pertenece a otro proyecto.");
  if (manifest.entries.length !== manifest.entryCount || sha256(JSON.stringify(canonical(manifest.entries))) !== manifest.checksum) {
    throw new Error("manifiesto alterado (recuento o checksum).");
  }
  if (manifest.inventoryHash !== inventoryHash(manifest.entries)) throw new Error("manifiesto alterado (inventario).");
  return manifest;
}

// ---------------------------------------------------------------- escritura guiada por manifiesto

async function applyManifest(db, options, deps = {}) {
  const manifest = readManifest(options.manifestPath, options.projectId, deps.reader);
  const report = { action: "APPLY_MANIFEST", dryRun: false, listed: manifest.entries.length, attempted: 0, migrated: 0,
    alreadyMigrated: 0, skippedByStartAfter: 0, invalidScope: 0, journalFailures: 0, privateCreated: 0, privateOverwritten: 0, privateKept: 0,
    conflicts: 0, errors: 0, stopped: null, backupPath: null, journalPath: null, lastProcessedId: null,
    conflictPaths: [], errorPaths: [], migratedPaths: [] };
  const maxConflicts = options.maxConflicts || DEFAULT_MAX_CONFLICTS;
  let consecutiveConflicts = 0;
  const conflict = path => { report.conflicts++; report.conflictPaths.push(path); consecutiveConflicts++;
    if (consecutiveConflicts >= maxConflicts) report.stopped = `MAX_CONSECUTIVE_CONFLICTS(${maxConflicts})`; };

  // Fase A (lectura): verifica cada documento listado contra el manifiesto.
  const ready = [];
  for (const item of manifest.entries) {
    if (report.stopped) break;
    if (options.startAfter && item.configId <= options.startAfter) { report.skippedByStartAfter++; continue; }
    const path = `${PUBLIC}/${item.configId}`;
    const doc = await db.collection(PUBLIC).doc(item.configId).get();
    if (doc.exists && doc.get("updatedBy") === undefined) { report.alreadyMigrated++; continue; } // reanudación
    if (report.attempted >= options.limit) break;
    report.attempted++;
    const privateDoc = await db.collection(PRIVATE).doc(item.configId).get();
    const unchanged = doc.exists && sameStamp(doc.updateTime, item.updateTime)
      && saltedHash(manifest.salt, doc.data()) === item.contentHash
      && saltedHash(manifest.salt, doc.get("updatedBy")) === item.updatedByHash
      && privateDoc.exists === item.privateExists
      && (!privateDoc.exists || (sameStamp(privateDoc.updateTime, item.privateUpdateTime) && saltedHash(manifest.salt, privateDoc.data()) === item.privateHash));
    if (!unchanged) { conflict(path); continue; }
    const plan = planFor(doc.data(), privateDoc.exists ? privateDoc.data() : null);
    if (plan.reason !== item.reason) { conflict(path); continue; }
    consecutiveConflicts = 0;
    if (plan.migrate === false) { report.invalidScope++; continue; } // se reporta; no se migra
    ready.push({ doc, privateDoc, plan });
  }
  if (ready.length === 0 || report.stopped) return report;

  // Fase B: respaldo escrito, releído y validado ANTES de escribir; diario creado vacío (wx).
  writeBackup(options.backupPath, ready, deps.writer, { projectId: options.projectId, manifestChecksum: manifest.checksum });
  readValidBackup(options.backupPath, deps.reader, ready.map(e => e.doc.id));
  report.backupPath = options.backupPath;
  const journalPath = journalPathFor(options.backupPath);
  if (fs.existsSync(journalPath)) throw new Error("ya existe un diario para este respaldo; usa otro --backup.");
  const journal = { kind: JOURNAL_KIND, projectId: options.projectId, backupPath: nodePath.resolve(options.backupPath),
    salt: manifest.salt, entries: [] };
  const saveJournal = () => (deps.journalWriter || writeJsonAtomic)(journalPath, journal);
  saveJournal();
  report.journalPath = journalPath;

  // Fase C: un batch atómico por documento, con precondiciones; parada ante error no CONFLICT.
  // El diario registra PENDING antes del commit y CONFIRMED después (recover verifica el estado real si quedó PENDING).
  for (const entry of ready) {
    if (report.stopped) break;
    const path = entry.doc.ref.path;
    const written = entry.plan.writePrivate ? privateRecord(entry.doc) : null;
    const { updatedBy: _removed, ...publicAfter } = entry.doc.data();
    const record = { configId: entry.doc.id, status: "PENDING",
      privateAction: !entry.plan.writePrivate ? "KEPT" : entry.privateDoc.exists ? "OVERWRITTEN" : "CREATED",
      publicHashAfter: saltedHash(manifest.salt, publicAfter), privateWrittenHash: written ? saltedHash(manifest.salt, written) : null,
      publicUpdateTimeAfter: null, privateUpdateTimeAfter: null };
    journal.entries.push(record);
    try { saveJournal(); }
    catch (error) { journal.entries.pop(); report.errors++; report.errorPaths.push(path); report.stopped = "JOURNAL_ERROR"; break; }
    let result;
    try {
      if (deps.beforeCommit) await deps.beforeCommit(entry.doc.id);
      result = await commitMigration(db, entry);
    } catch (error) {
      record.status = isConflict(error) ? "CONFLICT" : "FAILED";
      try { saveJournal(); } catch (_) { /* el estado real manda: recover lo verifica */ }
      if (isConflict(error)) conflict(path);
      else { report.errors++; report.errorPaths.push(path); report.stopped = "ERROR"; }
      continue;
    }
    report.migrated++; report.migratedPaths.push(path); report.lastProcessedId = entry.doc.id; consecutiveConflicts = 0;
    if (result.privateAction === "CREATED") report.privateCreated++;
    else if (result.privateAction === "OVERWRITTEN") report.privateOverwritten++;
    else report.privateKept++;
    Object.assign(record, { status: "CONFIRMED", publicUpdateTimeAfter: result.publicUpdateTimeAfter, privateUpdateTimeAfter: result.privateUpdateTimeAfter });
    // Commit hecho: si el diario no se confirma, cuenta como migrado (no como error), queda PENDING y se detiene la tanda.
    try { saveJournal(); } catch (error) { report.journalFailures++; report.stopped = "JOURNAL_ERROR"; }
  }
  return report;
}

// ---------------------------------------------------------------- recuperación

async function recover(db, options, deps = {}) {
  const read = deps.reader || fs.readFileSync;
  const backup = readValidBackup(options.backupPath, read);
  if (backup.projectId !== options.projectId) throw new Error("el respaldo no pertenece a este proyecto.");
  const journalPath = journalPathFor(options.backupPath);
  let journal;
  try { journal = JSON.parse(read(journalPath, "utf8")); } catch (error) { throw new Error("falta o es ilegible el diario de la migración."); }
  if (!journal || journal.kind !== JOURNAL_KIND || !Array.isArray(journal.entries)) throw new Error("diario con formato inesperado.");
  if (journal.projectId !== options.projectId) throw new Error("el diario no pertenece a este proyecto.");
  if (journal.backupPath !== nodePath.resolve(options.backupPath)) throw new Error("el diario no corresponde a este respaldo.");
  const salt = journal.salt;
  const byId = new Map(backup.entries.map(e => [e.configId, e]));
  const same = (a, b) => JSON.stringify(canonical(a)) === JSON.stringify(canonical(b));
  const report = { action: "RECOVER", restored: 0, alreadyRestored: 0, notMigrated: 0, modifiedAfterMigration: 0, conflicts: 0, errors: 0,
    restoredPaths: [], modifiedPaths: [], conflictPaths: [], errorPaths: [], stopped: null,
    note: "Con las reglas N1 vigentes, restaurar updatedBy solo tiene sentido junto a un rollback de reglas y APK." };
  let processed = 0;
  for (const applied of journal.entries) {
    if (processed >= options.limit) break;
    const original = byId.get(applied.configId);
    const path = `${PUBLIC}/${applied.configId}`;
    if (!original || applied.status === "CONFLICT") { report.notMigrated++; continue; }
    processed++;
    const pubRef = db.collection(PUBLIC).doc(applied.configId); const privRef = db.collection(PRIVATE).doc(applied.configId);
    const [pub, priv] = await Promise.all([pubRef.get(), privRef.get()]);
    const originalPublic = revive(original.publicData);
    const privateBefore = original.privateBefore ? revive(original.privateBefore) : null;
    // Público y privado iguales al estado previo: ya restaurado (CONFIRMED) o nunca migrado (PENDING/FAILED).
    const privateAsBefore = applied.privateAction === "KEPT" || (privateBefore ? priv.exists && same(priv.data(), privateBefore) : !priv.exists);
    if (pub.exists && same(pub.data(), originalPublic) && privateAsBefore) {
      if (applied.status === "CONFIRMED") report.alreadyRestored++; else report.notMigrated++;
      continue;
    }
    // Estado post-migración esperado (por contenido); si está CONFIRMED, además el updateTime exacto del commit.
    const confirmed = applied.status === "CONFIRMED";
    const publicOk = pub.exists && pub.get("updatedBy") === undefined && saltedHash(salt, pub.data()) === applied.publicHashAfter
      && (!confirmed || sameStamp(pub.updateTime, applied.publicUpdateTimeAfter));
    const privateOk = applied.privateAction === "KEPT" || (priv.exists && saltedHash(salt, priv.data()) === applied.privateWrittenHash
      && (!confirmed || sameStamp(priv.updateTime, applied.privateUpdateTimeAfter)));
    if (!publicOk || !privateOk) { report.modifiedAfterMigration++; report.modifiedPaths.push(path); continue; }
    const batch = db.batch();
    batch.update(pubRef, { updatedBy: originalPublic.updatedBy }, { lastUpdateTime: pub.updateTime });
    if (applied.privateAction !== "KEPT") {
      if (!privateBefore) batch.delete(privRef, { lastUpdateTime: priv.updateTime });
      else {
        const restore = { ...privateBefore };
        for (const key of Object.keys(priv.data())) if (!(key in privateBefore)) restore[key] = FieldValue.delete();
        batch.update(privRef, restore, { lastUpdateTime: priv.updateTime });
      }
    }
    try { await batch.commit(); report.restored++; report.restoredPaths.push(path); }
    catch (error) {
      if (isConflict(error)) { report.conflicts++; report.conflictPaths.push(path); }
      else { report.errors++; report.errorPaths.push(path); report.stopped = "ERROR"; break; }
    }
  }
  return report;
}

// ---------------------------------------------------------------- punto de entrada testeable

/**
 * Ejecuta una acción ya validada por resolveTarget. `options.projectId` lo fija el llamador: la CLI solo lo obtiene
 * de resolveTarget (producción literal o demo en emulador); las pruebas lo invocan con el proyecto demo.
 */
async function run(options, db, deps = {}) {
  switch (options.action) {
    case "PLAN": return planManifest(db, options, deps);
    case "APPLY_MANIFEST": return applyManifest(db, options, deps);
    case "RECOVER": return recover(db, options, deps);
    case "LEGACY_DRY_RUN": return migrate(db, { ...options, apply: false }, deps);
    case "LEGACY_APPLY": return migrate(db, { ...options, apply: true }, deps);
    default: throw new Error(`acción desconocida: ${options.action}`);
  }
}

async function main() {
  const args = parseArgs(process.argv.slice(2));
  const target = resolveTarget(args, process.env);
  if (target.error) { console.error(`Abortado: ${target.error}`); process.exit(2); }
  const app = initializeApp({ projectId: target.projectId }, "n1-migration");
  try {
    const report = await run({ ...args, ...target }, getFirestore(app));
    console.log(JSON.stringify({ mode: target.mode, projectId: target.projectId, ...report }, null, 2));
    if (report.errors > 0 || report.stopped) process.exitCode = 1;
  } finally {
    await deleteApp(app);
  }
}

if (require.main === module) main().catch(error => { console.error(error instanceof Error ? error.message : error); process.exit(1); });
module.exports = { parseArgs, resolveTarget, planFor, writeBackup, readValidBackup, migrate, run, journalPathFor,
  PUBLIC, PRIVATE, PRODUCTION_PROJECT, PRODUCTION_MAX_LIMIT };
