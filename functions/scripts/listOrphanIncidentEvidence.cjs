"use strict";
/**
 * HU26 — DRY-RUN de solo lectura (F4). Clasifica TODOS los objetos PRIVADOS de `incident_evidence/` (escritos solo por
 * foodApi, opción B) y solo propone como candidatos los realmente abandonados. Clases (ver classifyEvidence):
 *   LINKED                         vinculada a una incidencia con la MISMA ruta y generation (nunca candidata).
 *   LINKED_GENERATION_MISMATCH     la ruta está vinculada pero el objeto vivo tiene OTRA generation: revisión manual
 *                                  (no candidata: borrar podría tocar evidencia; el servidor nunca sobrescribe).
 *   PERMIT_ACTIVE                  permiso ACTIVE y vigente: aún puede vincularse o la subida sigue en curso (no candidata).
 *   RECENT_GRACE                   permiso ya cerrado pero objeto creado hace menos de --grace-minutes (def. 10): una
 *                                  subida concurrente puede estar terminando de revalidarse; se reevalúa luego.
 *   ABANDONED_PERMIT_EXPIRED       escrito mientras el permiso estaba ACTIVE; el permiso venció sin reporte. Candidata.
 *   ABANDONED_SLOT_NOT_LINKED      permiso CONSUMED por un reporte que no incluyó este hueco. Candidata.
 *   WRITTEN_AFTER_PERMIT_CLOSED    objeto creado DESPUÉS de consumirse o vencer el permiso (subida concurrente que perdió
 *                                  la carrera con el reporte o la revalidación posterior). Candidata.
 *   PERMIT_MISSING / PERMIT_MISMATCH / UNEXPECTED_PATH   anomalías. Candidatas solo para revisión manual.
 * «Escrito mientras el permiso estaba ACTIVE» se decide con timeCreated del objeto frente a consumedAt/expiresAt; un objeto
 * escrito con el permiso vigente NUNCA se trata como abandonado mientras el permiso siga vigente. Un objeto sin sha256 no
 * fue escrito por foodApi (subida heredada o manual): serverWritten=false. Nunca borra, mueve ni modifica metadatos.
 *
 * Por defecto exige el emulador (FIRESTORE_EMULATOR_HOST y STORAGE_EMULATOR_HOST) y el proyecto demo-chaski-hu15.
 * Apuntar a otro proyecto requiere, a propósito, las DOS banderas explícitas:
 *   --allow-non-emulator --project <id> [--bucket <bucket>]
 * Los UID y orderId se enmascaran en la salida salvo que se pase --show-paths (no publicar esa salida).
 * El bucket debe pertenecer al proyecto (<id>.appspot.com o <id>.firebasestorage.app); otro bucket se rechaza.
 *
 * Manifiesto opcional para una limpieza FUTURA (que requerirá aprobación aparte):
 *   --manifest <ruta>.orphan-manifest.json
 * Escribe un JSON con cada candidato: ruta REAL, generation y metageneration exactas (un borrado futuro debe usar
 * ifGenerationMatch para no tocar un objeto distinto), motivo, tamaño y fecha. Contiene UID y orderId en claro: el
 * patrón *.orphan-manifest.json está en .gitignore; no se publica ni se adjunta. No sobrescribe un archivo existente.
 *
 * Uso (emulador, desde functions/):
 *   FIRESTORE_EMULATOR_HOST=127.0.0.1:8089 STORAGE_EMULATOR_HOST=http://127.0.0.1:9199 \
 *     node scripts/listOrphanIncidentEvidence.cjs [--grace-minutes 10]
 */
const crypto = require("node:crypto");
const fs = require("node:fs");
const path = require("node:path");
const { initializeApp, deleteApp } = require("firebase-admin/app");
const { getFirestore, Timestamp } = require("firebase-admin/firestore");
const { getStorage } = require("firebase-admin/storage");

const DEMO_PROJECT = "demo-chaski-hu15";
const PREFIX = "incident_evidence/";

