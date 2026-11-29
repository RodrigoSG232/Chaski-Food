import { DocumentReference, Firestore, Timestamp, Transaction } from "firebase-admin/firestore";
import { buyerOrderId } from "./buyerOrdersPolicy";
import { OrderHttpError } from "./orderRequest";
import { ChatMessageRequest, chatIdFor, chatShouldBeOpen, MAX_MESSAGES_PER_CHAT, projectChat, projectMessage } from "./deliveryChatPolicy";

/**
 * HU25: buyer side of the delivery conversation. The server decides buyerUid, riderId, chat state, sender, time and a
 * per-chat sequence (deterministic order when timestamps coincide). clientMessageId makes a retry idempotent.
 */
export class DeliveryChatService {
  constructor(private readonly db: Firestore, private readonly enabled: boolean, private readonly now: () => number = Date.now) {}

  private async ownOrder(tx: Transaction, uid: string, rawId: string) {
    const id = buyerOrderId(rawId);
    if (!id) throw new OrderHttpError("ORDER_NOT_FOUND", 404);
    const order = (await tx.get(this.db.doc(`food_orders/${id}`))).data();
    if (!order || order.buyerUid !== uid || order.orderId !== id || order.schemaVersion !== 1) throw new OrderHttpError("ORDER_NOT_FOUND", 404);
    return { id, order };
  }

  async current(uid: string, rawId: string) {
    return this.db.runTransaction(async tx => {
      const { id, order } = await this.ownOrder(tx, uid, rawId);
      const assignment = order.riderIntegration?.assignment;
      if (!this.enabled || !assignment) return projectChat(null, undefined, this.enabled, null);
      const chatId = chatIdFor(id, assignment);
      const chat = (await tx.get(this.db.doc(`delivery_chats/${chatId}`))).data();
      return projectChat(chat ? chatId : null, chat, true, order.riderIntegration?.rider?.displayName ?? null);
    }, { readOnly: true });
  }

  async send(uid: string, rawId: string, request: ChatMessageRequest) {
    if (!this.enabled) throw new OrderHttpError("CHAT_UNAVAILABLE", 409);
    return this.db.runTransaction(async tx => {
      const { id, order } = await this.ownOrder(tx, uid, rawId);
      const assignment = order.riderIntegration?.assignment;
      if (!assignment || !chatShouldBeOpen(order)) throw new OrderHttpError("CHAT_CLOSED", 409);
      const chatRef = this.db.doc(`delivery_chats/${chatIdFor(id, assignment)}`);
      const messageRef = chatRef.collection("messages").doc(`BUYER_${request.clientMessageId}`);
      const [chatSnap, messageSnap] = await Promise.all([tx.get(chatRef), tx.get(messageRef)]);
      const chat = chatSnap.data(), existing = messageSnap.data();
      if (existing) {
        if (existing.text !== request.text) throw new OrderHttpError("IDEMPOTENCY_CONFLICT", 409);
        return { contractVersion: 1, replayed: true, message: projectMessage(messageRef.id, existing) };
      }
      if (!chat || chat.status !== "OPEN" || chat.buyerUid !== uid) throw new OrderHttpError("CHAT_CLOSED", 409);
      const sequence = (Number.isSafeInteger(chat.messageCount) ? chat.messageCount : 0) + 1;
      if (sequence > MAX_MESSAGES_PER_CHAT) throw new OrderHttpError("CHAT_LIMIT_REACHED", 429);
      const at = Timestamp.fromMillis(Math.max(this.now(), chat.lastMessageAt instanceof Timestamp ? chat.lastMessageAt.toMillis() + 1 : 0));
      const message = { schemaVersion: 1, senderRole: "BUYER", text: request.text, sequence, createdAt: at };
      tx.create(messageRef, message);
      tx.update(chatRef, { messageCount: sequence, lastMessageAt: at, updatedAt: at });
      return { contractVersion: 1, replayed: false, message: projectMessage(messageRef.id, message) };
    });
  }
}

/**
 * Lifecycle applied INSIDE the Rider event transaction (atomic with the order change): ASSIGNMENT_ACCEPTED opens the
 * chat of that assignment; ASSIGNMENT_RELEASED and COMPLETED_* close it. No reads are needed (deterministic ids).
 */
export function applyDeliveryChatLifecycle(tx: Transaction, db: Firestore, enabled: boolean, order: Record<string, any>,
  eventType: string, assignment: { id: string; version: number }, riderId: string | null, at: Timestamp) {
  if (!enabled) return;
  const ref: DocumentReference = db.doc(`delivery_chats/${chatIdFor(order.orderId, assignment)}`);
  if (eventType === "ASSIGNMENT_ACCEPTED") tx.create(ref, { schemaVersion: 1, orderId: order.orderId, buyerUid: order.buyerUid,
    riderId, assignment: { id: assignment.id, version: assignment.version }, status: "OPEN", messageCount: 0,
    openedAt: at, updatedAt: at });
  else if (eventType === "ASSIGNMENT_RELEASED" || eventType.startsWith("COMPLETED_"))
    tx.set(ref, { status: "CLOSED", closedReason: eventType === "ASSIGNMENT_RELEASED" ? "RIDER_RELEASED" : "DELIVERY_FINISHED",
      closedAt: at, updatedAt: at }, { merge: true });
}
