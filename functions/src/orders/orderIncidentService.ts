import { DocumentReference, Firestore, Timestamp, Transaction } from "firebase-admin/firestore";
import type { Auth } from "firebase-admin/auth";
import { CommercialAccessService } from "../access/commercialAccessService";
import { validId } from "../access/commercialAccessPolicy";
import type { CommercialIdentity } from "../auth/verifyBuyerToken";
import { buyerOrderId } from "./buyerOrdersPolicy";
import { OrderHttpError } from "./orderRequest";
import { requireFoodAdmin } from "./adminAccess";
import { permitQuotaError, permitUsable, PERMIT_SLOTS, PERMIT_TTL_MILLIS, projectPermit } from "./incidentUploadPolicy";
import { activeKey, ACTIVE_INCIDENT_STATUSES, AdminIncidentCommand, allowedIncidentTypes, IncidentRequest,
  incidentPayloadHash, incidentWindowOpen, nextIncidentStatus, projectIncident, ReporterRole } from "./orderIncidentPolicy";

/** Verified evidence object (Storage is not transactional: it is checked before, and pinned by generation). */
export type VerifiedEvidence = Readonly<{ slot: string; path: string; generation: string; size: number }>;
export interface EvidenceVerifier {
  /** null when the object is missing, not a structurally valid JPEG, too big or outside that permit's folder. */
  verify(uid: string, orderId: string, permitId: string, slot: string): Promise<VerifiedEvidence | null>;
}

type Reporter = Readonly<{ role: "BUYER" | "STORE"; uid: string; storeId?: string }>;

/**
 * HU26: incidents live in food_orders/{orderId}/incidents and are written only here. One ACTIVE incident per order, role
 * and type through incident_keys/{role_type}; a retry with the same operationId and content returns the same incident.
 */
export class OrderIncidentService {
  private readonly access: CommercialAccessService;
  constructor(private readonly db: Firestore, auth: Auth, private readonly evidence: EvidenceVerifier,
    private readonly now: () => number = Date.now) {
    this.access = new CommercialAccessService(db, auth);
  }

  private async authorizedOrder(tx: Transaction, reporter: Reporter, actor: CommercialIdentity | null, rawOrderId: string) {
    const orderId = buyerOrderId(rawOrderId);
    if (!orderId) throw new OrderHttpError("ORDER_NOT_FOUND", 404);
    let businessId: string | null = null, assignmentId: string | null = null;
    if (reporter.role === "STORE") {
      if (!reporter.storeId || !validId(reporter.storeId) || !actor) throw new OrderHttpError("ORDER_NOT_FOUND", 404);
      ({ businessId, assignmentId } = await this.access.requireStoreOrderReader(tx, actor, reporter.storeId));
    }
    const ref = this.db.doc(`food_orders/${orderId}`);
    const order = (await tx.get(ref)).data();
    if (!order || order.orderId !== orderId || order.schemaVersion !== 1) throw new OrderHttpError("ORDER_NOT_FOUND", 404);
    if (reporter.role === "BUYER" && order.buyerUid !== reporter.uid) throw new OrderHttpError("ORDER_NOT_FOUND", 404);
    if (reporter.role === "STORE" && (order.storeId !== reporter.storeId || order.businessId !== businessId))
      throw new OrderHttpError("ORDER_NOT_FOUND", 404);
    return { orderId, ref, order, assignmentId };
  }

