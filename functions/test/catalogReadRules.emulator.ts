import { before, after, test } from "node:test";
import assert from "node:assert/strict";
import { initializeApp, deleteApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getFirestore, Timestamp } from "firebase-admin/firestore";

// Matriz actor x estado de las reglas de lectura del catálogo (opción A, N1, N2).
// Solo usa Auth y Firestore del emulador con datos sintéticos; no llama a foodApi.
process.env.FIRESTORE_EMULATOR_HOST = "127.0.0.1:8089";
process.env.FIREBASE_AUTH_EMULATOR_HOST = "127.0.0.1:9099";
const project = "demo-chaski-hu15"; const prefix = `catalog-rules-${Date.now()}`;
const app = initializeApp({ projectId: project }, "catalog-read-rules-tests");
const db = getFirestore(app); const auth = getAuth(app);
const root = `projects/${project}/databases/(default)/documents/`;
const rest = `http://127.0.0.1:8089/v1/${root}`;
type Account = { uid: string; email: string; token: string };
type Filter = [field: string, op: "EQUAL" | "IN", value: unknown];
let sequence = 0;
let buyer: Account, ownerA: Account, ownerB: Account, ownerP: Account, managerA: Account, revoked: Account, managerB: Account, admin: Account;
const id = (name: string) => `${prefix}-${name}`;
const A = () => ownerA.uid; const B = () => ownerB.uid; const P = () => ownerP.uid;
const stores = { active: id("a-active"), paused: id("a-paused"), inactive: id("a-inactive"), suspended: id("a-suspended"),
  bInactive: id("b-inactive"), bActiveLegacy: id("b-active-legacy"), pActive: id("p-active") };
const items = { aProduct: id("a-product"), aInactiveProduct: id("a-product-off"), aCategory: id("a-category"), aInactiveCategory: id("a-category-off"),
  bProduct: id("b-product"), bCategory: id("b-category"), pProduct: id("p-product") };

async function account(claims = {}): Promise<Account> {
  const uid = `${prefix}-${++sequence}`; const email = `${uid}@example.test`;
  await auth.createUser({ uid, email, emailVerified: true, password: "emulator-password" }); await auth.setCustomUserClaims(uid, claims);
  const r = await fetch("http://127.0.0.1:9099/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=demo-key", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ email, password: "emulator-password", returnSecureToken: true }) });
  assert.equal(r.status, 200); return { uid, email, token: (await r.json() as { idToken: string }).idToken };
}
function value(v: any): any {
  if (v === null) return { nullValue: null }; if (typeof v === "boolean") return { booleanValue: v };
  if (typeof v === "number") return Number.isInteger(v) ? { integerValue: String(v) } : { doubleValue: v };
  if (Array.isArray(v)) return { arrayValue: { values: v.map(value) } };
  if (typeof v === "object") return { mapValue: { fields: fields(v) } }; return { stringValue: v };
}
function fields(data: any): any { return Object.fromEntries(Object.entries(data).map(([k, v]) => [k, value(v)])); }
async function read(actor: Account, path: string) { return (await fetch(rest + path, { headers: { Authorization: `Bearer ${actor.token}` } })).status; }
async function query(actor: Account, collectionId: string, filters: Filter[]) {
  const where = { compositeFilter: { op: "AND", filters: filters.map(([field, op, v]) => ({ fieldFilter: { field: { fieldPath: field }, op,
    value: field === "__name__" ? { arrayValue: { values: (v as string[]).map(doc => ({ referenceValue: `${root}${collectionId}/${doc}` })) } } : value(v) } })) } };
  const r = await fetch(`http://127.0.0.1:8089/v1/${root.slice(0, -1)}:runQuery`, { method: "POST", headers: { Authorization: `Bearer ${actor.token}`, "Content-Type": "application/json" }, body: JSON.stringify({ structuredQuery: { from: [{ collectionId }], where } }) });
  return r.status;
}
async function commit(actor: Account, write: object) {
  const r = await fetch(`http://127.0.0.1:8089/v1/${root}`.replace(/documents\/$/, "documents:commit"), { method: "POST", headers: { Authorization: `Bearer ${actor.token}`, "Content-Type": "application/json" }, body: JSON.stringify({ writes: [write] }) });
  return r.status;
}
async function commitAll(actor: Account, writes: object[]) {
  const r = await fetch(`http://127.0.0.1:8089/v1/${root}`.replace(/documents\/$/, "documents:commit"), { method: "POST", headers: { Authorization: `Bearer ${actor.token}`, "Content-Type": "application/json" }, body: JSON.stringify({ writes }) });
  return r.status;
}
const requestTime = [{ fieldPath: "updatedAt", setToServerValue: "REQUEST_TIME" }];
// N1 opción B: escritura del registro privado del último editor (acompaña a la de la configuración).
function editorWrite(configId: string, data: object) {
  return { update: { name: `${root}store_product_config_editors/${configId}`, fields: fields({ configId, ...data }) }, updateTransforms: requestTime };
}
async function bindManager(manager: Account, businessId: string, storeIds: string[], state = "VERIFIED") {
  const emailKey = `email_${manager.email.replace(/[^a-z0-9]/g, "_")}`;
  await db.doc(`commercial_access_index/uid_${manager.uid}`).set({ kind: "UID", authEmail: manager.email, emailKey });
  await db.doc(`commercial_access_index/${emailKey}`).set({ kind: "EMAIL", boundUid: manager.uid });
  await db.doc(`store_managers/${businessId}_${manager.email}`).set({ businessId, email: manager.email, bindingState: state,
    boundUid: state === "VERIFIED" ? manager.uid : "", assignedStoreIds: storeIds });
}
const config = (storeId: string, businessId: string, productId: string) => ({ businessId, storeId, productId, price: 12, availability: "AVAILABLE",
  updatedAt: Timestamp.now() });