function parseArgs(argv) {
  const args = { allowNonEmulator: false, project: DEMO_PROJECT, bucket: null, showPaths: false, manifest: null, graceMinutes: 10 };
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a === "--allow-non-emulator") args.allowNonEmulator = true;
    else if (a === "--show-paths") args.showPaths = true;
    else if (a === "--project") args.project = argv[++i];
    else if (a === "--bucket") args.bucket = argv[++i];
    else if (a === "--manifest") args.manifest = argv[++i];
    else if (a === "--grace-minutes") args.graceMinutes = Number(argv[++i]);
    else if (a === "--delete" || a === "--apply") throw new Error("Este script es solo DRY-RUN; no existe modo de borrado.");
    else throw new Error(`Argumento desconocido: ${a}`);
  }
  if (!args.project || !/^[a-z0-9-]{4,40}$/.test(args.project)) throw new Error("--project inválido");
  if (!Number.isInteger(args.graceMinutes) || args.graceMinutes < 0 || args.graceMinutes > 1440) throw new Error("--grace-minutes inválido (0-1440)");
  const allowedBuckets = [`${args.project}.appspot.com`, `${args.project}.firebasestorage.app`];
  if (args.bucket !== null && !allowedBuckets.includes(args.bucket))
    throw new Error(`--bucket debe ser uno de los del proyecto: ${allowedBuckets.join(" | ")}`);
  if (args.manifest !== null) {
    if (typeof args.manifest !== "string" || !args.manifest.endsWith(".orphan-manifest.json"))
      throw new Error("--manifest debe terminar en .orphan-manifest.json (patrón ignorado por Git)");
    if (fs.existsSync(args.manifest)) throw new Error("--manifest ya existe; no se sobrescribe");
  }
  return args;
}

function assertTarget(args) {
  const emulated = !!process.env.FIRESTORE_EMULATOR_HOST && !!process.env.STORAGE_EMULATOR_HOST;
  if (emulated) {
    if (args.project !== DEMO_PROJECT && !args.allowNonEmulator)
      throw new Error(`En emulador solo se admite ${DEMO_PROJECT} salvo --allow-non-emulator.`);
    return "LOCAL (emulador)";
  }
  if (process.env.FIRESTORE_EMULATOR_HOST || process.env.STORAGE_EMULATOR_HOST)
    throw new Error("Configuración mixta: define ambos emuladores (Firestore y Storage) o ninguno.");
  if (!args.allowNonEmulator || args.project === DEMO_PROJECT)
    throw new Error("Sin emulador. Para leer un proyecto real usa --allow-non-emulator --project <id> (solo lectura).");
  return "CONECTADO (proyecto real, solo lectura)";
}

const mask = (value) => crypto.createHash("sha256").update(String(value)).digest("hex").slice(0, 10);

/** incident_evidence/{uid}/{orderId}/{permitId}/{slot} */
function parsePath(name) {
  if (typeof name !== "string" || !name.startsWith(PREFIX)) return null;
  const parts = name.slice(PREFIX.length).split("/");
  if (parts.length !== 4 || parts.some(p => !p)) return null;
  const [uid, orderId, permitId, slot] = parts;
  return { uid, orderId, permitId, slot };
}

const NOT_CANDIDATES = new Set(["LINKED", "LINKED_GENERATION_MISMATCH", "PERMIT_ACTIVE", "RECENT_GRACE"]);
const millis = (t) => (t && typeof t.toMillis === "function" ? t.toMillis() : null);

/**
 * Pure classification (unit-tested in test/orphanEvidenceClassification.test.ts). object = { name, generation,
 * timeCreatedMillis }; permit and incident are plain Firestore data (or undefined); now and graceMillis in ms.
 */
function classifyEvidence(object, permit, incident, now, graceMillis) {
  const p = parsePath(object.name);
  if (!p) return { reason: "UNEXPECTED_PATH", p: null };
  // A linked path is checked first and independently of the permit state.
  const link = (incident?.evidence ?? []).find(e => e && e.path === object.name);
  if (link) return { reason: String(link.generation) === String(object.generation) ? "LINKED" : "LINKED_GENERATION_MISMATCH", p };
  if (!permit) return { reason: "PERMIT_MISSING", p };
  if (permit.uid !== p.uid || permit.orderId !== p.orderId) return { reason: "PERMIT_MISMATCH", p };
  const expiresAt = millis(permit.expiresAt);
  const active = permit.status === "ACTIVE" && expiresAt !== null && expiresAt > now;
  if (active) return { reason: "PERMIT_ACTIVE", p };
  const created = Number.isFinite(object.timeCreatedMillis) ? object.timeCreatedMillis : null;
  if (created !== null && now - created < graceMillis) return { reason: "RECENT_GRACE", p };
  const closedAt = permit.status === "CONSUMED" ? millis(permit.consumedAt) ?? expiresAt : expiresAt;
  if (created !== null && closedAt !== null && created > closedAt) return { reason: "WRITTEN_AFTER_PERMIT_CLOSED", p };
  if (permit.status === "CONSUMED") return { reason: "ABANDONED_SLOT_NOT_LINKED", p };
  return { reason: "ABANDONED_PERMIT_EXPIRED", p };
}

