import { after, test } from "node:test";
import assert from "node:assert/strict";
import { createHash, randomUUID } from "node:crypto";
import { initializeApp, deleteApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getFirestore, Timestamp } from "firebase-admin/firestore";
import { getStorage } from "firebase-admin/storage";
import { connectedHttp } from "./connectedHandler.fixture";
import { createDeliveryFailedIncident } from "../src/orders/orderIncidentService";

process.env.FIRESTORE_EMULATOR_HOST = "127.0.0.1:8089";
process.env.FIREBASE_AUTH_EMULATOR_HOST = "127.0.0.1:9099";
process.env.FIREBASE_STORAGE_EMULATOR_HOST = "127.0.0.1:9199";
const app = initializeApp({ projectId: "demo-chaski-hu15", storageBucket: "demo-chaski-hu15.appspot.com" }, "hu26-incident-tests");
const db = getFirestore(app), auth = getAuth(app), http = connectedHttp(app, undefined, false, true);
const disabledHttp = connectedHttp(app);
const prefix = `incident-${Date.now()}`; let n = 0;
const id = (key: string) => createHash("sha256").update(`${prefix}:${key}`).digest("hex");
type Actor = { uid: string; token: string };
async function actor(admin = false): Promise<Actor> {
  const uid = `${prefix}-${++n}`, email = `${uid}@example.test`;
  await auth.createUser({ uid, email, password: "emulator-password", emailVerified: true });
  if (admin) await auth.setCustomUserClaims(uid, { admin: true });
  const r = await fetch("http://127.0.0.1:9099/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=demo-key", {
    method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ email, password: "emulator-password", returnSecureToken: true }) });
  return { uid, token: (await r.json() as { idToken: string }).idToken };
}
async function seed(key: string, buyerUid: string, status: string, outcome: string | null = null, terminalAgo = 60_000) {
  const orderId = id(key), at = Timestamp.fromMillis(Date.now() - terminalAgo);
  await db.doc(`food_orders/${orderId}`).set({ schemaVersion: 1, orderId, buyerUid, storeId: "store", businessId: "business",
    status, createdAt: at, updatedAt: at, ...(status === "COMPLETED" ? { completedAt: at } : {}),
    ...(outcome ? { riderIntegration: { deliveryOutcome: outcome } } : {}) });
  return orderId;
}
const report = (extra: Record<string, unknown> = {}) =>
  ({ operationId: randomUUID(), type: "MISSING_ITEMS", description: "Faltó una bebida en el pedido", ...extra });
after(async () => { await db.terminate(); await deleteApp(app); });

test("HU26 the buyer reports on its own order; one active incident per type; retries return the same incident", async () => {
  const buyer = await actor(), other = await actor(), orderId = await seed("main", buyer.uid, "COMPLETED", "SUCCESS");
  const path = `/me/orders/${orderId}/incidents`, body = report();
  assert.equal((await http(other.token, path, body, "POST")).status, 404);
  const first = await http(buyer.token, path, body, "POST"), replay = await http(buyer.token, path, body, "POST");
  assert.equal(first.status, 200); assert.equal(replay.body.replayed, true);
  assert.equal(replay.body.incident.incidentId, first.body.incident.incidentId);
  assert.equal((await http(buyer.token, path, { ...body, description: "Otra descripción distinta" }, "POST")).body.error, "IDEMPOTENCY_CONFLICT");
  assert.equal((await http(buyer.token, path, report(), "POST")).body.error, "INCIDENT_ALREADY_OPEN");
  assert.equal((await http(buyer.token, path, report({ type: "DAMAGED_ORDER" }), "POST")).status, 200); // another type is fine
  const list = await http(buyer.token, path, undefined, "GET");
  assert.equal(list.body.incidents.length, 2); assert.equal(JSON.stringify(list.body).includes(buyer.uid), false);
});

test("state matrix and window: no received-products report on an undelivered order; closed after seven days", async () => {
  const buyer = await actor();
  const failed = await seed("failed", buyer.uid, "COMPLETED", "UNSUCCESSFUL");
  assert.equal((await http(buyer.token, `/me/orders/${failed}/incidents`, report(), "POST")).body.error, "INCIDENT_TYPE_NOT_ALLOWED");
  const cancelled = await seed("cancelled", buyer.uid, "CANCELLED");
  assert.equal((await http(buyer.token, `/me/orders/${cancelled}/incidents`, report(), "POST")).body.error, "INCIDENT_TYPE_NOT_ALLOWED");
  assert.equal((await http(buyer.token, `/me/orders/${cancelled}/incidents`, report({ type: "PAYMENT_PROBLEM" }), "POST")).status, 200);
  const old = await seed("old", buyer.uid, "COMPLETED", "SUCCESS", 8 * 24 * 60 * 60 * 1000);
  assert.equal((await http(buyer.token, `/me/orders/${old}/incidents`, report(), "POST")).body.error, "INCIDENT_WINDOW_CLOSED");
  const permit = await http(buyer.token, `/me/orders/${failed}/incident-uploads`, { permitId: randomUUID() }, "POST");
  assert.equal((await http(buyer.token, `/me/orders/${failed}/incidents`,
    report({ evidence: { permitId: permit.body.permitId, slots: ["1"] }, type: "OTHER" }), "POST")).body.error,
    "EVIDENCE_INVALID"); // a slot that was never uploaded is rejected
});

