import { Auth } from "firebase-admin/auth";
import { DocumentData, FieldPath, FieldValue, Firestore, Transaction } from "firebase-admin/firestore";
import { CommercialIdentity } from "../auth/verifyBuyerToken";
import { Assignment, assignmentFrom, assertExclusive, CommercialAccessError, CommercialCommand,
  confirmedAssignments, digest, inAuthorizationConflict, normalizedEmail, ownsCommercialBusiness, validId } from "./commercialAccessPolicy";

export const accessIndex = "commercial_access_index";
type Subject = { uid: string | null; email: string; emailVerified: boolean };
type Context = {
  subject: Subject; business: DocumentData | undefined; rows: Assignment[];
  mail: DocumentData | undefined; user: DocumentData | undefined;
  revision: number; sourceHash: string;
};
const verifiedAdmin = (actor: CommercialIdentity) => actor.admin === true && actor.emailVerified === true;
const emailKey = (email: string) => `email_${digest(email)}`;
const uidKey = (uid: string) => `uid_${uid}`;
const rowHash = (rows: Assignment[]) => digest([...rows].sort((a, b) => a.id.localeCompare(b.id)));

/** Auth se consulta fuera de la transaccion; no se afirma atomicidad Auth/Firestore. */
/** D-C10: order states that still need an action from the store (accept/reject, mark ready, verify the pickup code). */
export const STORE_ATTENTION_STATUSES = ["PENDING_CONFIRMATION", "PREPARING", "READY_FOR_PICKUP"];
/** Upper bound of orders read to report after an urgent revocation (shown as "100 o más"). */
const MAX_REPORTED_ORDERS = 100;
const CONFLICT_PAGE = 20;
const CONFLICT_PAGE_MAX = 50;
const ATTENTION_STORE_SCAN = 10;
export type AffectedOrder = { orderId: string; storeId: string; status: string };
const coveredByAnotherManager = (managers: Assignment[], row: Assignment, storeId: string) =>
  managers.some(other => other.id !== row.id && other.bindingState === "VERIFIED" && !!other.boundUid &&
    other.assignedStoreIds.includes(storeId));
const maskUid = (uid: string) => uid.length <= 6 ? "***" : `${uid.slice(0, 3)}***${uid.slice(-3)}`;

export class CommercialAccessService {
  constructor(private readonly db: Firestore, private readonly auth: Auth) {}

  private async subject(email: string): Promise<Subject> {
    email = normalizedEmail(email);
    try {
      const user = await this.auth.getUserByEmail(email);
      if (user.disabled) throw new CommercialAccessError("IDENTITY_UNAVAILABLE", 403);
      return { uid: user.uid, email, emailVerified: user.emailVerified };
    } catch (error) {
      if ((error as { code?: string }).code === "auth/user-not-found") return { uid: null, email, emailVerified: false };
      throw error;
    }
  }

  private async context(tx: Transaction, subject: Subject, preparing = false): Promise<Context> {
    const mail = (await tx.get(this.db.collection(accessIndex).doc(emailKey(subject.email)))).data();
    const user = subject.uid ? (await tx.get(this.db.collection(accessIndex).doc(uidKey(subject.uid)))).data() : undefined;
    const business = subject.uid ? (await tx.get(this.db.doc(`business_requests/${subject.uid}`))).data() : undefined;
    const owners = subject.uid ? await tx.get(this.db.collection("business_requests").where("ownerUid", "==", subject.uid)) : null;
    if (owners?.docs.some(d => d.id !== subject.uid) || (business && business.ownerUid !== subject.uid) ||
        (business && !["PENDING_REVIEW", "APPROVED", "OBSERVED", "REJECTED", "SUSPENDED"].includes(business.status))) {
      throw new CommercialAccessError("DATA_INCONSISTENT", 503);
    }
    const snapshot = await tx.get(this.db.collection("store_managers").where("email", "==", subject.email));
    const rows = snapshot.docs.map(d => assignmentFrom(d.id, d.data()));
    let hasLiveBindings = false;
    let boundRows = 0;
    if (subject.uid) {
      const bound = await tx.get(this.db.collection("store_managers").where("boundUid", "==", subject.uid));
      boundRows = bound.size;
      hasLiveBindings = bound.docs.some(d => d.data().bindingState !== "REVOKED");
      if (bound.docs.some(d => d.data().bindingState !== "REVOKED" && d.data().email !== subject.email)) {
        throw new CommercialAccessError("RECONCILIATION_REQUIRED");
      }
    }
    if (user && (user.kind !== "UID" || user.uid !== subject.uid || (user.emailKey !== emailKey(subject.email) && (!preparing || hasLiveBindings)))) {
      throw new CommercialAccessError("RECONCILIATION_REQUIRED");
    }
    if (mail && (mail.kind !== "EMAIL" || (mail.boundUid && mail.boundUid !== subject.uid))) {
      throw new CommercialAccessError("BINDING_OWNED_BY_ANOTHER_UID");
    }
    const sourceHash = rowHash(rows);
    // F5: the UID index carries the VERIFIED-assignment count that Rules read to block the owner branch.
    // A present but stale count (Admin SDK write outside foodApi) is detected here instead of trusted.
    if (!preparing && user && user.verifiedManagerAssignments !== undefined &&
        user.verifiedManagerAssignments !== confirmedAssignments(rows, subject.uid!).length) {
      throw new CommercialAccessError("INDEX_INCONSISTENT");
    }
    // Implicit CLIENT (D2-H1): no index and no commercial evidence at all, read inside this same transaction.
    // Nothing is written here; the first commercial operation creates the index at revision 1. Any trace of
    // ownership, assignment or partial index keeps requiring an authorized preparation.
    if (!preparing && !mail && !user && !business && !owners?.size && rows.length === 0 && boundRows === 0) {
      return { subject, business, rows, mail, user, revision: 0, sourceHash };
    }
    if (!preparing && (!mail || (subject.uid && !user))) throw new CommercialAccessError("PREPARATION_REQUIRED");
    if (!preparing && mail!.sourceHash !== sourceHash) throw new CommercialAccessError("INDEX_INCONSISTENT");
    if (mail && (!Number.isSafeInteger(mail.revision) || mail.revision < 0)) throw new CommercialAccessError("INDEX_INCONSISTENT");
    return { subject, business, rows, mail, user, revision: mail?.revision ?? 0, sourceHash };
  }

