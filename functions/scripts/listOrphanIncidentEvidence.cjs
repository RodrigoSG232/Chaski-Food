"use strict";
/**
 * HU26 — DRY-RUN de solo lectura. Lista objetos PRIVADOS de `incident_evidence/` (escritos solo por foodApi, opción B)
 * que NO están vinculados a una incidencia (ruta + generation) y cuyo permiso ya no puede vincularlos (vencido, consumido
 * sin ese hueco, inexistente o de otro dueño). Incluye los huérfanos que deja una revocación o un vencimiento DURANTE la
 * subida (Firestore y Storage no son atómicos). Para cada candidato muestra generation, metageneration, tamaño, la
 * huella sha256 registrada por el servidor y el estado del permiso. Un objeto sin sha256 no fue escrito por foodApi
 * (subida directa heredada o manual): se marca aparte. Nunca borra, mueve ni modifica metadatos: solo lee.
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
 *     node scripts/listOrphanIncidentEvidence.cjs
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
  const args = { allowNonEmulator: false, project: DEMO_PROJECT, bucket: null, showPaths: false, manifest: null };
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a === "--allow-non-emulator") args.allowNonEmulator = true;
    else if (a === "--show-paths") args.showPaths = true;
    else if (a === "--project") args.project = argv[++i];
    else if (a === "--bucket") args.bucket = argv[++i];
    else if (a === "--manifest") args.manifest = argv[++i];
    else if (a === "--delete" || a === "--apply") throw new Error("Este script es solo DRY-RUN; no existe modo de borrado.");
    else throw new Error(`Argumento desconocido: ${a}`);
  }
  if (!args.project || !/^[a-z0-9-]{4,40}$/.test(args.project)) throw new Error("--project inválido");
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
  const parts = name.slice(PREFIX.length).split("/");
  if (parts.length !== 4 || parts.some(p => !p)) return null;
  const [uid, orderId, permitId, slot] = parts;
  return { uid, orderId, permitId, slot };
}

async function classify(db, name, generation, now, cache) {
  const p = parsePath(name);
  if (!p) return { reason: "UNEXPECTED_PATH" };
  if (!cache.permits.has(p.permitId))
    cache.permits.set(p.permitId, (await db.doc(`incident_upload_permits/${p.permitId}`).get()).data());
  const permit = cache.permits.get(p.permitId);
  if (!permit) return { reason: "PERMIT_MISSING", p };
  if (permit.uid !== p.uid || permit.orderId !== p.orderId) return { reason: "PERMIT_MISMATCH", p };
  if (permit.status === "CONSUMED" && typeof permit.incidentId === "string") {
    const key = `${p.orderId}/${permit.incidentId}`;
    if (!cache.incidents.has(key))
      cache.incidents.set(key, (await db.doc(`food_orders/${p.orderId}/incidents/${permit.incidentId}`).get()).data());
    const incident = cache.incidents.get(key);
    const link = (incident?.evidence ?? []).find(e => e && e.path === name);
    if (link && String(link.generation) === generation) return null; // vinculada: nunca es candidata (aunque falte sha256)
    // Ruta vinculada pero con otra generation viva: anomalía (las reglas impiden sobrescribir). Solo revisión manual.
    if (link) return { reason: "LINKED_GENERATION_MISMATCH_REVIEW", p };
    // Permiso consumido, pero este slot no quedó vinculado (subido y no reportado).
    return { reason: "CONSUMED_SLOT_NOT_LINKED", p };
  }
  const expired = !(permit.expiresAt instanceof Timestamp) || permit.expiresAt.toMillis() <= now;
  if (permit.status === "ACTIVE" && !expired) return null; // aún puede vincularse: no se toca
  return { reason: "PERMIT_EXPIRED_NOT_LINKED", p };
}

async function main() {
  const args = parseArgs(process.argv.slice(2));
  const target = assertTarget(args);
  const bucketName = args.bucket ?? `${args.project}.appspot.com`;
  const app = initializeApp({ projectId: args.project, storageBucket: bucketName }, "orphan-evidence-dry-run");
  try {
    const db = getFirestore(app);
    const [files] = await getStorage(app).bucket().getFiles({ prefix: PREFIX });
    const now = Date.now(), cache = { permits: new Map(), incidents: new Map() }, candidates = [];
    for (const file of files) {
      const verdict = await classify(db, file.name, String(file.metadata?.generation ?? ""), now, cache);
      if (!verdict) continue;
      const meta = file.metadata ?? {};
      const shown = args.showPaths || !verdict.p ? file.name
        : `${PREFIX}${mask(verdict.p.uid)}/${mask(verdict.p.orderId)}/${verdict.p.permitId}/${verdict.p.slot}`;
      const sha256 = typeof meta.metadata?.sha256 === "string" ? meta.metadata.sha256 : null;
      const permit = verdict.p ? cache.permits.get(verdict.p.permitId) : undefined;
      const entry = { reason: verdict.reason, serverWritten: !!sha256, sha256, permitStatus: permit?.status ?? null,
        permitExpiresAt: permit?.expiresAt instanceof Timestamp ? permit.expiresAt.toDate().toISOString() : null, generation: String(meta.generation ?? ""), metageneration: String(meta.metageneration ?? ""),
        size: Number(meta.size ?? 0), updated: meta.updated ?? null, hasDownloadToken: !!meta.metadata?.firebaseStorageDownloadTokens };
      candidates.push({ shown: { path: shown, ...entry }, real: { path: file.name, ...entry } });
    }
    console.log(`Destino: ${target}; bucket ${args.showPaths ? bucketName : "(oculto)"}; DRY-RUN: no se borra nada.`);
    console.log(`Objetos revisados: ${files.length}; candidatos huérfanos: ${candidates.length}`);
    const byReason = candidates.reduce((acc, c) => ({ ...acc, [c.real.reason]: (acc[c.real.reason] ?? 0) + 1 }), {});
    console.log(`Por motivo: ${JSON.stringify(byReason)}`);
    for (const c of candidates) console.log(JSON.stringify(c.shown));
    if (args.manifest) {
      const manifest = { kind: "chaski.incidentEvidence.orphanManifest", version: 1, dryRun: true, target, project: args.project,
        bucket: bucketName, generatedAt: new Date(now).toISOString(), scanned: files.length, byReason,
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

main().catch(error => { console.error(error.message); process.exitCode = 1; });
