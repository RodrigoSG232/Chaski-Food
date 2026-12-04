/** F5 (relleno del contador, storage.rules) y F6 (cola/detalle de conflictos). Suite local: foodApi en proceso. */
import { after, before, test } from "node:test";
import assert from "node:assert/strict";
import path from "node:path";
import os from "node:os";
import { initializeApp, deleteApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getFirestore, FieldValue } from "firebase-admin/firestore";
import { connectedHttp } from "./connectedHandler.fixture";
import { digest } from "../src/access/commercialAccessPolicy";

process.env.FIRESTORE_EMULATOR_HOST = "127.0.0.1:8089";
process.env.FIREBASE_AUTH_EMULATOR_HOST = "127.0.0.1:9099";
// eslint-disable-next-line @typescript-eslint/no-var-requires
const backfill = require(path.join(__dirname, "..", "..", "test", "maintenance", "backfillVerifiedManagerAssignments.cjs"));
const project = "demo-chaski-hu15"; const prefix = `f56${Date.now()}`;
const app = initializeApp({ projectId: project, storageBucket: `${project}.appspot.com` }, "f5-f6-tests");
const db = getFirestore(app); const auth = getAuth(app); const http = connectedHttp(app);
type Account = { uid: string; email: string; token: string };
let n = 0; let admin: Account; let owner: Account;
async function account(claims = {}, emailVerified = true): Promise<Account> {
  const uid = `${prefix}-${++n}`; const email = `${uid}@example.test`;
  await auth.createUser({ uid, email, emailVerified, password: "emulator-password" }); await auth.setCustomUserClaims(uid, claims);
  const r = await fetch("http://127.0.0.1:9099/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=demo-key", { method: "POST",
    headers: { "Content-Type": "application/json" }, body: JSON.stringify({ email, password: "emulator-password", returnSecureToken: true }) });
  return { uid, email, token: (await r.json() as { idToken: string }).idToken };
}
async function op(actor: Account, body: Record<string, unknown>) {
  return http(actor.token, "/access/operations", { operationId: `${prefix}-op-${++n}`, ...body });
}
const uidDoc = (uid: string) => db.doc(`commercial_access_index/uid_${uid}`);
const rev = async (uid: string) => (await uidDoc(uid).get()).get("revision") as number;
async function manager(storeIds: string[]): Promise<Account> {
  const m = await account();
  const prepared = await op(admin, { action: "PREPARE", expectedRevision: 0, email: m.email });
  assert.equal(prepared.status, 200, JSON.stringify(prepared.body));
  const assigned = await op(owner, { action: "ASSIGN", expectedRevision: prepared.body.revision, businessId: owner.uid, email: m.email, storeIds, fullName: "Prueba", phone: "0" });
  assert.equal(assigned.status, 200, JSON.stringify(assigned.body));
  return m;
}
const store = (i: number) => `${prefix}-store-${i}`;
before(async () => {
  admin = await account({ admin: true }); owner = await account();
  await db.doc(`business_requests/${owner.uid}`).set({ ownerUid: owner.uid, status: "APPROVED", businessName: "Ficticio", ruc: "12345678901" });
  for (const i of [1, 2, 3, 4, 5, 6]) await db.doc(`stores/${store(i)}`).set({ businessId: owner.uid, status: "ACTIVE", operationalStatus: "OPEN", imageUrl: "" });
  assert.equal((await op(admin, { action: "PREPARE", expectedRevision: 0, email: owner.email })).status, 200);
});
after(async () => { await db.terminate(); await deleteApp(app); });
const backup = () => path.join(os.tmpdir(), `${prefix}-${++n}.backup.json`);
const target = { projectId: project, write: true };