  async report(reporter: Reporter, actor: CommercialIdentity | null, rawOrderId: string, request: IncidentRequest) {
    const hash = incidentPayloadHash(request);
    const orderId = buyerOrderId(rawOrderId);
    if (!orderId) throw new OrderHttpError("ORDER_NOT_FOUND", 404);
    // Evidence is verified BEFORE the transaction and pinned by generation (an object replaced later is detectable).
    const evidence: VerifiedEvidence[] = [];
    for (const slot of request.evidenceSlots) {
      const verified = await this.evidence.verify(reporter.uid, orderId, request.evidencePermitId!, slot);
      if (!verified) throw new OrderHttpError("EVIDENCE_INVALID", 422);
      evidence.push(verified);
    }
    return this.db.runTransaction(async tx => {
      const { ref, order } = await this.authorizedOrder(tx, reporter, actor, orderId);
      const incidentRef = ref.collection("incidents").doc(request.operationId);
      const keyRef = ref.collection("incident_keys").doc(activeKey(reporter.role, request.type));
      const permitRef = request.evidencePermitId ? this.db.doc(`incident_upload_permits/${request.evidencePermitId}`) : null;
      const [existingSnap, keySnap, permitSnap] = await Promise.all([tx.get(incidentRef), tx.get(keyRef),
        permitRef ? tx.get(permitRef) : Promise.resolve(null)]);
      const existing = existingSnap.data();
      if (existing) {
        if (existing.reporterUid !== reporter.uid || existing.payloadHash !== hash) throw new OrderHttpError("IDEMPOTENCY_CONFLICT", 409);
        return { contractVersion: 1, replayed: true, incident: projectIncident(incidentRef.id, existing) };
      }
      if (permitRef) {
        // The permit must be THIS reporter's, for this order and role, still usable: never another report's photos.
        const permit = permitSnap?.data();
        if (!permit || permit.uid !== reporter.uid || permit.orderId !== orderId || permit.role !== reporter.role ||
            (reporter.role === "STORE" && permit.storeId !== reporter.storeId)) throw new OrderHttpError("EVIDENCE_INVALID", 422);
        if (!permitUsable(permit, this.now())) throw new OrderHttpError("UPLOAD_PERMIT_EXPIRED", 409);
      }
      if (evidence.length) {
        // A photo already linked to another report of this reporter is never reused for a new one.
        const own = (await tx.get(ref.collection("incidents").where("reporterUid", "==", reporter.uid))).docs;
        const used = new Set(own.flatMap(d => (d.get("evidence") ?? []).map((e: VerifiedEvidence) => e.path)));
        if (evidence.some(e => used.has(e.path))) throw new OrderHttpError("EVIDENCE_ALREADY_USED", 409);
      }
      if (!incidentWindowOpen(order, this.now())) throw new OrderHttpError("INCIDENT_WINDOW_CLOSED", 409);
      if (!allowedIncidentTypes(order, reporter.role).includes(request.type)) throw new OrderHttpError("INCIDENT_TYPE_NOT_ALLOWED", 409);
      const key = keySnap.data();
      if (key?.activeIncidentId) {
        const active = (await tx.get(ref.collection("incidents").doc(key.activeIncidentId))).data();
        if (active && (ACTIVE_INCIDENT_STATUSES as readonly string[]).includes(active.status))
          // Another responsable's report is never revealed: same code, no id.
          throw new OrderHttpError("INCIDENT_ALREADY_OPEN", 409);
      }
      const at = Timestamp.fromMillis(this.now());
      const incident = { schemaVersion: 1, orderId, storeId: order.storeId, businessId: order.businessId,
        reporterRole: reporter.role, reporterUid: reporter.uid, type: request.type, description: request.description,
        evidence, status: "OPEN", operationId: request.operationId, payloadHash: hash, createdAt: at, updatedAt: at };
      tx.create(incidentRef, incident);
      tx.set(keyRef, { activeIncidentId: incidentRef.id, updatedAt: at });
      if (permitRef) tx.update(permitRef, { status: "CONSUMED", incidentId: incidentRef.id, consumedAt: at });
      tx.create(incidentRef.collection("history").doc("created"),
        { schemaVersion: 1, toStatus: "OPEN", actorRole: reporter.role, occurredAt: at });
      return { contractVersion: 1, replayed: false, incident: projectIncident(incidentRef.id, incident) };
    });
  }

