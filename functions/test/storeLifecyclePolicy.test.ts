import { test } from "node:test";
import assert from "node:assert/strict";
import { adminTransition, DAYS, ownerTransition, parseAdminStatusCommand, parseCreateStoreCommand,
  parseOperatingHours, parseOwnerStatusCommand } from "../src/stores/storeLifecyclePolicy";

const hours = () => DAYS.map(dayOfWeek => ({ dayOfWeek, openTime: "08:00", closeTime: "22:00", enabled: true }));
const valid = () => ({ operationId: "op-12345678", businessId: "biz1", storeId: "store1", store: {
  name: " Local ", imageUrl: "", address: "Av. Ficticia 123", latitude: -12.05, longitude: -77.04, deliveryRadiusKm: 5,
  phone: "", status: "ACTIVE", operatingHours: hours() } });
const code = (c: string) => (e: { code?: string }) => e.code === c;

test("create: valid payload is normalized and server-owned fields are rejected", () => {
  assert.equal(parseCreateStoreCommand(valid()).store.name, "Local");
  for (const mutate of [
    (b: any) => { b.store.operationalStatus = "OPEN"; }, (b: any) => { b.store.status = "SUSPENDED"; },
    (b: any) => { b.store.imageUrl = "http://x"; }, (b: any) => { b.store.latitude = 91; },
    (b: any) => { b.store.deliveryRadiusKm = 0; }, (b: any) => { b.storeId = "a/b"; }, (b: any) => { b.operationId = "x"; },
    (b: any) => { b.store.name = "  "; }, (b: any) => { b.extra = 1; }, (b: any) => { b.store.operatingHours.pop(); },
  ]) { const body = valid(); mutate(body); assert.throws(() => parseCreateStoreCommand(body), code("INVALID_REQUEST")); }
});

test("operating hours: duplicated day, bad time and empty enabled day are rejected; disabled empty day is allowed", () => {
  const dup = hours(); dup[1].dayOfWeek = "MONDAY"; assert.throws(() => parseOperatingHours(dup));
  const bad = hours(); bad[0].openTime = "24:00"; assert.throws(() => parseOperatingHours(bad));
  const empty = hours(); empty[0].closeTime = "08:00"; assert.throws(() => parseOperatingHours(empty));
  empty[0].enabled = false; assert.equal(parseOperatingHours(empty).length, 7);
});

test("owner status: only ACTIVE/INACTIVE; SUSPENDED store cannot be touched by the owner", () => {
  assert.deepEqual(parseOwnerStatusCommand("s1", { operationId: "op-12345678", status: "INACTIVE" }),
    { operationId: "op-12345678", storeId: "s1", status: "INACTIVE" });
  assert.throws(() => parseOwnerStatusCommand("s1", { operationId: "op-12345678", status: "SUSPENDED" }), code("INVALID_REQUEST"));
  assert.equal(ownerTransition("INACTIVE", "ACTIVE"), true);
  assert.equal(ownerTransition("ACTIVE", "ACTIVE"), false);
  assert.throws(() => ownerTransition("SUSPENDED", "ACTIVE"), code("STORE_SUSPENDED"));
  assert.throws(() => ownerTransition("WEIRD", "ACTIVE"), code("DATA_INCONSISTENT"));
});

test("admin status: suspension needs a reason; reactivation needs SUSPENDED store and APPROVED business", () => {
  assert.throws(() => parseAdminStatusCommand("s1", { operationId: "op-12345678", status: "SUSPENDED" }), code("INVALID_REQUEST"));
  assert.equal(parseAdminStatusCommand("s1", { operationId: "op-12345678", status: "SUSPENDED", reason: " Motivo " }).reason, "Motivo");
  assert.throws(() => parseAdminStatusCommand("s1", { operationId: "op-12345678", status: "INACTIVE" }), code("INVALID_REQUEST"));
  adminTransition("ACTIVE", "SUSPENDED", "SUSPENDED");
  adminTransition("SUSPENDED", "ACTIVE", "APPROVED");
  assert.throws(() => adminTransition("SUSPENDED", "SUSPENDED", "APPROVED"), code("STORE_STATE_CHANGED"));
  assert.throws(() => adminTransition("INACTIVE", "ACTIVE", "APPROVED"), code("STORE_STATE_CHANGED"));
  assert.throws(() => adminTransition("SUSPENDED", "ACTIVE", "SUSPENDED"), code("BUSINESS_NOT_APPROVED"));
});
