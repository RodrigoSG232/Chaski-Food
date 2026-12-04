import { test } from "node:test";
import assert from "node:assert/strict";
import { Auth } from "firebase-admin/auth";
import { Firestore } from "firebase-admin/firestore";
import { CommercialAccessService } from "../src/access/commercialAccessService";
import { verifyCommercialIdentity } from "../src/auth/verifyBuyerToken";
import { digest, assignmentFrom, assertExclusive, CommercialAccessError, normalizedEmail, parseCommercialCommand } from "../src/access/commercialAccessPolicy";

const row = assignmentFrom("b_u@example.test", { businessId: "b", email: "u@example.test", assignedStoreIds: ["s"], bindingState: "VERIFIED", boundUid: "u" });
for (const status of ["APPROVED", "SUSPENDED"]) test(`conflicto ${status} conserva propiedad`, () => {
  assert.throws(() => assertExclusive(status, [row], "u"), CommercialAccessError);
});
test("pendiente no es propietario ni invitacion es conflicto", () => {
  assert.doesNotThrow(() => assertExclusive("PENDING_REVIEW", [row], "u"));
  assert.doesNotThrow(() => assertExclusive("APPROVED", [{ ...row, bindingState: "PENDING", boundUid: null }], "u"));
  assert.doesNotThrow(() => assertExclusive("APPROVED", [row], "other"));
});
test("normalizacion y validacion de correo", () => {
  assert.equal(normalizedEmail(" U@Example.Test "), "u@example.test");
  for (const bad of [null, "missing", "a/b@example.test"]) assert.throws(() => normalizedEmail(bad));
});
test("registro antiguo no se convierte en vinculacion verificada", () => {
  assert.equal(assignmentFrom("b_u@example.test", { businessId: "b", email: "u@example.test", assignedStoreIds: ["s"] }).bindingState, "LEGACY");
});
test("rechaza asignaciones estructuralmente invalidas", () => {
  assert.throws(() => assignmentFrom("b_u@example.test", { ...row, assignedStoreIds: ["s", "s"] }));
  assert.throws(() => assignmentFrom("wrong", row));
});
test("contrato rechaza roles UID y revisiones inventadas", () => {
  const command = { action: "BIND", operationId: "op", expectedRevision: 0 };
  assert.equal(parseCommercialCommand(command).action, "BIND");
  for (const bad of [{ ...command, uid: "victim" }, { ...command, expectedRevision: -1 }, { ...command, expectedRevision: 1.2 }, { ...command, action: "UNKNOWN" }]) assert.throws(() => parseCommercialCommand(bad));
});
test("fallo Auth no concede identidad", async () => {
  const auth = { verifyIdToken: async () => { throw new Error("unavailable"); } } as unknown as Auth;
  await assert.rejects(verifyCommercialIdentity(auth, "Bearer fixture-token"));
});
test("token con correo anterior se rechaza contra identidad actual", async () => {
  const auth = { verifyIdToken: async () => ({ uid: "u", email: "old@example.test", email_verified: true }),
    getUser: async () => ({ uid: "u", email: "new@example.test", emailVerified: true, disabled: false }) } as unknown as Auth;
  await assert.rejects(verifyCommercialIdentity(auth, "Bearer fixture-token"));
});
test("claim administrativo anterior se rechaza", async () => {
  const auth = { verifyIdToken: async () => ({ uid: "u", email: "u@example.test", email_verified: true, admin: true }),
    getUser: async () => ({ uid: "u", email: "u@example.test", emailVerified: true, disabled: false }) } as unknown as Auth;
  await assert.rejects(verifyCommercialIdentity(auth, "Bearer fixture-token"));
});

test("reintento no depende del orden de campos JSON", () => {
  assert.equal(digest({ action: "ASSIGN", body: { email: "e", revision: 1 } }), digest({ body: { revision: 1, email: "e" }, action: "ASSIGN" }));
});

