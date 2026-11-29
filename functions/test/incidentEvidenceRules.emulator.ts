import { after, test } from "node:test";
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { initializeApp, deleteApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getFirestore, Timestamp } from "firebase-admin/firestore";
import { getStorage } from "firebase-admin/storage";
import { randomUUID } from "node:crypto";

process.env.FIRESTORE_EMULATOR_HOST = "127.0.0.1:8089";
process.env.FIREBASE_AUTH_EMULATOR_HOST = "127.0.0.1:9099";
process.env.FIREBASE_STORAGE_EMULATOR_HOST = "127.0.0.1:9199";
const app = initializeApp({ projectId: "demo-chaski-hu15" }, "hu26-storage-rules");
const db = getFirestore(app), auth = getAuth(app);
const bucket = "demo-chaski-hu15.appspot.com";
const prefix = `evrules-${Date.now()}`; let n = 0;
const jpeg = Buffer.from([0xff, 0xd8, 0xff, 0xe0, 0x00, 0x10, 0x4a, 0x46]);
type Actor = { uid: string; token: string };
async function actor(): Promise<Actor> {
  const uid = `${prefix}-${++n}`, email = `${uid}@example.test`;
  await auth.createUser({ uid, email, password: "emulator-password", emailVerified: true });
  const r = await fetch("http://127.0.0.1:9099/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=demo-key", {
    method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ email, password: "emulator-password", returnSecureToken: true }) });
  return { uid, token: (await r.json() as { idToken: string }).idToken };
}
async function upload(a: Actor, path: string, body = jpeg, contentType = "image/jpeg") {
  return (await fetch(`http://127.0.0.1:9199/v0/b/${bucket}/o?name=${encodeURIComponent(path)}`, { method: "POST",
    headers: { Authorization: `Bearer ${a.token}`, "Content-Type": contentType }, body })).status;
}
async function read(a: Actor, path: string) {
  return (await fetch(`http://127.0.0.1:9199/v0/b/${bucket}/o/${encodeURIComponent(path)}?alt=media`,
    { headers: { Authorization: `Bearer ${a.token}` } })).status;
}
async function order(key: string, buyerUid: string) {
  const id = createHash("sha256").update(`${prefix}:${key}`).digest("hex");
  await db.doc(`food_orders/${id}`).set({ schemaVersion: 1, orderId: id, buyerUid, status: "COMPLETED" });
  return id;
}
after(async () => { await db.terminate(); await deleteApp(app); });

async function permit(uid: string, orderId: string, expiresInMs = 600_000, status = "ACTIVE") {
  const id = randomUUID();
  await db.doc(`incident_upload_permits/${id}`).set({ uid, orderId, role: "BUYER", status,
    expiresAt: Timestamp.fromMillis(Date.now() + expiresInMs) });
  return id;
}

async function metadataStatus(a: Actor, path: string) {
  return (await fetch(`http://127.0.0.1:9199/v0/b/${bucket}/o/${encodeURIComponent(path)}`,
    { headers: { Authorization: `Bearer ${a.token}` } })).status;
}
async function listStatus(a: Actor, prefixPath: string) {
  return (await fetch(`http://127.0.0.1:9199/v0/b/${bucket}/o?prefix=${encodeURIComponent(prefixPath)}`,
    { headers: { Authorization: `Bearer ${a.token}` } })).status;
}
async function deleteStatus(a: Actor, path: string) {
  return (await fetch(`http://127.0.0.1:9199/v0/b/${bucket}/o/${encodeURIComponent(path)}`,
    { method: "DELETE", headers: { Authorization: `Bearer ${a.token}` } })).status;
}

test("HU26 option B rules: clients never create, overwrite, read, list or delete incident evidence, even with a usable permit", async () => {
  const buyer = await actor(), mine = await order("mine", buyer.uid), p = await permit(buyer.uid, mine);
  const slot = `incident_evidence/${buyer.uid}/${mine}/${p}/1`;
  assert.equal(await upload(buyer, slot), 403, "an ACTIVE, unexpired permit no longer allows client writes");
  // An object written by the server (Admin SDK) stays invisible and immutable for its own uploader.
  await getStorage(app).bucket(bucket).file(slot).save(jpeg, { contentType: "image/jpeg", metadata: { metadata: { sha256: "x" } } });
  assert.equal(await upload(buyer, slot), 403, "no overwrite");
  assert.equal(await metadataStatus(buyer, slot), 403, "no metadata read");
  assert.equal(await read(buyer, slot), 403, "no media read");
  assert.equal(await listStatus(buyer, `incident_evidence/${buyer.uid}/`), 403, "no listing");
  assert.equal(await deleteStatus(buyer, slot), 403, "no delete");
});

test("regression: catalog images still require the approved business owner", async () => {
  const stranger = await actor();
  assert.equal(await upload(stranger, `businesses/${stranger.uid}x/products/p1/image.jpg`), 403);
});
