/** Shared synthetic fixtures for the NEW_ORDER notification emulator tests (processor/local, http and notifier suites).
 * Only the demo-chaski-hu15 emulator project; fictional accounts, tokens and orders. */
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { initializeApp, deleteApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getFirestore, Timestamp } from "firebase-admin/firestore";
import { DeviceRegistry } from "../src/notifications/deviceRegistry";
import { NoticeSender, NewOrderNotice, SendResult } from "../src/notifications/fcmSender";
import { digest } from "../src/access/commercialAccessPolicy";
import { orderEventIdFor } from "../src/orders/orderService";
import { CommercialAccessService } from "../src/access/commercialAccessService";
import { CommercialIdentity } from "../src/auth/verifyBuyerToken";

export type Actor = CommercialIdentity & { token: string };

export class Sender implements NoticeSender {
  calls: { token: string; data: NewOrderNotice }[] = [];
  behavior: (token: string) => Promise<SendResult> = async () => "ACCEPTED";
  async send(token: string, data: NewOrderNotice) { this.calls.push({ token, data }); return this.behavior(token); }
}

export function notificationHarness(appName: string) {
  process.env.FIRESTORE_EMULATOR_HOST = "127.0.0.1:8089";
  process.env.FIREBASE_AUTH_EMULATOR_HOST = "127.0.0.1:9099";
  const project = "demo-chaski-hu15", app = initializeApp({ projectId: project }, appName), db = getFirestore(app), auth = getAuth(app);
  const access = new CommercialAccessService(db, auth), devices = new DeviceRegistry(db);
  const prefix = `notice-${Date.now()}`; let n = 0; let admin: Actor | undefined;

  async function login(uid: string): Promise<Actor> {
    const user = await auth.getUser(uid);
    const r = await fetch("http://127.0.0.1:9099/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=demo-key", {
      method: "POST", headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ email: user.email, password: "emulator-password", returnSecureToken: true }) });
    assert.equal(r.status, 200);
    return { uid, email: user.email!, emailVerified: user.emailVerified, admin: user.customClaims?.admin === true,
      token: (await r.json() as { idToken: string }).idToken };
  }
  async function actor(verified = true, isAdmin = false): Promise<Actor> {
    const uid = `${prefix}-${++n}`;
    await auth.createUser({ uid, email: `${uid}@example.test`, password: "emulator-password", emailVerified: verified });
    if (isAdmin) await auth.setCustomUserClaims(uid, { admin: true });
    return login(uid);
  }
  async function prepare(a: { email: string }, revision = 0) {
    return (await access.execute(requireAdmin(), { action: "PREPARE", operationId: `prepare-${++n}`, email: a.email, expectedRevision: revision })).revision;
  }
  function requireAdmin(): Actor { if (!admin) throw new Error("call setUp() in before()"); return admin; }
  async function fixture(verified = true) {
    const owner = await actor(), manager = await actor(verified), buyer = await actor();
    const store = `${owner.uid}-store`, other = `${owner.uid}-other`;
    await db.doc(`business_requests/${owner.uid}`).set({ ownerUid: owner.uid, status: "APPROVED", businessName: "Negocio ficticio" });
    for (const id of [store, other]) await db.doc(`stores/${id}`).set({ businessId: owner.uid, name: "Local ficticio", status: "ACTIVE", operationalStatus: "OPEN" });
    await prepare(owner); await prepare(buyer); await prepare(manager);
    const assignment = await access.execute(owner, { action: "ASSIGN", operationId: `assign-${++n}`, businessId: owner.uid,
      email: manager.email, expectedRevision: 1, storeIds: [store], fullName: "Responsable ficticio", phone: "000" });
    return { owner, manager, buyer, store, other, revision: assignment.revision };
  }
  type Fixture = Awaited<ReturnType<typeof fixture>>;
  async function seedOrder(store: string, businessId: string, id: string, createdAt = Timestamp.fromMillis(1800000000000)) {
    const data = { schemaVersion: 1, orderId: id, businessId, storeId: store, status: "PENDING_CONFIRMATION", createdAt, updatedAt: createdAt,
      buyerUid: "PRIVATE_BUYER", buyerSnapshot: { displayName: "PRIVATE_NAME", phone: "PRIVATE_PHONE" }, dropoffSnapshot: { addressText: "PRIVATE_ADDRESS" },
      pickupSnapshot: { addressText: "PRIVATE_PICKUP" }, intentId: randomUUID(), requestHash: "PRIVATE_HASH", quoteSnapshot: { quoteId: "PRIVATE_QUOTE" },
      items: [{ productId: "product", categoryId: "category", name: "Plato ficticio", quantity: 2, unitPriceMinor: 1000, lineTotalMinor: 2000 }],
      subtotalMinor: 2000, deliveryFeeMinor: 300, totalMinor: 2300, currency: "PEN", paymentMethod: "CASH_ON_DELIVERY" };
    await db.doc(`food_orders/${id}`).set(data); return data;
  }
  async function device(uid: string, id = randomUUID(), token = `fictional-${randomUUID()}`) {
    await devices.put(uid, id, { token, bindingVersion: 1, platform: "ANDROID" }); return { id, token, hash: digest(token) };
  }
  /** Seeds a PENDING NEW_ORDER event due at `now` (real clock by default). The caller decides who processes it:
   * the local suite has no Functions emulator, so only the processor with the injected clock touches it. */
  async function event(f: Fixture, now = Date.now()) {
    const id = digest(randomUUID()); await seedOrder(f.store, f.owner.uid, id);
    const eventId = orderEventIdFor(id);
    await db.doc(`order_events/${eventId}`).set({ schemaVersion: 1, type: "NEW_ORDER", orderId: id, businessId: f.owner.uid, storeId: f.store,
      status: "PENDING", attemptCount: 0, nextAttemptAt: Timestamp.fromMillis(now), createdAt: Timestamp.fromMillis(now) });
    return { id: eventId, ref: db.doc(`order_events/${eventId}`), order: db.doc(`food_orders/${id}`), now };
  }
  // D-C10: these scenarios test the security revocation (immediate loss of notifications), so it is urgent.
  async function revoke(f: Fixture) {
    await access.execute(f.owner, { action: "REVOKE", urgent: true, reason: "Revocacion de seguridad (prueba)", operationId: `revoke-${++n}`,
      businessId: f.owner.uid, email: f.manager.email, expectedRevision: f.revision });
  }
  async function setUp() { admin = await actor(true, true); await prepare(admin); }
  async function tearDown() { await db.terminate(); await deleteApp(app); }
  return { project, app, db, auth, devices, actor, fixture, device, event, revoke, setUp, tearDown, admin: requireAdmin };
}
