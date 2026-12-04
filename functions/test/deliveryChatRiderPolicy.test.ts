import { test } from "node:test";
import assert from "node:assert/strict";
import { Timestamp } from "firebase-admin/firestore";
import { isCurrentRiderAssignment, pageMessages, parseRiderChatMessage, parseRiderChatQuery, projectRiderMessage,
  resolveConversationState } from "../src/orders/deliveryChatPolicy";
import { riderChatReadReply, riderChatWriteReply } from "../src/riderApiHandler";

const q = { assignmentId: "asg-1", assignmentVersion: "2", riderId: "rider-1" };
const body = { schemaVersion: 1, assignmentId: "asg-1", assignmentVersion: 2, riderId: "rider-1",
  clientMessageId: "2b1e6c3a-0d7f-4b0e-9a51-1c2d3e4f5a6b", text: "  Llego en 5 minutos " };
const status = (fn: () => unknown) => { try { fn(); return 0; } catch (e: any) { return e.status; } };

test("parseRiderChatQuery: required ids, defaults and bounds; anything else is 400", () => {
  assert.deepEqual(parseRiderChatQuery(q), { assignmentId: "asg-1", assignmentVersion: 2, riderId: "rider-1", afterSequence: 0, limit: 50 });
  assert.equal(parseRiderChatQuery({ ...q, afterSequence: "7", limit: "1" }).afterSequence, 7);
  for (const bad of [{}, { ...q, extra: "1" }, { ...q, limit: "51" }, { ...q, limit: "0" }, { ...q, afterSequence: "-1" },
    { ...q, afterSequence: "1.5" }, { ...q, assignmentVersion: "0" }, { ...q, riderId: ["a", "b"] }, { ...q, assignmentId: "a b" },
    { assignmentId: "a", riderId: "r" }, { ...q, limit: "05" }])
    assert.equal(status(() => parseRiderChatQuery(bad as Record<string, unknown>)), 400, JSON.stringify(bad));
});

test("parseRiderChatMessage: exact keys, schemaVersion 1, uuid, trimmed 1-500 text; otherwise 422", () => {
  assert.equal(parseRiderChatMessage(body).text, "Llego en 5 minutos");
  assert.equal(parseRiderChatMessage({ ...body, text: "x".repeat(500) }).text.length, 500);
  for (const bad of [null, [], { ...body, extra: 1 }, { ...body, schemaVersion: 2 }, { ...body, assignmentVersion: 0 },
    { ...body, assignmentVersion: "2" }, { ...body, clientMessageId: "nope" }, { ...body, text: "   " }, { ...body, text: "x".repeat(501) },
    { ...body, text: "a\u0007" }, { ...body, riderId: "" }])
    assert.equal(status(() => parseRiderChatMessage(bad)), 422, JSON.stringify(bad));
});

test("current assignment requires id, version AND rider of the order", () => {
  const order = { riderIntegration: { assignment: { id: "asg-1", version: 2 }, rider: { id: "rider-1" } } };
  const caller = { assignmentId: "asg-1", assignmentVersion: 2, riderId: "rider-1" };
  assert.equal(isCurrentRiderAssignment(order, caller), true);
  assert.equal(isCurrentRiderAssignment(order, { ...caller, assignmentVersion: 1 }), false);
  assert.equal(isCurrentRiderAssignment(order, { ...caller, assignmentId: "asg-0" }), false);
  assert.equal(isCurrentRiderAssignment(order, { ...caller, riderId: "rider-2" }), false);
  assert.equal(isCurrentRiderAssignment({ riderIntegration: { assignment: null, rider: null } }, caller), false);
});

test("conversation state: OPEN only with an OPEN chat and an active order", () => {
  const active = { status: "IN_DELIVERY", riderIntegration: { assignment: { id: "a", version: 1 } } };
  assert.equal(resolveConversationState(active, undefined), "NOT_STARTED");
  assert.equal(resolveConversationState(active, { status: "OPEN" }), "OPEN");
  assert.equal(resolveConversationState(active, { status: "CLOSED" }), "CLOSED");
  assert.equal(resolveConversationState({ ...active, status: "DELIVERED" }, { status: "OPEN" }), "CLOSED");
  assert.equal(resolveConversationState({ ...active, status: "DELIVERED" }, undefined), "CLOSED");
});

test("pageMessages is exclusive, bounded and reports hasMore; projection is ISO without buyer data", () => {
  const rows = [1, 2, 3].map(sequence => ({ id: `BUYER_${sequence}`, data: { sequence, senderRole: "BUYER", text: "t", buyerUid: "secret",
    createdAt: Timestamp.fromMillis(Date.UTC(2026, 11, 10, 18, 42, 5, 120)) } }));
  const page = pageMessages(rows, 1, 1);
  assert.deepEqual(page.messages.map(m => m.sequence), [2]); assert.equal(page.nextAfterSequence, 2); assert.equal(page.hasMore, true);
  assert.deepEqual(pageMessages([], 4, 50), { messages: [], nextAfterSequence: 4, hasMore: false });
  const projected = projectRiderMessage("RIDER_x", rows[0].data);
  assert.equal(projected.createdAt, "2026-12-10T18:42:05.120Z"); assert.equal(JSON.stringify(projected).includes("secret"), false);
});

test("single internal→HTTP mapping of the rider chat adapter", () => {
  assert.deepEqual(riderChatReadReply({ kind: "UNAVAILABLE" }, 3).body, { contractVersion: 1, chatId: null, closedReason: null,
    messages: [], nextAfterSequence: 3, hasMore: false, status: "UNAVAILABLE" });
  assert.equal(riderChatReadReply({ kind: "NOT_STARTED" }, 0).body.status, "NOT_STARTED");
  assert.equal(riderChatReadReply({ kind: "CLOSED", chatId: "c", closedReason: "DELIVERY_FINISHED", nextAfterSequence: 0 }, 0).status, 200);
  assert.deepEqual(riderChatReadReply({ kind: "ASSIGNMENT_STALE" }, 0), { status: 409, body: { error: { code: "ASSIGNMENT_STALE", retryable: false } } });
  const w = (kind: any) => riderChatWriteReply({ kind } as any);
  assert.deepEqual(w("UNAVAILABLE"), { status: 503, body: { error: { code: "CHAT_UNAVAILABLE", retryable: true } } });
  assert.deepEqual(w("NOT_STARTED"), { status: 409, body: { error: { code: "CHAT_NOT_STARTED", retryable: true } } });
  assert.equal(w("CLOSED").status, 409); assert.equal(w("IDEMPOTENCY_CONFLICT").status, 409);
  assert.equal(w("LIMIT_REACHED").status, 429); assert.equal(w("ORDER_NOT_FOUND").status, 404);
});
