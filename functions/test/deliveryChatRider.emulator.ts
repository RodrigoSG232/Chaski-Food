/**
 * HU25 lado repartidor: riderApi EN PROCESO (runtime CLOUD con verificador OIDC sintético, sin credenciales reales) contra
 * el emulador de Firestore + foodApi del comprador en proceso. Datos sintéticos, proyecto demo-chaski-hu15.
 */
import { after, before, test } from "node:test";
import assert from "node:assert/strict";
import { createHash, randomUUID } from "node:crypto";
import { initializeApp, deleteApp, App } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getFirestore, Timestamp } from "firebase-admin/firestore";
import { connectedHttp } from "./connectedHandler.fixture";
import { createRiderApiHandler } from "../src/riderApiHandler";
import { resolveRuntimeEnvironment } from "../src/runtimeEnvironment";
import { parseRiderActivation, RIDER_INVOKER } from "../src/integration/riderActivation";
import { RIDER_AUDIENCE } from "../src/integration/riderCaller";
import { applyDeliveryChatLifecycle } from "../src/orders/deliveryChatService";
import { chatIdFor, MAX_MESSAGES_PER_CHAT } from "../src/orders/deliveryChatPolicy";

process.env.FIRESTORE_EMULATOR_HOST = "127.0.0.1:8089";
process.env.FIREBASE_AUTH_EMULATOR_HOST = "127.0.0.1:9099";
const project = "demo-chaski-hu15", app = initializeApp({ projectId: project }, "hu25-rider-chat-tests");
const db = getFirestore(app), auth = getAuth(app);
const VALID_TOKEN = "aGVhZGVy.cGF5bG9hZA.c2lnbmF0dXJl";

function riderHttp(target: App, chatEnabled: boolean) {
  assert.equal(target.options.projectId, project);
  const handler = createRiderApiHandler({
    runtime: () => resolveRuntimeEnvironment({ K_SERVICE: "riderapi", FUNCTION_TARGET: "riderApi", GCLOUD_PROJECT: "chaski-food-9adba" }, "riderApi"),
    app: () => target, activation: () => parseRiderActivation("general"), deliveryChat: () => chatEnabled,
    callerVerifier: async (token, audience) => {
      if (token !== VALID_TOKEN || audience !== RIDER_AUDIENCE) throw new Error("bad token");
      return { iss: "https://accounts.google.com", aud: RIDER_AUDIENCE, email: RIDER_INVOKER, email_verified: true };
    },
  });
  return async (route: string, method = "GET", body?: unknown, token: string | null = VALID_TOKEN) => {
    const url = new URL(`http://localhost/integration/v1${route}`);
    const result: { status: number; body: Record<string, any> } = { status: 0, body: {} };
    const response = { set() { return this; }, status(v: number) { result.status = v; return this; }, json(v: Record<string, any>) { result.body = v; return this; } };
    const query: Record<string, string> = {}; url.searchParams.forEach((v, k) => { query[k] = v; });
    const request = { path: url.pathname, method, body, query, headers: token ? { authorization: `Bearer ${token}` } : {} };
    await handler(request as any, response as any);
    return result;
  };
}
const rider = riderHttp(app, true), riderOff = riderHttp(app, false), buyerApi = connectedHttp(app, undefined, true);
const prefix = `rchat-${Date.now()}`; let n = 0;
const id = (key: string) => createHash("sha256").update(`${prefix}:${key}`).digest("hex");
async function buyer() {
  const uid = `${prefix}-${++n}`, email = `${uid}@example.test`;
  await auth.createUser({ uid, email, password: "emulator-password", emailVerified: true });
  const r = await fetch("http://127.0.0.1:9099/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=demo-key", {
    method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ email, password: "emulator-password", returnSecureToken: true }) });
  return { uid, token: (await r.json() as { idToken: string }).idToken };
}
async function seed(key: string, buyerUid: string, open = true) {
  const orderId = id(key), ref = db.doc(`food_orders/${orderId}`), assignment = { id: `asg-${key}`, version: 1 };
  const order = { schemaVersion: 1, orderId, buyerUid, storeId: "store", businessId: "business", status: "IN_DELIVERY",
    riderIntegration: { assignment, rider: { id: "rider-1", displayName: "Repartidor ficticio" } } };
  await ref.set(order);
  if (open) await db.runTransaction(async tx => applyDeliveryChatLifecycle(tx, db, true, order, "ASSIGNMENT_ACCEPTED", assignment, "rider-1", Timestamp.now(), false));
  return { orderId, ref, order, assignment };
}
const caller = (assignment: { id: string; version: number }, riderId = "rider-1") =>
  ({ assignmentId: assignment.id, assignmentVersion: assignment.version, riderId });
