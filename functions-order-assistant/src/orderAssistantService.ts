import { createHash } from "node:crypto";
import { Firestore, Timestamp } from "firebase-admin/firestore";
import { HttpsError } from "firebase-functions/v2/https";
import { OrderAssistantContext, OrderContextReader } from "./orderContext";
import { persistExchange } from "./orderAssistantHistory";
import { OrderAssistantReply, OrderAssistantRequest } from "./orderAssistantPolicy";
import { OrderAssistantProvider } from "./vertexProvider";

type Reservation = {kind: "NEW"} | {kind: "DONE"; reply: OrderAssistantReply};

export interface OrderAssistantRequestStore {
  reserve(uid: string, request: OrderAssistantRequest): Promise<Reservation>;
  complete(uid: string, request: OrderAssistantRequest, reply: OrderAssistantReply): Promise<void>;
  fail(uid: string, request: OrderAssistantRequest): Promise<void>;
}

export class FirestoreOrderAssistantRequestStore implements OrderAssistantRequestStore {
  constructor(private readonly db: Firestore, private readonly now: () => number = Date.now) {}

  async reserve(uid: string, request: OrderAssistantRequest): Promise<Reservation> {
    const ref = this.reference(uid, request.requestId);
    const requestHash = hash(JSON.stringify(request));
    return this.db.runTransaction(async transaction => {
      const saved = await transaction.get(ref);
      if (saved.exists) {
        if (saved.get("requestHash") !== requestHash || saved.get("uid") !== uid) {
          throw new HttpsError("already-exists", "El identificador ya fue utilizado.");
        }
        if (saved.get("status") === "DONE") {
          return {kind: "DONE", reply: saved.get("reply") as OrderAssistantReply};
        }
        if (saved.get("status") === "PENDING") {
          throw new HttpsError("unavailable", "La consulta todavía se está procesando.");
        }
        transaction.update(ref, {status: "PENDING", updatedAt: Timestamp.fromMillis(this.now())});
        return {kind: "NEW"};
      }
      const at = Timestamp.fromMillis(this.now());
      transaction.create(ref, {
        schemaVersion: 1,
        uid,
        orderId: request.orderId,
        requestHash,
        status: "PENDING",
        createdAt: at,
        updatedAt: at,
      });
      return {kind: "NEW"};
    });
  }

  async complete(uid: string, request: OrderAssistantRequest, reply: OrderAssistantReply): Promise<void> {
    const now = this.now();
    await this.db.runTransaction(async transaction => {
      transaction.update(this.reference(uid, request.requestId), {
        status: "DONE",
        reply,
        updatedAt: Timestamp.fromMillis(now),
      });
      persistExchange(transaction, this.db, uid, request, reply, now);
    });
  }

  async fail(uid: string, request: OrderAssistantRequest): Promise<void> {
    await this.reference(uid, request.requestId).update({
      status: "FAILED",
      updatedAt: Timestamp.fromMillis(this.now()),
    });
  }

  private reference(uid: string, requestId: string) {
    return this.db.doc(`order_assistant_requests/${hash(`${uid}:${requestId}`)}`);
  }
}

export async function answerOrderAssistant(
  uid: string,
  request: OrderAssistantRequest,
  reader: OrderContextReader,
  store: OrderAssistantRequestStore,
  provider: OrderAssistantProvider,
  now: () => number = Date.now,
): Promise<OrderAssistantReply> {
  const reservation = await store.reserve(uid, request);
  if (reservation.kind === "DONE") return reservation.reply;
  let providerCompleted = false;
  try {
    const context = await reader.read(uid, request.orderId);
    const answer = await provider(request, context);
    const reply = replyFrom(context, answer, now());
    providerCompleted = true;
    await store.complete(uid, request, reply);
    return reply;
  } catch (error) {
    // If persisting a generated answer fails, keep PENDING: a retry must not pay for a second model call.
    if (!providerCompleted) await store.fail(uid, request).catch(() => undefined);
    throw error;
  }
}

function replyFrom(context: OrderAssistantContext, answer: string, generatedAt: number): OrderAssistantReply {
  return {
    contractVersion: 1,
    answer,
    order: {
      orderId: context.orderId,
      status: context.status,
      updatedAtEpochMillis: context.updatedAtEpochMillis,
    },
    generatedAtEpochMillis: generatedAt,
  };
}

function hash(value: string): string {
  return createHash("sha256").update(value).digest("hex");
}
