import { Timestamp } from "firebase-admin/firestore";
import { validCoordinates } from "../delivery/routeReader";
import { OrderHttpError } from "./orderRequest";
import { buyerPaymentSummary } from "./buyerOrdersPolicy";

/** HU23: whitelist for the authenticated buyer, never the private Rider snapshot. */
export function projectBuyerTracking(orderId: string, data: Record<string, any>, now = Date.now()) {
  const invalid = (): never => { throw new OrderHttpError("DATA_INCONSISTENT", 503, true); };
  const statuses = ["PENDING_CONFIRMATION", "PREPARING", "READY_FOR_PICKUP", "IN_DELIVERY", "COMPLETED", "CANCELLED", "REJECTED"];
  if (data.orderId !== orderId || data.schemaVersion !== 1 || !statuses.includes(data.status)) invalid();
  const integration = data.riderIntegration;
  const assignment = integration?.assignment;
  const assigned = assignment != null;
  if (assigned && (typeof assignment.id !== "string" || !Number.isSafeInteger(assignment.version) ||
      assignment.version < 1 || typeof integration.rider?.displayName !== "string" || !integration.rider.displayName.trim())) invalid();
  const moving = data.status === "IN_DELIVERY";
  if (moving && !assigned) invalid();
  const outcome = data.status === "COMPLETED" ? integration?.deliveryOutcome ?? null : null;
  if (outcome !== null && outcome !== "SUCCESS" && outcome !== "UNSUCCESSFUL") invalid();
  let stage: string = data.status;
  if (data.status === "READY_FOR_PICKUP") {
    stage = assigned ? integration.status : "SEARCHING_RIDER";
    if (!["SEARCHING_RIDER", "ACCEPTED", "AT_MERCHANT"].includes(stage)) invalid();
  } else if (moving) {
    stage = integration?.status;
    if (!["ON_THE_WAY", "AT_CUSTOMER"].includes(stage)) invalid();
  }
  const sample = data.riderTracking;
  let position = null;
  let estimatedArrivalAtEpochMillis: number | null = null;
  // Hide coordinates before pickup, after termination, and from any former assignment.
  if (moving && assigned && sample && sample.assignmentId === assignment.id && sample.assignmentVersion === assignment.version &&
      sample.riderId === integration.rider?.id) {
    if (!validCoordinates(sample) || !(sample.recordedAt instanceof Timestamp) || !(sample.receivedAt instanceof Timestamp) ||
        typeof sample.accuracyMeters !== "number" || !Number.isFinite(sample.accuracyMeters) ||
        sample.accuracyMeters < 0 || sample.accuracyMeters > 500) invalid();
    position = { latitude: sample.latitude as number, longitude: sample.longitude as number, accuracyMeters: sample.accuracyMeters as number,
      recordedAtEpochMillis: sample.recordedAt.toMillis() as number, receivedAtEpochMillis: sample.receivedAt.toMillis() as number };
    if (sample.estimatedArrivalAt != null) {
      if (!(sample.estimatedArrivalAt instanceof Timestamp)) invalid();
      estimatedArrivalAtEpochMillis = sample.estimatedArrivalAt.toMillis();
    }
  }
  return { contractVersion: 1, orderId, status: data.status as string, stage, assigned,
    riderName: assigned ? integration.rider.displayName as string : null, deliveryOutcome: outcome as string | null,
    position, estimatedArrivalAtEpochMillis, serverTimeEpochMillis: now,
    // HU23 (D-A2, additive): fixed points frozen in the order itself, never the buyer's current address book.
    storeLocation: snapshotPoint(data.pickupSnapshot), destinationLocation: snapshotPoint(data.dropoffSnapshot),
    // HU23 (additive): same payment view as the detail, so the tracking screen needs no second request.
    payment: buyerPaymentSummary(data) };
}

/** A missing or invalid snapshot point is omitted (null): the map draws only what the order really stores. */
function snapshotPoint(snapshot: unknown): { latitude: number; longitude: number } | null {
  const location = (snapshot as { location?: { latitude?: unknown; longitude?: unknown } } | undefined)?.location;
  if (!location || typeof location.latitude !== "number" || typeof location.longitude !== "number") return null;
  const point = { latitude: location.latitude, longitude: location.longitude };
  return validCoordinates(point) ? point : null;
}
