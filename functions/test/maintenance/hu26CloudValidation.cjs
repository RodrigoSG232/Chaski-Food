"use strict";
/**
 * HU26 · F3 — Validación CONTROLADA de evidencias en el proyecto Cloud existente, modo ALLOWLIST. PREPARADO, NO EJECUTADO.
 * Vive en functions/test/ (firebase.json ignora "test": nunca se despliega). No borra nada en ninguna fase.
 *
 * ── Qué comprueba ────────────────────────────────────────────────────────────────────────────────────────────────────
 *  A. (solo lectura) listado: evidenceEnabled=true para el uid permitido en un pedido de negocio sintético y false para
 *     un uid excluido; acceso anónimo denegado (401) a permisos, subida y visor admin; lectura DIRECTA de Storage
 *     denegada (sin token y con ID token de cliente); marca sintética del negocio (Admin SDK, solo lectura).
 *  B. (--execute) flujo real por foodApi con la cuenta sintética permitida: permiso, subida (registra bytes y latencia
 *     cliente), reintento idempotente (misma generation, replayed=true, sin nueva escritura), otra foto en el mismo hueco
 *     → 409 EVIDENCE_SLOT_TAKEN, reporte con la foto, reintento del reporte (replayed), subida sobre permiso CONSUMIDO →
 *     409; uid excluido → 403 EVIDENCE_DISABLED en permiso/subida/reporte con fotos; reporte SIN fotos del excluido → 200
 *     (solo con --include-no-photo-report, crea una incidencia sintética). Después, Admin SDK de solo lectura:
 *     metadatos del objeto (sin firebaseStorageDownloadTokens y metageneration=1 ⇒ nunca tuvo token desde la creación,
 *     sha256 de metadatos = SHA-256 local = respuesta del servidor, generation de la respuesta = generation viva =
 *     generation vinculada en la incidencia), y el visor admin (bytes con el mismo SHA-256).
 *     Además deja una EVIDENCIA ABANDONADA a propósito (segundo permiso, una foto, sin reporte) e imprime su permitId.
 *  C. (--phase abandoned --permit <id>, ≥ 16 min después) el permiso venció sin consumirse y el objeto sigue privado;
 *     indica ejecutar scripts/listOrphanIncidentEvidence.cjs (dry-run) que debe listarlo como ABANDONED_PERMIT_EXPIRED.
 *  D. (--phase revoked) tras desactivar (DISABLED) o quitar el uid de la lista: evidenceEnabled=false y 403
 *     EVIDENCE_DISABLED en permiso. Opcional con STORE_ID_TOKEN/STORE_ID/STORE_ORDER_ID tras revocar la asignación
 *     store_managers del responsable sintético: su permiso da 403/404.
 *  Latencia: se mide en el cliente (ms por solicitud) y se imprime el comando de Cloud Logging (solo lectura) para leer
 *  httpRequest.latency del servicio foodapi (procesamiento en Cloud Run). No se ejecuta gcloud desde aquí.
 *
 * ── Entradas (variables de entorno; NO pegar tokens en archivos versionados ni en chats) ─────────────────────────────
 *  CHASKI_PROJECT        id del proyecto Cloud (se exige además --confirm-project <mismo id>).
 *  FOODAPI_BASE_URL      p. ej. https://<servicio>.a.run.app/api/v1 (sin barra final).
 *  STORAGE_BUCKET        bucket por defecto del proyecto (<id>.firebasestorage.app o <id>.appspot.com).
 *  ALLOWED_ID_TOKEN      ID token de la cuenta SINTÉTICA incluida en la lista. Obtenerlo por un medio autorizado
 *                        (p. ej. sesión de la app de pruebas con esa cuenta); el script no pide ni maneja contraseñas.
 *  EXCLUDED_ID_TOKEN     ID token de otra cuenta sintética NO incluida.
 *  ADMIN_ID_TOKEN        ID token de una cuenta con claim admin (solo para el visor admin; opcional en fase A).
 *  SYNTHETIC_ORDER_ID    pedido del comprador permitido, de un negocio con labScenario=true o seedNamespace=marketplace-demo,
 *                        en estado con ventana de incidencias abierta (p. ej. COMPLETED < 7 días).
 *  EXCLUDED_ORDER_ID     pedido del comprador excluido (también de negocio sintético).
 *  Admin SDK: credenciales ADC de solo lectura (gcloud auth application-default login con un rol lector de Firestore y
 *  Storage). El script solo hace get()/getMetadata()/exists(); nunca escribe con Admin SDK.
 *
 * ── Activación / desactivación (NO lo hace este script; lo ejecuta el responsable con autorización) ─────────────────
 *  Opción recomendada (queda versionada la intención, no los uid): archivo functions/.env.<projectId> (ignorado por Git):
 *      CHASKI_INCIDENT_EVIDENCE=ALLOWLIST
 *      CHASKI_INCIDENT_EVIDENCE_ALLOWLIST=<uidSintetico1>,<uidSintetico2>
 *    y `firebase deploy --only functions:foodApi --project <id>`.
 *  Alternativa sin redeploy de código (una nueva revisión de Cloud Run con el mismo código):
 *      gcloud run services update foodapi --region southamerica-west1 --project <id> \
 *        --update-env-vars "^@^CHASKI_INCIDENT_EVIDENCE=ALLOWLIST@CHASKI_INCIDENT_EVIDENCE_ALLOWLIST=<uid1>,<uid2>"
 *    ("^@^" cambia el separador de gcloud a "@" para que la coma quede dentro del valor de la lista).
 *    Ojo: un `firebase deploy` posterior reemplaza las variables por las de .env.<projectId>; mantener ambos coherentes.
 *  Desactivar (reversión inmediata): CHASKI_INCIDENT_EVIDENCE=DISABLED (o quitar la variable) por cualquiera de las dos
 *    vías. Cualquier valor distinto de ALLOWLIST/ENABLED, una lista vacía o un uid inválido = DISABLED (fail-closed).
 *  Nunca usar ENABLED en esta validación.
 *
 * ── Uso ──────────────────────────────────────────────────────────────────────────────────────────────────────────────
 *  node test/maintenance/hu26CloudValidation.cjs --confirm-project <id>                     # fase A (solo lectura)
 *  node test/maintenance/hu26CloudValidation.cjs --confirm-project <id> --execute [--jpeg <ruta.jpg>] [--include-no-photo-report]
 *  node test/maintenance/hu26CloudValidation.cjs --confirm-project <id> --phase abandoned --permit <permitId>
 *  node test/maintenance/hu26CloudValidation.cjs --confirm-project <id> --phase revoked
 *  La salida enmascara uid y orderId. Cualquier comprobación fallida termina con código 1: es un CRITERIO DE PARADA
 *  (desactivar de inmediato y no continuar).
 */
