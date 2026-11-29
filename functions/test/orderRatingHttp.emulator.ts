import { after, test } from "node:test";
import assert from "node:assert/strict";
import { createHash, randomUUID } from "node:crypto";
import { initializeApp, deleteApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getFirestore, Timestamp } from "firebase-admin/firestore";
import { connectedHttp } from "./connectedHandler.fixture";

process.env.FIRESTORE_EMULATOR_HOST = "127.0.0.1:8089";
process.env.FIREBASE_AUTH_EMULATOR_HOST = "127.0.0.1:9099";
const project = "demo-chaski-hu15", app = initializeApp({ projectId: project }, "hu27-rating-tests");
const db = getFirestore(app), auth = getAuth(app), http = connectedHttp(app);
const prefix = `rating-${Date.now()}`; let n = 0;
const id = (key: string) => createHash("sha256").update(`${prefix}:${key}`).digest("hex");
const DAY = 24 * 60 * 60 * 1000;
type Actor = { uid: string; token: string };
async function actor(): Promise<Actor> {
  const uid = `${prefix}-${++n}`, email = `${uid}@example.test`;
  await auth.createUser({ uid, email, password: "emulator-password", emailVerified: true });
  const r = await fetch("http://127.0.0.1:9099/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=demo-key", {
    method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ email, password: "emulator-password", returnSecureToken: true }) });
  assert.equal(r.status, 200);
  return { uid, token: (await r.json() as { idToken: string }).idToken };
}
async function seed(key: string, buyerUid: string, status: string, outcome: string | null, completedAgo = DAY) {
  const orderId = id(key), storeId = `${prefix}-store-${key}`, at = Timestamp.fromMillis(Date.now() - completedAgo);
  await db.doc(`food_orders/${orderId}`).set({ schemaVersion: 1, orderId, buyerUid, storeId, businessId: "business", status,
    createdAt: at, updatedAt: at, ...(status === "COMPLETED" ? { completedAt: at } : {}),
    riderIntegration: { ...(outcome ? { deliveryOutcome: outcome } : {}), assignment: { id: "assignment-1", version: 2 },
      rider: { id: "rider-1", displayName: "Repartidor ficticio" } } });
  return { orderId, storeId };
}
const body = (extra: Record<string, unknown> = {}) => ({ operationId: randomUUID(), storeScore: 4, deliveryScore: 5, ...extra });
after(async () => { await db.terminate(); await deleteApp(app); });

test("HU27 only the buyer rates its COMPLETED order once; a replay never counts twice", async () => {
  const buyer = await actor(), other = await actor(), { orderId, storeId } = await seed("ok", buyer.uid, "COMPLETED", "SUCCESS");
  const path = `/me/orders/${orderId}/rating`, request = body({ comment: "Todo bien" });
  assert.equal((await http(undefined, path, request, "POST")).status, 401);
  assert.equal((await http(other.token, path, request, "POST")).status, 404);
  const before = await http(buyer.token, path, undefined, "GET");
  assert.equal(before.status, 200); assert.equal(before.body.status, "ELIGIBLE");
  const first = await http(buyer.token, path, request, "POST"), replay = await http(buyer.token, path, request, "POST");
  assert.equal(first.status, 200); assert.equal(replay.status, 200); assert.equal(replay.body.replayed, true);
  assert.equal((await http(buyer.token, path, { ...request, storeScore: 1 }, "POST")).body.error, "IDEMPOTENCY_CONFLICT");
  assert.equal((await http(buyer.token, path, body(), "POST")).body.error, "ALREADY_RATED");
  const aggregate = (await db.doc(`store_ratings/${storeId}`).get()).data()!;
  assert.equal(aggregate.storeCount, 1); assert.equal(aggregate.storeSum, 4); assert.equal(aggregate.deliveryCount, 1);
  const stored = (await db.doc(`food_orders/${orderId}/rating/current`).get()).data()!;
  assert.equal(stored.riderId, "rider-1"); assert.equal(stored.storeId, storeId); // derived from the order, not the client
  const pub = await http(buyer.token, `/store-ratings?storeIds=${storeId}`, undefined, "GET");
  assert.deepEqual(pub.body.stores, [{ storeId, count: 1, average: 4 }]);
  assert.equal(JSON.stringify(pub.body).includes("Todo bien"), false);
});

test("two concurrent devices with different operations produce exactly one rating", async () => {
  const buyer = await actor(), { orderId, storeId } = await seed("race", buyer.uid, "COMPLETED", "SUCCESS");
  const path = `/me/orders/${orderId}/rating`;
  const results = await Promise.all([http(buyer.token, path, body(), "POST"), http(buyer.token, path, body({ storeScore: 2 }), "POST")]);
  assert.deepEqual(results.map(r => r.status).sort(), [200, 409]);
  assert.equal((await db.doc(`store_ratings/${storeId}`).get()).get("storeCount"), 1);
});

test("unsuccessful delivery: delivery score optional; non-COMPLETED and expired orders are rejected", async () => {
  const buyer = await actor();
  const failed = await seed("failed", buyer.uid, "COMPLETED", "UNSUCCESSFUL");
  const r = await http(buyer.token, `/me/orders/${failed.orderId}/rating`, { operationId: randomUUID(), storeScore: 3 }, "POST");
  assert.equal(r.status, 200); assert.equal(r.body.rating.deliveryOutcome, "UNSUCCESSFUL");
  assert.equal((await db.doc(`store_ratings/${failed.storeId}`).get()).get("deliveryCount"), undefined);
  const success = await seed("missing-delivery", buyer.uid, "COMPLETED", "SUCCESS");
  assert.equal((await http(buyer.token, `/me/orders/${success.orderId}/rating`,
    { operationId: randomUUID(), storeScore: 3 }, "POST")).body.error, "DELIVERY_SCORE_REQUIRED");
  for (const status of ["CANCELLED", "REJECTED", "IN_DELIVERY"]) {
    const o = await seed(`st-${status}`, buyer.uid, status, null);
    assert.equal((await http(buyer.token, `/me/orders/${o.orderId}/rating`, body(), "POST")).body.error, "ORDER_NOT_RATEABLE", status);
  }
  const old = await seed("expired", buyer.uid, "COMPLETED", "SUCCESS", 8 * DAY);
  assert.equal((await http(buyer.token, `/me/orders/${old.orderId}/rating`, body(), "POST")).body.error, "RATING_WINDOW_CLOSED");
});