  private writeIndex(tx: Transaction, ctx: Context, rows: Assignment[], revision: number): void {
    tx.set(this.db.collection(accessIndex).doc(emailKey(ctx.subject.email)), {
      kind: "EMAIL", schemaVersion: 1, boundUid: ctx.mail?.boundUid ?? null,
      revision, sourceHash: rowHash(rows), updatedAt: FieldValue.serverTimestamp(),
    });
    if (ctx.subject.uid) tx.set(this.db.collection(accessIndex).doc(uidKey(ctx.subject.uid)), {
      kind: "UID", schemaVersion: 1, uid: ctx.subject.uid, emailKey: emailKey(ctx.subject.email), authEmail: ctx.subject.email,
      verifiedManagerAssignments: confirmedAssignments(rows, ctx.subject.uid).length,
      revision, updatedAt: FieldValue.serverTimestamp(),
    });
  }

  private async requireOwner(tx: Transaction, actor: CommercialIdentity, businessId: string): Promise<void> {
    const ctx = await this.context(tx, actor);
    if (businessId !== actor.uid || ctx.business?.ownerUid !== actor.uid || ctx.business.status !== "APPROVED") {
      throw new CommercialAccessError("FORBIDDEN", 403);
    }
    assertExclusive(ctx.business.status, ctx.rows, actor.uid);
    if (ctx.rows.some(r => r.bindingState === "LEGACY" || r.bindingState === "RECONCILIATION_REQUIRED")) {
      throw new CommercialAccessError("RECONCILIATION_REQUIRED");
    }
  }

  /**
   * F8: composable owner check inside the caller's transaction (never nested). Reads business_requests/{uid} in `tx`,
   * so the caller's later writes commit only if the business is still APPROVED and without authorization conflict.
   */
  async requireApprovedOwner(tx: Transaction, actor: CommercialIdentity, businessId: string): Promise<void> {
    await this.requireOwner(tx, actor, businessId);
  }

