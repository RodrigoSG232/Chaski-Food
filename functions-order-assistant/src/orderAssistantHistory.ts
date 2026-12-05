import { createHash } from "node:crypto";
import { Firestore, Timestamp, Transaction } from "firebase-admin/firestore";
import { HttpsError } from "firebase-functions/v2/https";
import { OrderAssistantReply, OrderAssistantRequest } from "./orderAssistantPolicy";

const HISTORY_LIMIT = 20;
const RETENTION_MILLIS = 30 * 24 * 60 * 60 * 1000;
const historyRequestKeys = new Set(["action", "orderId"]);
const documentId = /^[A-Za-z0-9_-]{1,128}$/;

export type OrderAssistantHistoryAction = "LIST" | "CLEAR";

export type OrderAssistantHistoryRequest = {
  action: OrderAssistantHistoryAction;
  orderId: string;
};

export type OrderAssistantExchange = {
  requestId: string;
  question: string;
  answer: string;
  createdAtEpochMillis: number;
};

export function parseOrderAssistantHistoryRequest(raw: unknown): OrderAssistantHistoryRequest {
  const data = raw !== null && typeof raw === "object" && !Array.isArray(raw)
    ? raw as Record<string, unknown>
    : null;
  if (!data || Object.keys(data).some(key => !historyRequestKeys.has(key)) ||
      (data.action !== "LIST" && data.action !== "CLEAR") ||
      typeof data.orderId !== "string" || !documentId.test(data.orderId)) {
    throw new HttpsError("invalid-argument", "La solicitud del historial no es válida.");
  }
  return {action: data.action, orderId: data.orderId};
}

export class FirestoreOrderAssistantHistoryStore {
  constructor(private readonly db: Firestore) {}

  async list(uid: string, orderId: string): Promise<OrderAssistantExchange[]> {
    const snapshot = await exchanges(this.db, uid, orderId)
      .orderBy("createdAt", "desc")
      .limit(HISTORY_LIMIT)
      .get();
    return snapshot.docs.map(document => parseStoredOrderAssistantExchange(document.data())).reverse();
  }

  async clear(uid: string, orderId: string): Promise<void> {
    const collection = exchanges(this.db, uid, orderId);
    while (true) {
      const snapshot = await collection.limit(250).get();
      if (snapshot.empty) break;
      const batch = this.db.batch();
      snapshot.docs.forEach(document => batch.delete(document.ref));
      await batch.commit();
    }
    await thread(this.db, uid, orderId).delete();
  }
}

export function persistExchange(
  transaction: Transaction,
  db: Firestore,
  uid: string,
  request: OrderAssistantRequest,
  reply: OrderAssistantReply,
  now: number,
): void {
  const threadRef = thread(db, uid, request.orderId);
  const expiresAt = Timestamp.fromMillis(now + RETENTION_MILLIS);
  transaction.set(threadRef, {
    schemaVersion: 1,
    uid,
    orderId: request.orderId,
    updatedAt: Timestamp.fromMillis(now),
    expiresAt,
  }, {merge: true});
  transaction.set(threadRef.collection("order_assistant_exchanges").doc(request.requestId), {
    schemaVersion: 1,
    uid,
    orderId: request.orderId,
    requestId: request.requestId,
    question: request.body,
    answer: reply.answer,
    createdAt: Timestamp.fromMillis(reply.generatedAtEpochMillis),
    expiresAt,
  });
}

function thread(db: Firestore, uid: string, orderId: string) {
  return db.collection("order_assistant_threads").doc(hash(`${uid}:${orderId}`));
}

function exchanges(db: Firestore, uid: string, orderId: string) {
  return thread(db, uid, orderId).collection("order_assistant_exchanges");
}

export function parseStoredOrderAssistantExchange(data: Record<string, unknown>): OrderAssistantExchange {
  const createdAt = data.createdAt;
  if (data.schemaVersion !== 1 || typeof data.requestId !== "string" ||
      typeof data.question !== "string" || !data.question || data.question.length > 1_000 ||
      typeof data.answer !== "string" || !data.answer || data.answer.length > 1_500 ||
      !(createdAt instanceof Timestamp)) {
    throw new Error("INVALID_ORDER_ASSISTANT_HISTORY");
  }
  return {
    requestId: data.requestId,
    question: data.question,
    answer: data.answer,
    createdAtEpochMillis: createdAt.toMillis(),
  };
}

function hash(value: string): string {
  return createHash("sha256").update(value).digest("hex");
}
