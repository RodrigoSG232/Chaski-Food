import { FieldValue, Firestore } from "firebase-admin/firestore";
import { CommercialIdentity } from "../auth/verifyBuyerToken";
import { CommercialAccessError, digest, validId } from "../access/commercialAccessPolicy";
import { requireFoodAdmin } from "../orders/adminAccess";

/**
 * D-C9 (HU07): administrative business suspension with its store cascade, executed by foodApi.
 * - Authorization: requireFoodAdmin (admin claim + verified email); Admin SDK bypasses security rules, so this is the gate.
 * - Atomicity: business + every ACTIVE store + one audit per change are written in ONE transaction, or nothing.
 * - Limits: 2 + 2·N writes; N is capped (MAX_ACTIVE_STORES) far below Firestore's per-transaction write limit and the
 *   operation fails closed above it instead of suspending partially.
 * - Idempotency: the receipt `audit_logs/suspension_{operationId}` replays the original result; a reused operationId
 *   with another payload is rejected.
 * - Orders are never modified: accepted orders keep their flow; new orders are refused by eligibility (BUSINESS_SUSPENDED).
 * - F8: store creation/activation (StoreLifecycleService) also writes the business document, so it can never interleave
 *   with this transaction (a store inserted after the query would otherwise escape the cascade).
 */
export const MAX_ACTIVE_STORES = 200;
export type SuspensionCommand = { operationId: string; businessId: string; reason: string };

export function parseSuspensionCommand(body: unknown): SuspensionCommand {
  if (!body || typeof body !== "object" || Array.isArray(body)) throw new CommercialAccessError("INVALID_REQUEST", 400);
  const raw = body as Record<string, unknown>;
  if (Object.keys(raw).sort().join(",") !== "businessId,operationId,reason" || !validId(raw.businessId) ||
      typeof raw.operationId !== "string" || !/^[A-Za-z0-9-]{8,64}$/.test(raw.operationId) ||
      typeof raw.reason !== "string" || !raw.reason.trim() || raw.reason.trim().length > 500)
    throw new CommercialAccessError("INVALID_REQUEST", 400);
  return { operationId: raw.operationId, businessId: raw.businessId as string, reason: raw.reason.trim() };
}

export class BusinessSuspensionService {
  constructor(private readonly db: Firestore) {}

  async suspend(actor: CommercialIdentity, command: SuspensionCommand) {
    requireFoodAdmin(actor);
    const requestHash = digest({ actor: actor.uid, ...command });
    const receiptRef = this.db.doc(`audit_logs/suspension_${command.operationId}`);
    return this.db.runTransaction(async tx => {
      const receipt = (await tx.get(receiptRef)).data();
      if (receipt) {
        if (receipt.requestHash !== requestHash) throw new CommercialAccessError("OPERATION_ID_REUSED");
        return receipt.result as { outcome: "SUSPENDED"; inactivatedStores: number };
      }
      const businessRef = this.db.doc(`business_requests/${command.businessId}`);
      const business = (await tx.get(businessRef)).data();
      if (!business) throw new CommercialAccessError("BUSINESS_NOT_FOUND", 404);
      if (business.status !== "APPROVED") throw new CommercialAccessError("BUSINESS_STATE_CHANGED");
      // Read inside the transaction: every store document read here is part of the transaction's consistency check.
      const stores = (await tx.get(this.db.collection("stores").where("businessId", "==", command.businessId))).docs;
      if (stores.some(store => !["ACTIVE", "INACTIVE", "SUSPENDED"].includes(store.get("status"))))
        throw new CommercialAccessError("DATA_INCONSISTENT", 503);
      const active = stores.filter(store => store.get("status") === "ACTIVE");
      if (active.length > MAX_ACTIVE_STORES) throw new CommercialAccessError("TOO_MANY_ACTIVE_STORES", 409);
      const audit = (fields: Record<string, unknown>) => tx.create(this.db.collection("audit_logs").doc(), {
        adminUid: actor.uid, adminEmail: actor.email, details: command.reason, timestamp: FieldValue.serverTimestamp(), ...fields });
      tx.update(businessRef, { status: "SUSPENDED", suspensionReason: command.reason, reviewedBy: actor.email,
        reviewedAt: FieldValue.serverTimestamp(), updatedAt: FieldValue.serverTimestamp(), lastAuditId: receiptRef.id });
      for (const store of active) {
        tx.update(store.ref, { status: "INACTIVE", updatedAt: FieldValue.serverTimestamp() });
        audit({ action: "INACTIVAR_LOCAL_POR_SUSPENSION_NEGOCIO", targetStoreId: store.id, targetBusinessId: command.businessId,
          targetBusinessName: String(store.get("name") ?? ""), targetRuc: "", previousStatus: "ACTIVE", newStatus: "INACTIVE" });
      }
      const result = { outcome: "SUSPENDED" as const, inactivatedStores: active.length };
      tx.create(receiptRef, { adminUid: actor.uid, adminEmail: actor.email, action: "SUSPENDER_NEGOCIO",
        targetBusinessId: command.businessId, targetBusinessName: String(business.businessName ?? ""),
        targetRuc: String(business.ruc ?? ""), details: command.reason, previousStatus: "APPROVED", newStatus: "SUSPENDED",
        timestamp: FieldValue.serverTimestamp(), requestHash, result });
      return result;
    });
  }
}