// Minimal structurally valid JPEG (SOI, SOF0 32x16, SOS, EOI); not a decodable picture, only the structure is checked.
const jpeg = Buffer.from([0xff, 0xd8, 0xff, 0xc0, 0x00, 0x11, 0x08, 0x00, 0x10, 0x00, 0x20, 0x03, 1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1,
  0xff, 0xda, 0x00, 0x02, 0x00, 0xff, 0xd9]);

test("upload permits: per report, stable retry, bounded generation; photos link only inside their permit", async () => {
  const buyer = await actor(), other = await actor(), orderId = await seed("evidence", buyer.uid, "COMPLETED", "SUCCESS");
  const bucket = getStorage(app).bucket(), permitPath = `/me/orders/${orderId}/incident-uploads`, path = `/me/orders/${orderId}/incidents`;
  assert.equal((await http(other.token, permitPath, { permitId: randomUUID() }, "POST")).status, 404); // not their order
  const permitId = randomUUID();
  const first = await http(buyer.token, permitPath, { permitId }, "POST"), again = await http(buyer.token, permitPath, { permitId }, "POST");
  assert.equal(first.status, 200); assert.equal(again.body.permitId, permitId); // stable retry, same permit
  assert.equal((await http(other.token, `/me/orders/${await seed("other-order", other.uid, "COMPLETED", "SUCCESS")}/incident-uploads`,
    { permitId }, "POST")).body.error, "IDEMPOTENCY_CONFLICT"); // a permit id never moves to another user/order
  const put = (p: string, slot: string, body: Buffer, who = buyer) => http(who.token, `${permitPath}/${p}/slots/${slot}`, body, "PUT");
  const up = await put(permitId, "1", jpeg);
  assert.equal(up.status, 200); assert.equal(JSON.stringify(up.body).includes("incident_evidence"), false);
  assert.equal((await put(permitId, "1", jpeg)).body.generation, up.body.generation, "lost-response retry: same result by hash");
  assert.equal((await put(permitId, "1", Buffer.concat([jpeg.subarray(0, -2), Buffer.from([0, 0xff, 0xd9])]))).body.error,
    "EVIDENCE_SLOT_TAKEN", "a different photo never overwrites");
  assert.equal((await put(permitId, "2", Buffer.concat([Buffer.from([0xff, 0xd8, 0xff]), Buffer.from("renamed text")]))).body.error,
    "EVIDENCE_INVALID");
  assert.equal((await put(permitId, "2", jpeg, other)).status, 404, "another buyer cannot use the permit");
  // An object NOT written by foodApi (no server SHA-256), e.g. placed by an admin tool, is never linked.
  await bucket.file(`incident_evidence/${buyer.uid}/${orderId}/${permitId}/3`).save(jpeg, { contentType: "image/jpeg" });
  assert.equal((await http(buyer.token, path, report({ evidence: { permitId, slots: ["3"] } }), "POST")).body.error, "EVIDENCE_INVALID");
  const ok = await http(buyer.token, path, report({ evidence: { permitId, slots: ["1"] } }), "POST");
  assert.equal(ok.status, 200); assert.equal(ok.body.incident.evidenceCount, 1);
  const stored = (await db.doc(`food_orders/${orderId}/incidents/${ok.body.incident.incidentId}`).get()).get("evidence");
  assert.ok(stored[0].generation);
  assert.equal((await db.doc(`incident_upload_permits/${permitId}`).get()).get("status"), "CONSUMED");
  // A consumed permit is never reused for a second report of the same order; a NEW permit is needed.
  assert.equal((await http(buyer.token, path, report({ type: "DAMAGED_ORDER", evidence: { permitId, slots: ["1"] } }), "POST")).body.error,
    "UPLOAD_PERMIT_EXPIRED");
  const second = await http(buyer.token, permitPath, { permitId: randomUUID() }, "POST");
  assert.equal((await put(second.body.permitId, "1", jpeg)).status, 200);
  assert.equal((await http(buyer.token, path, report({ type: "DAMAGED_ORDER", evidence: { permitId: second.body.permitId, slots: ["1"] } }),
    "POST")).status, 200); // second incident of the same order, with its own photos
  // Generation is bounded: at most 2 active permits at a time and 6 per user and order.
  await http(buyer.token, permitPath, { permitId: randomUUID() }, "POST");
  await http(buyer.token, permitPath, { permitId: randomUUID() }, "POST");
  assert.equal((await http(buyer.token, permitPath, { permitId: randomUUID() }, "POST")).body.error, "UPLOAD_PERMIT_LIMIT");
  assert.equal((await http(buyer.token, path, report({ type: "PAYMENT_PROBLEM" }), "POST")).status, 200); // no photos: never blocked by the permit quota
  // Admin reads the pinned bytes through foodApi; others cannot.
  const admin = await actor(true), evidence = `/admin/order-incidents/${orderId}/${ok.body.incident.incidentId}/evidence/1`;
  assert.equal((await http(buyer.token, evidence, undefined, "GET")).status, 403);
  assert.equal((await http(admin.token, evidence, undefined, "GET")).status, 200);
});

