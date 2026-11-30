import { before, after, test } from "node:test";
import assert from "node:assert/strict";
import { createHash, randomUUID } from "node:crypto";
import { initializeApp, deleteApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getFirestore, Timestamp } from "firebase-admin/firestore";
import { getStorage } from "firebase-admin/storage";
import { CommercialAccessService } from "../src/access/commercialAccessService";
import { CommercialIdentity } from "../src/auth/verifyBuyerToken";
import { connectedHttp } from "./connectedHandler.fixture";

process.env.FIRESTORE_EMULATOR_HOST = "127.0.0.1:8089";
process.env.FIREBASE_AUTH_EMULATOR_HOST = "127.0.0.1:9099";
process.env.FIREBASE_STORAGE_EMULATOR_HOST = "127.0.0.1:9199";
const project = "demo-chaski-hu15", bucketName = "demo-chaski-hu15.appspot.com";
const app = initializeApp({ projectId: project, storageBucket: bucketName }, "hu26-store-evidence");
const db = getFirestore(app), auth = getAuth(app), access = new CommercialAccessService(db, auth), http = connectedHttp(app, undefined, false, true);
type Actor = CommercialIdentity & { token: string };
const prefix = `stev-${Date.now()}`; let n = 0; let admin: Actor;
const jpeg = Buffer.from([0xff, 0xd8, 0xff, 0xc0, 0x00, 0x11, 0x08, 0x00, 0x10, 0x00, 0x20, 0x03, 1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1,
  0xff, 0xda, 0x00, 0x02, 0x00, 0xff, 0xd9]);

async function login(uid: string): Promise<Actor> {
  const user = await auth.getUser(uid);
  const r = await fetch("http://127.0.0.1:9099/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=demo-key", {
    method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ email: user.email, password: "emulator-password", returnSecureToken: true }) });
  return { uid, email: user.email!, emailVerified: true, admin: user.customClaims?.admin === true, token: (await r.json() as { idToken: string }).idToken };
}
async function actor(isAdmin = false): Promise<Actor> {
  const uid = `${prefix}-${++n}`;
  await auth.createUser({ uid, email: `${uid}@example.test`, password: "emulator-password", emailVerified: true });
  if (isAdmin) await auth.setCustomUserClaims(uid, { admin: true });
  return login(uid);
}
const prepare = async (a: { email: string }) =>
  (await access.execute(admin, { action: "PREPARE", operationId: `prepare-${++n}`, email: a.email, expectedRevision: 0 })).revision;
async function fixture() {
  const owner = await actor(), manager = await actor();
  const store = `${owner.uid}-store`, other = `${owner.uid}-other`;
  await db.doc(`business_requests/${owner.uid}`).set({ ownerUid: owner.uid, status: "APPROVED", businessName: "Negocio ficticio" });
  for (const id of [store, other]) await db.doc(`stores/${id}`).set({ businessId: owner.uid, name: "Local ficticio", status: "ACTIVE", operationalStatus: "OPEN" });
  await prepare(owner); await prepare(manager);
  const assigned = await access.execute(owner, { action: "ASSIGN", operationId: `assign-${++n}`, businessId: owner.uid,
    email: manager.email, expectedRevision: 1, storeIds: [store], fullName: "Responsable ficticio", phone: "000" });
  const orderId = createHash("sha256").update(`${prefix}:${++n}`).digest("hex"), at = Timestamp.now();
  await db.doc(`food_orders/${orderId}`).set({ schemaVersion: 1, orderId, buyerUid: "PRIVATE_BUYER", businessId: owner.uid, storeId: store,
    status: "PREPARING", createdAt: at, updatedAt: at });
  return { owner, manager, store, other, orderId, revision: assigned.revision };
}
/** Option B: the photo goes through foodApi (raw image/jpeg); clients never write Storage directly. */
async function upload(a: Actor, store: string, orderId: string, permitId: string, slot: string) {
  return (await http(a.token, `/stores/${store}/orders/${orderId}/incident-uploads/${permitId}/slots/${slot}`, jpeg, "PUT")).status;
}
const report = (permitId: string) => ({ operationId: randomUUID(), type: "PICKUP_PROBLEM", description: "El repartidor no llegó a recoger",
  evidence: { permitId, slots: ["1"] } });
before(async () => { admin = await actor(true); await prepare(admin); });
after(async () => { await db.terminate(); await deleteApp(app); });

test("HU26 the authorized manager gets a permit for its store only and links its photo", async () => {
  const f = await fixture(), stranger = await actor();
  const ok = await http(f.manager.token, `/stores/${f.store}/orders/${f.orderId}/incident-uploads`, { permitId: randomUUID() }, "POST");
  assert.equal(ok.status, 200);
  assert.equal((await http(f.manager.token, `/stores/${f.other}/orders/${f.orderId}/incident-uploads`, { permitId: randomUUID() }, "POST")).status, 403);
  assert.equal((await http(stranger.token, `/stores/${f.store}/orders/${f.orderId}/incident-uploads`, { permitId: randomUUID() }, "POST")).status, 403);
  assert.equal(await upload(f.manager, f.store, f.orderId, ok.body.permitId, "1"), 200);
  assert.equal(await upload(stranger, f.store, f.orderId, ok.body.permitId, "2"), 403, "another account cannot use the permit");
  const linked = await http(f.manager.token, `/stores/${f.store}/orders/${f.orderId}/incidents`, report(ok.body.permitId), "POST");
  assert.equal(linked.status, 200, JSON.stringify(linked.body));
  // Written by the server: no download token, server SHA-256 in custom metadata.
  const [meta] = await getStorage(app).bucket().file(`incident_evidence/${f.manager.uid}/${f.orderId}/${ok.body.permitId}/1`).getMetadata();
  assert.equal(meta.metadata?.firebaseStorageDownloadTokens, undefined);
  assert.equal(meta.metadata?.sha256, createHash("sha256").update(jpeg).digest("hex"));
});

test("HU34 revocation is immediate for uploads too: a revoked manager's permit no longer accepts new photos", async () => {
  const f = await fixture();
  const permit = await http(f.manager.token, `/stores/${f.store}/orders/${f.orderId}/incident-uploads`, { permitId: randomUUID() }, "POST");
  assert.equal(await upload(f.manager, f.store, f.orderId, permit.body.permitId, "1"), 200); // before revocation
  await access.execute(f.owner, { action: "REVOKE", urgent: true, reason: "Revocacion de seguridad (prueba)", operationId: `revoke-${++n}`,
    businessId: f.owner.uid, email: f.manager.email, expectedRevision: f.revision });
  assert.equal(await upload(f.manager, f.store, f.orderId, permit.body.permitId, "2"), 403); // still-unexpired permit, revoked actor
  assert.equal((await http(f.manager.token, `/stores/${f.store}/orders/${f.orderId}/incidents`, report(permit.body.permitId), "POST")).status, 403);
});