  async execute(actor: CommercialIdentity, command: CommercialCommand) {
    // DEC-HU34-28: la excepcion administrativa exige claim admin y correo verificado (igual que requireFoodAdmin).
    if (["PREPARE", "APPROVE", "RESOLVE_CONFLICT"].includes(command.action) && !verifiedAdmin(actor)) throw new CommercialAccessError("FORBIDDEN", 403);
    const auditRef = this.db.doc(`audit_logs/access_${digest([actor.uid, command.operationId])}`);
    const requestHash = digest(command);
    // Recuperar exito previo no exige que la cuenta destinataria siga existiendo.
    const prior = (await auditRef.get()).data();
    if (prior) {
      if (prior.requestHash !== requestHash) throw new CommercialAccessError("OPERATION_ID_REUSED");
      return prior.result as { revision: number; action: string };
    }
    let target: Subject = actor;
    if (["PREPARE", "ASSIGN"].includes(command.action)) target = await this.subject(command.email!);
    if (command.action === "REVOKE" || command.action === "RESOLVE_CONFLICT") {
      const email = normalizedEmail(command.email);
      const mail = (await this.db.collection(accessIndex).doc(emailKey(email)).get()).data();
      target = { uid: mail?.boundUid ?? null, email, emailVerified: false };
    }
    if (command.action === "APPROVE") {
      const user = await this.auth.getUser(command.businessId!);
      if (!user.email || user.disabled) throw new CommercialAccessError("IDENTITY_UNAVAILABLE", 403);
      target = { uid: user.uid, email: normalizedEmail(user.email), emailVerified: user.emailVerified };
    }
    let previousSubject: Subject | undefined;
    if (command.previousEmail && normalizedEmail(command.previousEmail) !== target.email) {
      const email = normalizedEmail(command.previousEmail);
      const oldMail = (await this.db.collection(accessIndex).doc(emailKey(email)).get()).data();
      previousSubject = { uid: oldMail?.boundUid ?? null, email, emailVerified: false };
    }
    return this.db.runTransaction(async tx => {
      const receipt = (await tx.get(auditRef)).data();
      if (receipt) {
        if (receipt.requestHash !== requestHash) throw new CommercialAccessError("OPERATION_ID_REUSED");
        return receipt.result as { revision: number; action: string };
      }
      const ctx = await this.context(tx, target, command.action === "PREPARE");
      if (ctx.revision !== command.expectedRevision) throw new CommercialAccessError("STALE_REVISION");
      if (["ASSIGN", "REVOKE"].includes(command.action)) await this.requireOwner(tx, actor, command.businessId!);
      const previous = previousSubject ? await this.context(tx, previousSubject) : undefined;
      if (previous && previous.revision !== command.previousRevision) throw new CommercialAccessError("STALE_REVISION");
      const previousRow = previous?.rows.find(r => r.id === `${command.businessId}_${previous.subject.email}`);
      if (previous && (!previousRow || previousRow.bindingState === "REVOKED")) throw new CommercialAccessError("ASSIGNMENT_NOT_FOUND", 404);
      let rows = [...ctx.rows];
      let ordersNeedingAttention: number | undefined;
      let mutation: (() => void) | undefined;
      let bindingUid = ctx.mail?.boundUid ?? null;
      let conflictRemaining: boolean | undefined;
      let affectedOrders: AffectedOrder[] | undefined;
      switch (command.action) {
        case "PREPARE":
          // Recalcula solo metadatos derivados; nunca vincula ni elimina registros antiguos.
          break;
        case "APPROVE": {
          if (!ctx.business || ctx.business.ownerUid !== target.uid || ctx.business.status !== "PENDING_REVIEW") throw new CommercialAccessError("BUSINESS_STATE_CHANGED");
          if (confirmedAssignments(rows, target.uid!).length) throw new CommercialAccessError("AUTHORIZATION_CONFLICT");
          if (rows.some(r => r.bindingState === "LEGACY" || r.bindingState === "RECONCILIATION_REQUIRED")) throw new CommercialAccessError("RECONCILIATION_REQUIRED");
          mutation = () => tx.update(this.db.doc(`business_requests/${target.uid}`), {
            status: "APPROVED", reviewedBy: actor.email, reviewedAt: FieldValue.serverTimestamp(),
            updatedAt: FieldValue.serverTimestamp(), lastAuditId: auditRef.id,
          });
          break;
        }
        case "ASSIGN": {
          if (ownsCommercialBusiness(ctx.business?.status)) throw new CommercialAccessError("AUTHORIZATION_CONFLICT");
          const id = `${command.businessId}_${target.email}`;
          const existing = rows.find(r => r.id === id);
          if (existing && existing.bindingState !== "REVOKED" && existing.boundUid && existing.boundUid !== target.uid) throw new CommercialAccessError("BINDING_OWNED_BY_ANOTHER_UID");
          for (const id of command.storeIds!) {
            const store = (await tx.get(this.db.doc(`stores/${id}`))).data();
            if (!store || store.businessId !== command.businessId) throw new CommercialAccessError("STORE_NOT_OWNED", 403);
          }
          // D-C10: editing the assigned stores follows the same continuity rule as a full revocation.
          if (existing && existing.bindingState !== "REVOKED")
            if (await this.ordersWaitingWithoutManager(tx, existing, existing.assignedStoreIds.filter(store => !command.storeIds!.includes(store))) > 0)
              throw new CommercialAccessError("STORE_ORDERS_NEED_MANAGER", 409);
          // Reemplazar una vinculacion vieja exige primero revocacion autorizada, no transferencia.
          const bindingState = target.uid && target.emailVerified ? "VERIFIED" : "PENDING";
          const row: Assignment = { id, businessId: command.businessId!, email: target.email,
            assignedStoreIds: command.storeIds!, bindingState, boundUid: bindingState === "VERIFIED" ? target.uid : null };
          rows = rows.filter(r => r.id !== id).concat(row);
          if (row.boundUid) bindingUid = row.boundUid;
          mutation = () => tx.set(this.db.doc(`store_managers/${id}`), {
            businessId: row.businessId, email: row.email, assignedStoreIds: row.assignedStoreIds,
            bindingState: row.bindingState, boundUid: row.boundUid, fullName: command.fullName, phone: command.phone,
            ...(existing ? {} : { createdAt: Date.now() }), updatedAt: FieldValue.serverTimestamp(),
          }, { merge: true });
          break;
        }
        case "REVOKE": {
          const id = `${command.businessId}_${target.email}`;
          const row = rows.find(r => r.id === id);
          if (!row) throw new CommercialAccessError("ASSIGNMENT_NOT_FOUND", 404);
          // D-C10: an ordinary revocation keeps continuity; an urgent (security) one never waits for orders, but reports them.
          const waiting = await this.ordersWaitingWithoutManager(tx, row, row.assignedStoreIds);
          if (waiting > 0 && !command.urgent) throw new CommercialAccessError("STORE_ORDERS_NEED_MANAGER", 409);
          ordersNeedingAttention = waiting;
          rows = rows.map(r => r.id === id ? { ...r, assignedStoreIds: [], bindingState: "REVOKED", boundUid: null } : r);
          mutation = () => tx.update(this.db.doc(`store_managers/${id}`), {
            assignedStoreIds: [], bindingState: "REVOKED", boundUid: null, updatedAt: FieldValue.serverTimestamp(),
          });
          break;
        }
        case "RESOLVE_CONFLICT": {
          // F6 (DEC-HU34-11): verified admin, explicit conflict and explicit assignment; no automatic precedence.
          // Only the selected manager binding is revoked; the business, stores, orders and accounts are untouched.
          const id = `${command.businessId}_${target.email}`;
          const row = rows.find(r => r.id === id);
          if (!inAuthorizationConflict(ctx.business?.status, rows, target.uid) || !row ||
              row.bindingState !== "VERIFIED" || row.boundUid !== target.uid) throw new CommercialAccessError("CONFLICT_NOT_FOUND", 409);
          // Continuity (approved): revoking may leave orders without a manager, but only with an explicit acknowledgement
          // checked against the orders recalculated HERE, inside the transaction (never against the client's list).
          affectedOrders = await this.ordersWithoutOtherManager(tx, row, row.assignedStoreIds);
          if (affectedOrders.length > 0 && command.acknowledgeOrdersNeedingAttention !== true) {
            throw new CommercialAccessError("ORDERS_NEED_ATTENTION_CONFIRMATION", 409,
              { ordersNeedingAttention: affectedOrders.length, affectedOrders, revision: ctx.revision });
          }
          ordersNeedingAttention = affectedOrders.length;
          rows = rows.map(r => r.id === id ? { ...r, assignedStoreIds: [], bindingState: "REVOKED", boundUid: null } : r);
          conflictRemaining = inAuthorizationConflict(ctx.business?.status, rows, target.uid);
          mutation = () => tx.update(this.db.doc(`store_managers/${id}`), {
            assignedStoreIds: [], bindingState: "REVOKED", boundUid: null, updatedAt: FieldValue.serverTimestamp(),
          });
          break;
        }
        case "BIND": {
          if (!actor.emailVerified) throw new CommercialAccessError("EMAIL_VERIFICATION_REQUIRED", 403);
          if (rows.some(r => r.bindingState === "LEGACY" || r.bindingState === "RECONCILIATION_REQUIRED")) throw new CommercialAccessError("RECONCILIATION_REQUIRED");
          if (rows.some(r => r.bindingState !== "REVOKED" && r.boundUid && r.boundUid !== actor.uid)) throw new CommercialAccessError("BINDING_OWNED_BY_ANOTHER_UID");
          if (ownsCommercialBusiness(ctx.business?.status) && rows.some(r => r.bindingState !== "REVOKED")) throw new CommercialAccessError("AUTHORIZATION_CONFLICT");
          rows = rows.map(r => r.bindingState === "PENDING" ? { ...r, bindingState: "VERIFIED", boundUid: actor.uid } : r);
          bindingUid = actor.uid;
          mutation = () => rows.filter(r => r.bindingState === "VERIFIED").forEach(r => tx.update(this.db.doc(`store_managers/${r.id}`), { bindingState: "VERIFIED", boundUid: actor.uid }));
          break;
        }
        case "REGISTER":
        case "RESUBMIT": {
          if (confirmedAssignments(rows, actor.uid).length) throw new CommercialAccessError("MANAGER_CANNOT_REGISTER", 403);
          if (rows.some(r => r.bindingState === "LEGACY" || r.bindingState === "PENDING" || r.bindingState === "RECONCILIATION_REQUIRED")) throw new CommercialAccessError("RECONCILIATION_REQUIRED");
          if (command.action === "REGISTER" ? !!ctx.business : !ctx.business || ctx.business.status !== "OBSERVED") throw new CommercialAccessError("BUSINESS_STATE_CHANGED");
          mutation = () => tx.set(this.db.doc(`business_requests/${actor.uid}`), {
            ...command.business, ownerUid: actor.uid, status: "PENDING_REVIEW", observations: null, suspensionReason: null,
            reviewedBy: null, reviewedAt: null, updatedAt: FieldValue.serverTimestamp(),
            ...(command.action === "REGISTER" ? { createdAt: FieldValue.serverTimestamp() } : {}),
          }, { merge: true });
          break;
        }
      }
      const revision = ctx.revision + 1;
      if (!Number.isSafeInteger(revision)) throw new CommercialAccessError("INDEX_INCONSISTENT", 503);
      // Cambio de correo: retirar fila anterior y crear nueva en la misma transaccion.
      if (previous && previousRow) {
        const oldRows = previous.rows.map(r => r.id === previousRow.id ? { ...r, assignedStoreIds: [], bindingState: "REVOKED" as const, boundUid: null } : r);
        tx.update(this.db.doc(`store_managers/${previousRow.id}`), { assignedStoreIds: [], bindingState: "REVOKED", boundUid: null, updatedAt: FieldValue.serverTimestamp() });
        this.writeIndex(tx, previous, oldRows, previous.revision + 1);
      }
      mutation?.();
      ctx.mail = { ...ctx.mail, boundUid: bindingUid };
      this.writeIndex(tx, ctx, rows, revision);
      const result = { action: command.action, revision,
        ...(command.urgent ? { urgent: true, ordersNeedingAttention: ordersNeedingAttention ?? 0 } : {}),
        ...(conflictRemaining !== undefined ? { conflictRemaining, ordersNeedingAttention: ordersNeedingAttention ?? 0,
          affectedOrders: affectedOrders ?? [] } : {}) };
      tx.create(auditRef, {
        adminUid: actor.uid, adminEmail: actor.email,
        action: command.action === "APPROVE" ? "APROBAR_NEGOCIO" : command.urgent ? "ACCESS_REVOKE_URGENT" : `ACCESS_${command.action}`,
        targetBusinessId: command.businessId ?? target.uid ?? "", targetBusinessName: ctx.business?.businessName ?? "",
        targetRuc: ctx.business?.ruc ?? "", details: command.reason ?? "Coordinacion comercial",
        ...(command.action === "RESOLVE_CONFLICT" ? { conflictOwnerBusinessId: target.uid, conflictAssignmentId: `${command.businessId}_${target.email}`,
          ordersAttentionAcknowledged: command.acknowledgeOrdersNeedingAttention === true,
          affectedOrderIds: (affectedOrders ?? []).map(order => order.orderId) } : {}), timestamp: FieldValue.serverTimestamp(),
        previousStatus: ctx.business?.status ?? null, newStatus: command.action === "APPROVE" ? "APPROVED" : ctx.business?.status ?? null,
        requestHash, result,
      });
      return result;
    });
  }

