#!/usr/bin/env node
/*
 * F5 (DEC-HU34-11) – relleno controlado de `verifiedManagerAssignments` en commercial_access_index/uid_* ANTES de
 * publicar las reglas F5 (firestore.rules / storage.rules: `withoutManagerRole`). En las reglas un índice UID SIN el
 * campo vale -1 (ausente != 0) y bloquea la rama de propietario: publicar las reglas sin rellenar dejaría sin
 * gestión comercial a los propietarios con índice anterior a F5.
 *
 * Por qué un script y no PREPARE: PREPARE (foodApi) incrementa la revisión (invalida expectedRevision en curso de
 * propietarios y clientes), reescribe también el índice EMAIL, exige una llamada administrativa por correo y una
 * consulta a Auth. Este script SOLO añade el campo derivado ausente, sin tocar revisión ni otros campos, y deja
 * PREPARE como camino para las cuentas que el script no puede resolver (MISMATCH, RECONCILIATION, INVALID_INDEX).
 *
 * Cálculo (igual que foodApi confirmedAssignments): store_managers con email == authEmail del índice,
 * bindingState VERIFIED, boundUid == uid y assignedStoreIds no vacío.
 *
 * Clasificación (inventario de SOLO LECTURA):
 *   OK            campo presente y coincide.
 *   MISSING       campo ausente -> se escribe en modo escritura.
 *   MISMATCH      campo presente y distinto -> NO se toca (foodApi lo rechaza como INDEX_INCONSISTENT); PREPARE.
 *   RECONCILIATION filas vinculadas a ese uid con otro correo -> NO se toca.
 *   INVALID_INDEX índice sin uid/authEmail coherentes -> NO se toca.
 *   INDEX_ABSENT  filas VERIFIED cuyo uid no tiene índice (solo informe: sin índice las reglas no conceden rama de
 *                 responsable; foodApi exige PREPARE).
 *
 * Escritura (por documento MISSING, en una transacción): relee el índice y exige el mismo updateTime del inventario
 * (si cambió -> CONFLICT, p. ej. un ASSIGN concurrente que ya escribió el contador), comprueba que el campo sigue
 * ausente (ALREADY_SET), RELEE las filas fuente dentro de la transacción y escribe solo el campo con precondición
 * lastUpdateTime. Idempotente: una segunda ejecución ve OK. Verificación posterior: relee y recalcula.
 *
 * MODALIDADES
 *  A) Emulador: FIRESTORE_EMULATOR_HOST y proyecto demo-chaski-hu15. Dry-run por defecto; --apply escribe.
 *  B) Producción (solo con autorización humana explícita): --production --project=chaski-food-9adba (literal), sin
 *     variables de emulador. Dry-run por defecto; escritura con --confirm-write=chaski-food-9adba.
 *  En ambos, la escritura exige --backup=<ruta>.backup.json (ignorado por Git; contiene ids de índice = UID): se
 *  crea, se relee y se valida antes de escribir. Borrarlo al cerrar el relleno.
 *  El informe por consola nunca imprime UID: usa un hash corto del id.
 *
 * Uso (desde functions/):
 *   FIRESTORE_EMULATOR_HOST=127.0.0.1:8089 node test/maintenance/backfillVerifiedManagerAssignments.cjs
 *   FIRESTORE_EMULATOR_HOST=127.0.0.1:8089 node test/maintenance/backfillVerifiedManagerAssignments.cjs --apply --backup=../f5-local.backup.json
 *   node test/maintenance/backfillVerifiedManagerAssignments.cjs --production --project=chaski-food-9adba
 *   node test/maintenance/backfillVerifiedManagerAssignments.cjs --production --project=chaski-food-9adba \
 *     --confirm-write=chaski-food-9adba --backup=../f5-prod.backup.json
 */
"use strict";

const fs = require("node:fs");
const crypto = require("node:crypto");
const { initializeApp, deleteApp } = require("firebase-admin/app");
const { getFirestore, FieldPath, Timestamp } = require("firebase-admin/firestore");

const DEMO_PROJECT = "demo-chaski-hu15";
const PRODUCTION_PROJECT = "chaski-food-9adba";
const EMULATOR_VARS = ["FIRESTORE_EMULATOR_HOST", "FIREBASE_AUTH_EMULATOR_HOST", "FIREBASE_STORAGE_EMULATOR_HOST",
  "STORAGE_EMULATOR_HOST", "FIREBASE_DATABASE_EMULATOR_HOST", "FIREBASE_EMULATOR_HUB", "PUBSUB_EMULATOR_HOST"];
const INDEX = "commercial_access_index";
const FIELD = "verifiedManagerAssignments";
const PAGE = 300;
const BACKUP_KIND = "f5-verified-manager-assignments-backup/v1";
const CONFLICT_CODES = new Set([9, 6, 10, 5]);