test("an expired permit cannot be used to link photos", async () => {
  const buyer = await actor(), orderId = await seed("expired-permit", buyer.uid, "COMPLETED", "SUCCESS"), permitId = randomUUID();
  await http(buyer.token, `/me/orders/${orderId}/incident-uploads`, { permitId }, "POST");
  await db.doc(`incident_upload_permits/${permitId}`).update({ expiresAt: Timestamp.fromMillis(Date.now() - 1000) });
  assert.equal((await http(buyer.token, `/me/orders/${orderId}/incident-uploads/${permitId}/slots/1`, jpeg, "PUT")).body.error,
    "UPLOAD_PERMIT_EXPIRED");
  assert.equal((await http(buyer.token, `/me/orders/${orderId}/incidents`, report({ evidence: { permitId, slots: ["1"] } }), "POST")).body.error,
    "UPLOAD_PERMIT_EXPIRED");
});

test("admin reviews and resolves with a note and history; a resolved incident frees its type; others are denied", async () => {
  const buyer = await actor(), admin = await actor(true), orderId = await seed("admin", buyer.uid, "COMPLETED", "SUCCESS");
  const created = await http(buyer.token, `/me/orders/${orderId}/incidents`, report(), "POST");
  const incidentId = created.body.incident.incidentId, t = `/admin/order-incidents/${orderId}/${incidentId}/transition`;
  assert.equal((await http(buyer.token, "/admin/order-incidents", undefined, "GET")).status, 403);
  assert.equal((await http(buyer.token, t, { operationId: randomUUID(), action: "RESOLVE", note: "Revisado" }, "POST")).status, 403);
  const queue = await http(admin.token, "/admin/order-incidents", undefined, "GET");
  assert.equal(queue.status, 200); assert.ok(queue.body.incidents.some((i: { incidentId: string }) => i.incidentId === incidentId));
  const resolve = { operationId: randomUUID(), action: "RESOLVE", note: "Se coordinó la reposición con el local" };
  assert.equal((await http(admin.token, t, resolve, "POST")).body.incident.status, "RESOLVED");
  assert.equal((await http(admin.token, t, resolve, "POST")).body.replayed, true);
  assert.equal((await http(admin.token, t, { ...resolve, operationId: randomUUID(), action: "START_REVIEW" }, "POST")).body.error,
    "INCIDENT_STATE_CHANGED");
  const history = await db.collection(`food_orders/${orderId}/incidents/${incidentId}/history`).get();
  assert.equal(history.size, 2);
  assert.equal((await http(buyer.token, `/me/orders/${orderId}/incidents`, report(), "POST")).status, 200); // new report allowed
});

test("D-B6 the automatic delivery-failed incident is idempotent per Rider event", async () => {
  const orderId = await seed("auto", "buyer-x", "COMPLETED", "UNSUCCESSFUL"), ref = db.doc(`food_orders/${orderId}`);
  const order = (await ref.get()).data()!, event = { eventId: "evt-1", assignmentId: "a1", assignmentVersion: 1, reason: "Cliente ausente" };
  await db.runTransaction(async tx => createDeliveryFailedIncident(tx, ref, order, event, Timestamp.now()));
  await assert.rejects(db.runTransaction(async tx => createDeliveryFailedIncident(tx, ref, order, event, Timestamp.now())));
  const docs = await ref.collection("incidents").get();
  assert.equal(docs.size, 1); assert.equal(docs.docs[0].get("type"), "DELIVERY_FAILED");
});

test("CHASKI_INCIDENT_EVIDENCE disabled: permits, uploads and reports WITH photos are refused; reports without photos work", async () => {
  const buyer = await actor(), orderId = await seed("disabled", buyer.uid, "COMPLETED", "SUCCESS");
  const permitId = randomUUID();
  assert.equal((await disabledHttp(buyer.token, `/me/orders/${orderId}/incident-uploads`, { permitId }, "POST")).body.error, "EVIDENCE_DISABLED");
  assert.equal((await disabledHttp(buyer.token, `/me/orders/${orderId}/incident-uploads/${permitId}/slots/1`, jpeg, "PUT")).body.error,
    "EVIDENCE_DISABLED");
  assert.equal((await disabledHttp(buyer.token, `/me/orders/${orderId}/incidents`, report({ evidence: { permitId, slots: ["1"] } }), "POST"))
    .body.error, "EVIDENCE_DISABLED");
  assert.equal((await disabledHttp(buyer.token, `/me/orders/${orderId}/incidents`, report(), "POST")).status, 200);
  assert.equal((await disabledHttp(buyer.token, `/me/orders/${orderId}/incidents`, undefined, "GET")).body.evidenceEnabled, false);
  assert.equal((await http(buyer.token, `/me/orders/${orderId}/incidents`, undefined, "GET")).body.evidenceEnabled, true);
});