  /** Composable read-only authorization inside the caller's transaction, never a nested transaction. */
  async canStartPurchase(tx: Transaction, actor: CommercialIdentity): Promise<boolean> {
    const ctx = await this.context(tx, actor);
    if (ownsCommercialBusiness(ctx.business?.status) || confirmedAssignments(ctx.rows, actor.uid).length) return false;
    if (ctx.rows.some(r => !["REVOKED", "VERIFIED"].includes(r.bindingState))) {
      throw new CommercialAccessError("RECONCILIATION_REQUIRED", 503);
    }
    return true; // CLIENT from verified facts; admin claims never bypass these checks.
  }

  /** HU16 inbox: read-only, same HU34 context/index/exclusivity as existing facts.
   * Status/operational availability do not revoke a verified assignment. */
  async requireStoreOrderReader(tx: Transaction, actor: CommercialIdentity, storeId: string): Promise<{businessId:string;assignmentId:string}> {
    const assigned = (await this.orderReaderAssignments(tx, actor)).filter(row => row.assignedStoreIds.includes(storeId));
    if (assigned.length !== 1) throw new CommercialAccessError("FORBIDDEN",403);
    // assignmentId (store_managers doc): lets HU26 upload permits be re-checked by Storage Rules after a revocation.
    return {businessId:assigned[0].businessId,assignmentId:assigned[0].id};
  }

