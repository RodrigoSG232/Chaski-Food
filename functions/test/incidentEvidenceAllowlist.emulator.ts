/**
 * F3 (ALLOWLIST) and F4 (orphan dry-run) on the emulator. Suite "local": auth + firestore + storage, foodApi in-process.
 * Run: npm run build && firebase emulators:exec --only auth,firestore,storage --project demo-chaski-hu15
 *        --config ../firebase.json "node test/emulatorSuites.cjs local"
 * Synthetic data only (uids prefixed with f3-, demo project).
 */
import { after, test } from "node:test";
import assert from "node:assert/strict";
import { createHash, randomUUID } from "node:crypto";
import { spawnSync } from "node:child_process";
import { join } from "node:path";
import { initializeApp, deleteApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getFirestore, Timestamp } from "firebase-admin/firestore";
import { getStorage } from "firebase-admin/storage";
import { connectedHttp } from "./connectedHandler.fixture";
import { parseIncidentEvidenceConfig } from "../src/orders/incidentUploadPolicy";

process.env.FIRESTORE_EMULATOR_HOST = "127.0.0.1:8089";
process.env.FIREBASE_AUTH_EMULATOR_HOST = "127.0.0.1:9099";
process.env.FIREBASE_STORAGE_EMULATOR_HOST = "127.0.0.1:9199";
const app = initializeApp({ projectId: "demo-chaski-hu15", storageBucket: "demo-chaski-hu15.appspot.com" }, "f3-allowlist-tests");
const db = getFirestore(app), auth = getAuth(app);
const prefix = `f3-${Date.now()}`; let n = 0;
const id = (key: string) => createHash("sha256").update(`${prefix}:${key}`).digest("hex");
after(async () => { await db.terminate(); await deleteApp(app); });

async function actor() {
  const uid = `${prefix}-${++n}`, email = `${uid}@example.test`;
  await auth.createUser({ uid, email, password: "emulator-password", emailVerified: true });
  const r = await fetch("http://127.0.0.1:9099/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=demo-key", {
    method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ email, password: "emulator-password", returnSecureToken: true }) });
  return { uid, token: (await r.json() as { idToken: string }).idToken };
}
async function order(key: string, buyerUid: string, synthetic: boolean) {
  const orderId = id(key), businessId = `${prefix}-biz-${key}`, at = Timestamp.fromMillis(Date.now() - 60_000);
  await db.doc(`business_requests/${businessId}`).set({ ownerUid: businessId, status: "APPROVED", ...(synthetic ? { labScenario: true } : {}) });
  await db.doc(`food_orders/${orderId}`).set({ schemaVersion: 1, orderId, buyerUid, storeId: `${prefix}-store`, businessId,
    status: "COMPLETED", createdAt: at, updatedAt: at, completedAt: at, riderIntegration: { deliveryOutcome: "SUCCESS" } });
  return orderId;
}
const jpeg = Buffer.from([0xff, 0xd8, 0xff, 0xc0, 0x00, 0x11, 0x08, 0x00, 0x10, 0x00, 0x20, 0x03, 1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1,
  0xff, 0xda, 0x00, 0x02, 0x00, 0xff, 0xd9]);
const report = (extra: Record<string, unknown> = {}) =>
  ({ operationId: randomUUID(), type: "MISSING_ITEMS", description: "Faltó una bebida en el pedido", ...extra });

test("F3 ALLOWLIST: listed uid + synthetic business can use photos; others get EVIDENCE_DISABLED; reports without photos work", async () => {
  const allowed = await actor(), excluded = await actor();
  const http = connectedHttp(app, undefined, false, parseIncidentEvidenceConfig("ALLOWLIST", allowed.uid));
  const syntheticOrder = await order("synthetic", allowed.uid, true), realOrder = await order("real", allowed.uid, false);
  const excludedOrder = await order("excluded", excluded.uid, true);

  // Excluded uid: list says disabled; permit, upload and report with photos refused; report without photos accepted.
  const ex = `/me/orders/${excludedOrder}`, exPermit = randomUUID();
  assert.equal((await http(excluded.token, `${ex}/incidents`, undefined, "GET")).body.evidenceEnabled, false);
  assert.equal((await http(excluded.token, `${ex}/incident-uploads`, { permitId: exPermit }, "POST")).body.error, "EVIDENCE_DISABLED");
  assert.equal((await http(excluded.token, `${ex}/incident-uploads/${exPermit}/slots/1`, jpeg, "PUT")).body.error, "EVIDENCE_DISABLED");
  assert.equal((await http(excluded.token, `${ex}/incidents`, report({ evidence: { permitId: exPermit, slots: ["1"] } }), "POST"))
    .body.error, "EVIDENCE_DISABLED");
  assert.equal((await http(excluded.token, `${ex}/incidents`, report(), "POST")).status, 200);
  assert.equal((await db.doc(`incident_upload_permits/${exPermit}`).get()).exists, false);

  // Allowed uid on a NON-synthetic business: still disabled.
  assert.equal((await http(allowed.token, `/me/orders/${realOrder}/incidents`, undefined, "GET")).body.evidenceEnabled, false);
  assert.equal((await http(allowed.token, `/me/orders/${realOrder}/incident-uploads`, { permitId: randomUUID() }, "POST")).body.error,
    "EVIDENCE_DISABLED");

  // Allowed uid on a synthetic business: full flow.
  const ok = `/me/orders/${syntheticOrder}`, permitId = randomUUID();
  assert.equal((await http(allowed.token, `${ok}/incidents`, undefined, "GET")).body.evidenceEnabled, true);
  assert.equal((await http(allowed.token, `${ok}/incident-uploads`, { permitId }, "POST")).status, 200);
  const up = await http(allowed.token, `${ok}/incident-uploads/${permitId}/slots/1`, jpeg, "PUT");
  assert.equal(up.status, 200); assert.equal(up.body.sha256, createHash("sha256").update(jpeg).digest("hex"));
  const linked = await http(allowed.token, `${ok}/incidents`, report({ evidence: { permitId, slots: ["1"] } }), "POST");
  assert.equal(linked.status, 200);

  // Another authorized uid that is NOT the order's buyer keeps getting 404 (allowlist never widens access).
  const both = connectedHttp(app, undefined, false, parseIncidentEvidenceConfig("ALLOWLIST", `${allowed.uid},${excluded.uid}`));
  assert.equal((await both(excluded.token, `${ok}/incident-uploads`, { permitId: randomUUID() }, "POST")).status, 404);
});