  /**
   * Upload permit for one report attempt. Same permitId = same permit (stable retry). The actor is authorized with the
   * same order policy as the report; limits stop unbounded generation. A permit grants Storage writes only.
   */
  async createPermit(reporter: Reporter, actor: CommercialIdentity | null, rawOrderId: string, permitId: string) {
    return this.db.runTransaction(async tx => {
      const { orderId, order, assignmentId } = await this.authorizedOrder(tx, reporter, actor, rawOrderId);
      const ref = this.db.doc(`incident_upload_permits/${permitId}`);
      const [existingSnap, ownSnap] = await Promise.all([tx.get(ref),
        tx.get(this.db.collection("incident_upload_permits").where("uid", "==", reporter.uid).where("orderId", "==", orderId))]);
      const existing = existingSnap.data();
      if (existing) {
        if (existing.uid !== reporter.uid || existing.orderId !== orderId || existing.role !== reporter.role)
          throw new OrderHttpError("IDEMPOTENCY_CONFLICT", 409);
        return projectPermit(permitId, existing);
      }
      if (!incidentWindowOpen(order, this.now()) || allowedIncidentTypes(order, reporter.role).length === 0)
        throw new OrderHttpError("INCIDENT_WINDOW_CLOSED", 409);
      const quota = permitQuotaError(ownSnap.docs.map(d => d.data()), this.now());
      if (quota) throw new OrderHttpError(quota, 429);
      const at = Timestamp.fromMillis(this.now());
      const permit = { schemaVersion: 1, uid: reporter.uid, orderId, role: reporter.role, storeId: reporter.storeId ?? null,
        // STORE: the assignment that authorized it; Storage Rules re-check it on every upload (immediate revocation).
        assignmentId,
        status: "ACTIVE", slots: [...PERMIT_SLOTS], createdAt: at, expiresAt: Timestamp.fromMillis(this.now() + PERMIT_TTL_MILLIS) };
      tx.create(ref, permit);
      return projectPermit(permitId, permit);
    });
  }

  /** Admin-only evidence bytes (no public or long-lived URL is ever issued). */
  async adminEvidence(actor: CommercialIdentity, rawOrderId: string, incidentId: string, slot: string, read: (path: string, generation: string) => Promise<Buffer>) {
    requireFoodAdmin(actor);
    const orderId = buyerOrderId(rawOrderId);
    if (!orderId || !validId(incidentId) || !/^[1-3]$/.test(slot)) throw new OrderHttpError("EVIDENCE_NOT_FOUND", 404);
    const incident = (await this.db.doc(`food_orders/${orderId}/incidents/${incidentId}`).get()).data();
    const item = (incident?.evidence ?? []).find((e: VerifiedEvidence) => e.slot === slot) as VerifiedEvidence | undefined;
    if (!item) throw new OrderHttpError("EVIDENCE_NOT_FOUND", 404);
    return read(item.path, item.generation); // pinned generation: a replaced object is never served
  }

  /** Reporter's own incidents of that order (a responsable sees the store's, never the buyer's description). */
  async list(reporter: Reporter, actor: CommercialIdentity | null, rawOrderId: string) {
    return this.db.runTransaction(async tx => {
      const { ref } = await this.authorizedOrder(tx, reporter, actor, rawOrderId);
      const docs = (await tx.get(ref.collection("incidents").where("reporterRole", "==", reporter.role).limit(50))).docs;
      return { contractVersion: 1, incidents: docs.map(d => projectIncident(d.id, d.data()))
        .sort((a, b) => (b.createdAtEpochMillis ?? 0) - (a.createdAtEpochMillis ?? 0)) };
    }, { readOnly: true });
  }

  /** Admin queue (bounded); filters by status. Needs the collection-group index on incidents(status, createdAt). */
  async adminList(actor: CommercialIdentity, status: unknown) {
    requireFoodAdmin(actor);
    const statuses = ["OPEN", "IN_REVIEW", "RESOLVED", "DISMISSED"];
    if (status !== undefined && (typeof status !== "string" || !statuses.includes(status))) throw new OrderHttpError("INVALID_REQUEST", 400);
    const snap = await this.db.collectionGroup("incidents").where("status", "in", status ? [status] : ["OPEN", "IN_REVIEW"])
      .orderBy("createdAt", "asc").limit(51).get();
    return { contractVersion: 1, truncated: snap.size > 50, incidents: snap.docs.slice(0, 50).map(d => ({
      ...projectIncident(d.id, d.data()), storeId: d.get("storeId"), evidence: (d.get("evidence") ?? []).map((e: VerifiedEvidence) =>
        ({ slot: e.slot, size: e.size })) })) };
  }