test("CA34-10: PREPARE/APPROVE y revision administrativa exigen admin con correo verificado", async () => {
  const touched: string[] = [];
  const db = new Proxy({}, { get: (_t, k) => () => { touched.push(String(k)); throw new Error("no debe tocar Firestore"); } });
  const auth = { getUser: async () => { touched.push("getUser"); throw new Error("no debe consultar Auth"); } };
  const service = new CommercialAccessService(db as unknown as Firestore, auth as unknown as Auth);
  const unverified = { uid: "a", email: "a@example.test", emailVerified: false, admin: true };
  for (const action of ["PREPARE", "APPROVE"] as const) {
    await assert.rejects(service.execute(unverified, { action, operationId: "op-1", expectedRevision: 0, businessId: "b", email: "u@example.test" }),
      (e: unknown) => e instanceof CommercialAccessError && e.code === "FORBIDDEN");
  }
  await assert.rejects(service.assignmentRevision(unverified, "b"),
    (e: unknown) => e instanceof CommercialAccessError && e.code === "FORBIDDEN");
  assert.deepEqual(touched, []);
});

// F5/F6 (DEC-HU34-11): conflicto explícito y comando administrativo de resolución.
test("F5 conflicto solo con propiedad comercial y asignacion VERIFIED del mismo uid", async () => {
  const { inAuthorizationConflict } = await import("../src/access/commercialAccessPolicy");
  assert.equal(inAuthorizationConflict("APPROVED", [row], "u"), true);
  assert.equal(inAuthorizationConflict("SUSPENDED", [row], "u"), true);
  assert.equal(inAuthorizationConflict("PENDING_REVIEW", [row], "u"), false);
  assert.equal(inAuthorizationConflict("APPROVED", [row], "otro"), false);
  assert.equal(inAuthorizationConflict("APPROVED", [{ ...row, bindingState: "PENDING", boundUid: null }], "u"), false);
  assert.equal(inAuthorizationConflict("APPROVED", [row], null), false);
});
test("F6 RESOLVE_CONFLICT exige negocio, correo y motivo; no admite urgent", () => {
  const base = { action: "RESOLVE_CONFLICT", operationId: "op-1", expectedRevision: 2, businessId: "b", email: "U@Example.test" };
  assert.equal(parseCommercialCommand({ ...base, reason: "  Conflicto verificado  " }).reason, "Conflicto verificado");
  for (const bad of [base, { ...base, reason: "corto" }, { ...base, reason: "x".repeat(301) },
    { ...base, reason: "Conflicto verificado", urgent: true }, { ...base, businessId: undefined, reason: "Conflicto verificado" },
    { ...base, email: "no-es-correo", reason: "Conflicto verificado" }]) {
    assert.throws(() => parseCommercialCommand(bad), CommercialAccessError);
  }
  assert.throws(() => parseCommercialCommand({ action: "REVOKE", operationId: "op", expectedRevision: 0, businessId: "b", email: "u@example.test", reason: "Sin urgent no vale" }), CommercialAccessError);
});
test("F6 continuidad: acknowledgeOrdersNeedingAttention solo true y solo en RESOLVE_CONFLICT; entra en el requestHash", () => {
  const base = { action: "RESOLVE_CONFLICT", operationId: "op-1", expectedRevision: 2, businessId: "b", email: "u@example.test", reason: "Conflicto verificado" };
  assert.equal(parseCommercialCommand({ ...base, acknowledgeOrdersNeedingAttention: true }).acknowledgeOrdersNeedingAttention, true);
  for (const bad of [{ ...base, acknowledgeOrdersNeedingAttention: false }, { ...base, acknowledgeOrdersNeedingAttention: "true" },
    { action: "REVOKE", operationId: "op", expectedRevision: 0, businessId: "b", email: "u@example.test", acknowledgeOrdersNeedingAttention: true }]) {
    assert.throws(() => parseCommercialCommand(bad), CommercialAccessError);
  }
  assert.notEqual(digest(parseCommercialCommand({ ...base })), digest(parseCommercialCommand({ ...base, acknowledgeOrdersNeedingAttention: true })));
});