const crypto = require("node:crypto");
const fs = require("node:fs");

const sha256 = (b) => crypto.createHash("sha256").update(b).digest("hex");
const mask = (v) => sha256(String(v)).slice(0, 10);
// Minimal structurally valid JPEG (32x16), used when --jpeg is not given.
const TINY_JPEG = Buffer.from([0xff, 0xd8, 0xff, 0xc0, 0x00, 0x11, 0x08, 0x00, 0x10, 0x00, 0x20, 0x03, 1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1,
  0xff, 0xda, 0x00, 0x02, 0x00, 0xff, 0xd9]);

function parseArgs(argv) {
  const a = { confirm: null, execute: false, phase: "readonly", permit: null, jpeg: null, noPhotoReport: false };
  for (let i = 0; i < argv.length; i++) {
    const v = argv[i];
    if (v === "--confirm-project") a.confirm = argv[++i];
    else if (v === "--execute") a.execute = true;
    else if (v === "--phase") a.phase = argv[++i];
    else if (v === "--permit") a.permit = argv[++i];
    else if (v === "--jpeg") a.jpeg = argv[++i];
    else if (v === "--include-no-photo-report") a.noPhotoReport = true;
    else if (v === "--delete" || v === "--apply") throw new Error("Sin modo de borrado ni de escritura con Admin SDK.");
    else throw new Error(`Argumento desconocido: ${v}`);
  }
  if (a.execute) a.phase = "execute";
  if (!["readonly", "execute", "abandoned", "revoked"].includes(a.phase)) throw new Error("--phase inválida");
  return a;
}