async function loadContext(db, p, cache) {
  if (!p) return { permit: undefined, incident: undefined };
  if (!cache.permits.has(p.permitId))
    cache.permits.set(p.permitId, (await db.doc(`incident_upload_permits/${p.permitId}`).get()).data());
  const permit = cache.permits.get(p.permitId);
  let incident;
  if (permit && permit.status === "CONSUMED" && typeof permit.incidentId === "string" && permit.orderId === p.orderId) {
    const key = `${p.orderId}/${permit.incidentId}`;
    if (!cache.incidents.has(key))
      cache.incidents.set(key, (await db.doc(`food_orders/${p.orderId}/incidents/${permit.incidentId}`).get()).data());
    incident = cache.incidents.get(key);
  }
  return { permit, incident };
}

async function main() {
  const args = parseArgs(process.argv.slice(2));
  const target = assertTarget(args);
  const bucketName = args.bucket ?? `${args.project}.appspot.com`;
  const app = initializeApp({ projectId: args.project, storageBucket: bucketName }, "orphan-evidence-dry-run");
  try {
    const db = getFirestore(app);
    const [files] = await getStorage(app).bucket().getFiles({ prefix: PREFIX });
    const now = Date.now(), cache = { permits: new Map(), incidents: new Map() }, candidates = [], byClass = {};
    for (const file of files) {
      const meta = file.metadata ?? {};
      const timeCreatedMillis = meta.timeCreated ? Date.parse(meta.timeCreated) : NaN;
      const p = parsePath(file.name);
      const { permit, incident } = await loadContext(db, p, cache);
      const verdict = classifyEvidence({ name: file.name, generation: String(meta.generation ?? ""), timeCreatedMillis },
        permit, incident, now, args.graceMinutes * 60_000);
      byClass[verdict.reason] = (byClass[verdict.reason] ?? 0) + 1;
      if (NOT_CANDIDATES.has(verdict.reason)) continue;
      const shown = args.showPaths || !verdict.p ? file.name
        : `${PREFIX}${mask(verdict.p.uid)}/${mask(verdict.p.orderId)}/${verdict.p.permitId}/${verdict.p.slot}`;
      const sha256 = typeof meta.metadata?.sha256 === "string" ? meta.metadata.sha256 : null;
      const entry = { reason: verdict.reason, serverWritten: !!sha256, sha256, permitStatus: permit?.status ?? null,
        permitExpiresAt: permit?.expiresAt instanceof Timestamp ? permit.expiresAt.toDate().toISOString() : null,
        generation: String(meta.generation ?? ""), metageneration: String(meta.metageneration ?? ""),
        size: Number(meta.size ?? 0), timeCreated: meta.timeCreated ?? null, updated: meta.updated ?? null,
        hasDownloadToken: !!meta.metadata?.firebaseStorageDownloadTokens };
      candidates.push({ shown: { path: shown, ...entry }, real: { path: file.name, ...entry } });
    }
    console.log(`Destino: ${target}; bucket ${args.showPaths ? bucketName : "(oculto)"}; DRY-RUN: no se borra nada.`);
    console.log(`Objetos revisados: ${files.length}; candidatos huérfanos: ${candidates.length}`);
    console.log(`Por clase: ${JSON.stringify(byClass)}`);
    for (const c of candidates) console.log(JSON.stringify(c.shown));
    if (args.manifest) {
      const manifest = { kind: "chaski.incidentEvidence.orphanManifest", version: 2, dryRun: true, target, project: args.project,
        bucket: bucketName, generatedAt: new Date(now).toISOString(), graceMinutes: args.graceMinutes, scanned: files.length, byClass,
        // Reglas para un borrado futuro (no implementado aquí): revalidar cada candidato justo antes y borrar con
        // ifGenerationMatch=generation; nunca una ruta vinculada a una incidencia.
        candidates: candidates.map(c => c.real) };
      fs.mkdirSync(path.dirname(path.resolve(args.manifest)), { recursive: true });
      fs.writeFileSync(args.manifest, JSON.stringify(manifest, null, 2), { encoding: "utf8", flag: "wx" });
      console.log("Manifiesto escrito (contiene rutas reales: no publicar).");
    }
  } finally {
    await deleteApp(app);
  }
}

module.exports = { classifyEvidence, parsePath, NOT_CANDIDATES };

if (require.main === module) main().catch(error => { console.error(error.message); process.exitCode = 1; });