test("F5 relleno: guardas de destino antes de conectar", () => {
  assert.match(backfill.resolveTarget({ production: true, project: "otro" }, {}).error, /literal/);
  assert.match(backfill.resolveTarget({ production: true, project: "chaski-food-9adba" }, { FIRESTORE_EMULATOR_HOST: "x" }).error, /emulador/);
  assert.match(backfill.resolveTarget({ production: true, project: "chaski-food-9adba", confirmWrite: "chaski-food-9adba" }, {}).error, /backup/);
  assert.equal(backfill.resolveTarget({ production: true, project: "chaski-food-9adba" }, {}).write, false, "dry-run por defecto");
  assert.match(backfill.resolveTarget({ apply: true, backupPath: "x.backup.json" }, {}).error, /FIRESTORE_EMULATOR_HOST/);
  assert.match(backfill.resolveTarget({}, { FIRESTORE_EMULATOR_HOST: "x", GCLOUD_PROJECT: "otro" }).error, /demo-chaski-hu15/);
});

test("F5 relleno: indices antiguos sin campo, ausente, inconsistente y cuenta en conflicto; dry-run, idempotencia y verificacion", async () => {
  const legacy = await manager([store(1)]);        // indice antiguo con 1 asignacion
  const zero = await account();                    // indice antiguo con 0
  assert.equal((await op(admin, { action: "PREPARE", expectedRevision: 0, email: zero.email })).status, 200);
  const stale = await manager([store(2)]);         // contador presente e inconsistente
  const dual = await manager([store(3)]);          // propietario + responsable (conflicto)
  await db.doc(`business_requests/${dual.uid}`).set({ ownerUid: dual.uid, status: "SUSPENDED", businessName: "Dual", ruc: "12345678901" });
  for (const a of [legacy, zero, dual]) await uidDoc(a.uid).update({ verifiedManagerAssignments: FieldValue.delete() });
  await uidDoc(stale.uid).update({ verifiedManagerAssignments: 0 });
  const absent = await manager([store(4)]); await uidDoc(absent.uid).delete(); // indice UID ausente
  const ownerBefore = (await uidDoc(owner.uid).get()).updateTime!;

  const dry = await backfill.run(db, { projectId: project, write: false }, { idPrefix: prefix });
  assert.equal(dry.mode, "DRY_RUN"); assert.equal(dry.inventory.MISSING, 3); assert.equal(dry.inventory.MISMATCH, 1);
  assert.equal(dry.inventory.INDEX_ABSENT, 1);
  assert.equal(JSON.stringify(dry).includes(prefix), false, "el informe no contiene UID");
  assert.equal((await uidDoc(legacy.uid).get()).get("verifiedManagerAssignments"), undefined, "dry-run no escribe");

  const revisions = await Promise.all([legacy, dual].map(a => rev(a.uid)));
  const done = await backfill.run(db, target, { idPrefix: prefix, backupPath: backup() });
  assert.deepEqual([done.write.WRITTEN, done.verificationMismatches], [3, 0]);
  assert.equal((await uidDoc(legacy.uid).get()).get("verifiedManagerAssignments"), 1);
  assert.equal((await uidDoc(zero.uid).get()).get("verifiedManagerAssignments"), 0);
  assert.equal((await uidDoc(dual.uid).get()).get("verifiedManagerAssignments"), 1, "el conflicto queda visible en reglas");
  assert.equal((await uidDoc(stale.uid).get()).get("verifiedManagerAssignments"), 0, "MISMATCH no se toca");
  assert.equal((await uidDoc(absent.uid).get()).exists, false, "indice ausente no se crea");
  assert.deepEqual(await Promise.all([legacy, dual].map(a => rev(a.uid))), revisions, "sin cambio de revision");
  assert.ok((await uidDoc(owner.uid).get()).updateTime!.isEqual(ownerBefore), "OK no se reescribe");
  const again = await backfill.run(db, target, { idPrefix: prefix, backupPath: backup() });
  assert.equal(again.write.WRITTEN, undefined, "idempotente"); assert.equal(again.inventory.MISSING, undefined);
  // foodApi sigue detectando el MISMATCH y PREPARE lo repara.
  assert.equal((await http(stale.token, "/access/facts")).body.error, "INDEX_INCONSISTENT");
  assert.equal((await op(admin, { action: "PREPARE", expectedRevision: await rev(stale.uid), email: stale.email })).status, 200);
  assert.equal((await uidDoc(stale.uid).get()).get("verifiedManagerAssignments"), 1);
});