function env(name, required = true) {
  const v = process.env[name];
  if (required && !v) throw new Error(`Falta ${name}`);
  return v || null;
}

let failures = 0;
function check(label, ok, detail = "") {
  console.log(`${ok ? "OK  " : "FALLO"} ${label}${detail ? ` — ${detail}` : ""}`);
  if (!ok) failures++;
}

function client(base) {
  return async function call(method, route, { token, json, bytes } = {}) {
    const headers = {};
    if (token) headers.Authorization = `Bearer ${token}`;
    let body;
    if (json !== undefined) { headers["Content-Type"] = "application/json"; body = JSON.stringify(json); }
    if (bytes) { headers["Content-Type"] = "image/jpeg"; body = bytes; }
    const t0 = performance.now();
    const res = await fetch(`${base}${route}`, { method, headers, body });
    const buf = Buffer.from(await res.arrayBuffer());
    const ms = Math.round(performance.now() - t0);
    let parsed = null;
    if ((res.headers.get("content-type") || "").includes("json")) { try { parsed = JSON.parse(buf.toString("utf8")); } catch { /* */ } }
    return { status: res.status, body: parsed, bytes: buf, ms };
  };
}

async function adminReaders(project, bucketName) {
  const { initializeApp, applicationDefault } = require("firebase-admin/app");
  const { getFirestore } = require("firebase-admin/firestore");
  const { getStorage } = require("firebase-admin/storage");
  const app = initializeApp({ credential: applicationDefault(), projectId: project, storageBucket: bucketName }, "hu26-cloud-readonly");
  const db = getFirestore(app), bucket = getStorage(app).bucket();
  // Read-only surface on purpose: no set/update/delete/save is reachable from here.
  return {
    app,
    get: async (path) => (await db.doc(path).get()).data(),
    objectMeta: async (path) => { const [m] = await bucket.file(path).getMetadata(); return m; },
    exists: async (path) => (await bucket.file(path).exists())[0],
  };
}

const syntheticBusiness = (b) => !!b && (b.labScenario === true || b.seedNamespace === "marketplace-demo");

async function phaseReadonly(ctx) {
  const { call, allowed, excluded, order, excludedOrder, admin, bucketName, ro } = ctx;
  const o = (await ro.get(`food_orders/${order}`)) || {};
  check("pedido sintético existe", !!o.orderId, `order ${mask(order)}`);
  check("negocio marcado como sintético (labScenario/seedNamespace)", syntheticBusiness(await ro.get(`business_requests/${o.businessId}`)));
  const list = await call("GET", `/me/orders/${order}/incidents`, { token: allowed });
  check("uid permitido: evidenceEnabled=true", list.status === 200 && list.body?.evidenceEnabled === true, `${list.ms} ms`);
  const exList = await call("GET", `/me/orders/${excludedOrder}/incidents`, { token: excluded });
  check("uid excluido: evidenceEnabled=false", exList.status === 200 && exList.body?.evidenceEnabled === false);
  const fake = crypto.randomUUID();
  check("anónimo: permiso denegado", (await call("POST", `/me/orders/${order}/incident-uploads`, { json: { permitId: fake } })).status === 401);
  check("anónimo: subida denegada", (await call("PUT", `/me/orders/${order}/incident-uploads/${fake}/slots/1`, { bytes: TINY_JPEG })).status === 401);
  check("anónimo: visor admin denegado", (await call("GET", `/admin/order-incidents/${order}/x/evidence/1`)).status === 401);
  if (admin) check("cliente: visor admin denegado", [403].includes((await call("GET", `/admin/order-incidents/${order}/x/evidence/1`, { token: allowed })).status));
  // Direct Storage access (Firebase Storage REST), with and without a client token: storage.rules deny-all.
  const objectUrl = (p) => `https://firebasestorage.googleapis.com/v0/b/${bucketName}/o/${encodeURIComponent(p)}?alt=media`;
  const probe = `incident_evidence/${ctx.allowedUid}/${order}/${fake}/1`;
  const direct = await fetch(objectUrl(probe));
  check("Storage directo sin token denegado", [401, 403].includes(direct.status), `HTTP ${direct.status}`);
  const directTok = await fetch(objectUrl(probe), { headers: { Authorization: `Firebase ${allowed}` } });
  check("Storage directo con token de cliente denegado", [401, 403].includes(directTok.status), `HTTP ${directTok.status}`);
  return objectUrl;
}

