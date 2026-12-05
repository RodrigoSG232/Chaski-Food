import { connectedHttp } from "./connectedHandler.fixture";
import { before, after, test } from "node:test";
import assert from "node:assert/strict";
import { initializeApp, deleteApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getFirestore } from "firebase-admin/firestore";

/**
 * D-C9 (HU07) concurrency: an owner creates an ACTIVE store (client write validated by firestore.rules, which reads
 * business_requests/{id} with get()) while an admin suspends the business (Admin SDK transaction that queries the stores).
 * Invariant after both settle: a SUSPENDED business has no ACTIVE store. The query inside the transaction only locks the
 * documents it returns, so the only protection against a "phantom" insert is the rules read of the business document.
 * Requires auth + firestore emulators only (foodApi runs in-process through connectedHttp).
 * F8: client store creation is now denied by firestore.rules (`allow create: if false`; stores are created only by
 * foodApi), so this file no longer exercises the race: it is kept as a regression check that every concurrent client
 * create is 403 and the invariant holds. The real creation/suspension concurrency lives in storeLifecycle.emulator.ts.
 */
process.env.FIRESTORE_EMULATOR_HOST = "127.0.0.1:8089";
process.env.FIREBASE_AUTH_EMULATOR_HOST = "127.0.0.1:9099";
const project = "demo-chaski-hu15";
const app = initializeApp({ projectId: project }, "dc9-suspension-race-tests"), db = getFirestore(app), auth = getAuth(app);
const http = connectedHttp(app), prefix = `dc9race-${Date.now()}`;
const root = `projects/${project}/databases/(default)/documents/`;
const ROUNDS = Number(process.env.CHASKI_RACE_ROUNDS ?? 25);
let sequence = 0;

async function account(isAdmin: boolean) {
  const uid = `${prefix}-${++sequence}`, email = `${uid}@example.test`;
  await auth.createUser({ uid, email, password: "emulator-password", emailVerified: true });
  if (isAdmin) await auth.setCustomUserClaims(uid, { admin: true });
  const r = await fetch("http://127.0.0.1:9099/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=demo-key", {
    method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ email, password: "emulator-password", returnSecureToken: true }) });
  assert.equal(r.status, 200);
  return { uid, token: (await r.json() as { idToken: string }).idToken };
}
/** Client-side create through the Firestore REST API, so firestore.rules is evaluated exactly as for Android. */
function clientCreateStore(token: string, storeId: string, businessId: string) {
  const fields = { businessId: { stringValue: businessId }, name: { stringValue: "Local ficticio" },
    status: { stringValue: "ACTIVE" }, operationalStatus: { stringValue: "OPEN" }, imageUrl: { stringValue: "" } };
  return fetch(`http://127.0.0.1:8089/v1/${root.slice(0, -1)}:commit`, { method: "POST",
    headers: { Authorization: `Bearer ${token}`, "Content-Type": "application/json" },
    body: JSON.stringify({ writes: [{ update: { name: `${root}stores/${storeId}`, fields }, currentDocument: { exists: false } }] }) })
    .then(r => r.status);
}

let admin: { token: string };
before(async () => { admin = await account(true); });
after(async () => { await db.terminate(); await deleteApp(app); });

test("store creation racing the suspension never leaves an ACTIVE store under a SUSPENDED business", async () => {
  const violations: string[] = []; const created = 0; let denied = 0;
  for (let round = 0; round < ROUNDS; round++) {
    const owner = await account(false);
    await db.doc(`business_requests/${owner.uid}`).set({ ownerUid: owner.uid, status: "APPROVED", businessName: "Ficticio", ruc: "20123456789" });
    await db.doc(`stores/${owner.uid}-s0`).set({ businessId: owner.uid, name: "Local 0", status: "ACTIVE", operationalStatus: "OPEN", imageUrl: "" });
    const suspension = http(admin.token, "/admin/business-suspensions",
      { operationId: `op-${prefix}-${round}`, businessId: owner.uid, reason: "Prueba de concurrencia" });
    // Several concurrent creates spread around the suspension commit to widen the race window.
    const creates = Array.from({ length: 4 }, (_, i) => clientCreateStore(owner.token, `${owner.uid}-race${i}`, owner.uid));
    const [result, ...statuses] = await Promise.all([suspension, ...creates]);
    assert.equal(result.status, 200, JSON.stringify(result.body));
    for (const status of statuses) { assert.equal(status, 403, "F8: client store creation is always denied"); denied++; }
    assert.equal((await db.doc(`business_requests/${owner.uid}`).get()).get("status"), "SUSPENDED");
    const active = (await db.collection("stores").where("businessId", "==", owner.uid).where("status", "==", "ACTIVE").get()).docs;
    if (active.length) violations.push(`${round}:${active.map(s => s.id.slice(-5)).join(",")}`);
  }
  // Diagnostic (no personal data): how often each side won, to judge whether the race window was actually exercised.
  console.log(`suspension race: rounds=${ROUNDS} created=${created} denied=${denied} violations=${violations.length}`);
  assert.deepEqual(violations, [], "ACTIVE stores under a SUSPENDED business (phantom insert)");
});