test("F5 relleno: concurrencia con ASSIGN nunca deja un contador obsoleto", async () => {
  const m = await account();
  assert.equal((await op(admin, { action: "PREPARE", expectedRevision: 0, email: m.email })).status, 200);
  await uidDoc(m.uid).update({ verifiedManagerAssignments: FieldValue.delete() });
  const plan = await backfill.inventory(db, { idPrefix: m.uid });
  assert.equal(plan.entries[0].state, "MISSING"); assert.equal(plan.entries[0].expected, 0);
  // ASSIGN tras el inventario: el plan queda obsoleto (lastUpdateTime) y no sobrescribe el valor de foodApi.
  const assigned = await op(owner, { action: "ASSIGN", expectedRevision: await rev(m.uid), businessId: owner.uid, email: m.email, storeIds: [store(5)], fullName: "P", phone: "0" });
  assert.equal(assigned.status, 200, JSON.stringify(assigned.body));
  assert.deepEqual((await backfill.apply(db, plan.entries)).map((r: any) => r.status), ["CONFLICT"]);
  assert.equal((await uidDoc(m.uid).get()).get("verifiedManagerAssignments"), 1);
  // Carrera real: relleno y REVOKE simultaneos; el resultado final siempre coincide con las fuentes.
  await uidDoc(m.uid).update({ verifiedManagerAssignments: FieldValue.delete() });
  const fresh = await backfill.inventory(db, { idPrefix: m.uid });
  const revoke = { action: "REVOKE", expectedRevision: await rev(m.uid), businessId: owner.uid, email: m.email };
  await Promise.all([backfill.apply(db, fresh.entries), op(owner, revoke)]);
  const data = (await uidDoc(m.uid).get()).data()!;
  const row = (await db.doc(`store_managers/${owner.uid}_${m.email}`).get()).data()!;
  const truth = row.bindingState === "VERIFIED" ? 1 : 0;
  if (data.verifiedManagerAssignments !== undefined) assert.equal(data.verifiedManagerAssignments, truth);
});