test("F4 orphan dry-run distinguishes linked, active, abandoned and late uploads; deletes nothing", async () => {
  const bucket = getStorage(app).bucket(), uid = `${prefix}-orphans`, orderId = id("orphans"), now = Date.now();
  const sha = createHash("sha256").update(jpeg).digest("hex");
  const put = async (permitId: string, slot: string) => {
    const path = `incident_evidence/${uid}/${orderId}/${permitId}/${slot}`, file = bucket.file(path);
    await file.save(jpeg, { resumable: false, contentType: "image/jpeg", metadata: { metadata: { sha256: sha } }, preconditionOpts: { ifGenerationMatch: 0 } });
    return { path, generation: String(file.metadata.generation) };
  };
  const [consumed, active, expired] = [randomUUID(), randomUUID(), randomUUID()];
  const linked = await put(consumed, "1"), unlinkedSlot = await put(consumed, "2");
  const pending = await put(active, "1"), abandoned = await put(expired, "1");
  await db.doc(`food_orders/${orderId}/incidents/op-${prefix}`).set({ evidence: [{ slot: "1", path: linked.path, generation: linked.generation }] });
  const base = { uid, orderId, role: "BUYER" };
  // consumedAt in the future relative to the object creation: slot 2 was written while ACTIVE and not linked -> abandoned.
  await db.doc(`incident_upload_permits/${consumed}`).set({ ...base, status: "CONSUMED", incidentId: `op-${prefix}`,
    consumedAt: Timestamp.fromMillis(now + 60_000), expiresAt: Timestamp.fromMillis(now + 600_000) });
  await db.doc(`incident_upload_permits/${active}`).set({ ...base, status: "ACTIVE", expiresAt: Timestamp.fromMillis(now + 600_000) });
  await db.doc(`incident_upload_permits/${expired}`).set({ ...base, status: "ACTIVE", expiresAt: Timestamp.fromMillis(now + 1_000) });
  await new Promise(r => setTimeout(r, 1_500)); // let the "expired" permit expire (still written while ACTIVE)

  const script = join(__dirname, "..", "..", "scripts", "listOrphanIncidentEvidence.cjs");
  const run = spawnSync(process.execPath, [script, "--show-paths", "--grace-minutes", "0"], { encoding: "utf8",
    env: { ...process.env, FIRESTORE_EMULATOR_HOST: "127.0.0.1:8089", STORAGE_EMULATOR_HOST: "http://127.0.0.1:9199" } });
  assert.equal(run.status, 0, run.stderr);
  const rows = run.stdout.split("\n").filter(l => l.startsWith("{")).map(l => JSON.parse(l) as { path: string; reason: string });
  const reasonOf = (p: string) => rows.find(r => r.path === p)?.reason;
  assert.equal(reasonOf(linked.path), undefined, "linked: not a candidate");
  assert.equal(reasonOf(pending.path), undefined, "usable permit (concurrent upload): not a candidate");
  assert.equal(reasonOf(unlinkedSlot.path), "ABANDONED_SLOT_NOT_LINKED");
  assert.equal(reasonOf(abandoned.path), "ABANDONED_PERMIT_EXPIRED");
  for (const o of [linked, unlinkedSlot, pending, abandoned]) assert.equal((await bucket.file(o.path).exists())[0], true, "nothing deleted");
  assert.equal(spawnSync(process.execPath, [script, "--delete"], { encoding: "utf8", env: process.env }).status, 1, "no delete mode");
});
