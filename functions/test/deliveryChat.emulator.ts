import { after, before, test } from "node:test";
import assert from "node:assert/strict";
import { createHash, randomUUID } from "node:crypto";
import { initializeApp, deleteApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getFirestore, Timestamp } from "firebase-admin/firestore";
import { connectedHttp } from "./connectedHandler.fixture";
import { applyDeliveryChatLifecycle } from "../src/orders/deliveryChatService";
import { chatIdFor } from "../src/orders/deliveryChatPolicy";

process.env.FIRESTORE_EMULATOR_HOST = "127.0.0.1:8089";
process.env.FIREBASE_AUTH_EMULATOR_HOST = "127.0.0.1:9099";
const project = "demo-chaski-hu15", app = initializeApp({ projectId: project }, "hu25-chat-tests");
const db = getFirestore(app), auth = getAuth(app);
const enabled = connectedHttp(app, undefined, true), disabled = connectedHttp(app);
const prefix = `chat-${Date.now()}`; let n = 0;
const id = (key: string) => createHash("sha256").update(`${prefix}:${key}`).digest("hex");
type Actor = { uid: string; token: string };
async function actor(): Promise<Actor> {
  const uid = `${prefix}-${++n}`, email = `${uid}@example.test`;
  await auth.createUser({ uid, email, password: "emulator-password", emailVerified: true });
  const r = await fetch("http://127.0.0.1:9099/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=demo-key", {
    method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ email, password: "emulator-password", returnSecureToken: true }) });
  return { uid, token: (await r.json() as { idToken: string }).idToken };
}
/** Synthetic order with an accepted assignment; the lifecycle is applied exactly as the Rider event transaction does. */
async function seed(key: string, buyerUid: string, version = 1) {
  const orderId = id(key), ref = db.doc(`food_orders/${orderId}`), assignment = { id: `asg-${key}`, version };
  const order = { schemaVersion: 1, orderId, buyerUid, storeId: "store", businessId: "business", status: "READY_FOR_PICKUP",
    riderIntegration: { assignment, rider: { id: "rider-1", displayName: "Repartidor ficticio" } } };
  await ref.set(order);
  await db.runTransaction(async tx => applyDeliveryChatLifecycle(tx, db, true, order, "ASSIGNMENT_ACCEPTED", assignment, "rider-1", Timestamp.now(), false));
  return { orderId, ref, order, assignment };
}
async function readAs(token: string, path: string) {
  return (await fetch(`http://127.0.0.1:8089/v1/projects/${project}/databases/(default)/documents/${path}`,
    { headers: { Authorization: `Bearer ${token}` } })).status;
}
const message = (text = "Estoy en la puerta azul") => ({ clientMessageId: randomUUID(), text });
// F7: the authoritative switch (Admin SDK only) must be enabled; the env guard is the handler flag below.
before(async () => { await db.doc("system_config/delivery_chat").set({ enabled: true, schemaVersion: 1, updatedAt: Timestamp.now() }); });
after(async () => { await db.terminate(); await deleteApp(app); });

test("HU25 disabled by default: no conversation is offered nor accepted", async () => {
  const buyer = await actor(), { orderId } = await seed("off", buyer.uid);
  assert.equal((await disabled(buyer.token, `/me/orders/${orderId}/chat`, undefined, "GET")).body.status, "UNAVAILABLE");
  assert.equal((await disabled(buyer.token, `/me/orders/${orderId}/chat/messages`, message(), "POST")).body.error, "CHAT_UNAVAILABLE");
});

test("only the buyer of the order sends; retries are idempotent and messages get a deterministic sequence", async () => {
  const buyer = await actor(), other = await actor(), { orderId, assignment } = await seed("main", buyer.uid);
  const path = `/me/orders/${orderId}/chat/messages`, first = message("Hola"), second = message("Toca el timbre");
  assert.equal((await enabled(other.token, path, first, "POST")).status, 404);
  const a = await enabled(buyer.token, path, first, "POST"), replay = await enabled(buyer.token, path, first, "POST");
  assert.equal(a.status, 200); assert.equal(replay.body.replayed, true); assert.equal(replay.body.message.sequence, 1);
  assert.equal((await enabled(buyer.token, path, { ...first, text: "otro" }, "POST")).body.error, "IDEMPOTENCY_CONFLICT");
  assert.equal((await enabled(buyer.token, path, second, "POST")).body.message.sequence, 2);
  assert.equal((await enabled(buyer.token, path, { clientMessageId: randomUUID(), text: "x".repeat(501) }, "POST")).status, 400);
  const chat = await enabled(buyer.token, `/me/orders/${orderId}/chat`, undefined, "GET");
  assert.equal(chat.body.status, "OPEN"); assert.equal(JSON.stringify(chat.body).includes("rider-1"), false);
  // Rules: the buyer reads its conversation and messages; another account reads nothing; nobody writes directly.
  const chatId = chatIdFor(orderId, assignment);
  assert.equal(await readAs(buyer.token, `delivery_chats/${chatId}`), 200);
  assert.equal(await readAs(buyer.token, `delivery_chats/${chatId}/messages/BUYER_${first.clientMessageId}`), 200);
  assert.equal(await readAs(other.token, `delivery_chats/${chatId}`), 403);
  assert.equal(await readAs(other.token, `delivery_chats/${chatId}/messages/BUYER_${first.clientMessageId}`), 403);
});

test("release closes the conversation; the new assignment gets a NEW one and the old courier keeps no access", async () => {
  const buyer = await actor(), { orderId, ref, order, assignment } = await seed("release", buyer.uid);
  await db.runTransaction(async tx => applyDeliveryChatLifecycle(tx, db, true, order, "ASSIGNMENT_RELEASED", assignment, null, Timestamp.now(), true));
  await ref.update({ "riderIntegration.assignment": null });
  assert.equal((await enabled(buyer.token, `/me/orders/${orderId}/chat/messages`, message(), "POST")).body.error, "CHAT_CLOSED");
  const next = { id: "asg-release-2", version: 2 };
  await ref.update({ "riderIntegration.assignment": next, "riderIntegration.rider": { id: "rider-2", displayName: "Otro" } });
  await db.runTransaction(async tx => applyDeliveryChatLifecycle(tx, db, true, order, "ASSIGNMENT_ACCEPTED", next, "rider-2", Timestamp.now(), false));
  assert.equal((await enabled(buyer.token, `/me/orders/${orderId}/chat/messages`, message(), "POST")).body.message.sequence, 1);
  assert.equal((await db.doc(`delivery_chats/${chatIdFor(orderId, assignment)}`).get()).get("status"), "CLOSED");
  assert.equal((await db.doc(`delivery_chats/${chatIdFor(orderId, next)}`).get()).get("riderId"), "rider-2");
});

test("a finished delivery closes the chat and later messages are rejected", async () => {
  const buyer = await actor(), { orderId, ref, order, assignment } = await seed("done", buyer.uid);
  await ref.update({ status: "COMPLETED" });
  await db.runTransaction(async tx => applyDeliveryChatLifecycle(tx, db, true, order, "COMPLETED_SUCCESSFULLY", assignment, null, Timestamp.now(), true));
  assert.equal((await enabled(buyer.token, `/me/orders/${orderId}/chat/messages`, message(), "POST")).body.error, "CHAT_CLOSED");
  assert.equal((await enabled(buyer.token, `/me/orders/${orderId}/chat`, undefined, "GET")).body.status, "CLOSED");
});
