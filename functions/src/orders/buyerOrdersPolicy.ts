import { Timestamp } from "firebase-admin/firestore";
import { digest, validId } from "../access/commercialAccessPolicy";
import { MAX_ORDER_EPOCH_MILLIS, orderText } from "./orderModels";
import { REJECTION_REASONS, RejectionReason } from "./orderDecisionPolicy";
import { OrderHttpError } from "./orderRequest";
import { optionalCounter, validatedOrderCore } from "./storeOrdersPolicy";

/** HU17 read vocabulary. HU17 never writes statuses; HU18–HU23 add transitions (HU19: PENDING_CONFIRMATION → PREPARING). */
export const ACTIVE_ORDER_STATUSES = ["PENDING_CONFIRMATION", "PREPARING", "READY_FOR_PICKUP", "IN_DELIVERY"] as const;
export const HISTORICAL_ORDER_STATUSES = ["COMPLETED", "CANCELLED", "REJECTED"] as const;
export type OrderPhase = "ACTIVE" | "HISTORICAL";
export const DEFAULT_BUYER_PAGE_SIZE = 20;
export const MAX_BUYER_PAGE_SIZE = 50;
/** Documents read per Firestore query and per request. Bounds billable reads; select() only trims transfer. */
export const BUYER_SCAN_BATCH = 50;
export const BUYER_SCAN_BUDGET = 200;
/** Lines shown on a list row, taken in snapshot order from the HU16 historical items; the rest is «+N más». */
export const BUYER_ITEM_PREVIEW = 2;
/** Fields the projections need; everything else (buyer identity, hashes, quote) is never read into the response. */
export const BUYER_ORDER_FIELDS = ["schemaVersion", "orderId", "buyerUid", "status", "createdAt", "items", "subtotalMinor",
  "deliveryFeeMinor","tipMinor", "totalMinor", "currency", "paymentMethod","paymentStatus", "storeSnapshot", "businessSnapshot", "riderIntegration.deliveryOutcome"] as const;

const inconsistent = (): never => { throw new OrderHttpError("DATA_INCONSISTENT", 503, true); };

/** A present, well-formed but unknown status is shown as ACTIVE (N1); missing/null/malformed is an inconsistency. */
export function classifyStatus(status: unknown): { status: string; phase: OrderPhase; known: boolean } {
  if (typeof status !== "string" || !/^[A-Z][A-Z0-9_]{1,63}$/.test(status)) return inconsistent();
  if ((ACTIVE_ORDER_STATUSES as readonly string[]).includes(status)) return { status, phase: "ACTIVE", known: true };
  if ((HISTORICAL_ORDER_STATUSES as readonly string[]).includes(status)) return { status, phase: "HISTORICAL", known: true };
  return { status, phase: "ACTIVE", known: false };
}

function snapshotName(snapshot: unknown): string {
  if (!snapshot || typeof snapshot !== "object") return inconsistent();
  return orderText((snapshot as Record<string, unknown>).name);
}

/** List row: no buyer identity, addresses, contacts, hashes or quote evidence. */
export function projectBuyerOrderSummary(id: string, data: Record<string, any>, uid: string) {
  try {
    if (data.buyerUid !== uid) throw new Error();
    const core = validatedOrderCore(id, data), state = classifyStatus(data.status);
    return { orderId: id, createdAtEpochMillis: core.createdAtEpochMillis, status: state.status, phase: state.phase,
      statusKnown: state.known, storeName: snapshotName(data.storeSnapshot), businessName: snapshotName(data.businessSnapshot),
      itemCount: core.items.reduce((sum: number, item: { quantity: number }) => sum + item.quantity, 0),
      itemPreview: core.items.slice(0, BUYER_ITEM_PREVIEW).map((item: { name: string; quantity: number }) =>
        ({ name: item.name, quantity: item.quantity })),
      itemLineCount: core.items.length,
      totalMinor: core.totalMinor, currency: core.currency,
      ...(data.riderIntegration?.deliveryOutcome ?
        { deliveryOutcome: buyerDeliveryOutcome(data) } : {}) };
  } catch (error) {
    if (error instanceof OrderHttpError) throw error;
    return inconsistent();
  }
}

function buyerDeliveryOutcome(data: Record<string, any>): "SUCCESS" | "UNSUCCESSFUL" {
  const outcome = data.riderIntegration?.deliveryOutcome;
  if (data.status !== "COMPLETED" || (outcome !== "SUCCESS" && outcome !== "UNSUCCESSFUL")) return inconsistent();
  return outcome;
}

function optionalText(value: unknown): string | null {
  if (value === null || value === undefined || value === "") return null;
  return orderText(value);
}

