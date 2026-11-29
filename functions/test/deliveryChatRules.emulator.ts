import { before, after, test } from "node:test";
import assert from "node:assert/strict";
import { initializeApp, deleteApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getFirestore, Timestamp } from "firebase-admin/firestore";

// HU25: reglas de lectura de delivery_chats con datos sintéticos (solo Auth y Firestore del emulador; no llama a foodApi).
// El comprador lee el documento del chat siempre (estado y cierre) y sus mensajes solo mientras el chat está OPEN.
process.env.FIRESTORE_EMULATOR_HOST = "127.0.0.1:8089";
process.env.FIREBASE_AUTH_EMULATOR_HOST = "127.0.0.1:9099";
const project = "demo-chaski-hu15"; const prefix = `chat-rules-${Date.now()}`;
const app = initializeApp({ projectId: project }, "delivery-chat-rules-tests");
const db = getFirestore(app); const auth = getAuth(app);
const root = `projects/${project}/databases/(default)/documents/`;
type Account = { uid: string; token: string };
let sequence = 0; let buyer: Account; let other: Account;

async function account(): Promise<Account> {
  const uid = `${prefix}-${++sequence}`; const email = `${uid}@example.test`;
  await auth.createUser({ uid, email, emailVerified: true, password: "emulator-password" });
  const r = await fetch("http://127.0.0.1:9099/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=demo-key", { method: "POST",
    headers: { "Content-Type": "application/json" }, body: JSON.stringify({ email, password: "emulator-password", returnSecureToken: true }) });
  assert.equal(r.status, 200); return { uid, token: (await r.json() as { idToken: string }).idToken };
}
const read = async (actor: Account, path: string) =>
  (await fetch(`http://127.0.0.1:8089/v1/${root}${path}`, { headers: { Authorization: `Bearer ${actor.token}` } })).status;
async function listMessages(actor: Account, chatId: string) {
  const r = await fetch(`http://127.0.0.1:8089/v1/${root}delivery_chats/${chatId}:runQuery`, { method: "POST",
    headers: { Authorization: `Bearer ${actor.token}`, "Content-Type": "application/json" },
    body: JSON.stringify({ structuredQuery: { from: [{ collectionId: "messages" }], orderBy: [{ field: { fieldPath: "sequence" } }] } }) });
  return r.status;
}
async function chat(name: string, status: "OPEN" | "CLOSED") {
  const chatId = `${prefix}-${name}`;
  await db.doc(`delivery_chats/${chatId}`).set({ buyerUid: buyer.uid, orderId: `${prefix}-order`, riderId: "rider-ficticio", status,
    messageCount: 1, ...(status === "CLOSED" ? { closedReason: "DELIVERY_FINISHED" } : {}) });
  await db.doc(`delivery_chats/${chatId}/messages/m1`).set({ sender: "BUYER", text: "Mensaje ficticio", sequence: 1, createdAt: Timestamp.now() });
  return chatId;
}

before(async () => { buyer = await account(); other = await account(); });
after(async () => { await db.terminate(); await deleteApp(app); });

test("HU25: chat OPEN: el comprador lee chat y mensajes; otra cuenta no", async () => {
  const id = await chat("open", "OPEN");
  assert.deepEqual({ chat: await read(buyer, `delivery_chats/${id}`), message: await read(buyer, `delivery_chats/${id}/messages/m1`),
    list: await listMessages(buyer, id), otherChat: await read(other, `delivery_chats/${id}`), otherMessage: await read(other, `delivery_chats/${id}/messages/m1`) },
  { chat: 200, message: 200, list: 200, otherChat: 403, otherMessage: 403 });
});

test("HU25: chat CLOSED: el comprador sigue leyendo el estado del chat pero ya no sus mensajes", async () => {
  const id = await chat("closed", "CLOSED");
  assert.deepEqual({ chat: await read(buyer, `delivery_chats/${id}`), message: await read(buyer, `delivery_chats/${id}/messages/m1`),
    list: await listMessages(buyer, id) }, { chat: 200, message: 403, list: 403 });
});

test("HU25: el cierre posterior corta la lectura de mensajes y nadie escribe directamente", async () => {
  const id = await chat("closing", "OPEN");
  assert.equal(await read(buyer, `delivery_chats/${id}/messages/m1`), 200);
  await db.doc(`delivery_chats/${id}`).update({ status: "CLOSED", closedReason: "RIDER_RELEASED" });
  assert.equal(await read(buyer, `delivery_chats/${id}/messages/m1`), 403);
  const r = await fetch(`http://127.0.0.1:8089/v1/${root.slice(0, -1)}:commit`, { method: "POST",
    headers: { Authorization: `Bearer ${buyer.token}`, "Content-Type": "application/json" },
    body: JSON.stringify({ writes: [{ update: { name: `${root}delivery_chats/${id}/messages/forged`, fields: { text: { stringValue: "x" } } } }] }) });
  assert.equal(r.status, 403);
});