test("F6 cola y detalle de conflictos: admin verificado, paginacion, pedidos afectados y suspension sigue en conflicto", async () => {
  const dual = await manager([store(6)]);
  await db.doc(`business_requests/${dual.uid}`).set({ ownerUid: dual.uid, status: "SUSPENDED", businessName: "Dual", ruc: "12345678901" });
  await db.doc(`food_orders/${prefix}-order`).set({ storeId: store(6), businessId: owner.uid, status: "PREPARING", createdAt: new Date() });
  assert.equal((await http(owner.token, "/admin/access/conflicts")).status, 403, "solo admin");
  assert.equal((await http(admin.token, "/admin/access/conflicts?limit=999")).status, 400);
  assert.equal((await http(admin.token, "/admin/access/conflicts?cursor=basura")).status, 400);
  assert.equal((await http(admin.token, "/admin/access/conflicts", {}, "POST")).status, 405);
  const items: any[] = []; let cursor: string | null = null; let pages = 0;
  do {
    const page: any = await http(admin.token, `/admin/access/conflicts?limit=2${cursor ? `&cursor=${cursor}` : ""}`);
    assert.equal(page.status, 200, JSON.stringify(page.body)); items.push(...page.body.items); cursor = page.body.nextCursor; pages++;
  } while (cursor && pages < 500);
  const mine = items.filter(i => i.email === dual.email);
  assert.equal(mine.length, 1); assert.equal(mine[0].ownBusiness.status, "SUSPENDED", "SUSPENDED cuenta como rol");
  assert.equal(mine[0].uidMasked.includes(dual.uid), false);
  const conflictId = `email_${digest(dual.email)}`; assert.equal(mine[0].conflictId, conflictId);
  assert.equal((await http(owner.token, `/admin/access/conflicts/${conflictId}`)).status, 403);
  assert.equal((await http(admin.token, `/admin/access/conflicts/${`email_${digest(owner.email)}`}`)).status, 404);
  const detail = await http(admin.token, `/admin/access/conflicts/${conflictId}`);
  assert.equal(detail.status, 200, JSON.stringify(detail.body));
  assert.equal(detail.body.assignments.length, 1);
  assert.equal(detail.body.assignments[0].activeOrdersWithoutOtherManager, 1);
  assert.equal(detail.body.assignments[0].activeOrders, 1);
  assert.deepEqual(detail.body.assignments[0].affectedOrders, [{ orderId: `${prefix}-order`, storeId: store(6), status: "PREPARING" }]);
  assert.equal(mine[0].attention, "REQUIRED", "el listado marca pedidos activos sin otro responsable");
  const resolve = { ...detail.body.resolution, businessId: owner.uid, reason: "Conflicto revisado por soporte" };
  // Continuidad: sin confirmacion explicita -> 409 con la lista recalculada en la transaccion; nada cambia.
  const operationId = `${prefix}-resolve-${++n}`;
  const missing = await http(admin.token, "/access/operations", { ...resolve, operationId });
  assert.equal(missing.status, 409, JSON.stringify(missing.body));
  assert.equal(missing.body.error, "ORDERS_NEED_ATTENTION_CONFIRMATION");
  assert.deepEqual(missing.body.affectedOrders.map((o: any) => o.orderId), [`${prefix}-order`]);
  assert.equal((await db.doc(`store_managers/${owner.uid}_${dual.email}`).get()).get("bindingState"), "VERIFIED");
  // Con confirmacion vigente (mismo operationId: el 409 no dejo recibo) revoca, informa y nunca toca propiedad ni pedidos.
  const body = { ...resolve, operationId, acknowledgeOrdersNeedingAttention: true };
  const resolved = await http(admin.token, "/access/operations", body);
  assert.equal(resolved.status, 200, JSON.stringify(resolved.body));
  assert.deepEqual([resolved.body.conflictRemaining, resolved.body.ordersNeedingAttention], [false, 1]);
  assert.equal(resolved.body.affectedOrders[0].orderId, `${prefix}-order`);
  const replay = await http(admin.token, "/access/operations", body);
  assert.deepEqual([replay.status, replay.body], [200, resolved.body], "idempotente con el mismo operationId");
  assert.equal((await http(admin.token, "/access/operations", { ...resolve, operationId })).body.error, "OPERATION_ID_REUSED",
    "la confirmacion forma parte del requestHash");
  const audit = (await db.collection("audit_logs").where("conflictAssignmentId", "==", `${owner.uid}_${dual.email}`).get()).docs[0].data();
  assert.deepEqual([audit.ordersAttentionAcknowledged, audit.affectedOrderIds], [true, [`${prefix}-order`]]);
  assert.equal((await db.doc(`business_requests/${dual.uid}`).get()).get("status"), "SUSPENDED");
  assert.equal((await db.doc(`food_orders/${prefix}-order`).get()).get("status"), "PREPARING");
  assert.equal((await http(admin.token, `/admin/access/conflicts/${conflictId}`)).status, 404, "resuelto");
  await db.doc(`food_orders/${prefix}-order`).delete();
});