  /** Device registration eligibility only; it grants nothing and every send calls requireStoreOrderReader again. */
  async requireAnyStoreOrderReader(tx: Transaction, actor: CommercialIdentity): Promise<void> {
    if (!(await this.orderReaderAssignments(tx, actor)).length) throw new CommercialAccessError("FORBIDDEN",403);
  }

  /** HU28: owner sees only their business; a manager sees only verified assigned stores. */
  async dashboardScope(tx: Transaction, actor: CommercialIdentity, businessId: string): Promise<{allStores: boolean; storeIds: string[]}> {
    if (!validId(businessId)) throw new CommercialAccessError("INVALID_REQUEST",400);
    const ctx = await this.context(tx, actor);
    assertExclusive(ctx.business?.status, ctx.rows, actor.uid);
    if (ownsCommercialBusiness(ctx.business?.status)) {
      if (businessId !== actor.uid || ctx.business?.ownerUid !== actor.uid)
        throw new CommercialAccessError("FORBIDDEN",403);
      if (ctx.rows.some(row => ["LEGACY","RECONCILIATION_REQUIRED"].includes(row.bindingState)))
        throw new CommercialAccessError("RECONCILIATION_REQUIRED",503);
      return {allStores:true,storeIds:[]};
    }
    if (ctx.rows.some(row => !["VERIFIED","REVOKED"].includes(row.bindingState)))
      throw new CommercialAccessError("RECONCILIATION_REQUIRED",503);
    if (!actor.emailVerified || ctx.mail?.boundUid !== actor.uid) throw new CommercialAccessError("FORBIDDEN",403);
    const ids = [...new Set(confirmedAssignments(ctx.rows, actor.uid)
      .filter(row => row.businessId === businessId).flatMap(row => row.assignedStoreIds))].sort();
    if (!ids.length) throw new CommercialAccessError("FORBIDDEN",403);
    return {allStores:false,storeIds:ids};
  }

  private async orderReaderAssignments(tx: Transaction, actor: CommercialIdentity): Promise<Assignment[]> {
    const ctx = await this.context(tx, actor);
    assertExclusive(ctx.business?.status, ctx.rows, actor.uid);
    if (ownsCommercialBusiness(ctx.business?.status)) throw new CommercialAccessError("FORBIDDEN",403);
    if (!actor.emailVerified || ctx.mail?.boundUid !== actor.uid) throw new CommercialAccessError("FORBIDDEN",403);
    if (ctx.rows.some(row => !["VERIFIED","REVOKED"].includes(row.bindingState)))
      throw new CommercialAccessError("RECONCILIATION_REQUIRED",503);
    return confirmedAssignments(ctx.rows, actor.uid);
  }

