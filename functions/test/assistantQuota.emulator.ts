import { after, test } from "node:test";
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { initializeApp, deleteApp } from "firebase-admin/app";
import { getFirestore, Timestamp } from "firebase-admin/firestore";
import { answerAssistant } from "../src/assistant/assistantService";
import { AssistantRequest } from "../src/assistant/assistantPolicy";

if (process.env.FIRESTORE_EMULATOR_HOST !== "127.0.0.1:8089") throw new Error("Requires isolated demo Firestore Emulator");
const app = initializeApp({projectId: "demo-chaski-hu15"}, "assistant-quota-test"), db = getFirestore(app);
const request = (): AssistantRequest => ({requestId: randomUUID(), body: "Recomienda algo", history: []});
const offer = {storeId: "local", productId: "producto", storeName: "Local ficticio", productName: "Plato ficticio", priceMinor: 2000};
let modelCalls = 0;
const sources = {
  catalog: async () => ({offers: [offer], stores: [{storeId: "local", name: "Local ficticio", distanceKm: 1}], partial: false}),
  recommend: async () => { modelCalls++; return {answer: "Una sugerencia.", offers: [offer], stores: []}; },
};
after(async () => { await db.terminate(); await deleteApp(app); });

test("replaying one send returns its saved answer without repeating the model; a changed body is refused", async () => {
  const r = request(), before = modelCalls, uid = `demo-${randomUUID()}`;
  const first = await answerAssistant(db, uid, r, "demo-chaski-hu15", "gemini-test", sources);
  assert.deepEqual(await answerAssistant(db, uid, r, "demo-chaski-hu15", "gemini-test", sources), first);
  assert.equal(modelCalls - before, 1);
  await assert.rejects(answerAssistant(db, uid, {...r, body: "Otro texto"}, "demo-chaski-hu15", "gemini-test", sources),
    (e: any) => e.code === "already-exists");
});

test("authenticated users have no former per-user or project daily caps; replies stay isolated by uid", async () => {
  const uid = `demo-${randomUUID()}`, before = modelCalls;
  const sameRequest = request();
  for (let i = 0; i < 51; i++) await answerAssistant(db, uid, i === 0 ? sameRequest : request(), "demo-chaski-hu15", "gemini-test", sources);
  await answerAssistant(db, `other-${randomUUID()}`, sameRequest, "demo-chaski-hu15", "gemini-test", sources);
  assert.equal(modelCalls - before, 52);
});

test("catalog uses the owned selected address, checks coverage and hours, and excludes private or inactive data", async () => {
  const { readAssistantCatalog } = await import("../src/assistant/assistantCatalog");
  const id = `demo-${randomUUID()}`, businessId = id, storeId = id, uid = id;
  const days = ["MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY"];
  const batch = db.batch();
  const version = new Timestamp(123456, 789123000);
  batch.set(db.doc(`users/${uid}/addresses/home`), {location: {lat: -12.05, lng: -77.03},
    addressText: "PRIVATE-ADDRESS", reference: "PRIVATE-REFERENCE", updatedAt: version});
  batch.set(db.doc(`users/${uid}/addresses/default`), {location: {lat: 40, lng: -74}, updatedAt: version});
  batch.set(db.doc(`users/${uid}/preferences/delivery`), {defaultAddressId: "default"});
  batch.set(db.doc(`business_requests/${businessId}`), {status: "APPROVED"});
  const store = {businessId, status: "ACTIVE", operationalStatus: "OPEN", name: "Local demo",
    latitude: -12.05, longitude: -77.03, deliveryRadiusKm: 5,
    operatingHours: days.map(dayOfWeek => ({dayOfWeek, enabled: true, openTime: "00:00", closeTime: "23:59"}))};
  batch.set(db.doc(`stores/${storeId}`), store);
  batch.set(db.doc(`stores/${id}-outside`), {...store, latitude: -12.25, deliveryRadiusKm: 1});
  batch.set(db.doc(`stores/${id}-closed`), {...store, operationalStatus: "CLOSED"});
  batch.set(db.doc(`stores/${id}-off-hours`), {...store, operatingHours: store.operatingHours.map(h => ({...h, enabled: false}))});
  batch.set(db.doc(`stores/${id}-invalid-hours`), {...store, operatingHours: []});
  batch.set(db.doc(`business_requests/${id}-suspended`), {status: "SUSPENDED"});
  batch.set(db.doc(`stores/${id}-suspended`), {...store, businessId: `${id}-suspended`});
  batch.set(db.doc(`categories/${id}-active`), {businessId, isActive: true});
  batch.set(db.doc(`categories/${id}-inactive`), {businessId, isActive: false});
  for (const kind of ["good", "inactive-product", "inactive-category", "other-business"]) {
    const productId = `${id}-${kind}`;
    batch.set(db.doc(`products/${productId}`), {businessId, isActive: kind !== "inactive-product", name: "Plato demo",
      categoryId: `${id}-${kind === "inactive-category" ? "inactive" : "active"}`});
    batch.set(db.doc(`store_product_configs/${storeId}_${productId}`), {businessId: kind === "other-business" ? "other" : businessId,
      storeId, productId, price: 20, availability: "AVAILABLE", updatedBy: "PRIVATE-EDITOR"});
  }
  await batch.commit();
  const now = new Date("2026-12-01T18:00:00Z"), selected = {addressId: "home", addressVersion: Math.floor(version.toMillis())};
  const catalog = await readAssistantCatalog(db, now, uid, selected);
  assert.deepEqual(catalog.offers.map(o => o.productId), [`${id}-good`]);
  assert.deepEqual(catalog.stores, [{storeId, name: "Local demo", distanceKm: 0}]);
  for (const privateField of ["PRIVATE-EDITOR", "PRIVATE-ADDRESS", "PRIVATE-REFERENCE", "latitude", "longitude"])
    assert.equal(JSON.stringify(catalog).includes(privateField), false);
  assert.deepEqual((await readAssistantCatalog(db, now, uid)).stores, []); // remote default is not the device selection
  await assert.rejects(readAssistantCatalog(db, now, `other-${uid}`, selected), (e: any) => e.details?.code === "ADDRESS_REQUIRED");
  await assert.rejects(readAssistantCatalog(db, now, uid, {...selected, addressVersion: 1}), (e: any) => e.details?.code === "ADDRESS_CHANGED");
});
