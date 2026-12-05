import { DocumentReference, Firestore, Timestamp, Transaction } from "firebase-admin/firestore";
import { buyerOrderId } from "./buyerOrdersPolicy";
import { OrderHttpError } from "./orderRequest";
import { riderOrderId } from "../integration/riderIntegrationPolicy";
import { assertExpectedChat, DELIVERY_CHAT_CONTROL_PATH, effectiveDeliveryChatEnabled, ChatMessageRequest, chatIdFor, chatShouldBeOpen,
  isCurrentRiderAssignment, MAX_MESSAGES_PER_CHAT, pageMessages, projectChat, projectMessage, projectRiderMessage,
  resolveConversationState, RiderChatCaller, RiderChatMessageRequest, RiderChatQuery } from "./deliveryChatPolicy";

export type SenderRole = "BUYER" | "RIDER";
/** Resultado del núcleo «añadir mensaje»: sin HTTP; cada adaptador (foodApi comprador, riderApi) lo traduce. */
type AppendOutcome<Blocked> = { kind: "SENT"; replayed: boolean; id: string; data: Record<string, any> }
  | { kind: "IDEMPOTENCY_CONFLICT" } | { kind: "LIMIT_REACHED" } | { kind: Blocked };

/** Estados internos del lado repartidor (el mapeo a HTTP vive solo en riderApiHandler). */
export type RiderChatReadOutcome = { kind: "ORDER_NOT_FOUND" } | { kind: "ASSIGNMENT_STALE" } | { kind: "UNAVAILABLE" }
  | { kind: "NOT_STARTED" }
  | { kind: "CLOSED"; chatId: string | null; closedReason: string | null; nextAfterSequence: number }
  | { kind: "OPEN"; chatId: string; page: ReturnType<typeof pageMessages> };
export type RiderChatWriteOutcome = { kind: "ORDER_NOT_FOUND" } | { kind: "ASSIGNMENT_STALE" } | { kind: "UNAVAILABLE" }
  | { kind: "NOT_STARTED" } | { kind: "CLOSED" } | { kind: "IDEMPOTENCY_CONFLICT" } | { kind: "LIMIT_REACHED" }
  | { kind: "SENT"; replayed: boolean; message: ReturnType<typeof projectRiderMessage> };
type RiderAuthorized = { kind: "AUTHORIZED"; orderId: string; order: Record<string, any>; chatRef: DocumentReference } | { kind: "ORDER_NOT_FOUND" }
  | { kind: "ASSIGNMENT_STALE" } | { kind: "UNAVAILABLE" };

/**
 * HU25: buyer side of the delivery conversation. The server decides buyerUid, riderId, chat state, sender, time and a
 * per-chat sequence (deterministic order when timestamps coincide). clientMessageId makes a retry idempotent.
 */
export class DeliveryChatService {
  /**
   * `envEnabled` is CHASKI_DELIVERY_CHAT (restrictive guard only). The authoritative switch is read INSIDE each
   * transaction (one extra document read): no cache, so a deactivation applies to the very next call, and a send that
   * races with the deactivation is retried by Firestore and sees it. With the env disabled nothing extra is read.
   */
  constructor(private readonly db: Firestore, private readonly envEnabled: boolean, private readonly now: () => number = Date.now) {}

  private async ownOrder(tx: Transaction, uid: string, rawId: string) {
    const id = buyerOrderId(rawId);
    if (!id) throw new OrderHttpError("ORDER_NOT_FOUND", 404);
    const order = (await tx.get(this.db.doc(`food_orders/${id}`))).data();
    if (!order || order.buyerUid !== uid || order.orderId !== id || order.schemaVersion !== 1) throw new OrderHttpError("ORDER_NOT_FOUND", 404);
    return { id, order };
  }

  /** Both switches must agree; the control document is only read when the env guard allows the chat. */
  private async enabledIn(tx: Transaction): Promise<boolean> {
    if (!this.envEnabled) return false;
    return effectiveDeliveryChatEnabled(true, (await tx.get(deliveryChatControlRef(this.db))).data());
  }

  async current(uid: string, rawId: string) {
    return this.db.runTransaction(async tx => {
      const { id, order } = await this.ownOrder(tx, uid, rawId);
      const enabled = await this.enabledIn(tx);
      const assignment = order.riderIntegration?.assignment;
      if (!enabled || !assignment) return projectChat(null, undefined, enabled, null);
      const chatId = chatIdFor(id, assignment);
      const chat = (await tx.get(this.db.doc(`delivery_chats/${chatId}`))).data();
      return projectChat(chat ? chatId : null, chat, true, order.riderIntegration?.rider?.displayName ?? null);
    }, { readOnly: true });
  }