/**
 * HU19: reason stored by the manager decision, visible only to the order's buyer. Historical or malformed values
 * degrade to null instead of making the whole detail inconsistent; the deciding actor is never exposed.
 */
function buyerRejection(data: Record<string, any>): { rejectionReason: RejectionReason | null; rejectionExplanation: string | null } {
  const reason = REJECTION_REASONS.includes(data.rejectionReason) ? data.rejectionReason as RejectionReason : null;
  let explanation: string | null = null;
  if (reason === "OTHER" && typeof data.rejectionExplanation === "string") {
    try {
      const text = orderText(data.rejectionExplanation).trim();
      if (text.length >= 3 && text.length <= 300) explanation = text;
    } catch {
      explanation = null;
    }
  }
  return { rejectionReason: reason, rejectionExplanation: explanation };
}

/** Detail keeps the HU16 historical snapshots by value; coordinates, buyer data and actors are excluded. */
export function projectBuyerOrderDetail(id: string, data: Record<string, any>, uid: string, history: Array<Record<string, any>>) {
  const summary = projectBuyerOrderSummary(id, data, uid);
  try {
    const core = validatedOrderCore(id, data), store = data.storeSnapshot, pickup = data.pickupSnapshot, dropoff = data.dropoffSnapshot;
    if(data.paymentStatus!=="PENDING"&&data.paymentStatus!=="PAID")throw new Error();
    if (!pickup || !dropoff || typeof pickup !== "object" || typeof dropoff !== "object") throw new Error();
    const statusHistory = history.map(entry => {
      if (entry.schemaVersion !== 1 || !(entry.occurredAt instanceof Timestamp)) throw new Error();
      const occurredAtEpochMillis = Math.floor(entry.occurredAt.toMillis());
      if (occurredAtEpochMillis < 1 || occurredAtEpochMillis > MAX_ORDER_EPOCH_MILLIS) throw new Error();
      const state = classifyStatus(entry.toStatus);
      return { status: state.status, statusKnown: state.known, occurredAtEpochMillis };
    }).sort((a, b) => a.occurredAtEpochMillis - b.occurredAtEpochMillis);
    if (statusHistory.length === 0) throw new Error();
    const hasEstimate=["PREPARING","READY_FOR_PICKUP"].includes(summary.status);
    const estimatedReadyAtEpochMillis = hasEstimate ?
      (data.estimatedReadyAt instanceof Timestamp ? data.estimatedReadyAt.toMillis() : (()=>{throw new Error();})()) : null;
    const estimatedPreparationMinutes = hasEstimate && Number.isInteger(data.estimatedPreparationMinutes) &&
      data.estimatedPreparationMinutes >= 5 && data.estimatedPreparationMinutes <= 180 ? data.estimatedPreparationMinutes : null;
    if(hasEstimate && estimatedPreparationMinutes === null)throw new Error();
    // HU20: minutes added through extensions; legacy replacements are not counted and never shown as extensions.
    const extension = hasEstimate ? { preparationExtendedMinutes: optionalCounter(data.preparationExtendedMinutes) } : {};
    return { ...summary, storePhone: optionalText(store.phone), pickupAddressText: orderText(pickup.addressText),
      delivery: { label: optionalText(dropoff.label), addressText: orderText(dropoff.addressText),
        reference: optionalText(dropoff.reference), instructions: optionalText(dropoff.instructions) },
      items: core.items, subtotalMinor: core.subtotalMinor, deliveryFeeMinor: core.deliveryFeeMinor,tipMinor:core.tipMinor,
      paymentMethod: core.paymentMethod,paymentStatus:data.paymentStatus,
      // E4 (additive): who registered the payment and whether a collection is under review; never amounts or actors.
      // E5.4a: a reconciled full collection is still "registered on delivery" for the buyer.
      paymentSource: buyerPaymentSource(data),
      paymentReview: buyerPaymentReview(data), paymentExcess: buyerPaymentExcess(data), statusHistory, estimatedPreparationMinutes, estimatedReadyAtEpochMillis,
      ...extension, ...(summary.status === "REJECTED" ? buyerRejection(data) : {}) };
  } catch (error) {
    if (error instanceof OrderHttpError) throw error;
    return inconsistent();
  }
}

export type BuyerOrdersCursor = Readonly<{ v: 1; phase: OrderPhase; subject: string; anchorId: string }>;
const cursorSubject = (uid: string) => digest(["buyer-orders-cursor-v1", uid]);
/** Opaque pointer to the LAST EXAMINED document. digest() is an unkeyed SHA-256: it binds, it does not authenticate;
 * the reader re-validates the anchor against the authenticated UID, so a forged cursor can only reach the caller's orders. */
