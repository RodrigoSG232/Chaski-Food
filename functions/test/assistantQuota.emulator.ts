import { after, test } from "node:test";
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { initializeApp, deleteApp } from "firebase-admin/app";
import { getFirestore } from "firebase-admin/firestore";
import { answerAssistant } from "../src/assistant/assistantService";
import { AssistantRequest } from "../src/assistant/assistantPolicy";

if (process.env.FIRESTORE_EMULATOR_HOST !== "127.0.0.1:8089") throw new Error("Requires isolated demo Firestore Emulator");
const app = initializeApp({projectId: "demo-chaski-hu15"}, "assistant-quota-test"), db = getFirestore(app);
const request = (): AssistantRequest => ({requestId: randomUUID(), body: "Recomienda algo", history: []});
const offer = {storeId: "local", productId: "producto", storeName: "Local ficticio", productName: "Plato ficticio", priceMinor: 2000};
let modelCalls = 0;
const sources = {
  catalog: async () => [offer],
  recommend: async () => { modelCalls++; return {answer: "Una sugerencia.", offers: [offer]}; },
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

test("catalog projection excludes inactive products, inactive categories and cross-business configurations", async () => {
  const { readAssistantCatalog } = await import("../src/assistant/assistantCatalog");
  const id = `demo-${randomUUID()}`, businessId = id, storeId = id;
  const days = ["MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY"];
  const batch = db.batch();
  batch.set(db.doc(`business_requests/${businessId}`), {status: "APPROVED"});
  batch.set(db.doc(`stores/${storeId}`), {businessId, status: "ACTIVE", operationalStatus: "OPEN", name: "Local demo",
    operatingHours: days.map(dayOfWeek => ({dayOfWeek, enabled: true, openTime: "00:00", closeTime: "23:59"}))});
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
  const catalog = await readAssistantCatalog(db, new Date("2026-12-01T18:00:00Z"));
  assert.deepEqual(catalog.map(o => o.productId), [`${id}-good`]);
  assert.equal(JSON.stringify(catalog).includes("PRIVATE-EDITOR"), false);
});