  async send(uid: string, rawId: string, request: ChatMessageRequest) {
    if (!this.envEnabled) throw new OrderHttpError("CHAT_UNAVAILABLE", 409);
    return this.db.runTransaction(async tx => {
      const { id, order } = await this.ownOrder(tx, uid, rawId);
      if (!(await this.enabledIn(tx))) throw new OrderHttpError("CHAT_UNAVAILABLE", 409);
      const assignment = order.riderIntegration?.assignment;
      if (!assignment || !chatShouldBeOpen(order)) throw new OrderHttpError("CHAT_CLOSED", 409);
      const chatId = chatIdFor(id, assignment);
      assertExpectedChat(request, chatId);
      const outcome = await this.appendMessage(tx, this.db.doc(`delivery_chats/${chatId}`), "BUYER", request,
        chat => !chat || chat.status !== "OPEN" || chat.buyerUid !== uid ? "CLOSED" : null);
      if (outcome.kind === "IDEMPOTENCY_CONFLICT") throw new OrderHttpError("IDEMPOTENCY_CONFLICT", 409);
      if (outcome.kind === "LIMIT_REACHED") throw new OrderHttpError("CHAT_LIMIT_REACHED", 429);
      if (outcome.kind !== "SENT") throw new OrderHttpError("CHAT_CLOSED", 409);
      return { contractVersion: 1, replayed: outcome.replayed, message: projectMessage(outcome.id, outcome.data) };
    });
  }

  /**
   * Núcleo compartido BUYER/RIDER, dentro de la transacción del llamador y DESPUÉS de su autorización. El id del
   * documento es `<ROL>_<clientMessageId>`: mismo id + mismo texto = replay (aunque el chat ya se haya cerrado, igual
   * que hacía el comprador); otro texto = conflicto. `blocked` decide si la conversación admite un mensaje nuevo.
   * sequence = messageCount+1 (contador común a ambos roles, límite MAX_MESSAGES_PER_CHAT); hora monótona.
   */
  private async appendMessage<Blocked extends string>(tx: Transaction, chatRef: DocumentReference, role: SenderRole,
    request: { clientMessageId: string; text: string }, blocked: (chat: Record<string, any> | undefined) => Blocked | null): Promise<AppendOutcome<Blocked>> {
    const messageRef = chatRef.collection("messages").doc(`${role}_${request.clientMessageId}`);
    const [chatSnap, messageSnap] = await Promise.all([tx.get(chatRef), tx.get(messageRef)]);
    const chat = chatSnap.data(), existing = messageSnap.data();
    if (existing) return existing.text !== request.text ? { kind: "IDEMPOTENCY_CONFLICT" } : { kind: "SENT", replayed: true, id: messageRef.id, data: existing };
    const reason = blocked(chat);
    if (reason !== null || !chat) return { kind: reason ?? ("CLOSED" as Blocked) };
    const sequence = (Number.isSafeInteger(chat.messageCount) ? chat.messageCount : 0) + 1;
    if (sequence > MAX_MESSAGES_PER_CHAT) return { kind: "LIMIT_REACHED" };
    const at = Timestamp.fromMillis(Math.max(this.now(), chat.lastMessageAt instanceof Timestamp ? chat.lastMessageAt.toMillis() + 1 : 0));
    const message = { schemaVersion: 1, senderRole: role, text: request.text, sequence, createdAt: at };
    tx.create(messageRef, message);
    tx.update(chatRef, { messageCount: sequence, lastMessageAt: at, updatedAt: at });
    return { kind: "SENT", replayed: false, id: messageRef.id, data: message };
  }

  /**
   * Autorización del repartidor, en este orden y dentro de la transacción: pedido en ámbito Rider → asignación y
   * riderId VIGENTES → interruptores. Hasta superar la asignación no se calcula chatId ni se lee ninguna conversación,
   * así un repartidor obsoleto no puede obtener nada de la conversación nueva (ni su existencia).
   */
  private async authorizeRider(tx: Transaction, rawId: string, caller: RiderChatCaller, inScope: (order: Record<string, any>) => boolean): Promise<RiderAuthorized> {
    const orderId = riderOrderId(rawId);
    if (!orderId) return { kind: "ORDER_NOT_FOUND" };
    const order = (await tx.get(this.db.doc(`food_orders/${orderId}`))).data();
    if (!order || order.schemaVersion !== 1 || order.orderId !== orderId || !inScope(order)) return { kind: "ORDER_NOT_FOUND" };
    if (!isCurrentRiderAssignment(order, caller)) return { kind: "ASSIGNMENT_STALE" };
    if (!(await this.enabledIn(tx))) return { kind: "UNAVAILABLE" };
    const chatId = chatIdFor(orderId, { id: caller.assignmentId, version: caller.assignmentVersion });
    return { kind: "AUTHORIZED", orderId, order, chatRef: this.db.doc(`delivery_chats/${chatId}`) };
  }