const readPath = (orderId: string, a: { id: string; version: number }, extra = "", riderId = "rider-1") =>
  `/orders/${orderId}/chat?assignmentId=${a.id}&assignmentVersion=${a.version}&riderId=${riderId}${extra}`;
const send = (orderId: string, a: { id: string; version: number }, text = "Llego en 5 minutos", clientMessageId = randomUUID(), riderId = "rider-1") =>
  rider(`/orders/${orderId}/chat/messages`, "POST", { schemaVersion: 1, ...caller(a, riderId), clientMessageId, text });

before(async () => { await db.doc("system_config/delivery_chat").set({ enabled: true, schemaVersion: 1, updatedAt: Timestamp.now() }); });
after(async () => { await db.doc("system_config/delivery_chat").set({ enabled: true, schemaVersion: 1, updatedAt: Timestamp.now() });
  await db.terminate(); await deleteApp(app); });

test("order of checks: auth → validation → current assignment → switches → chat state", async () => {
  const b = await buyer(), { orderId, assignment } = await seed("order", b.uid);
  assert.equal((await rider(readPath(orderId, assignment), "GET", undefined, null)).status, 403);
  assert.equal((await rider(`/orders/${orderId}/chat?assignmentId=x`, "GET", undefined, null)).status, 403); // auth before validation
  assert.equal((await rider(`/orders/${orderId}/chat?assignmentId=x`)).status, 400);
  assert.equal((await rider(`/orders/${orderId}/chat/messages`, "POST", { text: "x" })).status, 422);
  assert.equal((await rider(readPath(id("missing"), assignment))).body.error.code, "ORDER_NOT_FOUND");
  // stale is reported even with the chat switched off (assignment before switches)
  assert.equal((await riderOff(readPath(orderId, { ...assignment, version: 9 }))).body.error.code, "ASSIGNMENT_STALE");
  assert.equal((await rider(readPath(orderId, assignment), "POST")).status, 405);
});

test("4 states: UNAVAILABLE (env and control doc), NOT_STARTED, OPEN, CLOSED", async () => {
  const b = await buyer(), { orderId, ref, order, assignment } = await seed("states", b.uid);
  const off = await riderOff(readPath(orderId, assignment));
  assert.equal(off.status, 200); assert.equal(off.body.status, "UNAVAILABLE"); assert.deepEqual(off.body.messages, []);
  assert.deepEqual((await riderOff(`/orders/${orderId}/chat/messages`, "POST", { schemaVersion: 1, ...caller(assignment),
    clientMessageId: randomUUID(), text: "hola" })).body, { error: { code: "CHAT_UNAVAILABLE", retryable: true } });
  await db.doc("system_config/delivery_chat").set({ enabled: false, schemaVersion: 1, updatedAt: Timestamp.now() });
  try {
    assert.equal((await rider(readPath(orderId, assignment))).body.status, "UNAVAILABLE");
    assert.equal((await send(orderId, assignment)).status, 503);
  } finally { await db.doc("system_config/delivery_chat").set({ enabled: true, schemaVersion: 1, updatedAt: Timestamp.now() }); }

  const pending = await seed("not-started", b.uid, false);
  const ns = await rider(readPath(pending.orderId, pending.assignment));
  assert.equal(ns.status, 200); assert.equal(ns.body.status, "NOT_STARTED"); assert.equal(ns.body.chatId, null);
  assert.deepEqual((await send(pending.orderId, pending.assignment)).body, { error: { code: "CHAT_NOT_STARTED", retryable: true } });
  assert.equal((await db.doc(`delivery_chats/${chatIdFor(pending.orderId, pending.assignment)}`).get()).exists, false);

  assert.equal((await send(orderId, assignment, "En camino")).status, 200);
  const open = await rider(readPath(orderId, assignment));
  assert.equal(open.body.status, "OPEN"); assert.equal(open.body.messages[0].senderRole, "RIDER");
  assert.match(open.body.messages[0].createdAt, /^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\.\d{3}Z$/);
  assert.equal(JSON.stringify(open.body).includes(b.uid), false);

  await db.runTransaction(async tx => applyDeliveryChatLifecycle(tx, db, true, order, "COMPLETED_SUCCESSFULLY", assignment, "rider-1", Timestamp.now(), true));
  await ref.update({ status: "DELIVERED" });
  const closed = await rider(readPath(orderId, assignment, "&afterSequence=0"));
  assert.equal(closed.status, 200); assert.equal(closed.body.status, "CLOSED"); assert.deepEqual(closed.body.messages, []);
  assert.equal(closed.body.closedReason, "DELIVERY_FINISHED");
  assert.deepEqual((await send(orderId, assignment)).body, { error: { code: "CHAT_CLOSED", retryable: false } });
});