  /**
   * D-C10: orders (PENDING_CONFIRMATION, PREPARING, READY_FOR_PICKUP; IN_DELIVERY is handled by Chaski Rider) of the
   * stores this manager loses that no OTHER VERIFIED manager covers. Only a VERIFIED (bound) manager can operate orders,
   * so a PENDING invitation counts 0. Ordinary REVOKE/ASSIGN reject when > 0 (409 STORE_ORDERS_NEED_MANAGER); an urgent
   * REVOKE proceeds and reports the number. Runs inside the operation's transaction (concurrency is serialized).
   */
  private async ordersWaitingWithoutManager(tx: Transaction, row: Assignment, lostStoreIds: string[]): Promise<number> {
    return (await this.ordersWithoutOtherManager(tx, row, lostStoreIds)).length;
  }

  /** Same D-C10 rule as ordersWaitingWithoutManager, returning the (capped) orders themselves, newest first per store. */
  private async ordersWithoutOtherManager(tx: Transaction, row: Assignment, lostStoreIds: string[]): Promise<AffectedOrder[]> {
    if (row.bindingState !== "VERIFIED" || !lostStoreIds.length) return [];
    const orders: AffectedOrder[] = [];
    const managers = (await tx.get(this.db.collection("store_managers").where("businessId", "==", row.businessId))).docs
      .map(doc => assignmentFrom(doc.id, doc.data()));
    for (const storeId of lostStoreIds) {
      if (orders.length >= MAX_REPORTED_ORDERS) break;
      if (coveredByAnotherManager(managers, row, storeId)) continue;
      const pending = await tx.get(this.activeOrdersQuery(row.businessId, storeId, MAX_REPORTED_ORDERS - orders.length));
      for (const doc of pending.docs) orders.push({ orderId: doc.id, storeId, status: String(doc.get("status")) });
    }
    return orders;
  }

  private activeOrdersQuery(businessId: string, storeId: string, limit: number) {
    return this.db.collection("food_orders").where("storeId", "==", storeId).where("businessId", "==", businessId)
      .where("status", "in", STORE_ATTENTION_STATUSES).orderBy("createdAt", "desc").limit(limit);
  }

  /**
   * Listing flag «requiere atención», computed from current persisted data (no extra stored field). Bounded per
   * conflict: 1 query for its VERIFIED rows, 1 per assigned business for the other managers and 1 existence query
   * (limit 1) per uncovered store, stopping at the first hit and after ATTENTION_STORE_SCAN stores (then "UNKNOWN").
   * Outside a transaction: a snapshot for triage only; detail and RESOLVE_CONFLICT always recalculate.
   */
  private async conflictAttention(uid: string): Promise<"REQUIRED" | "NONE" | "UNKNOWN"> {
    const rows = (await this.db.collection("store_managers").where("boundUid", "==", uid).get()).docs
      .map(doc => assignmentFrom(doc.id, doc.data())).filter(r => r.bindingState === "VERIFIED" && r.boundUid === uid);
    let scanned = 0;
    for (const row of rows) {
      const managers = (await this.db.collection("store_managers").where("businessId", "==", row.businessId).get()).docs
        .map(doc => assignmentFrom(doc.id, doc.data()));
      for (const storeId of row.assignedStoreIds) {
        if (coveredByAnotherManager(managers, row, storeId)) continue;
        if (++scanned > ATTENTION_STORE_SCAN) return "UNKNOWN";
        if (!(await this.activeOrdersQuery(row.businessId, storeId, 1).get()).empty) return "REQUIRED";
      }
    }
    return "NONE";
  }

  private async countActiveOrders(tx: Transaction, row: Assignment): Promise<number> {
    let total = 0;
    for (const storeId of row.assignedStoreIds) {
      if (total >= MAX_REPORTED_ORDERS) break;
      total += (await tx.get(this.activeOrdersQuery(row.businessId, storeId, MAX_REPORTED_ORDERS - total))).size;
    }
    return total;
  }

  async hasReceivingManager(tx: Transaction, businessId: string, storeId: string): Promise<boolean> {
    const docs = await tx.get(this.db.collection("store_managers").where("businessId", "==", businessId));
    let uncertain = false;
    for (const doc of docs.docs) {
      const row = assignmentFrom(doc.id, doc.data());
      if (!row.assignedStoreIds.includes(storeId) || row.bindingState === "REVOKED") continue;
      if (!["PENDING", "VERIFIED"].includes(row.bindingState) || (row.bindingState === "PENDING" && row.boundUid)) {
        uncertain = true; continue;
      }
      try {
        // PENDING need not have an Auth account. Existing UID indexes resolve known identities without Auth I/O.
        const known = await tx.get(this.db.collection(accessIndex).where("kind", "==", "UID").where("authEmail", "==", row.email));
        if (known.size > 1) throw new CommercialAccessError("INDEX_INCONSISTENT", 503);
        const knownUid = known.docs[0]?.data().uid as string | undefined;
        const uid = row.boundUid ?? knownUid ?? null;
        const ctx = await this.context(tx, { uid, email: row.email, emailVerified: row.bindingState === "VERIFIED" });
        assertExclusive(ctx.business?.status, ctx.rows, uid ?? "");
        if (ownsCommercialBusiness(ctx.business?.status)) continue;
        if (row.bindingState === "VERIFIED" && (ctx.mail?.boundUid !== uid || (knownUid && knownUid !== uid))) {
          throw new CommercialAccessError("INDEX_INCONSISTENT", 503);
        }
        return true;
      } catch (error) {
        if (!(error instanceof CommercialAccessError)) throw error;
        uncertain = true;
      }
    }
    if (uncertain) throw new CommercialAccessError("RECONCILIATION_REQUIRED", 503);
    return false;
  }