before(async () => {
  [buyer, ownerA, ownerB, ownerP, managerA, revoked, managerB] = [await account(), await account(), await account(), await account(), await account(), await account(), await account()];
  admin = await account({ admin: true });
  const business = (owner: Account, status: string) => db.doc(`business_requests/${owner.uid}`).set({ ownerUid: owner.uid, status, businessName: "Ficticio", ruc: "12345678901" });
  await Promise.all([business(ownerA, "APPROVED"), business(ownerB, "SUSPENDED"), business(ownerP, "PENDING_REVIEW")]);
  const store = (storeId: string, businessId: string, status: string, operationalStatus = "OPEN") =>
    db.doc(`stores/${storeId}`).set({ businessId, status, operationalStatus, imageUrl: "", name: "Local ficticio" });
  await Promise.all([store(stores.active, A(), "ACTIVE"), store(stores.paused, A(), "ACTIVE", "PAUSED"), store(stores.inactive, A(), "INACTIVE"),
    store(stores.suspended, A(), "SUSPENDED"), store(stores.bInactive, B(), "INACTIVE"), store(stores.bActiveLegacy, B(), "ACTIVE"), store(stores.pActive, P(), "ACTIVE")]);
  await Promise.all([
    db.doc(`categories/${items.aCategory}`).set({ businessId: A(), name: "Cat", isActive: true }),
    db.doc(`categories/${items.aInactiveCategory}`).set({ businessId: A(), name: "Cat off", isActive: false }),
    db.doc(`categories/${items.bCategory}`).set({ businessId: B(), name: "Cat B", isActive: true }),
    db.doc(`products/${items.aProduct}`).set({ businessId: A(), categoryId: items.aCategory, price: 10, prepTimeMinutes: 5, imageUrl: "", isActive: true }),
    db.doc(`products/${items.aInactiveProduct}`).set({ businessId: A(), categoryId: items.aCategory, price: 10, prepTimeMinutes: 5, imageUrl: "", isActive: false }),
    db.doc(`products/${items.bProduct}`).set({ businessId: B(), categoryId: items.bCategory, price: 10, prepTimeMinutes: 5, imageUrl: "", isActive: true }),
    db.doc(`products/${items.pProduct}`).set({ businessId: P(), categoryId: "x", price: 10, prepTimeMinutes: 5, imageUrl: "", isActive: true }),
  ]);
  for (const [storeId, businessId, productId] of [[stores.active, A(), items.aProduct], [stores.paused, A(), items.aProduct], [stores.inactive, A(), items.aProduct],
    [stores.suspended, A(), items.aProduct], [stores.bInactive, B(), items.bProduct], [stores.bActiveLegacy, B(), items.bProduct], [stores.pActive, P(), items.pProduct]] as const) {
    await db.doc(`store_product_configs/${storeId}_${productId}`).set(config(storeId, businessId, productId));
  }
  await bindManager(managerA, A(), [stores.active, stores.paused, stores.inactive]);
  await bindManager(revoked, A(), [stores.active, stores.paused, stores.inactive], "REVOKED");
  await bindManager(managerB, B(), [stores.bInactive, stores.bActiveLegacy]);
});
after(async () => { await db.terminate(); await deleteApp(app); });

function expectAll(actual: Record<string, number>, expected: Record<string, number>) { assert.deepEqual(actual, expected); }