test("stale assignment or other rider: 409 without data of the new conversation; a retry never lands there", async () => {
  const b = await buyer(), { orderId, ref, order, assignment } = await seed("stale", b.uid);
  const pendingId = randomUUID();
  await db.runTransaction(async tx => applyDeliveryChatLifecycle(tx, db, true, order, "ASSIGNMENT_RELEASED", assignment, null, Timestamp.now(), true));
  const next = { id: "asg-stale-2", version: 2 };
  await ref.update({ "riderIntegration.assignment": next, "riderIntegration.rider": { id: "rider-2", displayName: "Otro" } });
  await db.runTransaction(async tx => applyDeliveryChatLifecycle(tx, db, true, order, "ASSIGNMENT_ACCEPTED", next, "rider-2", Timestamp.now(), false));
  assert.equal((await buyerApi(b.token, `/me/orders/${orderId}/chat/messages`, { clientMessageId: randomUUID(), text: "Secreto nuevo" }, "POST")).status, 200);
  for (const r of [await rider(readPath(orderId, assignment)), await send(orderId, assignment, "reintento", pendingId),
    await rider(readPath(orderId, next, "", "rider-1")), await send(orderId, next, "intruso", randomUUID(), "rider-1")]) {
    assert.equal(r.status, 409); assert.deepEqual(r.body, { error: { code: "ASSIGNMENT_STALE", retryable: false } });
  }
  const fresh = (await db.collection(`delivery_chats/${chatIdFor(orderId, next)}/messages`).get()).docs;
  assert.deepEqual(fresh.map(d => d.get("senderRole")), ["BUYER"]);
  assert.equal((await rider(readPath(orderId, next, "", "rider-2"))).body.messages[0].text, "Secreto nuevo");
});

test("lost response: same POST replays the stored message; other text is IDEMPOTENCY_CONFLICT; sequences shared with buyer", async () => {
  const b = await buyer(), { orderId, assignment } = await seed("replay", b.uid), cid = randomUUID();
  assert.equal((await buyerApi(b.token, `/me/orders/${orderId}/chat/messages`, { clientMessageId: randomUUID(), text: "Portón verde" }, "POST")).body.message.sequence, 1);
  const first = await send(orderId, assignment, "Llego en 5", cid), again = await send(orderId, assignment, "Llego en 5", cid);
  assert.equal(first.body.replayed, false); assert.equal(again.status, 200); assert.equal(again.body.replayed, true);
  assert.deepEqual(again.body.message, first.body.message);
  assert.equal(first.body.message.messageId, `RIDER_${cid}`); assert.equal(first.body.message.sequence, 2);
  assert.equal((await send(orderId, assignment, "otro texto", cid)).body.error.code, "IDEMPOTENCY_CONFLICT");
  const chat = await db.doc(`delivery_chats/${chatIdFor(orderId, assignment)}`).get();
  assert.equal(chat.get("messageCount"), 2);
});

test("pagination by afterSequence (exclusive) and limit ≤ 50", async () => {
  const b = await buyer(), { orderId, assignment } = await seed("page", b.uid);
  for (let i = 1; i <= 5; i++) assert.equal((await send(orderId, assignment, `m${i}`)).body.message.sequence, i);
  const p1 = await rider(readPath(orderId, assignment, "&afterSequence=0&limit=2"));
  assert.deepEqual(p1.body.messages.map((m: any) => m.sequence), [1, 2]); assert.equal(p1.body.hasMore, true); assert.equal(p1.body.nextAfterSequence, 2);
  const p2 = await rider(readPath(orderId, assignment, `&afterSequence=${p1.body.nextAfterSequence}&limit=50`));
  assert.deepEqual(p2.body.messages.map((m: any) => m.text), ["m3", "m4", "m5"]); assert.equal(p2.body.hasMore, false);
  const empty = await rider(readPath(orderId, assignment, "&afterSequence=5"));
  assert.deepEqual(empty.body.messages, []); assert.equal(empty.body.nextAfterSequence, 5);
  assert.equal((await rider(readPath(orderId, assignment, "&limit=51"))).status, 400);
});

test("limits: 500 characters and 500 shared messages", async () => {
  const b = await buyer(), { orderId, assignment } = await seed("limits", b.uid);
  assert.equal((await send(orderId, assignment, "x".repeat(500))).status, 200);
  assert.equal((await send(orderId, assignment, "x".repeat(501))).status, 422);
  await db.doc(`delivery_chats/${chatIdFor(orderId, assignment)}`).update({ messageCount: MAX_MESSAGES_PER_CHAT });
  assert.deepEqual((await send(orderId, assignment)).body, { error: { code: "CHAT_LIMIT_REACHED", retryable: false } });
  assert.equal((await buyerApi(b.token, `/me/orders/${orderId}/chat/messages`, { clientMessageId: randomUUID(), text: "hola" }, "POST")).status, 429);
});