  async assignmentRevision(actor: CommercialIdentity, businessId: string, email?: string) {
    if (!validId(businessId)) throw new CommercialAccessError("INVALID_REQUEST", 400);
    let target: Subject;
    if (email === undefined) {
      if (!verifiedAdmin(actor)) throw new CommercialAccessError("FORBIDDEN", 403);
      const user = await this.auth.getUser(businessId);
      if (!user.email || user.disabled) throw new CommercialAccessError("IDENTITY_UNAVAILABLE", 403);
      target = { uid: user.uid, email: normalizedEmail(user.email), emailVerified: user.emailVerified };
    } else {
      const normalized = normalizedEmail(email);
      const mail = (await this.db.collection(accessIndex).doc(emailKey(normalized)).get()).data();
      target = mail?.boundUid ? { uid: mail.boundUid, email: normalized, emailVerified: false } : await this.subject(normalized);
    }
    return this.db.runTransaction(async tx => {
      // F6: a verified admin reads the target revision to resolve a conflict; the revision grants no ownership.
      if (email !== undefined && !verifiedAdmin(actor)) await this.requireOwner(tx, actor, businessId);
      const ctx = await this.context(tx, target);
      return { revision: ctx.revision };
    }, { readOnly: true });
  }

  /**
   * F6 (DEC-HU34-11): admin queue of owner+manager conflicts. Candidates are UID indexes with a positive F5 counter
   * (single-field inequality + __name__ order: automatic index, no composite needed); each costs one extra read of
   * business_requests/{uid}. An index WITHOUT the counter (pre-F5) is not listed: run the F5 backfill first.
   * The counter is a derived projection maintained by foodApi; it does not detect arbitrary administrative edits
   * (detail() re-validates through context(), which raises INDEX_INCONSISTENT on a stale counter).
   */
  async listConflicts(actor: CommercialIdentity, cursor?: unknown, rawLimit?: unknown) {
    if (!verifiedAdmin(actor)) throw new CommercialAccessError("FORBIDDEN", 403);
    const limit = rawLimit === undefined ? CONFLICT_PAGE : Number(rawLimit);
    if (!Number.isInteger(limit) || limit < 1 || limit > CONFLICT_PAGE_MAX) throw new CommercialAccessError("INVALID_REQUEST", 400);
    let after: [number, string] | undefined;
    if (cursor !== undefined) {
      try { after = JSON.parse(Buffer.from(String(cursor), "base64url").toString("utf8")); } catch { after = undefined; }
      if (!Array.isArray(after) || !Number.isSafeInteger(after[0]) || after[0] < 1 || typeof after[1] !== "string" ||
          !/^uid_[A-Za-z0-9_-]{1,128}$/.test(after[1])) throw new CommercialAccessError("INVALID_REQUEST", 400);
    }
    let query = this.db.collection(accessIndex).where("verifiedManagerAssignments", ">", 0)
      .orderBy("verifiedManagerAssignments").orderBy(FieldPath.documentId()).limit(limit);
    if (after) query = query.startAfter(after[0], after[1]);
    const page = await query.get();
    const items = [];
    for (const doc of page.docs) {
      const index = doc.data();
      if (index.kind !== "UID" || !validId(index.uid) || doc.id !== uidKey(index.uid)) continue;
      const business = (await this.db.doc(`business_requests/${index.uid}`).get()).data();
      if (!ownsCommercialBusiness(business?.status)) continue;
      items.push({ conflictId: index.emailKey as string, email: index.authEmail as string, uidMasked: maskUid(index.uid),
        ownBusiness: { businessId: index.uid as string, businessName: business?.businessName ?? "", status: business?.status },
        verifiedManagerAssignments: index.verifiedManagerAssignments as number,
        attention: await this.conflictAttention(index.uid as string) });
    }
    const last = page.docs[page.docs.length - 1];
    const nextCursor = page.size === limit && last
      ? Buffer.from(JSON.stringify([last.get("verifiedManagerAssignments"), last.id])).toString("base64url") : null;
    return { contractVersion: 1, items, scanned: page.size, nextCursor };
  }

