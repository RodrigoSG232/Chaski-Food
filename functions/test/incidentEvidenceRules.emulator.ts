import { after, test } from "node:test";
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { initializeApp, deleteApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getFirestore, Timestamp } from "firebase-admin/firestore";
import { randomUUID } from "node:crypto";

process.env.FIRESTORE_EMULATOR_HOST = "127.0.0.1:8089";
process.env.FIREBASE_AUTH_EMULATOR_HOST = "127.0.0.1:9099";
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

test("HU26 rules: writes only inside an ACTIVE unexpired permit of the same user and order; 3 create-only JPEG slots", async () => {
  const buyer = await actor(), other = await actor(), mine = await order("mine", buyer.uid), theirs = await order("theirs", other.uid);
  const p = await permit(buyer.uid, mine);
  const path = (uid: string, orderId: string, permitId: string, slot: string) => `incident_evidence/${uid}/${orderId}/${permitId}/${slot}`;
  assert.equal(await upload(buyer, path(buyer.uid, mine, p, "1")), 200);
  assert.equal(await upload(buyer, path(buyer.uid, mine, p, "1")), 403, "no overwrite of a slot");
  assert.equal(await upload(buyer, path(buyer.uid, mine, p, "4")), 403, "a fourth photo has no slot");
  assert.equal(await upload(buyer, path(buyer.uid, mine, randomUUID(), "1")), 403, "an invented permit");
  assert.equal(await upload(buyer, path(buyer.uid, theirs, p, "2")), 403, "permit of another order");
  assert.equal(await upload(other, path(other.uid, mine, p, "2")), 403, "permit of another user");
  assert.equal(await upload(buyer, path(buyer.uid, mine, await permit(buyer.uid, mine, -1000), "1")), 403, "expired permit");
  assert.equal(await upload(buyer, path(buyer.uid, mine, await permit(buyer.uid, mine, 600_000, "CONSUMED"), "1")), 403, "consumed permit");
  assert.equal(await upload(buyer, path(buyer.uid, mine, p, "2"), jpeg, "image/png"), 403, "JPEG only");
  assert.equal(await upload(buyer, path(buyer.uid, mine, p, "3"), Buffer.alloc(5 * 1024 * 1024 + 1)), 403, "5 MB limit");
  assert.equal(await read(buyer, path(buyer.uid, mine, p, "1")), 200);
  assert.equal(await read(other, path(buyer.uid, mine, p, "1")), 403, "evidence is private");
});

test("regression: catalog images still require the approved business owner", async () => {
  const stranger = await actor();
  assert.equal(await upload(stranger, `businesses/${stranger.uid}x/products/p1/image.jpg`), 403);
});