test("F6 continuidad: confirmacion obsoleta procede, varias vinculaciones dejan conflicto restante y motivo/admin se validan", async () => {
  const other = await account();
  await db.doc(`business_requests/${other.uid}`).set({ ownerUid: other.uid, status: "APPROVED", businessName: "Otro", ruc: "12345678901" });
  await db.doc(`stores/${prefix}-other-store`).set({ businessId: other.uid, status: "ACTIVE", operationalStatus: "OPEN", imageUrl: "" });
  assert.equal((await op(admin, { action: "PREPARE", expectedRevision: 0, email: other.email })).status, 200);
  const dual = await manager([store(5)]);
  const second = await op(other, { action: "ASSIGN", expectedRevision: await rev(dual.uid), businessId: other.uid, email: dual.email,
    storeIds: [`${prefix}-other-store`], fullName: "Prueba", phone: "0" });
  assert.equal(second.status, 200, JSON.stringify(second.body));
  await db.doc(`business_requests/${dual.uid}`).set({ ownerUid: dual.uid, status: "APPROVED", businessName: "Dual2", ruc: "12345678901" });
  const conflictId = `email_${digest(dual.email)}`;
  const detail = await http(admin.token, `/admin/access/conflicts/${conflictId}`);
  assert.equal(detail.body.assignments.length, 2);
  assert.equal(detail.body.assignments.every((a: any) => a.activeOrdersWithoutOtherManager === 0), true);
  const base = { ...detail.body.resolution, businessId: owner.uid, reason: "Conflicto revisado por soporte" };
  assert.equal((await op(dual, base)).status, 403, "no admin");
  assert.equal((await op(admin, { ...base, reason: "corto" })).status, 400, "motivo invalido");
  assert.equal((await op(admin, { ...base, expectedRevision: base.expectedRevision - 1 })).body.error, "STALE_REVISION");
  // Confirmacion presente pero ya sin pedidos afectados: procede (la decision usa los datos releidos).
  const first = await op(admin, { ...base, acknowledgeOrdersNeedingAttention: true });
  assert.equal(first.status, 200, JSON.stringify(first.body));
  assert.deepEqual([first.body.conflictRemaining, first.body.ordersNeedingAttention, first.body.affectedOrders], [true, 0, []]);
  const remaining = await http(admin.token, `/admin/access/conflicts/${conflictId}`);
  assert.equal(remaining.body.assignments.length, 1);
  const last = await op(admin, { ...remaining.body.resolution, businessId: other.uid, reason: "Conflicto revisado por soporte" });
  assert.deepEqual([last.status, last.body.conflictRemaining], [200, false]);
});

test("F6 RESOLVE_CONFLICT: admin con correo sin verificar recibe FORBIDDEN y no modifica datos", async () => {
  const unverifiedAdmin = await account({ admin: true }, false);
  const dual = await manager([store(6)]);
  await db.doc(`business_requests/${dual.uid}`).set({ ownerUid: dual.uid, status: "APPROVED", businessName: "DualSinVerificar", ruc: "12345678901" });
  const conflictId = `email_${digest(dual.email)}`;
  const before = await http(admin.token, `/admin/access/conflicts/${conflictId}`);
  assert.equal(before.status, 200, JSON.stringify(before.body));
  const revisionBefore = await rev(dual.uid);
  const request = { ...before.body.resolution, businessId: owner.uid, reason: "Conflicto revisado por soporte", acknowledgeOrdersNeedingAttention: true };
  const denied = await op(unverifiedAdmin, request);
  assert.deepEqual([denied.status, denied.body.error], [403, "FORBIDDEN"]);
  const afterDenied = await http(admin.token, `/admin/access/conflicts/${conflictId}`);
  assert.deepEqual(afterDenied.body.assignments, before.body.assignments, "la vinculacion sigue intacta");
  assert.equal(await rev(dual.uid), revisionBefore, "el indice no cambia");
  const control = await op(admin, request);
  assert.equal(control.status, 200, JSON.stringify(control.body));
});
test("F5 storage.rules: imagenes comerciales exigen propietario sin rol de responsable", async () => {
  const dual = await manager([store(2)]);
  await db.doc(`business_requests/${dual.uid}`).set({ ownerUid: dual.uid, status: "APPROVED", businessName: "Dual", ruc: "12345678901" });
  const jpeg = Buffer.from([0xff, 0xd8, 0xff, 0xe0, 0, 0x10]);
  const upload = (a: Account, business: string) => fetch(`http://127.0.0.1:9199/v0/b/${project}.appspot.com/o?name=${encodeURIComponent(`businesses/${business}/stores/s/${prefix}.jpg`)}`,
    { method: "POST", headers: { Authorization: `Bearer ${a.token}`, "Content-Type": "image/jpeg" }, body: jpeg }).then(r => r.status);
  assert.equal(await upload(owner, owner.uid), 200, "propietario legitimo");
  assert.equal(await upload(dual, dual.uid), 403, "conflicto bloquea imagenes");
  await uidDoc(owner.uid).update({ verifiedManagerAssignments: FieldValue.delete() });
  assert.equal(await upload(owner, owner.uid), 403, "indice sin contador falla cerrado");
  assert.equal((await op(admin, { action: "PREPARE", expectedRevision: await rev(owner.uid), email: owner.email })).status, 200);
  assert.equal(await upload(owner, owner.uid), 200);
});