  /** Lectura incremental del repartidor: sequence > afterSequence, asc, hasta `limit`. CLOSED no devuelve mensajes. */
  async riderList(rawId: string, query: RiderChatQuery, inScope: (order: Record<string, any>) => boolean): Promise<RiderChatReadOutcome> {
    return this.db.runTransaction(async tx => {
      const auth = await this.authorizeRider(tx, rawId, query, inScope);
      if (auth.kind !== "AUTHORIZED") return auth;
      const chat = (await tx.get(auth.chatRef)).data(), state = resolveConversationState(auth.order, chat);
      if (state === "NOT_STARTED") return { kind: "NOT_STARTED" };
      if (state === "CLOSED") return { kind: "CLOSED", chatId: chat ? auth.chatRef.id : null, closedReason: chat?.closedReason ?? null,
        nextAfterSequence: query.afterSequence };
      const rows = await tx.get(auth.chatRef.collection("messages").where("sequence", ">", query.afterSequence)
        .orderBy("sequence", "asc").limit(query.limit + 1));
      return { kind: "OPEN", chatId: auth.chatRef.id, page: pageMessages(rows.docs.map(doc => ({ id: doc.id, data: doc.data() })),
        query.afterSequence, query.limit) };
    }, { readOnly: true });
  }

  /** Envío del repartidor: mismo núcleo que el comprador con rol RIDER; el chat sale de la asignación del cuerpo. */
  async riderSend(rawId: string, request: RiderChatMessageRequest, inScope: (order: Record<string, any>) => boolean): Promise<RiderChatWriteOutcome> {
    return this.db.runTransaction(async tx => {
      const auth = await this.authorizeRider(tx, rawId, request, inScope);
      if (auth.kind !== "AUTHORIZED") return auth;
      const outcome = await this.appendMessage(tx, auth.chatRef, "RIDER", request, chat => {
        const state = resolveConversationState(auth.order, chat);
        if (state !== "OPEN") return state;
        return chat?.riderId === request.riderId ? null : "CLOSED";
      });
      if (outcome.kind !== "SENT") return { kind: outcome.kind };
      return { kind: "SENT", replayed: outcome.replayed, message: projectRiderMessage(outcome.id, outcome.data) };
    });
  }
}

export function deliveryChatControlRef(db: Firestore): DocumentReference {
  return db.doc(DELIVERY_CHAT_CONTROL_PATH);
}

export function closesDeliveryChat(eventType: string): boolean {
  return eventType === "ASSIGNMENT_RELEASED" || eventType.startsWith("COMPLETED_");
}

export function deliveryChatRef(db: Firestore, orderId: string, assignment: { id: string; version: number }): DocumentReference {
  return db.doc(`delivery_chats/${chatIdFor(orderId, assignment)}`);
}

/**
 * Lifecycle applied INSIDE the Rider event transaction (atomic with the order change): ASSIGNMENT_ACCEPTED opens the
 * chat of that assignment (only when `enabled`, i.e. env AND control document); ASSIGNMENT_RELEASED and COMPLETED_* close it EVEN with the
 * flag disabled, so a chat opened before a deactivation never stays OPEN. `chatExists` is read by the caller before
 * any write (Firestore transactions require reads first); closing only updates an existing chat (no orphan docs).
 */
export function applyDeliveryChatLifecycle(tx: Transaction, db: Firestore, enabled: boolean, order: Record<string, any>,
  eventType: string, assignment: { id: string; version: number }, riderId: string | null, at: Timestamp, chatExists: boolean) {
  const ref = deliveryChatRef(db, order.orderId, assignment);
  if (eventType === "ASSIGNMENT_ACCEPTED") { if (enabled) tx.create(ref, { schemaVersion: 1, orderId: order.orderId, buyerUid: order.buyerUid,
    riderId, assignment: { id: assignment.id, version: assignment.version }, status: "OPEN", messageCount: 0,
    openedAt: at, updatedAt: at }); }
  else if (closesDeliveryChat(eventType) && chatExists)
    tx.update(ref, { status: "CLOSED", closedReason: eventType === "ASSIGNMENT_RELEASED" ? "RIDER_RELEASED" : "DELIVERY_FINISHED",
      closedAt: at, updatedAt: at });
}
