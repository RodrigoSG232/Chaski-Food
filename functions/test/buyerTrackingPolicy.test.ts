import assert from "node:assert/strict";
import test from "node:test";
import { Timestamp } from "firebase-admin/firestore";
import { projectBuyerTracking } from "../src/orders/buyerTrackingPolicy";
import { parseRiderTracking } from "../src/integration/riderIntegrationPolicy";

const now = 1_800_000_000_000, id = "a".repeat(64);
const integration = { status: "ON_THE_WAY", assignment: { id: "asg", version: 1 },
  rider: { id: "rider", displayName: "Ana", phone: "PRIVATE_PHONE" } };
const sample = { assignmentId: "asg", assignmentVersion: 1, riderId: "rider", latitude: -12.1, longitude: -77.1,
  accuracyMeters: 10, recordedAt: Timestamp.fromMillis(now), receivedAt: Timestamp.fromMillis(now),
  estimatedArrivalAt: Timestamp.fromMillis(now + 600_000) };
const order = { schemaVersion: 1, orderId: id, status: "IN_DELIVERY", riderIntegration: integration,
  riderTracking: sample, pickupCode: "PRIVATE_PIN", buyerUid: "PRIVATE_UID" };

test("tracking exposes a strict buyer projection and the Rider ETA", () => {
  const view = projectBuyerTracking(id, order, now);
  assert.equal(view.estimatedArrivalAtEpochMillis, now + 600_000);
  assert.equal(view.position?.latitude, -12.1);
  assert.deepEqual(Object.keys(view).sort(), ["contractVersion", "orderId", "status", "stage", "assigned", "riderName",
    "deliveryOutcome", "position", "estimatedArrivalAtEpochMillis", "serverTimeEpochMillis", "storeLocation", "destinationLocation", "payment"].sort());
  assert.equal(JSON.stringify(view).includes("PRIVATE"), false);
  assert.equal(JSON.stringify(view).includes("riderId"), false);
});

test("HU23 D-A2: store and destination come from the order snapshots; missing or invalid points are null", () => {
  const withPoints = { ...order, pickupSnapshot: { addressText: "Local", location: { latitude: -12.05, longitude: -77.03 } },
    dropoffSnapshot: { addressText: "Casa", location: { latitude: -12.09, longitude: -77.05 }, reference: "PRIVATE_REF" } };
  const view = projectBuyerTracking(id, withPoints, now);
  assert.deepEqual(view.storeLocation, { latitude: -12.05, longitude: -77.03 });
  assert.deepEqual(view.destinationLocation, { latitude: -12.09, longitude: -77.05 });
  assert.equal(JSON.stringify(view).includes("PRIVATE"), false);
  const bad = projectBuyerTracking(id, { ...withPoints, pickupSnapshot: { location: { latitude: 120, longitude: 0 } },
    dropoffSnapshot: { addressText: "Casa" } }, now);
  assert.equal(bad.storeLocation, null); assert.equal(bad.destinationLocation, null);
  // Points are fixed order data: shown before pickup too, unlike the rider position.
  const ready = projectBuyerTracking(id, { ...withPoints, status: "READY_FOR_PICKUP", riderIntegration: null, riderTracking: undefined }, now);
  assert.notEqual(ready.storeLocation, null); assert.equal(ready.position, null);
});