  async adminTransition(actor: CommercialIdentity, rawOrderId: string, incidentId: string, command: AdminIncidentCommand) {
    requireFoodAdmin(actor);
    const orderId = buyerOrderId(rawOrderId);
    if (!orderId || !validId(incidentId)) throw new OrderHttpError("INCIDENT_NOT_FOUND", 404);
    return this.db.runTransaction(async tx => {
      const incidentRef = this.db.doc(`food_orders/${orderId}/incidents/${incidentId}`);
      const historyRef = incidentRef.collection("history").doc(command.operationId);
      const [snap, historySnap] = await Promise.all([tx.get(incidentRef), tx.get(historyRef)]);
      const incident = snap.data();
      if (!incident) throw new OrderHttpError("INCIDENT_NOT_FOUND", 404);
      const previous = historySnap.data();
      if (previous) {
        if (previous.action !== command.action || previous.note !== command.note || previous.actorUid !== actor.uid)
          throw new OrderHttpError("IDEMPOTENCY_CONFLICT", 409);
        return { contractVersion: 1, replayed: true, incident: projectIncident(incidentId, incident) };
      }
      const next = nextIncidentStatus(incident.status, command.action);
      if (!next) throw new OrderHttpError("INCIDENT_STATE_CHANGED", 409);
      const at = Timestamp.fromMillis(this.now());
      const update: Record<string, any> = { status: next, updatedAt: at };
      if (next === "RESOLVED" || next === "DISMISSED") Object.assign(update, { resolutionNote: command.note, resolvedAt: at });
      tx.update(incidentRef, update);
      tx.create(historyRef, { schemaVersion: 1, action: command.action, fromStatus: incident.status, toStatus: next,
        note: command.note, actorUid: actor.uid, actorRole: "ADMIN", occurredAt: at });
      // A closed incident frees its key: a later NEW report of the same type is possible and fully traceable.
      if (next !== "IN_REVIEW") tx.set(this.db.doc(`food_orders/${orderId}/incident_keys/${activeKey(incident.reporterRole, incident.type)}`),
        { activeIncidentId: null, updatedAt: at });
      return { contractVersion: 1, replayed: false, incident: projectIncident(incidentId, { ...incident, ...update }) };
    });
  }
}

/**
 * D-B6: operational incident created inside the SAME transaction that applies COMPLETED_UNSUCCESSFULLY. The Rider event
 * itself is deduplicated by rider_events/{eventId}, and the incident id is derived from it, so retries never duplicate.
 * It is not a financial review: a collection mismatch keeps using collectionReview/conciliation.
 */
export function createDeliveryFailedIncident(tx: Transaction, orderRef: DocumentReference, order: Record<string, any>,
  event: { eventId: string; assignmentId: string; assignmentVersion: number; reason?: string | null }, at: Timestamp) {
  const id = `system_${event.eventId}`.slice(0, 128);
  const incidentRef = orderRef.collection("incidents").doc(id);
  tx.create(incidentRef, { schemaVersion: 1, orderId: order.orderId, storeId: order.storeId, businessId: order.businessId,
    reporterRole: "SYSTEM", reporterUid: "CHASKI_RIDER", type: "DELIVERY_FAILED",
    description: event.reason ? `Entrega no exitosa: ${event.reason}` : "Entrega no exitosa informada por Chaski Rider.",
    evidence: [], status: "OPEN", riderEventId: event.eventId,
    assignment: { id: event.assignmentId, version: event.assignmentVersion }, createdAt: at, updatedAt: at });
  tx.set(orderRef.collection("incident_keys").doc(activeKey("SYSTEM" as ReporterRole, "DELIVERY_FAILED")),
    { activeIncidentId: id, updatedAt: at });
  tx.create(incidentRef.collection("history").doc("created"), { schemaVersion: 1, toStatus: "OPEN", actorRole: "SYSTEM", occurredAt: at });
}
