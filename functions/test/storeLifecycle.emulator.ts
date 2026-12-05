import { connectedHttp } from "./connectedHandler.fixture";
import { before, after, test } from "node:test";
import assert from "node:assert/strict";
import { initializeApp, deleteApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getFirestore, Timestamp } from "firebase-admin/firestore";
import { CommercialAccessService } from "../src/access/commercialAccessService";
import { DAYS } from "../src/stores/storeLifecyclePolicy";

/**
 * F8: store creation / status changes through foodApi, serialized with the business suspension (D-C9).
 * Suite "local" (auth + firestore; foodApi in-process). Synthetic data only, project demo-chaski-hu15.
 */
process.env.FIRESTORE_EMULATOR_HOST = "127.0.0.1:8089";
process.env.FIREBASE_AUTH_EMULATOR_HOST = "127.0.0.1:9099";
const app = initializeApp({ projectId: "demo-chaski-hu15" }, "f8-store-lifecycle-tests"), db = getFirestore(app), auth = getAuth(app);
const http = connectedHttp(app), access = new CommercialAccessService(db, auth), prefix = `f8-${Date.now()}`;
const ROUNDS = Number(process.env.CHASKI_RACE_ROUNDS ?? 25);
let sequence = 0;
type Who = { uid: string; email: string; token: string };
let admin: Who;

async function account(isAdmin = false): Promise<Who> {
  const uid = `${prefix}-${++sequence}`, email = `${uid}@example.test`;
  await auth.createUser({ uid, email, password: "emulator-password", emailVerified: true });
  if (isAdmin) await auth.setCustomUserClaims(uid, { admin: true });
  const r = await fetch("http://127.0.0.1:9099/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=demo-key", {
    method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ email, password: "emulator-password", returnSecureToken: true }) });
  return { uid, email, token: (await r.json() as { idToken: string }).idToken };
}
const prepare = (who: Who) => access.execute({ uid: admin.uid, email: admin.email, emailVerified: true, admin: true } as never,
  { action: "PREPARE", operationId: `prepare-${prefix}-${++sequence}`, email: who.email, expectedRevision: 0 });
async function owner(status = "APPROVED") {
  const who = await account();
  await db.doc(`business_requests/${who.uid}`).set({ ownerUid: who.uid, status, businessName: "Ficticio", ruc: "20123456789" });
  await prepare(who);
  return who;
}
const op = () => `op-${prefix}-${++sequence}`.slice(0, 64);
const store = (status = "ACTIVE") => ({ name: "Local ficticio", imageUrl: "", address: "Av. Ficticia 1", latitude: -12.05,
  longitude: -77.04, deliveryRadiusKm: 5, phone: "", status,
  operatingHours: DAYS.map(dayOfWeek => ({ dayOfWeek, openTime: "08:00", closeTime: "22:00", enabled: true })) });
const create = (who: Who, storeId: string, operationId = op(), status = "ACTIVE") =>
  http(who.token, "/stores", { operationId, businessId: who.uid, storeId, store: store(status) });
const ownerStatus = (who: Who, storeId: string, status: string, operationId = op()) =>
  http(who.token, `/stores/${storeId}/status`, { operationId, status });
const adminStatus = (storeId: string, status: string, reason?: string) =>
  http(admin.token, `/admin/stores/${storeId}/status`, { operationId: op(), status, ...(reason ? { reason } : {}) });
const suspend = (businessId: string) => http(admin.token, "/admin/business-suspensions",
  { operationId: op(), businessId, reason: "Prueba de concurrencia" });
const activeStores = async (businessId: string) =>
  (await db.collection("stores").where("businessId", "==", businessId).where("status", "==", "ACTIVE").get()).size;

before(async () => { admin = await account(true); await prepare(admin); });
after(async () => { await db.terminate(); await deleteApp(app); });

test("owner creates a store; replaying the operationId returns the same result; reuse with other data is rejected", async () => {
  const who = await owner(), id = `${who.uid}-s1`, operationId = op();
  const first = await create(who, id, operationId);
  assert.equal(first.status, 200, JSON.stringify(first.body));
  assert.deepEqual(first.body, { storeId: id, status: "ACTIVE", changed: true });
  assert.deepEqual((await create(who, id, operationId)).body, first.body);
  assert.equal((await create(who, `${who.uid}-other`, operationId)).body.error, "OPERATION_ID_REUSED");
  const doc = (await db.doc(`stores/${id}`).get()).data()!;
  assert.equal(doc.operationalStatus, "OPEN"); assert.equal(doc.businessId, who.uid);
  assert.equal((await create(who, id)).body.error, "STORE_ALREADY_EXISTS");
});

