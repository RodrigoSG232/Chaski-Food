import { Timestamp } from "firebase-admin/firestore";
import { digest } from "../access/commercialAccessPolicy";
import { OrderHttpError } from "./orderRequest";

/** HU27: rating window, counted from the server completedAt with the server clock. */
export const RATING_WINDOW_MILLIS = 7 * 24 * 60 * 60 * 1000;
export const MAX_RATING_COMMENT = 300;
const UUID_V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const CONTROL_CHARS = /[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F]/;

export type RatingRequest = Readonly<{ operationId: string; storeScore: number; deliveryScore: number | null; comment: string | null }>;

const invalid = () => new OrderHttpError("INVALID_REQUEST", 400);
const score = (value: unknown): number => {
  if (!Number.isSafeInteger(value) || (value as number) < 1 || (value as number) > 5) throw invalid();
  return value as number;
};

/** Exact body: operationId, storeScore, and optional deliveryScore/comment. Unknown fields are rejected. */
export function parseRatingRequest(value: unknown): RatingRequest {
  if (!value || typeof value !== "object" || Array.isArray(value)) throw invalid();
  const body = value as Record<string, unknown>;
  const allowed = ["comment", "deliveryScore", "operationId", "storeScore"];
  if (Object.keys(body).some(key => !allowed.includes(key))) throw invalid();
  if (typeof body.operationId !== "string" || !UUID_V4.test(body.operationId)) throw invalid();
  const deliveryScore = body.deliveryScore === undefined || body.deliveryScore === null ? null : score(body.deliveryScore);
  let comment: string | null = null;
  if (body.comment !== undefined && body.comment !== null) {
    if (typeof body.comment !== "string") throw invalid();
    const text = body.comment.trim();
    if (text.length > MAX_RATING_COMMENT || CONTROL_CHARS.test(text)) throw invalid();
    comment = text.length ? text : null;
  }
  return { operationId: body.operationId, storeScore: score(body.storeScore), deliveryScore, comment };
}

export type RatingEligibility = "ELIGIBLE" | "NOT_COMPLETED" | "WINDOW_CLOSED" | "DATA_INCONSISTENT";
export type DeliveryOutcome = "SUCCESS" | "UNSUCCESSFUL";

/** Only a COMPLETED order, inside 7 days of completedAt (server time). CANCELLED, REJECTED or active never. */
export function ratingEligibility(order: Record<string, any>, nowMillis: number): { eligibility: RatingEligibility;
  outcome: DeliveryOutcome | null; deadlineEpochMillis: number | null } {
  if (order.status !== "COMPLETED") return { eligibility: "NOT_COMPLETED", outcome: null, deadlineEpochMillis: null };
  const outcome = order.riderIntegration?.deliveryOutcome;
  const completedAt = order.completedAt instanceof Timestamp ? order.completedAt.toMillis() : null;
  if ((outcome !== "SUCCESS" && outcome !== "UNSUCCESSFUL") || completedAt === null)
    return { eligibility: "DATA_INCONSISTENT", outcome: null, deadlineEpochMillis: null };
  const deadline = completedAt + RATING_WINDOW_MILLIS;
  return { eligibility: nowMillis <= deadline ? "ELIGIBLE" : "WINDOW_CLOSED", outcome, deadlineEpochMillis: deadline };
}

/** SUCCESS requires both scores; UNSUCCESSFUL makes the delivery score optional. */
export function checkScoresForOutcome(request: RatingRequest, outcome: DeliveryOutcome): void {
  if (outcome === "SUCCESS" && request.deliveryScore === null) throw new OrderHttpError("DELIVERY_SCORE_REQUIRED", 422);
}

/** Hash of the rated content: the same operationId with other content is a conflict, never an overwrite. */
export function ratingPayloadHash(request: RatingRequest): string {
  return digest({ storeScore: request.storeScore, deliveryScore: request.deliveryScore, comment: request.comment });
}

export type ExistingRatingDecision = "REPLAY" | "IDEMPOTENCY_CONFLICT" | "ALREADY_RATED";
export function existingRatingDecision(existing: Record<string, any>, operationId: string, hash: string): ExistingRatingDecision {
  if (existing.operationId === operationId) return existing.payloadHash === hash ? "REPLAY" : "IDEMPOTENCY_CONFLICT";
  return "ALREADY_RATED";
}

/** Buyer view of its own rating. */
export function projectRating(data: Record<string, any>) {
  return { storeScore: data.storeScore, deliveryScore: data.deliveryScore ?? null, comment: data.comment ?? null,
    deliveryOutcome: data.deliveryOutcome,
    createdAtEpochMillis: data.createdAt instanceof Timestamp ? data.createdAt.toMillis() : null };
}

/** Public aggregate of a store: only count and average of the store score (no comments, buyers or single scores). */
export function projectStoreRating(storeId: string, data: Record<string, any> | undefined) {
  const count = Number.isSafeInteger(data?.storeCount) ? data!.storeCount as number : 0;
  const sum = Number.isSafeInteger(data?.storeSum) ? data!.storeSum as number : 0;
  return { storeId, count, average: count > 0 ? Math.round((sum / count) * 10) / 10 : null };
}