export function encodeBuyerOrdersCursor(uid: string, phase: OrderPhase, anchorId: string): string {
  return Buffer.from(JSON.stringify({ v: 1, phase, subject: cursorSubject(uid), anchorId })).toString("base64url");
}
export function parseBuyerOrdersQuery(query: Record<string, unknown>, uid: string):
  { phase: OrderPhase; pageSize: number; cursor: BuyerOrdersCursor | null } {
  if (Object.keys(query).some(key => !["phase", "pageSize", "cursor"].includes(key))) throw new OrderHttpError("INVALID_REQUEST", 400);
  const phase = query.phase;
  if (phase !== "ACTIVE" && phase !== "HISTORICAL") throw new OrderHttpError("INVALID_REQUEST", 400);
  const size = query.pageSize;
  if (size !== undefined && (typeof size !== "string" || !/^[1-9][0-9]?$/.test(size) || Number(size) > MAX_BUYER_PAGE_SIZE))
    throw new OrderHttpError("INVALID_REQUEST", 400);
  let cursor: BuyerOrdersCursor | null = null;
  if (query.cursor !== undefined) {
    try {
      if (typeof query.cursor !== "string" || query.cursor.length > 1024 || !/^[A-Za-z0-9_-]+$/.test(query.cursor)) throw new Error();
      const raw = JSON.parse(Buffer.from(query.cursor, "base64url").toString("utf8"));
      if (!raw || Array.isArray(raw) || Object.keys(raw).sort().join(",") !== "anchorId,phase,subject,v" || raw.v !== 1 ||
        raw.phase !== phase || raw.subject !== cursorSubject(uid) || typeof raw.anchorId !== "string" || !/^[0-9a-f]{64}$/.test(raw.anchorId) ||
        encodeBuyerOrdersCursor(uid, phase, raw.anchorId) !== query.cursor) throw new Error();
      cursor = Object.freeze(raw);
    } catch { throw new OrderHttpError("INVALID_CURSOR", 400); }
  }
  return { phase, pageSize: size === undefined ? DEFAULT_BUYER_PAGE_SIZE : Number(size), cursor };
}
/** Order IDs are SHA-256 hex (HU16); anything else is reported as not found, never as a distinct validation error. */
export function buyerOrderId(value: string): string | null {
  return validId(value) && /^[0-9a-f]{64}$/.test(value) ? value : null;
}

/** E4: who registered the payment as seen by the buyer (a reconciled full collection is still "RIDER"). */
function buyerPaymentSource(data: Record<string, any>): "RIDER" | null {
  return ["RIDER", "RECONCILED"].includes(data.paymentCollection?.source) ? "RIDER" : null;
}

/**
 * HU23 (additive): the same buyer payment view as the order detail, for the tracking screen. Authoritative stored
 * values only (never recomputed); an unexpected payment shape yields null so the client shows a neutral summary.
 */
export function buyerPaymentSummary(data: Record<string, any>) {
  if (data.paymentMethod !== "CASH_ON_DELIVERY" || !["PENDING", "PAID"].includes(data.paymentStatus) ||
      !Number.isSafeInteger(data.totalMinor) || data.totalMinor < 1 || data.currency !== "PEN") return null;
  return { method: data.paymentMethod as string, status: data.paymentStatus as string, totalMinor: data.totalMinor as number,
    currency: data.currency as string, source: buyerPaymentSource(data), review: buyerPaymentReview(data), excess: buyerPaymentExcess(data) };
}

/** E5.4a: OPEN while under review; INCOMPLETE once resolved as not fully collected (no partial amounts shown). */
function buyerPaymentReview(data: Record<string, any>): "OPEN" | "INCOMPLETE" | null {
  const review = data.collectionReview;
  if (review?.status === "OPEN") return "OPEN";
  if (review?.status === "RESOLVED" && review.resolution?.outcome === "NOT_FULLY_COLLECTED" && data.paymentStatus === "PENDING") return "INCOMPLETE";
  return null;
}
/** E5.4a: the buyer's own overpayment and whether it is still owed; never actors or evidence. */
function buyerPaymentExcess(data: Record<string, any>): { amountMinor: number; status: "PENDING_REFUND" | "REFUNDED" } | null {
  const r = data.collectionReview?.status === "RESOLVED" ? data.collectionReview.resolution : null;
  if (!r || !Number.isSafeInteger(r.excessMinor) || r.excessMinor < 1 || !["PENDING_REFUND", "REFUNDED"].includes(r.excessStatus)) return null;
  return { amountMinor: r.excessMinor, status: r.excessStatus };
}