test("stores: get directo por actor y estado (cierre por horario o pausa sigue público)", async () => {
  const s = stores; const get = async (actor: Account, storeId: string) => read(actor, `stores/${storeId}`);
  expectAll({ active: await get(buyer, s.active), paused: await get(buyer, s.paused), inactive: await get(buyer, s.inactive), suspended: await get(buyer, s.suspended) },
    { active: 200, paused: 200, inactive: 403, suspended: 403 });
  expectAll({ inactive: await get(ownerA, s.inactive), suspended: await get(ownerA, s.suspended), foreign: await get(ownerB, s.inactive) },
    { inactive: 200, suspended: 200, foreign: 403 });
  expectAll({ assigned: await get(managerA, s.inactive), unassigned: await get(managerA, s.suspended), revoked: await get(revoked, s.inactive) },
    { assigned: 200, unassigned: 403, revoked: 403 });
  expectAll({ inactive: await get(admin, s.inactive), suspended: await get(admin, s.suspended), b: await get(admin, s.bInactive) },
    { inactive: 200, suspended: 200, b: 200 });
  // N2: negocio suspendido -> el propietario lee, el responsable no.
  expectAll({ owner: await get(ownerB, s.bInactive), manager: await get(managerB, s.bInactive), buyer: await get(buyer, s.bInactive) },
    { owner: 200, manager: 403, buyer: 403 });
  // Limitación documentada: un local ACTIVE de negocio no APPROVED (estado inconsistente) sigue siendo público.
  expectAll({ legacy: await get(buyer, s.bActiveLegacy), pending: await get(buyer, s.pActive) }, { legacy: 200, pending: 200 });
});

test("stores: consultas reales de Android (Discover, propietario y responsable)", async () => {
  assert.equal(await query(buyer, "stores", [["status", "EQUAL", "ACTIVE"]]), 200, "Discover");
  assert.equal(await query(ownerA, "stores", [["businessId", "EQUAL", A()]]), 200, "propietario por negocio");
  assert.equal(await query(ownerB, "stores", [["businessId", "EQUAL", B()]]), 200, "propietario de negocio suspendido");
  assert.equal(await query(buyer, "stores", [["businessId", "EQUAL", A()]]), 403, "comprador no lista locales no públicos");
  assert.equal(await query(ownerB, "stores", [["businessId", "EQUAL", A()]]), 403, "propietario ajeno");
  const assigned = [stores.active, stores.paused, stores.inactive];
  assert.equal(await query(managerA, "stores", [["businessId", "EQUAL", A()], ["__name__", "IN", assigned]]), 200, "responsable: consulta nueva");
  assert.equal(await query(managerA, "stores", [["__name__", "IN", assigned]]), 200, "responsable: consulta del APK 1.1.1-e6 (sin businessId) sigue siendo compatible");
  assert.equal(await query(managerA, "stores", [["businessId", "EQUAL", A()], ["__name__", "IN", [stores.suspended]]]), 403, "local no asignado");
  assert.equal(await query(revoked, "stores", [["businessId", "EQUAL", A()], ["__name__", "IN", assigned]]), 403, "responsable revocado");
  assert.equal(await query(managerB, "stores", [["businessId", "EQUAL", B()], ["__name__", "IN", [stores.bInactive]]]), 403, "N2 responsable con negocio suspendido");
  assert.equal(await query(admin, "stores", [["businessId", "EQUAL", B()]]), 200, "admin");
});

test("categories y products: público solo con negocio APPROVED; isActive no restringe lectura", async () => {
  for (const collection of ["products", "categories"] as const) {
    const a = collection === "products" ? items.aProduct : items.aCategory;
    const aOff = collection === "products" ? items.aInactiveProduct : items.aInactiveCategory;
    const b = collection === "products" ? items.bProduct : items.bCategory;
    expectAll({ a: await read(buyer, `${collection}/${a}`), aOff: await read(buyer, `${collection}/${aOff}`), b: await read(buyer, `${collection}/${b}`),
      ownerB: await read(ownerB, `${collection}/${b}`), managerB: await read(managerB, `${collection}/${b}`), admin: await read(admin, `${collection}/${b}`),
      ownerAonB: await read(ownerA, `${collection}/${b}`) },
    { a: 200, aOff: 200, b: 403, ownerB: 200, managerB: 403, admin: 200, ownerAonB: 403 }, );
    expectAll({ buyerA: await query(buyer, collection, [["businessId", "EQUAL", A()]]), managerA: await query(managerA, collection, [["businessId", "EQUAL", A()]]),
      buyerB: await query(buyer, collection, [["businessId", "EQUAL", B()]]), ownerB: await query(ownerB, collection, [["businessId", "EQUAL", B()]]),
      managerB: await query(managerB, collection, [["businessId", "EQUAL", B()]]), buyerP: await query(buyer, collection, [["businessId", "EQUAL", P()]]) },
    { buyerA: 200, managerA: 200, buyerB: 403, ownerB: 200, managerB: 403, buyerP: 403 });
  }
  assert.equal(await read(buyer, `products/${items.pProduct}`), 403, "local ACTIVE de negocio pendiente no expone su catálogo");
});

