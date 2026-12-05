#!/usr/bin/env node
/*
 * F7 (HU25, D-B7) – cierre controlado de conversaciones de reparto al DESACTIVAR CHASKI_DELIVERY_CHAT.
 * Vive en test/ (fuera del paquete de deploy). Interruptor AUTORITATIVO: el documento system_config/delivery_chat
 * (enabled == true para habilitar; lo respetan reglas, foodApi y riderApi); CHASKI_DELIVERY_CHAT es una protección
 * adicional restrictiva. Este script solo alinea los datos: pone status CLOSED + closedReason FEATURE_DISABLED en los
 * chats OPEN. NO modifica el documento de control (se cambia aparte, con Admin SDK y autorización) y se niega a cerrar
 * si el documento no está desactivado (enabled !== true; ausente cuenta como desactivado).
 * NUNCA borra mensajes ni el documento del chat; no toca otros campos ni chats ya cerrados.
 *
 * Orden operativo: 1) poner system_config/delivery_chat.enabled = false (corta al instante la lectura de mensajes por
 * reglas y los envíos/aperturas de foodApi/riderApi); 2) opcionalmente desplegar CHASKI_DELIVERY_CHAT distinto de
 * ENABLED; 3) dry-run (informa el estado del documento); 4) cierre con --flag-disabled-confirmed. El cierre vuelve a
 * leer el documento antes de cada página y se detiene si alguien lo reactivó.
 *
 * Uso (emulador, desde functions/):
 *   FIRESTORE_EMULATOR_HOST=127.0.0.1:8089 node test/maintenance/closeDeliveryChats.cjs              # dry-run
 *   FIRESTORE_EMULATOR_HOST=127.0.0.1:8089 node test/maintenance/closeDeliveryChats.cjs --flag-disabled-confirmed \
 *     --confirm-close=demo-chaski-hu15
 * Producción (solo con autorización humana explícita):
 *   node test/maintenance/closeDeliveryChats.cjs --production --project=chaski-food-9adba            # dry-run
 *   node test/maintenance/closeDeliveryChats.cjs --production --project=chaski-food-9adba --flag-disabled-confirmed \
 *     --confirm-close=chaski-food-9adba
 * El informe solo imprime ids de chat y totales (nunca buyerUid, riderId ni texto de mensajes).
 */
"use strict";

const DEMO_PROJECT = "demo-chaski-hu15";
const PRODUCTION_PROJECT = "chaski-food-9adba";
const EMULATOR_VARS = ["FIRESTORE_EMULATOR_HOST", "FIREBASE_AUTH_EMULATOR_HOST", "FIREBASE_STORAGE_EMULATOR_HOST",
  "STORAGE_EMULATOR_HOST", "FIREBASE_DATABASE_EMULATOR_HOST", "FIREBASE_EMULATOR_HUB", "PUBSUB_EMULATOR_HOST"];
const COLLECTION = "delivery_chats";
const REASON = "FEATURE_DISABLED";
const PAGE = 200;
const CONTROL_PATH = "system_config/delivery_chat";

/** El documento de control está desactivado salvo enabled === true (misma semántica que reglas y backend). */
function controlDisabled(data) { return !(data && data.enabled === true); }

function parseArgs(argv) {
  const value = name => { const a = argv.find(x => x.startsWith(`--${name}=`)); return a ? a.slice(name.length + 3) : ""; };
  const known = /^--(production|flag-disabled-confirmed|project=.*|confirm-close=.*)$/;
  return { production: argv.includes("--production"), flagDisabled: argv.includes("--flag-disabled-confirmed"),
    project: value("project"), confirmClose: value("confirm-close"), unknown: argv.filter(a => !known.test(a)) };
}

