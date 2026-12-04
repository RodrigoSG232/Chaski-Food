import { test } from "node:test";
import assert from "node:assert/strict";
import path from "node:path";
import { Timestamp } from "firebase-admin/firestore";
import { DELIVERY_CHAT_RETENTION_DAYS } from "../src/orders/deliveryChatPolicy";
import { ACTIVE_INCIDENT_STATUSES } from "../src/orders/orderIncidentPolicy";

// eslint-disable-next-line @typescript-eslint/no-var-requires
const script = require(path.join(__dirname, "..", "..", "test", "maintenance", "purgeDeliveryChatMessages.cjs"));
// eslint-disable-next-line @typescript-eslint/no-var-requires
const closeScript = require(path.join(__dirname, "..", "..", "test", "maintenance", "closeDeliveryChats.cjs"));
const DAY = 86_400_000, NOW = 1_900_000_000_000;
const closed = (daysAgo: number, extra: Record<string, unknown> = {}) =>
  ({ status: "CLOSED", closedReason: "DELIVERY_FINISHED", closedAt: Timestamp.fromMillis(NOW - daysAgo * DAY), messageCount: 3, ...extra });
const order = (extra: Record<string, unknown> = {}) => ({ schemaVersion: 1, status: "COMPLETED", ...extra });
const reason = (chat: unknown, o: unknown, incidents = 0) => {
  const r = script.purgeEligibility(chat, o, incidents, NOW); return r.eligible ? "ELIGIBLE" : r.reason;
};

test("F7 retention matches the approved policy and the backend constants", () => {
  assert.equal(script.RETENTION_DAYS, 15); assert.equal(script.RETENTION_DAYS, DELIVERY_CHAT_RETENTION_DAYS);
  assert.deepEqual(script.ACTIVE_INCIDENT_STATUSES, [...ACTIVE_INCIDENT_STATUSES]);
});

test("F7 eligibility: only CLOSED chats more than 15 days old without exceptions", () => {
  assert.equal(reason(closed(16), order()), "ELIGIBLE");
  assert.equal(reason(closed(15), order()), "ELIGIBLE", "exactly 15 days is eligible");
  assert.equal(reason(closed(14.9), order()), "WITHIN_RETENTION");
  assert.equal(reason({ ...closed(30), status: "OPEN" }, order()), "NOT_CLOSED");
  assert.equal(reason(undefined, order()), "NOT_CLOSED");
  assert.equal(reason(closed(30, { closedAt: null }), order()), "INVALID_CLOSED_AT");
  assert.equal(reason(closed(30, { messagesPurgedAt: Timestamp.fromMillis(NOW - DAY) }), order()), "ALREADY_PURGED");
  assert.equal(reason(closed(30), undefined), "ORDER_MISSING");
  assert.equal(reason(closed(30), order(), 1), "ACTIVE_INCIDENT");
  assert.equal(reason(closed(30), order({ collectionReview: { status: "OPEN" } })), "COLLECTION_REVIEW_OPEN");
  assert.equal(reason(closed(30), order({ collectionReview: { status: "RESOLVED", resolution: { excessStatus: "PENDING_REFUND" } } })), "REFUND_PENDING");
  assert.equal(reason(closed(30), order({ collectionReview: { status: "RESOLVED", resolution: { excessStatus: "REFUNDED" } } })), "ELIGIBLE");
});

test("F7 purge marks metadata only (no status change, no texts)", () => {
  const at = { t: 1 };
  assert.deepEqual(script.purgePatch(at, 7), { messagesPurgedAt: at, messagesPurgedCount: 7, updatedAt: at });
});

test("F7 purge script is dry-run by default and needs the literal project to write", () => {
  const emu = { FIRESTORE_EMULATOR_HOST: "127.0.0.1:8089" }, args = (...a: string[]) => script.parseArgs(a);
  assert.deepEqual(script.resolveTarget(args(), emu), { projectId: "demo-chaski-hu15", mode: "EMULATOR", purge: false });
  assert.match(script.resolveTarget(args("--confirm-purge=otro"), emu).error, /exactamente/);
  assert.equal(script.resolveTarget(args("--confirm-purge=demo-chaski-hu15"), emu).purge, true);
  assert.match(script.resolveTarget(args("--apply"), emu).error, /desconocidos/);
  assert.match(script.resolveTarget(args(), {}).error, /FIRESTORE_EMULATOR_HOST/);
  assert.match(script.resolveTarget(args("--production", "--project=otro"), {}).error, /literal/);
  assert.match(script.resolveTarget(args("--production", "--project=chaski-food-9adba"), emu).error, /emulador/);
  assert.match(script.resolveTarget(args("--production", "--project=chaski-food-9adba", "--confirm-purge=demo-chaski-hu15"), {}).error,
    /exactamente chaski-food-9adba/);
});

test("F7 close script treats the control document as disabled unless enabled === true", () => {
  assert.equal(closeScript.CONTROL_PATH, "system_config/delivery_chat");
  for (const d of [undefined, {}, { enabled: false }, { enabled: "true" }]) assert.equal(closeScript.controlDisabled(d), true);
  assert.equal(closeScript.controlDisabled({ enabled: true }), false);
});
