import { test } from "node:test";
import assert from "node:assert/strict";
import { join } from "node:path";
import { Timestamp } from "firebase-admin/firestore";

// lib/test/*.test.js -> functions/scripts (the dry-run script is plain CommonJS, outside the deployed package).
// eslint-disable-next-line @typescript-eslint/no-var-requires
const { classifyEvidence, NOT_CANDIDATES } = require(join(__dirname, "..", "..", "scripts", "listOrphanIncidentEvidence.cjs")) as {
  classifyEvidence: (o: { name: string; generation: string; timeCreatedMillis: number }, permit: unknown, incident: unknown,
    now: number, grace: number) => { reason: string }; NOT_CANDIDATES: Set<string> };

const NOW = 1_800_000_000_000, MIN = 60_000, GRACE = 10 * MIN;
const UID = "lab-buyer", ORDER = "a".repeat(64), PERMIT = "11111111-2222-4333-8444-555555555555";
const NAME = (slot = "1") => `incident_evidence/${UID}/${ORDER}/${PERMIT}/${slot}`;
const obj = (over: Partial<{ name: string; generation: string; timeCreatedMillis: number }> = {}) =>
  ({ name: NAME(), generation: "101", timeCreatedMillis: NOW - 60 * MIN, ...over });
const permit = (over: Record<string, unknown> = {}) => ({ uid: UID, orderId: ORDER, status: "ACTIVE",
  expiresAt: Timestamp.fromMillis(NOW - 30 * MIN), ...over });
const reason = (o = obj(), p: unknown = permit(), i: unknown = undefined) => classifyEvidence(o, p, i, NOW, GRACE).reason;

test("F4 linked objects are never candidates; another live generation is flagged for manual review only", () => {
  const consumed = permit({ status: "CONSUMED", consumedAt: Timestamp.fromMillis(NOW - 50 * MIN), incidentId: "op" });
  const incident = { evidence: [{ slot: "1", path: NAME(), generation: "101" }] };
  assert.equal(reason(obj(), consumed, incident), "LINKED");
  assert.equal(reason(obj({ generation: "202" }), consumed, incident), "LINKED_GENERATION_MISMATCH");
  assert.ok(NOT_CANDIDATES.has("LINKED") && NOT_CANDIDATES.has("LINKED_GENERATION_MISMATCH"));
});

test("F4 a usable permit protects its objects (upload in progress or concurrent): never abandoned", () => {
  assert.equal(reason(obj({ timeCreatedMillis: NOW - 1000 }), permit({ expiresAt: Timestamp.fromMillis(NOW + 5 * MIN) })), "PERMIT_ACTIVE");
  assert.ok(NOT_CANDIDATES.has("PERMIT_ACTIVE"));
});

test("F4 expired vs. abandoned vs. written after closing vs. recent grace", () => {
  assert.equal(reason(), "ABANDONED_PERMIT_EXPIRED", "written while ACTIVE, expired without report");
  const consumed = permit({ status: "CONSUMED", consumedAt: Timestamp.fromMillis(NOW - 50 * MIN), incidentId: "op" });
  assert.equal(reason(obj({ name: NAME("2") }), consumed, { evidence: [{ slot: "1", path: NAME(), generation: "101" }] }),
    "ABANDONED_SLOT_NOT_LINKED");
  assert.equal(reason(obj({ timeCreatedMillis: NOW - 40 * MIN }), consumed, { evidence: [] }), "WRITTEN_AFTER_PERMIT_CLOSED",
    "concurrent upload finished after the report consumed the permit");
  assert.equal(reason(obj({ timeCreatedMillis: NOW - 20 * MIN })), "WRITTEN_AFTER_PERMIT_CLOSED", "after expiry");
  assert.equal(reason(obj({ timeCreatedMillis: NOW - MIN })), "RECENT_GRACE", "still inside the grace window");
  assert.ok(NOT_CANDIDATES.has("RECENT_GRACE"));
});

test("F4 anomalies: missing permit, foreign permit, unexpected path", () => {
  assert.equal(reason(obj(), null), "PERMIT_MISSING");
  assert.equal(reason(obj(), permit({ uid: "someone-else" })), "PERMIT_MISMATCH");
  assert.equal(reason(obj({ name: "incident_evidence/x/y" })), "UNEXPECTED_PATH");
});