function parseArgs(argv) {
  const value = name => { const arg = argv.find(a => a.startsWith(`--${name}=`)); return arg ? arg.slice(name.length + 3) : ""; };
  return { apply: argv.includes("--apply"), production: argv.includes("--production"), project: value("project"),
    confirmWrite: value("confirm-write"), backupPath: value("backup"), idPrefix: value("id-prefix") };
}

/** Rechaza combinaciones peligrosas antes de conectar. Devuelve { projectId, write } o { error }. */
function resolveTarget(args, env) {
  const emulatorVars = EMULATOR_VARS.filter(name => env[name]);
  let write;
  if (args.production) {
    if (args.project !== PRODUCTION_PROJECT) return { error: `--production solo admite --project=${PRODUCTION_PROJECT} (literal).` };
    if (emulatorVars.length) return { error: `--production no puede combinarse con variables de emulador (${emulatorVars.join(", ")}).` };
    if (env.GCLOUD_PROJECT && env.GCLOUD_PROJECT !== PRODUCTION_PROJECT) return { error: "GCLOUD_PROJECT apunta a otro proyecto." };
    if (args.apply) return { error: "en producción la escritura se confirma con --confirm-write, no con --apply." };
    if (args.confirmWrite && args.confirmWrite !== PRODUCTION_PROJECT) return { error: `--confirm-write debe ser ${PRODUCTION_PROJECT}.` };
    write = args.confirmWrite === PRODUCTION_PROJECT;
  } else {
    if (args.project || args.confirmWrite) return { error: "--project y --confirm-write solo se admiten con --production." };
    if (!env.FIRESTORE_EMULATOR_HOST) return { error: "define FIRESTORE_EMULATOR_HOST (emulador) o usa --production con autorización." };
    if ((env.GCLOUD_PROJECT || DEMO_PROJECT) !== DEMO_PROJECT) return { error: `en emulador solo se admite ${DEMO_PROJECT}.` };
    write = args.apply;
  }
  if (write && !/\.backup\.json$/.test(args.backupPath || "")) return { error: "--backup=<ruta>.backup.json es obligatorio para escribir (ignorado por Git)." };
  return { projectId: args.production ? PRODUCTION_PROJECT : DEMO_PROJECT, write };
}

const label = id => `h:${crypto.createHash("sha256").update(id).digest("hex").slice(0, 10)}`;

/** Filas fuente de un índice UID, con la misma lectura que context() de foodApi. `get` = db o transacción. */
async function sourceCount(db, get, uid, authEmail) {
  const byEmail = await get(db.collection("store_managers").where("email", "==", authEmail));
  const bound = await get(db.collection("store_managers").where("boundUid", "==", uid));
  const reconciliation = bound.docs.some(d => d.get("bindingState") !== "REVOKED" && d.get("email") !== authEmail);
  const count = byEmail.docs.filter(d => d.get("bindingState") === "VERIFIED" && d.get("boundUid") === uid &&
    Array.isArray(d.get("assignedStoreIds")) && d.get("assignedStoreIds").length > 0).length;
  return { count, reconciliation };
}

function classify(id, data, source) {
  const uid = data.uid;
  if (data.kind !== "UID" || typeof uid !== "string" || id !== `uid_${uid}` || typeof data.authEmail !== "string") return "INVALID_INDEX";
  if (source.reconciliation) return "RECONCILIATION";
  if (data[FIELD] === undefined) return "MISSING";
  return data[FIELD] === source.count ? "OK" : "MISMATCH";
}

/** Inventario de solo lectura. `idPrefix` acota la prueba a sus propios documentos. */
async function inventory(db, { idPrefix = "" } = {}) {
  const entries = [];
  const indexed = new Set();
  let last = null;
  for (;;) {
    let query = db.collection(INDEX).where("kind", "==", "UID").orderBy(FieldPath.documentId()).limit(PAGE);
    if (last) query = query.startAfter(last);
    else if (idPrefix) query = query.startAt(`uid_${idPrefix}`);
    const page = await query.get();
    for (const doc of page.docs) {
      if (idPrefix && !doc.id.startsWith(`uid_${idPrefix}`)) continue;
      indexed.add(doc.id);
      const data = doc.data();
      const source = typeof data.uid === "string" && typeof data.authEmail === "string"
        ? await sourceCount(db, q => q.get(), data.uid, data.authEmail) : { count: 0, reconciliation: false };
      entries.push({ id: doc.id, state: classify(doc.id, data, source), expected: source.count,
        updateTime: { seconds: doc.updateTime.seconds, nanoseconds: doc.updateTime.nanoseconds } });
    }
    if (page.size < PAGE || (idPrefix && !page.docs[page.docs.length - 1].id.startsWith(`uid_${idPrefix}`))) break;
    last = page.docs[page.docs.length - 1].id;
  }
  // INDEX_ABSENT: VERIFIED rows whose uid has no UID index (report only).
  const verified = await db.collection("store_managers").where("bindingState", "==", "VERIFIED").get();
  const absent = new Set();
  for (const doc of verified.docs) {
    const uid = doc.get("boundUid");
    if (typeof uid !== "string" || (idPrefix && !uid.startsWith(idPrefix))) continue;
    if (!indexed.has(`uid_${uid}`) && !(await db.doc(`${INDEX}/uid_${uid}`).get()).exists) absent.add(uid);
  }
  return { entries, indexAbsent: absent.size };
}

