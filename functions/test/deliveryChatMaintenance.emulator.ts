import { after, before, test } from "node:test";
import assert from "node:assert/strict";
import path from "node:path";
import { createHash } from "node:crypto";
import { initializeApp, deleteApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getFirestore, Timestamp } from "firebase-admin/firestore";
import { connectedHttp } from "./connectedHandler.fixture";
import { applyDeliveryChatLifecycle } from "../src/orders/deliveryChatService";
import { chatIdFor } from "../src/orders/deliveryChatPolicy";

// eslint-disable-next-line @typescript-eslint/no-var-requires
const script = require(path.join(__dirname, "..", "..", "test", "maintenance", "closeDeliveryChats.cjs"));
process.env.FIRESTORE_EMULATOR_HOST = "127.0.0.1:8089";
process.env.FIREBASE_AUTH_EMULATOR_HOST = "127.0.0.1:9099";
const project = "demo-chaski-hu15", app = initializeApp({ projectId: project }, "f7-chat-maintenance");
const db = getFirestore(app), auth = getAuth(app), enabled = connectedHttp(app, undefined, true);
const prefix = `f7-${Date.now()}`;
const id = (k: string) => createHash("sha256").update(`${prefix}:${k}`).digest("hex");
const CONTROL = "system_config/delivery_chat";
const setControl = (enabled: boolean) => db.doc(CONTROL).set({ enabled, schemaVersion: 1, updatedAt: Timestamp.now() });
before(async () => { await setControl(true); });
after(async () => { await setControl(true); await db.terminate(); await deleteApp(app); });

async function buyer(k: string) {
  const uid = `${prefix}-${k}`, email = `${uid}@example.test`;
  await auth.createUser({ uid, email, password: "emulator-password", emailVerified: true });
  const r = await fetch("http://127.0.0.1:9099/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=demo-key", {
    method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ email, password: "emulator-password", returnSecureToken: true }) });
  return { uid, token: (await r.json() as { idToken: string }).idToken };
}
async function seedOpenChat(k: string, buyerUid: string) {
  const orderId = id(k), assignment = { id: `asg-${k}`, version: 1 };
  const order = { schemaVersion: 1, orderId, buyerUid, storeId: "store", businessId: "business", status: "READY_FOR_PICKUP",
    riderIntegration: { assignment, rider: { id: "rider-1", displayName: "Repartidor ficticio" } } };
  await db.doc(`food_orders/${orderId}`).set(order);
  await db.runTransaction(async tx => applyDeliveryChatLifecycle(tx, db, true, order, "ASSIGNMENT_ACCEPTED", assignment, "rider-1", Timestamp.now(), false));
  return { orderId, chatId: chatIdFor(orderId, assignment) };
}
const readAs = async (token: string, p: string) => (await fetch(
  `http://127.0.0.1:8089/v1/projects/${project}/databases/(default)/documents/${p}`, { headers: { Authorization: `Bearer ${token}` } })).status;

test("F7 dry-run lists OPEN chats without writing; closing revokes message reads and keeps messages", async () => {
  const b = await buyer("a"), { orderId, chatId } = await seedOpenChat("a", b.uid);
  const sent = await enabled(b.token, `/me/orders/${orderId}/chat/messages`, { clientMessageId: "3f0c1a52-7b7e-4c1e-9d6a-1e2b3c4d5e6f", text: "Hola" }, "POST");
  assert.equal(sent.status, 200);
  const messagePath = `delivery_chats/${chatId}/messages/${sent.body.message.messageId}`;
  assert.equal(await readAs(b.token, messagePath), 200);

  // F7: closing is refused while the authoritative switch is still enabled (dry-run is allowed and reports it).
  await assert.rejects(script.run(db, { close: true, Timestamp, log: () => undefined }), /sigue habilitado/);
  assert.equal((await db.doc(`delivery_chats/${chatId}`).get()).get("status"), "OPEN");
  await setControl(false);
  assert.equal(await readAs(b.token, messagePath), 403, "the control document alone already revokes message reads");

  const lines: string[] = [];
  const dry = await script.run(db, { close: false, Timestamp, log: (l: string) => lines.push(l) });
  assert.ok(dry.open >= 1); assert.equal(dry.closed, 0); assert.equal(dry.controlDisabled, true);
  assert.ok(lines.includes(`OPEN ${chatId}`)); assert.equal(lines.join("\n").includes(b.uid), false);
  assert.equal((await db.doc(`delivery_chats/${chatId}`).get()).get("status"), "OPEN");

  const result = await script.run(db, { close: true, Timestamp, log: () => undefined });
  assert.ok(result.closed >= 1); assert.equal(result.failed, 0);
  const chat = (await db.doc(`delivery_chats/${chatId}`).get()).data()!;
  assert.equal(chat.status, "CLOSED"); assert.equal(chat.closedReason, "FEATURE_DISABLED");
  assert.equal(chat.messageCount, 1); assert.ok(chat.closedAt instanceof Timestamp);
  assert.equal((await db.doc(messagePath).get()).exists, true, "messages are never deleted");
  assert.equal(await readAs(b.token, messagePath), 403, "rules deny message reads once CLOSED");
  assert.equal(await readAs(b.token, `delivery_chats/${chatId}`), 200, "chat doc stays readable to show the reason");

  const current = await enabled(b.token, `/me/orders/${orderId}/chat`, undefined, "GET");
  // F7: with the control document disabled foodApi reports UNAVAILABLE even with the env guard ENABLED.
  assert.equal(current.body.status, "UNAVAILABLE");
  assert.equal((await enabled(b.token, `/me/orders/${orderId}/chat/messages`,
    { clientMessageId: "4f0c1a52-7b7e-4c1e-9d6a-1e2b3c4d5e6f", text: "Otra" }, "POST")).body.error, "CHAT_UNAVAILABLE");
  // Re-enabling never reopens: the chat stays CLOSED with its reason and sends are rejected.
  await setControl(true);
  const again = await enabled(b.token, `/me/orders/${orderId}/chat`, undefined, "GET");
  assert.equal(again.body.status, "CLOSED"); assert.equal(again.body.closedReason, "FEATURE_DISABLED");
  assert.equal((await enabled(b.token, `/me/orders/${orderId}/chat/messages`,
    { clientMessageId: "5f0c1a52-7b7e-4c1e-9d6a-1e2b3c4d5e6f", text: "Otra" }, "POST")).body.error, "CHAT_CLOSED");
  await setControl(false);
  assert.equal((await script.run(db, { close: true, Timestamp, log: () => undefined })).open, 0, "idempotent");
});

test("F7 closing does not overwrite a chat already closed by a delivery event", async () => {
  await setControl(true);
  const b = await buyer("b"), { orderId, chatId } = await seedOpenChat("b", b.uid);
  await setControl(false);
  const order = (await db.doc(`food_orders/${orderId}`).get()).data()!;
  await db.runTransaction(async tx => applyDeliveryChatLifecycle(tx, db, false, order, "ASSIGNMENT_RELEASED",
    order.riderIntegration.assignment, "rider-1", Timestamp.now(), true));
  await script.run(db, { close: true, Timestamp, log: () => undefined });
  assert.equal((await db.doc(`delivery_chats/${chatId}`).get()).get("closedReason"), "RIDER_RELEASED");
});
