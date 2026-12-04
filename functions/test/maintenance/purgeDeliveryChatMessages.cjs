#!/usr/bin/env node
/*
 * F7 (HU25, D-B7) – retención APROBADA de mensajes del chat de reparto. Manual, sin tareas programadas.
 * Política: los mensajes de un chat CLOSED se eliminan 15 días después de closedAt, SALVO que el pedido tenga:
 *   - una incidencia activa en food_orders/{orderId}/incidents (status OPEN o IN_REVIEW; HU26, ACTIVE_INCIDENT_STATUSES),
 *   - una revisión de cobro abierta (food_orders/{orderId}.collectionReview.status == OPEN), o
 *   - un excedente pendiente de devolución (collectionReview.resolution.excessStatus == PENDING_REFUND).
 * Pedido ausente o chat con datos inválidos → se conserva (conservador). Se borra SOLO la subcolección messages; el
 * documento del chat se conserva como metadato de auditoría (status, closedReason, closedAt, messageCount, sin textos)
 * y se marca messagesPurgedAt + messagesPurgedCount. Nunca toca chats OPEN ni reabre nada.
 *
 * Dry-run por defecto: lista chats elegibles y cuántos mensajes se eliminarían; también los retenidos y su motivo.
 * Uso (emulador, desde functions/):
 *   FIRESTORE_EMULATOR_HOST=127.0.0.1:8089 node test/maintenance/purgeDeliveryChatMessages.cjs                 # dry-run
 *   FIRESTORE_EMULATOR_HOST=127.0.0.1:8089 node test/maintenance/purgeDeliveryChatMessages.cjs --confirm-purge=demo-chaski-hu15
 * Producción (solo con autorización humana explícita):
 *   node test/maintenance/purgeDeliveryChatMessages.cjs --production --project=chaski-food-9adba               # dry-run
 *   node test/maintenance/purgeDeliveryChatMessages.cjs --production --project=chaski-food-9adba --confirm-purge=chaski-food-9adba
 * El informe solo imprime ids de chat, motivos y totales (nunca buyerUid, riderId ni texto de mensajes).
 */
"use strict";

const DEMO_PROJECT = "demo-chaski-hu15";
const PRODUCTION_PROJECT = "chaski-food-9adba";
const EMULATOR_VARS = ["FIRESTORE_EMULATOR_HOST", "FIREBASE_AUTH_EMULATOR_HOST", "FIREBASE_STORAGE_EMULATOR_HOST",
  "STORAGE_EMULATOR_HOST", "FIREBASE_DATABASE_EMULATOR_HOST", "FIREBASE_EMULATOR_HUB", "PUBSUB_EMULATOR_HOST"];
const COLLECTION = "delivery_chats";
const RETENTION_DAYS = 15;
const DAY_MS = 24 * 60 * 60 * 1000;
const ACTIVE_INCIDENT_STATUSES = ["OPEN", "IN_REVIEW"];
const PAGE = 100;
const DELETE_BATCH = 200;

function parseArgs(argv) {
  const value = name => { const a = argv.find(x => x.startsWith(`--${name}=`)); return a ? a.slice(name.length + 3) : ""; };
  const known = /^--(production|project=.*|confirm-purge=.*)$/;
  return { production: argv.includes("--production"), project: value("project"), confirmPurge: value("confirm-purge"),
    unknown: argv.filter(a => !known.test(a)) };
}

/** Valida destino y modo ANTES de conectar. Devuelve { projectId, mode, purge } o { error }. */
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
  if (!args.confirmPurge) return { projectId, mode, purge: false };
  if (args.confirmPurge !== projectId) return { error: `--confirm-purge debe ser exactamente ${projectId}.` };
  return { projectId, mode, purge: true };
}

const millis = t => (t && typeof t.toMillis === "function" ? t.toMillis() : null);

/**
 * Elegibilidad (función pura, probada). chat: datos del chat; order: datos del pedido o undefined;
 * activeIncidents: número de incidencias OPEN/IN_REVIEW del pedido; nowMs: reloj.
 * Devuelve { eligible: true } o { eligible: false, reason }.
 */
function purgeEligibility(chat, order, activeIncidents, nowMs) {
  if (!chat || chat.status !== "CLOSED") return { eligible: false, reason: "NOT_CLOSED" };
  if (millis(chat.messagesPurgedAt) !== null) return { eligible: false, reason: "ALREADY_PURGED" };
  const closedAt = millis(chat.closedAt);
  if (closedAt === null) return { eligible: false, reason: "INVALID_CLOSED_AT" };
  if (nowMs - closedAt < RETENTION_DAYS * DAY_MS) return { eligible: false, reason: "WITHIN_RETENTION" };
  if (!order) return { eligible: false, reason: "ORDER_MISSING" };
  if (activeIncidents > 0) return { eligible: false, reason: "ACTIVE_INCIDENT" };
  const review = order.collectionReview;
  if (review && review.status === "OPEN") return { eligible: false, reason: "COLLECTION_REVIEW_OPEN" };
  if (review && review.resolution && review.resolution.excessStatus === "PENDING_REFUND")
    return { eligible: false, reason: "REFUND_PENDING" };
  return { eligible: true };
}