function writeBackup(path, projectId, entries) {
  const payload = { kind: BACKUP_KIND, projectId, createdAt: new Date().toISOString(),
    note: `Antes del relleno estos documentos NO tenían ${FIELD}. Reversión: borrar solo ese campo con precondición.`,
    entries: entries.map(e => ({ id: e.id, updateTime: e.updateTime, expected: e.expected })) };
  const text = JSON.stringify(payload, null, 2);
  fs.writeFileSync(path, text, { encoding: "utf8", flag: "wx", mode: 0o600 });
  const back = JSON.parse(fs.readFileSync(path, "utf8"));
  const checksum = s => crypto.createHash("sha256").update(s).digest("hex");
  if (back.kind !== BACKUP_KIND || back.entries.length !== entries.length ||
      checksum(JSON.stringify(back.entries.map(e => e.id))) !== checksum(JSON.stringify(entries.map(e => e.id)))) {
    throw new Error("El respaldo no se pudo validar tras escribirlo; no se escribe nada.");
  }
}

/** Escribe solo las entradas MISSING. Devuelve resultados por entrada (sin UID). */
async function apply(db, entries) {
  const results = [];
  for (const entry of entries.filter(e => e.state === "MISSING")) {
    const ref = db.collection(INDEX).doc(entry.id);
    const planned = new Timestamp(entry.updateTime.seconds, entry.updateTime.nanoseconds);
    try {
      const outcome = await db.runTransaction(async tx => {
        const snap = await tx.get(ref);
        if (!snap.exists || !snap.updateTime.isEqual(planned)) return { status: "CONFLICT" };
        const data = snap.data();
        if (data[FIELD] !== undefined) return { status: "ALREADY_SET" };
        const source = await sourceCount(db, q => tx.get(q), data.uid, data.authEmail);
        if (classify(entry.id, data, source) !== "MISSING") return { status: "SKIPPED_SOURCE_CHANGED" };
        tx.update(ref, { [FIELD]: source.count }, { lastUpdateTime: planned });
        return { status: "WRITTEN", value: source.count, sourceChanged: source.count !== entry.expected };
      });
      results.push({ id: entry.id, ...outcome });
    } catch (error) {
      if (CONFLICT_CODES.has(error && error.code)) results.push({ id: entry.id, status: "CONFLICT" });
      else throw error;
    }
  }
  return results;
}

/** Verificación posterior: cada escrito debe seguir coincidiendo con sus fuentes. */
async function verify(db, results) {
  let mismatches = 0;
  for (const r of results.filter(x => x.status === "WRITTEN")) {
    const data = (await db.collection(INDEX).doc(r.id).get()).data();
    const source = await sourceCount(db, q => q.get(), data.uid, data.authEmail);
    if (data[FIELD] !== source.count) mismatches++;
  }
  return mismatches;
}

function summary(entries, indexAbsent) {
  const counts = {};
  for (const e of entries) counts[e.state] = (counts[e.state] || 0) + 1;
  return { total: entries.length, ...counts, INDEX_ABSENT: indexAbsent,
    attention: entries.filter(e => ["MISMATCH", "RECONCILIATION", "INVALID_INDEX"].includes(e.state)).map(e => `${label(e.id)} ${e.state}`) };
}

async function run(db, target, args) {
  const { entries, indexAbsent } = await inventory(db, { idPrefix: args.idPrefix });
  const report = { mode: target.write ? "WRITE" : "DRY_RUN", inventory: summary(entries, indexAbsent) };
  if (!target.write) return report;
  const missing = entries.filter(e => e.state === "MISSING");
  if (missing.length) writeBackup(args.backupPath, target.projectId, missing);
  const results = await apply(db, entries);
  const written = {};
  for (const r of results) written[r.status] = (written[r.status] || 0) + 1;
  report.write = written;
  report.verificationMismatches = await verify(db, results);
  return report;
}

async function main() {
  const args = parseArgs(process.argv.slice(2));
  const target = resolveTarget(args, process.env);
  if (target.error) { console.error(target.error); process.exit(2); }
  const app = initializeApp({ projectId: target.projectId }, "f5-backfill");
  try {
    const report = await run(getFirestore(app), target, args);
    console.log(JSON.stringify(report, null, 2));
    if (report.verificationMismatches) process.exit(1);
  } finally { await deleteApp(app); }
}

if (require.main === module) main().catch(error => { console.error(error instanceof Error ? error.message : error); process.exit(1); });
module.exports = { parseArgs, resolveTarget, inventory, apply, verify, run, writeBackup, FIELD, PRODUCTION_PROJECT };