test("permissions: other business, not approved, suspended business, unauthenticated, invalid payload", async () => {
  const who = await owner(), stranger = await owner();
  assert.equal((await http(stranger.token, "/stores", { operationId: op(), businessId: who.uid, storeId: `${who.uid}-x`, store: store() })).status, 403);
  const observed = await owner("OBSERVED");
  assert.equal((await create(observed, `${observed.uid}-x`)).status, 403);
  const suspended = await owner(); await suspend(suspended.uid);
  assert.equal((await create(suspended, `${suspended.uid}-x`)).status, 403);
  assert.equal((await http(undefined, "/stores", { operationId: op() })).status, 401);
  assert.equal((await http(who.token, "/stores", { operationId: op(), businessId: who.uid, storeId: "s", store: { ...store(), operationalStatus: "OPEN" } })).status, 400);
  // Non-owner trying to change status of someone else's store: indistinguishable from a missing store.
  await create(who, `${who.uid}-mine`);
  assert.equal((await ownerStatus(stranger, `${who.uid}-mine`, "INACTIVE")).status, 404);
  // Owner cannot use the admin route.
  assert.equal((await http(who.token, `/admin/stores/${who.uid}-mine/status`, { operationId: op(), status: "SUSPENDED", reason: "x" })).status, 403);
});

test("authorization conflict: an owner with a VERIFIED manager assignment elsewhere cannot create stores", async () => {
  const other = await owner(), who = await owner();
  // Seeded conflict (DEC-HU34-11). context() refuses it either as AUTHORIZATION_CONFLICT or as an inconsistent index;
  // both must block the creation and leave no store behind.
  await db.doc(`store_managers/${other.uid}_${who.email}`).set({ businessId: other.uid, email: who.email,
    assignedStoreIds: [`${other.uid}-a`], bindingState: "VERIFIED", boundUid: who.uid });
  const result = await create(who, `${who.uid}-x`);
  assert.ok([409, 503].includes(result.status), JSON.stringify(result.body));
  assert.equal((await db.doc(`stores/${who.uid}-x`).get()).exists, false);
});

test("owner ACTIVE/INACTIVE, suspended store untouchable by owner, admin suspend and reactivate with audit", async () => {
  const who = await owner(), id = `${who.uid}-s`;
  await create(who, id, op(), "INACTIVE");
  assert.deepEqual((await ownerStatus(who, id, "ACTIVE")).body, { storeId: id, status: "ACTIVE", changed: true });
  assert.equal((await ownerStatus(who, id, "ACTIVE")).body.changed, false);
  const suspended = await adminStatus(id, "SUSPENDED", "Incumplimiento");
  assert.equal(suspended.status, 200, JSON.stringify(suspended.body));
  const doc = (await db.doc(`stores/${id}`).get()).data()!;
  assert.equal(doc.status, "SUSPENDED");
  const audit = (await db.doc(`audit_logs/${doc.lastAuditId}`).get()).data()!;
  assert.equal(audit.action, "SUSPENDER_LOCAL"); assert.equal(audit.previousStatus, "ACTIVE");
  assert.equal((await ownerStatus(who, id, "ACTIVE")).body.error, "STORE_SUSPENDED");
  assert.equal((await adminStatus(id, "SUSPENDED", "Otra vez")).body.error, "STORE_STATE_CHANGED");
  // Business suspended → admin cannot reactivate the store until the business is APPROVED again.
  await suspend(who.uid);
  assert.equal((await adminStatus(id, "ACTIVE")).body.error, "BUSINESS_NOT_APPROVED");
  await db.doc(`business_requests/${who.uid}`).update({ status: "APPROVED" }); // business reactivation (client path)
  assert.equal((await adminStatus(id, "ACTIVE")).status, 200);
  assert.equal((await db.doc(`stores/${id}`).get()).get("status"), "ACTIVE");
});

test("existing orders are not modified by store lifecycle operations", async () => {
  const who = await owner(), id = `${who.uid}-o`;
  await create(who, id);
  const order = `${who.uid}-order`;
  await db.doc(`food_orders/${order}`).set({ businessId: who.uid, storeId: id, status: "PREPARING", createdAt: Timestamp.now() });
  await ownerStatus(who, id, "INACTIVE"); await adminStatus(id, "SUSPENDED", "Revisión");
  assert.equal((await db.doc(`food_orders/${order}`).get()).get("status"), "PREPARING");
});

test("race: suspension vs concurrent create/activate never leaves an ACTIVE store under a SUSPENDED business", async () => {
  const violations: string[] = []; let created = 0, activated = 0, refused = 0;
  for (let round = 0; round < ROUNDS; round++) {
    const who = await owner();
    await create(who, `${who.uid}-s0`);
    await create(who, `${who.uid}-off`, op(), "INACTIVE");
    const [result, activation, ...creates] = await Promise.all([
      suspend(who.uid), ownerStatus(who, `${who.uid}-off`, "ACTIVE"),
      ...Array.from({ length: 4 }, (_, i) => create(who, `${who.uid}-race${i}`)),
    ]);
    assert.equal(result.status, 200, JSON.stringify(result.body));
    if (activation.status === 200) activated++; else refused++;
    for (const c of creates) { if (c.status === 200) created++; else { assert.equal(c.status, 403, JSON.stringify(c.body)); refused++; } }
    assert.equal((await db.doc(`business_requests/${who.uid}`).get()).get("status"), "SUSPENDED");
    const active = await activeStores(who.uid);
    if (active) violations.push(`${round}:${active}`);
  }
  console.log(`F8 race: rounds=${ROUNDS} created=${created} activated=${activated} refused=${refused} violations=${violations.length}`);
  assert.deepEqual(violations, []);
});