/** Metadatos que se marcan en el chat tras borrar sus mensajes (función pura). No toca status ni closedReason. */
function purgePatch(at, count) { return { messagesPurgedAt: at, messagesPurgedCount: count, updatedAt: at }; }

async function evaluate(db, chatDoc, nowMs) {
  const chat = chatDoc.data();
  const pre = purgeEligibility(chat, {}, 0, nowMs); // filtros que no necesitan leer el pedido
  if (!pre.eligible) return pre;
  const orderId = typeof chat.orderId === "string" && chat.orderId ? chat.orderId : null;
  if (!orderId) return { eligible: false, reason: "ORDER_MISSING" };
  const orderRef = db.doc(`food_orders/${orderId}`);
  const [order, incidents] = await Promise.all([orderRef.get(),
    orderRef.collection("incidents").where("status", "in", ACTIVE_INCIDENT_STATUSES).limit(1).get()]);
  return purgeEligibility(chat, order.data(), incidents.size, nowMs);
}

/**
 * Recorre chats CLOSED (paginado por id). En dry-run solo cuenta mensajes (agregación count). Con purge borra la
 * subcolección messages en lotes y, al final, marca el chat con precondición lastUpdateTime (si cambió, se omite).
 */
async function run(db, { purge, Timestamp, nowMs = Date.now(), log = console.log }) {
  const summary = { closed: 0, eligible: 0, retained: 0, messages: 0, purgedChats: 0, purgedMessages: 0, skipped: 0 };
  let last = null;
  for (;;) {
    let query = db.collection(COLLECTION).where("status", "==", "CLOSED").orderBy("__name__").limit(PAGE);
    if (last) query = query.startAfter(last);
    const page = await query.get();
    if (page.empty) break;
    for (const doc of page.docs) {
      summary.closed++;
      const decision = await evaluate(db, doc, nowMs);
      if (!decision.eligible) {
        summary.retained++;
        if (decision.reason !== "ALREADY_PURGED" && decision.reason !== "WITHIN_RETENTION") log(`RETAINED ${doc.id} ${decision.reason}`);
        continue;
      }
      const messages = doc.ref.collection("messages");
      const count = (await messages.count().get()).data().count;
      summary.eligible++; summary.messages += count;
      if (!purge) { log(`ELIGIBLE ${doc.id} messages=${count}`); continue; }
      // Revalida justo antes de borrar: el chat no cambió y sigue elegible (p. ej. no se abrió una incidencia).
      const fresh = await doc.ref.get();
      if (!fresh.updateTime.isEqual(doc.updateTime) || !(await evaluate(db, fresh, nowMs)).eligible) {
        summary.skipped++; log(`SKIPPED_CHANGED ${doc.id}`); continue;
      }
      let deleted = 0;
      for (;;) {
        const batchDocs = await messages.orderBy("__name__").limit(DELETE_BATCH).get();
        if (batchDocs.empty) break;
        const batch = db.batch();
        for (const m of batchDocs.docs) batch.delete(m.ref);
        await batch.commit();
        deleted += batchDocs.size;
        if (batchDocs.size < DELETE_BATCH) break;
      }
      try {
        await doc.ref.update(purgePatch(Timestamp.now(), deleted), { lastUpdateTime: fresh.updateTime });
      } catch (error) {
        if (error && (error.code === 9 || error.code === 5)) { summary.skipped++; log(`MARK_SKIPPED_CHANGED ${doc.id}`); continue; }
        throw error;
      }
      summary.purgedChats++; summary.purgedMessages += deleted; log(`PURGED ${doc.id} messages=${deleted}`);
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
  const app = initializeApp({ projectId: target.projectId }, `purge-delivery-chats-${Date.now()}`);
  const db = getFirestore(app);
  try {
    console.log(`${target.mode} ${target.projectId} · ${target.purge ? "PURGA" : "DRY-RUN (solo lectura)"} · retención ${RETENTION_DAYS} días`);
    console.log(JSON.stringify(await run(db, { purge: target.purge, Timestamp })));
  } finally { await db.terminate(); await deleteApp(app); }
}

module.exports = { parseArgs, resolveTarget, purgeEligibility, purgePatch, run, RETENTION_DAYS, ACTIVE_INCIDENT_STATUSES,
  DEMO_PROJECT, PRODUCTION_PROJECT };
if (require.main === module) main().catch(error => { console.error(error && error.message); process.exit(1); });
