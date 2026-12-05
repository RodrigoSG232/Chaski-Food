import { Auth } from "firebase-admin/auth";
import { DocumentReference, FieldValue, Firestore, Transaction } from "firebase-admin/firestore";
import { CommercialIdentity } from "../auth/verifyBuyerToken";
import { CommercialAccessService } from "../access/commercialAccessService";
import { CommercialAccessError, digest } from "../access/commercialAccessPolicy";
import { requireFoodAdmin } from "../orders/adminAccess";
import { adminTransition, AdminStatusCommand, CreateStoreCommand, ownerTransition, OwnerStatusCommand } from "./storeLifecyclePolicy";

/**
 * F8 (alternativa A): creación y cambios de `status` de un local, serializados con la suspensión del negocio (D-C9).
 *
 * Invariante: un negocio que no está APPROVED no tiene locales ACTIVE.
 * Mecanismo: cada operación que puede dejar un local ACTIVE (crear, activar, reactivar) LEE business_requests/{id}
 * y además lo ESCRIBE (`storeLifecycleRevision`) en la misma transacción. La suspensión también lee y escribe ese
 * documento. Dos transacciones que escriben el mismo documento nunca se intercalan: la que confirma después ve
 * invalidada su lectura y Firestore la reintenta desde cero (relee negocio y locales). Solo LEER el negocio no basta:
 * la consulta de locales de la suspensión bloquea los documentos que devuelve, no los que aún no existen, así que un
 * alta "fantasma" podría confirmarse entre la consulta y el commit de la suspensión sin invalidarla.
 *
 * Idempotencia: recibo `store_lifecycle_operations/{sha256(uid, operationId)}` (sin reglas de cliente: deny por defecto)
 * con el hash de la petición; repetir devuelve el resultado original y reutilizar el id con otros datos se rechaza.
 */
export type StoreLifecycleResult = { storeId: string; status: "ACTIVE" | "INACTIVE" | "SUSPENDED"; changed: boolean };

export class StoreLifecycleService {
  private readonly access: CommercialAccessService;
  constructor(private readonly db: Firestore, auth: Auth) { this.access = new CommercialAccessService(db, auth); }

  async create(actor: CommercialIdentity, command: CreateStoreCommand): Promise<StoreLifecycleResult> {
    return this.idempotent(actor, "CREATE_STORE", command, async tx => {
      await this.access.requireApprovedOwner(tx, actor, command.businessId);
      const storeRef = this.db.doc(`stores/${command.storeId}`);
      if ((await tx.get(storeRef)).exists) throw new CommercialAccessError("STORE_ALREADY_EXISTS");
      this.touchBusiness(tx, command.businessId);
      tx.create(storeRef, { businessId: command.businessId, ...command.store, operationalStatus: "OPEN", pauseReason: "",
        createdAt: Date.now(), updatedAt: FieldValue.serverTimestamp() });
      return { storeId: command.storeId, status: command.store.status, changed: true };
    });
  }

  async setOwnerStatus(actor: CommercialIdentity, command: OwnerStatusCommand): Promise<StoreLifecycleResult> {
    return this.idempotent(actor, "SET_STORE_STATUS", command, async tx => {
      const store = await this.existingStore(tx, command.storeId);
      // Un local de otro negocio se responde igual que uno inexistente para no revelar su existencia.
      if (store.get("businessId") !== actor.uid) throw new CommercialAccessError("STORE_NOT_FOUND", 404);
      await this.access.requireApprovedOwner(tx, actor, actor.uid);
      const changed = ownerTransition(store.get("status"), command.status);
      if (changed) {
        this.touchBusiness(tx, actor.uid);
        tx.update(store.ref, { status: command.status, updatedAt: FieldValue.serverTimestamp() });
      }
      return { storeId: command.storeId, status: command.status, changed };
    });
  }

  async setAdminStatus(actor: CommercialIdentity, command: AdminStatusCommand): Promise<StoreLifecycleResult> {
    requireFoodAdmin(actor);
    return this.idempotent(actor, "ADMIN_STORE_STATUS", command, async tx => {
      const store = await this.existingStore(tx, command.storeId);
      const businessId = String(store.get("businessId") ?? "");
      const business = (await tx.get(this.db.doc(`business_requests/${businessId}`))).data();
      if (!business) throw new CommercialAccessError("DATA_INCONSISTENT", 503);
      const previous = store.get("status");
      adminTransition(previous, command.status, business.status);
      const audit = this.db.collection("audit_logs").doc();
      if (command.status === "ACTIVE") this.touchBusiness(tx, businessId);
      tx.update(store.ref, { status: command.status, suspensionReason: command.status === "SUSPENDED" ? command.reason : null,
        lastAuditId: audit.id, updatedAt: FieldValue.serverTimestamp() });
      tx.create(audit, { adminUid: actor.uid, adminEmail: actor.email,
        action: command.status === "SUSPENDED" ? "SUSPENDER_LOCAL" : "REACTIVAR_LOCAL",
        targetStoreId: command.storeId, targetBusinessId: businessId, targetBusinessName: String(store.get("name") ?? ""),
        targetRuc: "", details: command.reason, previousStatus: previous, newStatus: command.status,
        timestamp: FieldValue.serverTimestamp() });
      return { storeId: command.storeId, status: command.status, changed: true };
    });
  }

  private async existingStore(tx: Transaction, storeId: string) {
    const store = await tx.get(this.db.doc(`stores/${storeId}`));
    if (!store.exists) throw new CommercialAccessError("STORE_NOT_FOUND", 404);
    return store;
  }

  /** Escritura de serialización (ver cabecera). Campo nuevo, solo del Admin SDK; las reglas lo tratan como cualquier otro. */
  private touchBusiness(tx: Transaction, businessId: string): void {
    tx.update(this.db.doc(`business_requests/${businessId}`), { storeLifecycleRevision: FieldValue.increment(1) });
  }

  private async idempotent(actor: CommercialIdentity, action: string, command: { operationId: string },
    body: (tx: Transaction) => Promise<StoreLifecycleResult>): Promise<StoreLifecycleResult> {
    const receiptRef: DocumentReference = this.db.doc(`store_lifecycle_operations/${digest([actor.uid, command.operationId])}`);
    const requestHash = digest({ actor: actor.uid, action, command });
    return this.db.runTransaction(async tx => {
      const receipt = (await tx.get(receiptRef)).data();
      if (receipt) {
        if (receipt.requestHash !== requestHash) throw new CommercialAccessError("OPERATION_ID_REUSED");
        return receipt.result as StoreLifecycleResult;
      }
      const result = await body(tx);
      tx.create(receiptRef, { actorUid: actor.uid, action, requestHash, result, createdAt: FieldValue.serverTimestamp() });
      return result;
    });
  }
}