async function verifyStored(ctx, path, expected, label) {
  const m = await ctx.ro.objectMeta(path);
  const tokens = m.metadata?.firebaseStorageDownloadTokens;
  check(`${label}: sin token de descarga`, !tokens);
  check(`${label}: metageneration=1 (sin cambios de metadatos desde la creación)`, String(m.metageneration) === "1", `metageneration ${m.metageneration}`);
  check(`${label}: generation exacta`, String(m.generation) === String(expected.generation), `gen ${m.generation}`);
  check(`${label}: sha256 de metadatos = servidor = local`, m.metadata?.sha256 === expected.sha256);
  check(`${label}: tamaño real`, Number(m.size) === expected.size, `${m.size} bytes`);
  check(`${label}: contentType image/jpeg y cache privada`, m.contentType === "image/jpeg" && /no-store/.test(m.cacheControl || ""));
  return m;
}

async function phaseExecute(ctx, args) {
  const objectUrl = await phaseReadonly(ctx);
  if (failures) throw new Error("La fase de solo lectura falló: no se ejecuta nada más (criterio de parada).");
  const { call, allowed, excluded, order, excludedOrder, admin } = ctx;
  const jpeg = args.jpeg ? fs.readFileSync(args.jpeg) : TINY_JPEG, localSha = sha256(jpeg);
  console.log(`Foto: ${jpeg.length} bytes, sha256 ${localSha.slice(0, 12)}…`);
  // Excluded uid: every evidence endpoint refused.
  const exPermit = crypto.randomUUID();
  check("excluido: permiso → EVIDENCE_DISABLED", (await call("POST", `/me/orders/${excludedOrder}/incident-uploads`, { token: excluded, json: { permitId: exPermit } })).body?.error === "EVIDENCE_DISABLED");
  check("excluido: subida → EVIDENCE_DISABLED", (await call("PUT", `/me/orders/${excludedOrder}/incident-uploads/${exPermit}/slots/1`, { token: excluded, bytes: jpeg })).body?.error === "EVIDENCE_DISABLED");
  const exReport = { operationId: crypto.randomUUID(), type: "OTHER", description: "Validación HU26 sintética (excluido)", evidence: { permitId: exPermit, slots: ["1"] } };
  check("excluido: reporte con fotos → EVIDENCE_DISABLED", (await call("POST", `/me/orders/${excludedOrder}/incidents`, { token: excluded, json: exReport })).body?.error === "EVIDENCE_DISABLED");
  if (args.noPhotoReport) {
    const { evidence, ...plain } = exReport; void evidence;
    check("excluido: reporte SIN fotos funciona", (await call("POST", `/me/orders/${excludedOrder}/incidents`, { token: excluded, json: plain })).status === 200);
  }
  // Allowed uid: permit, upload, idempotent retry, conflict, report, replay, consumed permit.
  const permitId = crypto.randomUUID(), base = `/me/orders/${order}/incident-uploads/${permitId}`;
  const permit = await call("POST", `/me/orders/${order}/incident-uploads`, { token: allowed, json: { permitId } });
  check("permitido: permiso ACTIVE", permit.status === 200 && permit.body?.status === "ACTIVE", `${permit.ms} ms`);
  const up = await call("PUT", `${base}/slots/1`, { token: allowed, bytes: jpeg });
  check("permitido: subida 200", up.status === 200, `transferencia+procesamiento ${up.ms} ms, ${jpeg.length} bytes`);
  check("SHA-256 del servidor = local", up.body?.sha256 === localSha);
  const again = await call("PUT", `${base}/slots/1`, { token: allowed, bytes: jpeg });
  check("reintento idempotente: replayed, misma generation", again.body?.replayed === true && again.body?.generation === up.body?.generation, `${again.ms} ms`);
  const otherJpeg = Buffer.concat([jpeg.subarray(0, jpeg.length - 2), Buffer.from([0x00, 0xff, 0xd9])]);
  const conflict = await call("PUT", `${base}/slots/1`, { token: allowed, bytes: otherJpeg });
  check("otra foto en el mismo hueco → 409", conflict.status === 409 && conflict.body?.error === "EVIDENCE_SLOT_TAKEN");
  const path = `incident_evidence/${ctx.allowedUid}/${order}/${permitId}/1`;
  await verifyStored(ctx, path, { generation: up.body?.generation, sha256: localSha, size: jpeg.length }, "objeto subido");
  const anonObj = await fetch(objectUrl(path));
  check("objeto real: Storage directo sin token denegado", [401, 403].includes(anonObj.status), `HTTP ${anonObj.status}`);
  const report = { operationId: crypto.randomUUID(), type: "OTHER", description: "Validación HU26 sintética con foto", evidence: { permitId, slots: ["1"] } };
  const rep = await call("POST", `/me/orders/${order}/incidents`, { token: allowed, json: report });
  check("reporte con foto 200", rep.status === 200, `${rep.ms} ms`);
  const replay = await call("POST", `/me/orders/${order}/incidents`, { token: allowed, json: report });
  check("reintento del reporte: replayed", replay.body?.replayed === true);
  const incidentId = rep.body?.incident?.incidentId;
  const stored = incidentId ? await ctx.ro.get(`food_orders/${order}/incidents/${incidentId}`) : null;
  const link = stored?.evidence?.find((e) => e.slot === "1");
  check("generation vinculada = generation subida", !!link && String(link.generation) === String(up.body?.generation));
  check("permiso CONSUMED", (await ctx.ro.get(`incident_upload_permits/${permitId}`))?.status === "CONSUMED");
  check("subida con permiso consumido → 409", (await call("PUT", `${base}/slots/2`, { token: allowed, bytes: jpeg })).status === 409);
  if (admin && incidentId) {
    const view = await call("GET", `/admin/order-incidents/${order}/${incidentId}/evidence/1`, { token: admin });
    check("visor admin: bytes con el mismo SHA-256", view.status === 200 && sha256(view.bytes) === localSha, `${view.ms} ms`);
    check("visor: cliente denegado", (await call("GET", `/admin/order-incidents/${order}/${incidentId}/evidence/1`, { token: allowed })).status === 403);
  }
  // Deliberately abandoned evidence (checked later with --phase abandoned).
  const abandoned = crypto.randomUUID();
  await call("POST", `/me/orders/${order}/incident-uploads`, { token: allowed, json: { permitId: abandoned } });
  const ab = await call("PUT", `/me/orders/${order}/incident-uploads/${abandoned}/slots/1`, { token: allowed, bytes: jpeg });
  check("evidencia abandonada creada (sin reporte)", ab.status === 200);
  console.log(`Permiso abandonado para la fase C: ${abandoned} (repetir con --phase abandoned --permit ${abandoned} en ≥ 16 min).`);
}