/** Valida destino y modo ANTES de conectar. Devuelve { projectId, mode, close } o { error }. */
function resolveTarget(args, env) {
  if (args.unknown.length) return { error: `argumentos desconocidos: ${args.unknown.join(" ")}` };
  const emulatorVars = EMULATOR_VARS.filter(n => env[n]);
  let projectId, mode;
  if (args.production) {
    if (args.project !== PRODUCTION_PROJECT) return { error: `--production solo admite --project=${PRODUCTION_PROJECT} (literal).` };
    if (emulatorVars.length) return { error: `--production no puede combinarse con variables de emulador (${emulatorVars.join(", ")}).` };
    if (env.GCLOUD_PROJECT && env.GCLOUD_PROJECT !== PRODUCTION_PROJECT) return { error: "GCLOUD_PROJECT apunta a otro proyecto." };
    projectId = PRODUCTION_PROJECT; mode = "PRODUCTION";
  } else {
    if (args.project) return { error: "--project solo se admite con --production." };
    if (!env.FIRESTORE_EMULATOR_HOST) return { error: "define FIRESTORE_EMULATOR_HOST o usa --production con autorización." };
    projectId = env.GCLOUD_PROJECT || DEMO_PROJECT;
    if (projectId !== DEMO_PROJECT) return { error: `en emulador solo se admite ${DEMO_PROJECT}.` };
    mode = "EMULATOR";
  }
  if (!args.confirmClose) return { projectId, mode, close: false };
  if (args.confirmClose !== projectId) return { error: `--confirm-close debe ser exactamente ${projectId}.` };
  if (!args.flagDisabled) return { error: "el cierre exige --flag-disabled-confirmed (system_config/delivery_chat ya desactivado)." };
  return { projectId, mode, close: true };
}

/** Actualización exacta de cierre (función pura, probada). Solo se aplica a chats con status OPEN. */
function closurePatch(at) {
  return { status: "CLOSED", closedReason: REASON, closedAt: at, updatedAt: at };
}

/** Lista chats OPEN (paginado por id) y, si close, los cierra uno a uno con precondición lastUpdateTime. */
async function run(db, { close, Timestamp, log = console.log }) {
  const summary = { controlDisabled: controlDisabled((await db.doc(CONTROL_PATH).get()).data()),
    open: 0, closed: 0, skipped: 0, failed: 0 };
  log(`CONTROL ${CONTROL_PATH} ${summary.controlDisabled ? "DESACTIVADO" : "ACTIVO"}`);
  if (close && !summary.controlDisabled) throw new Error(`Rechazado: ${CONTROL_PATH} sigue habilitado; desactívalo antes de cerrar.`);
  let last = null;
  for (;;) {
    if (close && !controlDisabled((await db.doc(CONTROL_PATH).get()).data()))
      throw new Error(`Rechazado: ${CONTROL_PATH} se reactivó durante el cierre; detenido sin continuar.`);
    let query = db.collection(COLLECTION).where("status", "==", "OPEN").orderBy("__name__").limit(PAGE);
    if (last) query = query.startAfter(last);
    const page = await query.get();
    if (page.empty) break;
    for (const doc of page.docs) {
      summary.open++;
      if (!close) { log(`OPEN ${doc.id}`); continue; }
      try {
        // Precondición: si el chat cambió desde la lectura (p. ej. lo cerró un evento de Rider), no se pisa.
        await doc.ref.update(closurePatch(Timestamp.now()), { lastUpdateTime: doc.updateTime });
        summary.closed++; log(`CLOSED ${doc.id}`);
      } catch (error) {
        if (error && (error.code === 9 || error.code === 5)) { summary.skipped++; log(`SKIPPED_CHANGED ${doc.id}`); }
        else { summary.failed++; log(`FAILED ${doc.id} (${error && error.code})`); throw error; }
      }
    }
    last = page.docs[page.docs.length - 1];
    if (page.size < PAGE) break;
  }
  return summary;
}

async function main() {
  const args = parseArgs(process.argv.slice(2)), target = resolveTarget(args, process.env);
  if (target.error) { console.error(`Rechazado: ${target.error}`); process.exit(2); }
  const { initializeApp, deleteApp } = require("firebase-admin/app");
  const { getFirestore, Timestamp } = require("firebase-admin/firestore");
  const app = initializeApp({ projectId: target.projectId }, `close-delivery-chats-${Date.now()}`);
  const db = getFirestore(app);
  try {
    console.log(`${target.mode} ${target.projectId} · ${target.close ? "CIERRE" : "DRY-RUN (solo lectura)"}`);
    const summary = await run(db, { close: target.close, Timestamp });
    console.log(JSON.stringify(summary));
  } finally { await db.terminate(); await deleteApp(app); }
}

module.exports = { parseArgs, resolveTarget, closurePatch, controlDisabled, run, REASON, CONTROL_PATH, DEMO_PROJECT, PRODUCTION_PROJECT };
if (require.main === module) main().catch(error => { console.error(error && error.message); process.exit(1); });
