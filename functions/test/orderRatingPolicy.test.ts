import { test } from "node:test";
import assert from "node:assert/strict";
import { Timestamp } from "firebase-admin/firestore";
import { checkScoresForOutcome, existingRatingDecision, parseRatingRequest, projectStoreRating, RATING_WINDOW_MILLIS,
  ratingEligibility, ratingPayloadHash } from "../src/orders/orderRatingPolicy";
import { OrderHttpError } from "../src/orders/orderRequest";

const op = "3f1c2b9a-4d5e-4f60-8a7b-0c1d2e3f4a5b";
const completedAt = 1_800_000_000_000;
const order = (status: string, outcome = "SUCCESS") =>
  ({ status, completedAt: Timestamp.fromMillis(completedAt), riderIntegration: { deliveryOutcome: outcome } });
const code = (fn: () => unknown) => { try { fn(); return "OK"; } catch (e) { return (e as OrderHttpError).code; } };

test("HU27 accepts integer scores 1-5 and an optional trimmed comment of at most 300 characters", () => {
  assert.deepEqual(parseRatingRequest({ operationId: op, storeScore: 5, deliveryScore: 4, comment: "  Muy bien  " }),
    { operationId: op, storeScore: 5, deliveryScore: 4, comment: "Muy bien" });
  assert.equal(parseRatingRequest({ operationId: op, storeScore: 3, comment: "   " }).comment, null);
  for (const body of [{ operationId: op, storeScore: 0 }, { operationId: op, storeScore: 6 }, { operationId: op, storeScore: 4.5 },
    { operationId: op, storeScore: 4, deliveryScore: 9 }, { operationId: "x", storeScore: 4 },
    { operationId: op, storeScore: 4, comment: "a".repeat(301) }, { operationId: op, storeScore: 4, comment: "a\u0007" },
    { operationId: op, storeScore: 4, buyerUid: "other" }, null, []])
    assert.equal(code(() => parseRatingRequest(body)), "INVALID_REQUEST", JSON.stringify(body));
});

test("only COMPLETED orders inside seven days of completedAt (server clock) are eligible", () => {
  assert.equal(ratingEligibility(order("COMPLETED"), completedAt + RATING_WINDOW_MILLIS).eligibility, "ELIGIBLE");
  assert.equal(ratingEligibility(order("COMPLETED"), completedAt + RATING_WINDOW_MILLIS + 1).eligibility, "WINDOW_CLOSED");
  for (const status of ["CANCELLED", "REJECTED", "PENDING_CONFIRMATION", "PREPARING", "READY_FOR_PICKUP", "IN_DELIVERY"])
    assert.equal(ratingEligibility(order(status), completedAt).eligibility, "NOT_COMPLETED", status);
  assert.equal(ratingEligibility({ status: "COMPLETED" }, completedAt).eligibility, "DATA_INCONSISTENT");
});

test("a successful delivery requires both scores; an unsuccessful one makes the delivery score optional", () => {
  const storeOnly = parseRatingRequest({ operationId: op, storeScore: 4 });
  assert.equal(code(() => checkScoresForOutcome(storeOnly, "SUCCESS")), "DELIVERY_SCORE_REQUIRED");
  assert.equal(code(() => checkScoresForOutcome(storeOnly, "UNSUCCESSFUL")), "OK");
  assert.equal(ratingEligibility(order("COMPLETED", "UNSUCCESSFUL"), completedAt).outcome, "UNSUCCESSFUL");
});

test("idempotency: same id and content replays, same id other content conflicts, a new id is already rated", () => {
  const request = parseRatingRequest({ operationId: op, storeScore: 4, deliveryScore: 5 });
  const stored = { operationId: op, payloadHash: ratingPayloadHash(request) };
  assert.equal(existingRatingDecision(stored, op, ratingPayloadHash(request)), "REPLAY");
  assert.equal(existingRatingDecision(stored, op, ratingPayloadHash({ ...request, storeScore: 1 })), "IDEMPOTENCY_CONFLICT");
  assert.equal(existingRatingDecision(stored, "7a1c2b9a-4d5e-4f60-8a7b-0c1d2e3f4a5b", ratingPayloadHash(request)), "ALREADY_RATED");
});

test("the public aggregate exposes only count and store average, and nothing when there are no ratings", () => {
  assert.deepEqual(projectStoreRating("s1", undefined), { storeId: "s1", count: 0, average: null });
  assert.deepEqual(projectStoreRating("s1", { storeSum: 14, storeCount: 3, deliverySum: 3, deliveryCount: 1, comment: "x" }),
    { storeId: "s1", count: 3, average: 4.7 });
});