async function phaseAbandoned(ctx, args) {
  if (!args.permit || !/^[0-9a-f-]{36}$/.test(args.permit)) throw new Error("--permit <uuid> requerido");
  const p = await ctx.ro.get(`incident_upload_permits/${args.permit}`);
  check("permiso existe y es del pedido", !!p && p.orderId === ctx.order);
  check("permiso no consumido y vencido", p?.status === "ACTIVE" && p.expiresAt.toMillis() <= Date.now());
  const path = `incident_evidence/${ctx.allowedUid}/${ctx.order}/${args.permit}/1`;
  check("objeto abandonado sigue existiendo y privado", await ctx.ro.exists(path));
  if (await ctx.ro.exists(path)) {
    const m = await ctx.ro.objectMeta(path);
    check("abandonado: sin token de descarga", !m.metadata?.firebaseStorageDownloadTokens);
  }
  console.log("Siguiente (solo lectura): desde functions/  node scripts/listOrphanIncidentEvidence.cjs --allow-non-emulator " +
    `--project ${ctx.project} --bucket ${ctx.bucketName}  → debe incluir el permiso como ABANDONED_PERMIT_EXPIRED.`);
}

async function phaseRevoked(ctx) {
  const list = await ctx.call("GET", `/me/orders/${ctx.order}/incidents`, { token: ctx.allowed });
  check("tras desactivar: evidenceEnabled=false", list.body?.evidenceEnabled === false);
  check("tras desactivar: permiso → EVIDENCE_DISABLED", (await ctx.call("POST", `/me/orders/${ctx.order}/incident-uploads`,
    { token: ctx.allowed, json: { permitId: crypto.randomUUID() } })).body?.error === "EVIDENCE_DISABLED");
  const storeToken = env("STORE_ID_TOKEN", false), storeId = env("STORE_ID", false), storeOrder = env("STORE_ORDER_ID", false);
  if (storeToken && storeId && storeOrder) {
    const r = await ctx.call("POST", `/stores/${storeId}/orders/${storeOrder}/incident-uploads`, { token: storeToken, json: { permitId: crypto.randomUUID() } });
    check("responsable revocado: permiso denegado", [403, 404].includes(r.status), `HTTP ${r.status} ${r.body?.error ?? ""}`);
  }
}

