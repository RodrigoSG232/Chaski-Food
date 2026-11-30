import { FieldValue, Firestore, Timestamp } from "firebase-admin/firestore";
import { buyerOrderId } from "./buyerOrdersPolicy";
import { OrderHttpError } from "./orderRequest";
import { checkScoresForOutcome, existingRatingDecision, projectRating, projectStoreRating, ratingEligibility,
  ratingPayloadHash, RatingRequest } from "./orderRatingPolicy";
import { validId } from "../access/commercialAccessPolicy";

/**
 * HU27: one rating per COMPLETED order of the authenticated buyer. The order is the only authority for buyer, store,
 * business, assignment and rider; the client only sends scores and an operationId. The rating document and the store
 * aggregate are written in the same transaction, so a retry or a concurrent second device never counts twice.
 */
export class OrderRatingService {
  constructor(private readonly db: Firestore, private readonly now: () => number = Date.now) {}

  private async ownOrder(tx: FirebaseFirestore.Transaction, uid: string, rawId: string) {
    const id = buyerOrderId(rawId);
    if (!id) throw new OrderHttpError("ORDER_NOT_FOUND", 404);
    const ref = this.db.doc(`food_orders/${id}`);
    const order = (await tx.get(ref)).data();
    // Another buyer's order is indistinguishable from a missing one.
    if (!order || order.buyerUid !== uid || order.orderId !== id || order.schemaVersion !== 1)
      throw new OrderHttpError("ORDER_NOT_FOUND", 404);
    return { id, ref, order };
  }

  async get(uid: string, rawId: string) {
    return this.db.runTransaction(async tx => {
      const { ref, order } = await this.ownOrder(tx, uid, rawId);
      const existing = (await tx.get(ref.collection("rating").doc("current"))).data();
      const window = ratingEligibility(order, this.now());
      if (window.eligibility === "DATA_INCONSISTENT") throw new OrderHttpError("DATA_INCONSISTENT", 503, true);
      return { contractVersion: 1, status: existing ? "RATED" : window.eligibility, deliveryOutcome: window.outcome,
        deadlineEpochMillis: window.deadlineEpochMillis, rating: existing ? projectRating(existing) : null };
    }, { readOnly: true });
  }

  async submit(uid: string, rawId: string, request: RatingRequest) {
    const hash = ratingPayloadHash(request);
    return this.db.runTransaction(async tx => {
      const { id, ref, order } = await this.ownOrder(tx, uid, rawId);
      const ratingRef = ref.collection("rating").doc("current");
      const existing = (await tx.get(ratingRef)).data();
      if (existing) {
        const decision = existingRatingDecision(existing, request.operationId, hash);
        if (decision === "REPLAY") return { contractVersion: 1, outcome: "RATED", replayed: true, rating: projectRating(existing) };
        throw new OrderHttpError(decision, 409);
      }
      const window = ratingEligibility(order, this.now());
      if (window.eligibility === "NOT_COMPLETED") throw new OrderHttpError("ORDER_NOT_RATEABLE", 409);
      if (window.eligibility === "WINDOW_CLOSED") throw new OrderHttpError("RATING_WINDOW_CLOSED", 409);
      if (window.eligibility !== "ELIGIBLE" || !validId(order.storeId) || !validId(order.businessId))
        throw new OrderHttpError("DATA_INCONSISTENT", 503, true);
      checkScoresForOutcome(request, window.outcome!);
      const assignment = order.riderIntegration?.assignment;
      const riderId = order.riderIntegration?.rider?.id;
      const aggregateRef = this.db.doc(`store_ratings/${order.storeId}`);
      const at = Timestamp.fromMillis(this.now());
      const rating = { schemaVersion: 1, orderId: id, buyerUid: uid, storeId: order.storeId, businessId: order.businessId,
        storeScore: request.storeScore, deliveryScore: request.deliveryScore, comment: request.comment,
        deliveryOutcome: window.outcome,
        // Identity of the delivery service rated, derived from the order (RID-06: Rider may consume it later).
        assignment: assignment && typeof assignment.id === "string" ? { id: assignment.id, version: assignment.version ?? null } : null,
        riderId: typeof riderId === "string" ? riderId : null,
        operationId: request.operationId, payloadHash: hash, createdAt: at };
      tx.create(ratingRef, rating);
      tx.set(aggregateRef, { schemaVersion: 1, storeId: order.storeId, businessId: order.businessId,
        storeSum: FieldValue.increment(request.storeScore), storeCount: FieldValue.increment(1),
        ...(request.deliveryScore !== null ? { deliverySum: FieldValue.increment(request.deliveryScore),
          deliveryCount: FieldValue.increment(1) } : {}),
        updatedAt: at }, { merge: true });
      return { contractVersion: 1, outcome: "RATED", replayed: false, rating: projectRating(rating) };
    });
  }

  /** Public aggregates for up to 30 stores in one read batch (avoids one request per card). */
  async storeRatings(storeIds: string[]) {
    const ids = [...new Set(storeIds)];
    if (ids.length === 0 || ids.length > 30 || !ids.every(validId)) throw new OrderHttpError("INVALID_REQUEST", 400);
    const docs = await this.db.getAll(...ids.map(id => this.db.doc(`store_ratings/${id}`)));
    return { contractVersion: 1, stores: docs.map((doc, index) => projectStoreRating(ids[index], doc.data())) };
  }
}