test("store_product_configs: get directo y consulta por storeId", async () => {
  const cfg = (storeId: string, productId = items.aProduct) => `store_product_configs/${storeId}_${productId}`;
  expectAll({ active: await read(buyer, cfg(stores.active)), paused: await read(buyer, cfg(stores.paused)), inactive: await read(buyer, cfg(stores.inactive)),
    suspended: await read(buyer, cfg(stores.suspended)), bLegacy: await read(buyer, cfg(stores.bActiveLegacy, items.bProduct)),
    pending: await read(buyer, cfg(stores.pActive, items.pProduct)) },
  { active: 200, paused: 200, inactive: 403, suspended: 403, bLegacy: 403, pending: 403 });
  expectAll({ ownerA: await read(ownerA, cfg(stores.inactive)), managerA: await read(managerA, cfg(stores.inactive)), revoked: await read(revoked, cfg(stores.inactive)),
    unassigned: await read(managerA, cfg(stores.suspended)), ownerB: await read(ownerB, cfg(stores.bInactive, items.bProduct)),
    managerB: await read(managerB, cfg(stores.bInactive, items.bProduct)), admin: await read(admin, cfg(stores.bInactive, items.bProduct)) },
  { ownerA: 200, managerA: 200, revoked: 403, unassigned: 403, ownerB: 200, managerB: 403, admin: 200 });
  expectAll({ buyerActive: await query(buyer, "store_product_configs", [["storeId", "EQUAL", stores.active]]),
    buyerInactive: await query(buyer, "store_product_configs", [["storeId", "EQUAL", stores.inactive]]),
    ownerInactive: await query(ownerA, "store_product_configs", [["storeId", "EQUAL", stores.inactive]]),
    managerInactive: await query(managerA, "store_product_configs", [["storeId", "EQUAL", stores.inactive]]),
    managerB: await query(managerB, "store_product_configs", [["storeId", "EQUAL", stores.bInactive]]),
    ownerB: await query(ownerB, "store_product_configs", [["storeId", "EQUAL", stores.bInactive]]) },
  { buyerActive: 200, buyerInactive: 403, ownerInactive: 200, managerInactive: 200, managerB: 403, ownerB: 200 });
});

test("N1: ninguna escritura conserva updatedBy; un documento legado solo puede retirarlo", async () => {
  const productId = id("n1-product");
  await db.doc(`products/${productId}`).set({ businessId: A(), categoryId: items.aCategory, price: 10, prepTimeMinutes: 5, imageUrl: "", isActive: true });
  const path = `store_product_configs/${stores.active}_${productId}`; const name = `${root}${path}`;
  const base = { businessId: A(), storeId: stores.active, productId, price: 12, availability: "AVAILABLE", showInPromotions: false };
  const stamp = [{ fieldPath: "updatedAt", setToServerValue: "REQUEST_TIME" }];
  expectAll({
    createWithOwnUid: await commit(managerA, { update: { name, fields: fields({ ...base, updatedBy: managerA.uid }) }, updateTransforms: stamp, currentDocument: { exists: false } }),
    createWithForeignUid: await commit(managerA, { update: { name, fields: fields({ ...base, updatedBy: ownerA.uid }) }, updateTransforms: stamp, currentDocument: { exists: false } }),
    create: await commitAll(managerA, [{ update: { name, fields: fields(base) }, updateTransforms: stamp, currentDocument: { exists: false } },
      editorWrite(`${stores.active}_${productId}`, { storeId: stores.active, businessId: A(), lastEditorUid: managerA.uid })]),
    updateAddsOwnUid: await commit(managerA, { update: { name, fields: fields({ ...base, updatedBy: managerA.uid }) }, updateTransforms: stamp }),
  }, { createWithOwnUid: 403, createWithForeignUid: 403, create: 200, updateAddsOwnUid: 403 });
  // Documento legado (escrito antes de N1, simulado con Admin SDK).
  await db.doc(path).update({ updatedBy: ownerA.uid });
  expectAll({
    keepsLegacy: await commit(ownerA, { update: { name, fields: fields({ ...base, price: 13 }) }, updateMask: { fieldPaths: ["price"] }, updateTransforms: stamp }),
    replacesLegacy: await commit(ownerA, { update: { name, fields: fields({ ...base, price: 13, updatedBy: ownerA.uid }) }, updateMask: { fieldPaths: ["price", "updatedBy"] }, updateTransforms: stamp }),
    buyerRemoves: await commit(buyer, { update: { name, fields: fields({ ...base, price: 13 }) }, updateMask: { fieldPaths: ["price", "updatedBy"] }, updateTransforms: stamp }),
    removesLegacy: await commitAll(ownerA, [{ update: { name, fields: fields({ ...base, price: 13 }) }, updateMask: { fieldPaths: ["price", "updatedBy"] }, updateTransforms: stamp },
      editorWrite(`${stores.active}_${productId}`, { storeId: stores.active, businessId: A(), lastEditorUid: ownerA.uid })]),
  }, { keepsLegacy: 403, replacesLegacy: 403, buyerRemoves: 403, removesLegacy: 200 });
  const migrated = await db.doc(path).get();
  assert.equal(migrated.get("updatedBy"), undefined); assert.equal(migrated.get("price"), 13);
  assert.equal(await read(buyer, path), 200);
});