async function main() {
  const args = parseArgs(process.argv.slice(2));
  const project = env("CHASKI_PROJECT");
  if (args.confirm !== project) throw new Error("--confirm-project debe coincidir con CHASKI_PROJECT");
  if (process.env.FIRESTORE_EMULATOR_HOST || process.env.STORAGE_EMULATOR_HOST) throw new Error("Este script es para Cloud; quita las variables de emulador.");
  const bucketName = env("STORAGE_BUCKET");
  if (![`${project}.appspot.com`, `${project}.firebasestorage.app`].includes(bucketName)) throw new Error("STORAGE_BUCKET no pertenece al proyecto");
  const base = env("FOODAPI_BASE_URL").replace(/\/+$/, "");
  if (!/^https:\/\//.test(base)) throw new Error("FOODAPI_BASE_URL debe ser https");
  const allowed = env("ALLOWED_ID_TOKEN");
  const allowedUid = JSON.parse(Buffer.from(allowed.split(".")[1], "base64url").toString("utf8")).user_id; // only to derive paths
  const ro = await adminReaders(project, bucketName);
  const ctx = { project, bucketName, call: client(base), allowed, allowedUid, ro, order: env("SYNTHETIC_ORDER_ID"),
    excluded: args.phase === "readonly" || args.phase === "execute" ? env("EXCLUDED_ID_TOKEN") : null,
    excludedOrder: args.phase === "readonly" || args.phase === "execute" ? env("EXCLUDED_ORDER_ID") : null,
    admin: env("ADMIN_ID_TOKEN", false) };
  console.log(`CONECTADO: ${project} · fase ${args.phase} · uid permitido ${mask(allowedUid)} · pedido ${mask(ctx.order)} · sin borrados`);
  try {
    if (args.phase === "readonly") await phaseReadonly(ctx);
    else if (args.phase === "execute") await phaseExecute(ctx, args);
    else if (args.phase === "abandoned") await phaseAbandoned(ctx, args);
    else await phaseRevoked(ctx);
  } finally {
    await require("firebase-admin/app").deleteApp(ro.app);
  }
  console.log(`\nLatencia de procesamiento en Cloud Run (solo lectura, ejecutar manualmente):\n  gcloud logging read ` +
    `'resource.type="cloud_run_revision" AND resource.labels.service_name="foodapi" AND httpRequest.requestUrl:"incident-uploads"' ` +
    `--project ${project} --freshness 1h --limit 50 --format "table(timestamp,httpRequest.requestMethod,httpRequest.status,httpRequest.latency,httpRequest.requestSize)"`);
  console.log(failures ? `\n${failures} comprobación(es) FALLIDA(S): desactivar (DISABLED) y detener la validación.` : "\nTodas las comprobaciones OK.");
  if (failures) process.exitCode = 1;
}

main().catch((e) => { console.error(e.message); process.exitCode = 1; });