  /** F6: one conflict, re-validated inside a read-only transaction through the same context() used by RESOLVE_CONFLICT. */
  async conflictDetail(actor: CommercialIdentity, conflictId: string) {
    if (!verifiedAdmin(actor)) throw new CommercialAccessError("FORBIDDEN", 403);
    if (!/^email_[0-9a-f]{64}$/.test(conflictId)) throw new CommercialAccessError("INVALID_REQUEST", 400);
    return this.db.runTransaction(async tx => {
      const mail = (await tx.get(this.db.collection(accessIndex).doc(conflictId))).data();
      const uid = mail?.kind === "EMAIL" && validId(mail.boundUid) ? mail.boundUid as string : null;
      const user = uid ? (await tx.get(this.db.collection(accessIndex).doc(uidKey(uid)))).data() : undefined;
      if (!uid || !user || typeof user.authEmail !== "string" || emailKey(user.authEmail) !== conflictId) {
        throw new CommercialAccessError("CONFLICT_NOT_FOUND", 404);
      }
      const ctx = await this.context(tx, { uid, email: user.authEmail, emailVerified: false });
      if (!inAuthorizationConflict(ctx.business?.status, ctx.rows, uid)) throw new CommercialAccessError("CONFLICT_NOT_FOUND", 404);
      const assignments = [];
      for (const row of confirmedAssignments(ctx.rows, uid)) {
        const business = (await tx.get(this.db.doc(`business_requests/${row.businessId}`))).data();
        assignments.push({ assignmentId: row.id, businessId: row.businessId, businessName: business?.businessName ?? "",
          businessStatus: business?.status ?? null, storeIds: row.assignedStoreIds,
          // Distinguishes the stores' active orders from those that really keep no OTHER verified manager (capped at 100).
          activeOrders: await this.countActiveOrders(tx, row),
          ...await (async () => { const orders = await this.ordersWithoutOtherManager(tx, row, row.assignedStoreIds);
            return { activeOrdersWithoutOtherManager: orders.length, affectedOrders: orders }; })() });
      }
      return { contractVersion: 1, conflictId, email: ctx.subject.email, uidMasked: maskUid(uid), revision: ctx.revision,
        ownBusiness: { businessId: uid, businessName: ctx.business?.businessName ?? "", status: ctx.business?.status },
        assignments, resolution: { action: "RESOLVE_CONFLICT", email: ctx.subject.email, expectedRevision: ctx.revision } };
    }, { readOnly: true });
  }

  async ownRevision(actor: CommercialIdentity) {
    return this.db.runTransaction(async tx => ({ revision: (await this.context(tx, actor)).revision }), { readOnly: true });
  }

  async facts(actor: CommercialIdentity) {
    return this.db.runTransaction(async tx => {
      const ctx = await this.context(tx, actor);
      assertExclusive(ctx.business?.status, ctx.rows, actor.uid);
      if (ctx.rows.some(r => r.bindingState === "LEGACY" || r.bindingState === "PENDING" || r.bindingState === "RECONCILIATION_REQUIRED")) {
        // Invitacion no efectiva no bloquea propiedad legitima; no se convierte en permiso.
        if (!ownsCommercialBusiness(ctx.business?.status) || ctx.rows.some(r => r.bindingState !== "PENDING" && r.bindingState !== "REVOKED" && r.bindingState !== "VERIFIED")) {
          throw new CommercialAccessError("RECONCILIATION_REQUIRED");
        }
      }
      const assignments = confirmedAssignments(ctx.rows, actor.uid);
      if (assignments.length && (!actor.emailVerified || ctx.mail?.boundUid !== actor.uid)) throw new CommercialAccessError("EMAIL_VERIFICATION_REQUIRED", 403);
      const stores = [];
      // Propiedad aprobada: la consulta y sus estados pertenecen a la misma instantanea.
      // Suspendido conserva identidad, pero no recibe listado de locales.
      if (ctx.business?.status === "APPROVED") {
        const owned = await tx.get(this.db.collection("stores").where("businessId", "==", actor.uid));
        for (const doc of owned.docs) {
          const store = doc.data();
          if (!["ACTIVE", "INACTIVE", "SUSPENDED"].includes(store.status) ||
              !["OPEN", "CLOSED", "PAUSED"].includes(store.operationalStatus)) throw new CommercialAccessError("DATA_INCONSISTENT", 503);
          stores.push({ storeId: doc.id, businessId: actor.uid, status: store.status,
            operationalStatus: store.operationalStatus, businessStatus: "APPROVED" });
        }
      }
      for (const row of assignments) for (const id of row.assignedStoreIds) {
        const store = (await tx.get(this.db.doc(`stores/${id}`))).data();
        const business = (await tx.get(this.db.doc(`business_requests/${row.businessId}`))).data();
        if (!store || store.businessId !== row.businessId || !business ||
            !["ACTIVE", "INACTIVE", "SUSPENDED"].includes(store.status) ||
            !["OPEN", "CLOSED", "PAUSED"].includes(store.operationalStatus) ||
            !["APPROVED", "SUSPENDED", "PENDING_REVIEW", "OBSERVED", "REJECTED"].includes(business.status)) throw new CommercialAccessError("DATA_INCONSISTENT", 503);
        stores.push({ storeId: id, businessId: row.businessId, status: store.status, operationalStatus: store.operationalStatus, businessStatus: business.status });
      }
      return { uid: actor.uid, revision: ctx.revision, exclusivity: "VERIFIED", ownership: ctx.business ? {
        businessId: actor.uid, ownerUid: ctx.business.ownerUid, status: ctx.business.status,
        suspensionReason: ctx.business.suspensionReason ?? null,
      } : null, assignments, stores };
    }, { readOnly: true });
  }
}