test("N1-B: configuración y registro privado del editor se escriben juntos y de forma atómica", async () => {
  const productId = id("n1b-product");
  await db.doc(`products/${productId}`).set({ businessId: A(), categoryId: items.aCategory, price: 10, prepTimeMinutes: 5, imageUrl: "", isActive: true });
  const configId = `${stores.active}_${productId}`; const configPath = `store_product_configs/${configId}`; const editorPath = `store_product_config_editors/${configId}`;
  const base = { businessId: A(), storeId: stores.active, productId, price: 12, availability: "AVAILABLE", showInPromotions: false };
  const configWrite = (data: object = base) => ({ update: { name: `${root}${configPath}`, fields: fields(data) }, updateTransforms: requestTime });
  const editor = (actor: Account, extra: object = {}) => editorWrite(configId, { storeId: stores.active, businessId: A(), lastEditorUid: actor.uid, ...extra });
  const both = (actor: Account, data: object = base, extra: object = {}) => commitAll(actor, [configWrite(data), editor(actor, extra)]);

  expectAll({
    configOnlyCreate: await commitAll(ownerA, [configWrite()]),
    editorOnlyCreate: await commitAll(ownerA, [editor(ownerA)]),
    ownerCreate: await both(ownerA),
  }, { configOnlyCreate: 403, editorOnlyCreate: 403, ownerCreate: 200 });
  const created = (await db.doc(editorPath).get()).data()!;
  assert.equal(created.lastEditorUid, A()); assert.ok(created.updatedAt.isEqual((await db.doc(configPath).get()).get("updatedAt")), "misma request.time");

  expectAll({
    managerUpdate: await both(managerA, { ...base, price: 14 }),
    // Reutilizar el registro anterior (ya existe y es de managerA) sin reescribirlo: request.time no coincide.
    reuseStaleEditor: await commitAll(managerA, [configWrite({ ...base, price: 15 })]),
    editorOnlyUpdate: await commitAll(managerA, [editor(managerA)]),
    forgedUid: await commitAll(managerA, [configWrite({ ...base, price: 15 }), editor(managerA, { lastEditorUid: ownerA.uid })]),
    wrongStore: await commitAll(managerA, [configWrite({ ...base, price: 15 }), editor(managerA, { storeId: stores.paused })]),
    wrongBusiness: await commitAll(ownerA, [configWrite({ ...base, price: 15 }), editor(ownerA, { businessId: B() })]),
    extraKey: await commitAll(ownerA, [configWrite({ ...base, price: 15 }), editor(ownerA, { history: [] })]),
    revokedManager: await both(revoked, { ...base, price: 15 }),
    foreignOwner: await both(ownerB, { ...base, price: 15 }),
    buyerWrite: await both(buyer, { ...base, price: 15 }),
  }, { managerUpdate: 200, reuseStaleEditor: 403, editorOnlyUpdate: 403, forgedUid: 403, wrongStore: 403, wrongBusiness: 403,
    extraKey: 403, revokedManager: 403, foreignOwner: 403, buyerWrite: 403 });
  assert.equal((await db.doc(configPath).get()).get("price"), 14, "ninguna escritura rechazada se aplicó a medias");
  assert.equal((await db.doc(editorPath).get()).get("lastEditorUid"), managerA.uid);

  // Lectura del privado: solo propietario del negocio y admin; borrado prohibido a cualquier cliente.
  expectAll({ owner: await read(ownerA, editorPath), admin: await read(admin, editorPath), manager: await read(managerA, editorPath),
    buyer: await read(buyer, editorPath), foreignOwner: await read(ownerB, editorPath),
    buyerQuery: await query(buyer, "store_product_config_editors", [["storeId", "EQUAL", stores.active]]),
    ownerQuery: await query(ownerA, "store_product_config_editors", [["businessId", "EQUAL", A()]]) },
  { owner: 200, admin: 200, manager: 403, buyer: 403, foreignOwner: 403, buyerQuery: 403, ownerQuery: 200 });
  for (const actor of [ownerA, admin, managerA]) {
    assert.equal(await commitAll(actor, [{ delete: `${root}${editorPath}` }]), 403, "sin delete del privado");
  }
  assert.equal((await db.doc(editorPath).get()).exists, true);
});