test("HU23: payment summary reuses the detail rules and never invents a registered payment", () => {
  const cash = { ...order, paymentMethod: "CASH_ON_DELIVERY", paymentStatus: "PENDING", totalMinor: 4680, currency: "PEN" };
  assert.deepEqual(projectBuyerTracking(id, cash, now).payment,
    { method: "CASH_ON_DELIVERY", status: "PENDING", totalMinor: 4680, currency: "PEN", source: null, review: null, excess: null });
  const paid = projectBuyerTracking(id, { ...cash, status: "COMPLETED", paymentStatus: "PAID", paymentCollection: { source: "RIDER" },
    riderIntegration: { ...integration, deliveryOutcome: "SUCCESS" } }, now).payment;
  assert.equal(paid?.status, "PAID"); assert.equal(paid?.source, "RIDER");
  // Delivered but the collection differs: still PENDING and under review (never shown as paid).
  const review = projectBuyerTracking(id, { ...cash, status: "COMPLETED", collectionReview: { status: "OPEN" },
    riderIntegration: { ...integration, deliveryOutcome: "SUCCESS" } }, now).payment;
  assert.equal(review?.status, "PENDING"); assert.equal(review?.review, "OPEN");
  const excess = projectBuyerTracking(id, { ...cash, status: "COMPLETED", paymentStatus: "PAID", paymentCollection: { source: "RECONCILED" },
    collectionReview: { status: "RESOLVED", resolution: { outcome: "FULLY_COLLECTED", excessMinor: 300, excessStatus: "PENDING_REFUND" } },
    riderIntegration: { ...integration, deliveryOutcome: "SUCCESS" } }, now).payment;
  assert.deepEqual(excess?.excess, { amountMinor: 300, status: "PENDING_REFUND" });
  assert.equal(projectBuyerTracking(id, { ...cash, paymentMethod: "CARD" }, now).payment, null);
});

test("no assignment, pre-pickup and terminal orders never expose GPS or ETA", () => {
  for (const state of [
    { status: "READY_FOR_PICKUP", riderIntegration: null },
    { status: "READY_FOR_PICKUP", riderIntegration: { ...integration, status: "ACCEPTED" } },
    { status: "READY_FOR_PICKUP", riderIntegration: { ...integration, status: "AT_MERCHANT" } },
    { status: "COMPLETED", riderIntegration: { ...integration, deliveryOutcome: "UNSUCCESSFUL" } },
    { status: "CANCELLED" },
  ]) {
    const view = projectBuyerTracking(id, { ...order, ...state }, now);
    assert.equal(view.position, null); assert.equal(view.estimatedArrivalAtEpochMillis, null);
  }
  assert.equal(projectBuyerTracking(id, { ...order, status: "READY_FOR_PICKUP", riderIntegration: null }).stage, "SEARCHING_RIDER");
});

test("stale GPS remains available but an old assignment is never projected", () => {
  assert.equal(projectBuyerTracking(id, order, now + 600_000).position?.recordedAtEpochMillis, now);
  assert.equal(projectBuyerTracking(id, { ...order, riderTracking: { ...sample, assignmentVersion: 2 } }).position, null);
  assert.equal(projectBuyerTracking(id, { ...order, riderTracking: null }).position, null);
  assert.throws(() => projectBuyerTracking(id, { ...order, riderIntegration: null }));
  assert.throws(() => projectBuyerTracking(id, { ...order, riderTracking: { ...sample, latitude: 100 } }));
});

test("optional ETA preserves old Rider payloads and validates the proposed extension", () => {
  const body = { assignmentId: "asg", assignmentVersion: 1, sequence: 1, riderId: "rider", latitude: -12.1,
    longitude: -77.1, accuracyMeters: 10, recordedAt: new Date(now).toISOString() };
  assert.equal(parseRiderTracking(body).estimatedArrivalAt, null);
  assert.equal(parseRiderTracking({ ...body, estimatedArrivalAt: null }).estimatedArrivalAt, null);
  assert.equal(parseRiderTracking({ ...body, estimatedArrivalAt: new Date(now + 600_000).toISOString() })
    .estimatedArrivalAt?.toMillis(), now + 600_000);
  for (const bad of ["soon", 15, new Date(now - 1).toISOString(), new Date(now + 86_400_001).toISOString()])
    assert.throws(() => parseRiderTracking({ ...body, estimatedArrivalAt: bad }));
});

test("un pedido en reparto sin asignación Rider (p. ej. un dato de la antigua simulación) es inconsistente",()=>{
  assert.throws(()=>projectBuyerTracking(id,{schemaVersion:1,orderId:id,status:"IN_DELIVERY",
    fulfillmentSimulation:{stage:"AT_CUSTOMER"}},now),/DATA_INCONSISTENT/);
});