test("HU10: esquema de categorias (saveCategory/toggleCategoryStatus)", async () => {
  const path = (n: string) => `categories/${id(`cat-schema-${n}`)}`;
  const put = (actor: Account, p: string, data: object, mask?: string[]) =>
    commit(actor, { update: { name: `${root}${p}`, fields: fields(data) }, ...(mask ? { updateMask: { fieldPaths: mask } } : {}) });
  const valid = { businessId: A(), name: "Entradas", displayOrder: 0, isActive: true };
  expectAll({
    valid: await put(ownerA, path("ok"), valid),
    blankName: await put(ownerA, path("blank"), { ...valid, name: "   " }),
    extraKey: await put(ownerA, path("extra"), { ...valid, ownerUid: A() }),
    missingOrder: await put(ownerA, path("missing"), { businessId: A(), name: "X", isActive: true }),
    decimalOrder: await put(ownerA, path("decimal"), { ...valid, displayOrder: 1.5 }),
    textActive: await put(ownerA, path("text"), { ...valid, isActive: "true" }),
    suspendedOwner: await put(ownerB, path("b"), { ...valid, businessId: B() }),
    manager: await put(managerA, path("manager"), valid),
  }, { valid: 200, blankName: 403, extraKey: 403, missingOrder: 403, decimalOrder: 403, textActive: 403, suspendedOwner: 403, manager: 403 });
  // Documento sembrado con Admin SDK con claves extra: el dueño puede alternarlo o reemplazarlo con el esquema.
  await db.doc(path("seeded")).set({ ...valid, seedNamespace: "marketplace-demo", seedVersion: 1, environment: "DEMO", createdAt: Timestamp.now() });
  expectAll({
    toggle: await put(ownerA, path("seeded"), { isActive: false }, ["isActive"]),
    toggleText: await put(ownerA, path("seeded"), { isActive: "no" }, ["isActive"]),
    renameKeepingSeed: await put(ownerA, path("seeded"), { name: "Otra" }, ["name"]),
    replace: await put(ownerA, path("seeded"), { ...valid, name: "Reemplazada" }),
    moveBusiness: await put(ownerA, path("ok"), { ...valid, businessId: B() }),
  }, { toggle: 200, toggleText: 403, renameKeepingSeed: 403, replace: 200, moveBusiness: 403 });
});

test("HU10: esquema de productos (saveProduct/toggleProductStatus) y relacion negocio-categoria", async () => {
  const path = (n: string) => `products/${id(`prod-schema-${n}`)}`;
  const put = (actor: Account, p: string, data: object, mask?: string[]) =>
    commit(actor, { update: { name: `${root}${p}`, fields: fields(data) }, ...(mask ? { updateMask: { fieldPaths: mask } } : {}) });
  const valid = { businessId: A(), categoryId: items.aCategory, categoryName: "Cat", name: "Ceviche", description: "", price: 18.5,
    imageUrl: "", prepTimeMinutes: 20, isActive: true, createdAt: 1_700_000_000_000 };
  const without = (key: string) => Object.fromEntries(Object.entries(valid).filter(([k]) => k !== key));
  expectAll({
    valid: await put(ownerA, path("ok"), valid),
    minPrep: await put(ownerA, path("min"), { ...valid, prepTimeMinutes: 1 }),
    maxPrep: await put(ownerA, path("max"), { ...valid, prepTimeMinutes: 1440 }),
    zeroPrep: await put(ownerA, path("zero"), { ...valid, prepTimeMinutes: 0 }),
    overPrep: await put(ownerA, path("over"), { ...valid, prepTimeMinutes: 1441 }),
    decimalPrep: await put(ownerA, path("dec"), { ...valid, prepTimeMinutes: 12.5 }),
    textPrep: await put(ownerA, path("txt"), { ...valid, prepTimeMinutes: "20" }),
    zeroPrice: await put(ownerA, path("price0"), { ...valid, price: 0 }),
    textPrice: await put(ownerA, path("priceTxt"), { ...valid, price: "18" }),
    httpImage: await put(ownerA, path("http"), { ...valid, imageUrl: "http://example.test/a.jpg" }),
    blankName: await put(ownerA, path("blank"), { ...valid, name: " " }),
    noDescription: await put(ownerA, path("nodesc"), without("description")),
    noCreatedAt: await put(ownerA, path("nocreated"), without("createdAt")),
    extraKey: await put(ownerA, path("extra"), { ...valid, rating: 5 }),
    foreignCategory: await put(ownerA, path("foreign"), { ...valid, categoryId: items.bCategory }),
    missingCategory: await put(ownerA, path("missingcat"), { ...valid, categoryId: id("no-category") }),
    suspendedOwner: await put(ownerB, path("b"), { ...valid, businessId: B(), categoryId: items.bCategory }),
    pendingOwner: await put(ownerP, path("p"), { ...valid, businessId: P() }),
  }, { valid: 200, minPrep: 200, maxPrep: 200, zeroPrep: 403, overPrep: 403, decimalPrep: 403, textPrep: 403, zeroPrice: 403, textPrice: 403,
    httpImage: 403, blankName: 403, noDescription: 403, noCreatedAt: 403, extraKey: 403, foreignCategory: 403, missingCategory: 403,
    suspendedOwner: 403, pendingOwner: 403 });
  // Productos sembrados (marketplace/lab) con claves extra: alternar isActive o reemplazar con el esquema completo.
  await db.doc(path("seeded")).set({ ...valid, displayOrder: 1, labScenario: true, updatedAt: Timestamp.now() });
  expectAll({
    toggle: await put(ownerA, path("seeded"), { isActive: false }, ["isActive"]),
    toggleText: await put(ownerA, path("seeded"), { isActive: 1 }, ["isActive"]),
    partialPrep: await put(ownerA, path("seeded"), { prepTimeMinutes: 2000 }, ["prepTimeMinutes"]),
    replace: await put(ownerA, path("seeded"), { ...valid, prepTimeMinutes: 45 }),
    updatePrepOutOfRange: await put(ownerA, path("ok"), { ...valid, prepTimeMinutes: 0 }),
    moveBusiness: await put(ownerA, path("ok"), { ...valid, businessId: B(), categoryId: items.bCategory }),
    otherOwner: await put(ownerB, path("ok"), { isActive: false }, ["isActive"]),
  }, { toggle: 200, toggleText: 403, partialPrep: 403, replace: 200, updatePrepOutOfRange: 403, moveBusiness: 403, otherOwner: 403 });
});

test("invariante de suspension: negocio suspendido no crea ni activa locales; admin no reactiva local sin negocio APPROVED", async () => {
  const create = (actor: Account, storeId: string, data: object) =>
    commit(actor, { update: { name: `${root}stores/${storeId}`, fields: fields(data) }, currentDocument: { exists: false } });
  const store = { businessId: B(), name: "Local", status: "ACTIVE", operationalStatus: "OPEN", imageUrl: "" };
  expectAll({
    suspendedCreatesActive: await create(ownerB, id("b-new"), store),
    suspendedCreatesInactive: await create(ownerB, id("b-new2"), { ...store, status: "INACTIVE" }),
    suspendedActivates: await commit(ownerB, { update: { name: `${root}stores/${stores.bInactive}`, fields: fields({ status: "ACTIVE" }) }, updateMask: { fieldPaths: ["status"] } }),
    managerOperatesSuspended: await commit(managerB, { update: { name: `${root}stores/${stores.bActiveLegacy}`, fields: fields({ operationalStatus: "PAUSED" }) }, updateMask: { fieldPaths: ["operationalStatus"] } }),
    approvedCreatesSuspended: await create(ownerA, id("a-new"), { ...store, businessId: A(), status: "SUSPENDED" }),
  }, { suspendedCreatesActive: 403, suspendedCreatesInactive: 403, suspendedActivates: 403, managerOperatesSuspended: 403, approvedCreatesSuspended: 403 });
  const auditId = id("reactivate-audit");
  const writes = [{ update: { name: `${root}stores/${stores.bInactive}`, fields: fields({ status: "ACTIVE", lastAuditId: auditId }) },
    updateMask: { fieldPaths: ["status", "lastAuditId"] }, updateTransforms: [{ fieldPath: "updatedAt", setToServerValue: "REQUEST_TIME" }] },
  { update: { name: `${root}audit_logs/${auditId}`, fields: fields({ adminUid: admin.uid, targetStoreId: stores.bInactive, targetBusinessId: B(),
    previousStatus: "INACTIVE", newStatus: "ACTIVE" }) }, updateTransforms: [{ fieldPath: "timestamp", setToServerValue: "REQUEST_TIME" }] }];
  const r = await fetch(`http://127.0.0.1:8089/v1/${root.slice(0, -1)}:commit`, { method: "POST", headers: { Authorization: `Bearer ${admin.token}`, "Content-Type": "application/json" }, body: JSON.stringify({ writes }) });
  assert.equal(r.status, 403, "admin no activa un local de negocio suspendido");
});

test("CA34-10: claim admin sin correo verificado no concede lectura administrativa", async () => {
  const uid = `${prefix}-unverified-admin`; const email = `${uid}@example.test`;
  await auth.createUser({ uid, email, emailVerified: false, password: "emulator-password" }); await auth.setCustomUserClaims(uid, { admin: true });
  const r = await fetch("http://127.0.0.1:9099/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=demo-key", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ email, password: "emulator-password", returnSecureToken: true }) });
  const unverified: Account = { uid, email, token: (await r.json() as { idToken: string }).idToken };
  expectAll({ store: await read(unverified, `stores/${stores.inactive}`), business: await read(unverified, `business_requests/${A()}`), verified: await read(admin, `business_requests/${A()}`) },
    { store: 403, business: 403, verified: 200 });
});

test("observations de una decision administrativa debe ser texto no vacio tras trim", async () => {
  const candidate = await account();
  await db.doc(`business_requests/${candidate.uid}`).set({ ownerUid: candidate.uid, status: "PENDING_REVIEW", businessName: "Ficticio", ruc: "12345678901",
    legalAddress: "Lima", phone: "0", email: "contact@example.test", observations: null, suspensionReason: null, reviewedBy: null, reviewedAt: null });
  const base = (await db.doc(`business_requests/${candidate.uid}`).get()).data()!;
  const decide = async (observations: unknown) => {
    const auditId = `${prefix}-obs-${++sequence}`;
    const writes = [{ update: { name: `${root}business_requests/${candidate.uid}`, fields: fields({ ...base, status: "OBSERVED", observations, reviewedBy: admin.email, lastAuditId: auditId }) },
      updateTransforms: ["reviewedAt", "updatedAt"].map(fieldPath => ({ fieldPath, setToServerValue: "REQUEST_TIME" })) },
    { update: { name: `${root}audit_logs/${auditId}`, fields: fields({ adminUid: admin.uid, adminEmail: admin.email, targetBusinessId: candidate.uid, previousStatus: "PENDING_REVIEW", newStatus: "OBSERVED" }) },
      updateTransforms: [{ fieldPath: "timestamp", setToServerValue: "REQUEST_TIME" }] }];
    return (await fetch(`http://127.0.0.1:8089/v1/${root.slice(0, -1)}:commit`, { method: "POST", headers: { Authorization: `Bearer ${admin.token}`, "Content-Type": "application/json" }, body: JSON.stringify({ writes }) })).status;
  };
  expectAll({ spaces: await decide("   "), list: await decide(["falta RUC"]), text: await decide("Falta el RUC") }, { spaces: 403, list: 403, text: 200 });
});

test("HU03: el dueño actualiza, valida o quita su teléfono; otro uid denegado", async () => {
  const path = `users/${buyer.uid}`;
  await db.doc(path).set({ uid: buyer.uid, email: buyer.email, displayName: "Comprador", createdAt: Timestamp.now(), updatedAt: Timestamp.now() });
  const name = `${root}${path}`; const stamp = [{ fieldPath: "updatedAt", setToServerValue: "REQUEST_TIME" }];
  const patch = (actor: Account, data: object, mask: string[]) => commit(actor, { update: { name, fields: fields(data) }, updateMask: { fieldPaths: mask }, updateTransforms: stamp });
  expectAll({
    valid: await patch(buyer, { displayName: "Comprador", phone: "+51987654321" }, ["displayName", "phone"]),
    invalid: await patch(buyer, { displayName: "Comprador", phone: "987654321" }, ["displayName", "phone"]),
    landline: await patch(buyer, { displayName: "Comprador", phone: "+5114567890" }, ["displayName", "phone"]),
    other: await patch(ownerA, { displayName: "Intruso", phone: "+51987654321" }, ["displayName", "phone"]),
    removed: await patch(buyer, { displayName: "Comprador" }, ["displayName", "phone"]),
    email: await patch(buyer, { displayName: "Comprador", email: "x@example.test" }, ["displayName", "email"]),
  }, { valid: 200, invalid: 403, landline: 403, other: 403, removed: 200, email: 403 });
  assert.equal((await db.doc(path).get()).get("phone"), undefined);
});
