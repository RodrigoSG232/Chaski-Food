import { Firestore, Timestamp } from "firebase-admin/firestore";
import { HttpsError } from "firebase-functions/v2/https";

export type OrderAssistantItem = {
  name: string;
  quantity: number;
};

export type OrderAssistantContext = {
  orderId: string;
  status: string;
  storeName: string;
  items: OrderAssistantItem[];
  totalMinor: number;
  currency: "PEN";
  createdAtEpochMillis: number;
  updatedAtEpochMillis: number;
  estimatedReadyAtEpochMillis: number | null;
  riderAssigned: boolean;
  cancellationAllowed: boolean;
};

export interface OrderDocumentSource {
  get(orderId: string): Promise<Record<string, unknown> | null>;
}

export class FirestoreOrderDocumentSource implements OrderDocumentSource {
  constructor(private readonly db: Firestore) {}

  async get(orderId: string): Promise<Record<string, unknown> | null> {
    return (await this.db.doc(`food_orders/${orderId}`).get()).data() ?? null;
  }
}

export class OrderContextReader {
  constructor(private readonly source: OrderDocumentSource) {}

  async read(uid: string, orderId: string): Promise<OrderAssistantContext> {
    const data = await this.source.get(orderId);
    if (!data || data.buyerUid !== uid) {
      throw new HttpsError("not-found", "No se encontró el pedido.");
    }
    try {
      return projectOrderContext(orderId, data);
    } catch {
      throw new HttpsError("unavailable", "No pudimos consultar el pedido en este momento.");
    }
  }
}

const statuses = new Set([
  "PENDING_CONFIRMATION",
  "PREPARING",
  "READY_FOR_PICKUP",
  "IN_DELIVERY",
  "COMPLETED",
  "CANCELLED",
  "REJECTED",
]);

export function projectOrderContext(orderId: string, data: Record<string, unknown>): OrderAssistantContext {
  const status = requiredText(data.status, 40);
  const createdAt = timestamp(data.createdAt);
  const updatedAt = timestamp(data.updatedAt);
  const store = record(data.storeSnapshot);
  if (data.schemaVersion !== 1 || data.orderId !== orderId || !statuses.has(status) || updatedAt < createdAt ||
      data.currency !== "PEN" || !Number.isSafeInteger(data.totalMinor) || (data.totalMinor as number) < 0 ||
      !Array.isArray(data.items) || data.items.length < 1 || data.items.length > 100) {
    throw new Error("INVALID_ORDER_CONTEXT");
  }
  const items = data.items.map(raw => {
    const item = record(raw);
    if (!Number.isSafeInteger(item.quantity) || (item.quantity as number) < 1) {
      throw new Error("INVALID_ORDER_CONTEXT");
    }
    return {name: requiredText(item.name, 160), quantity: item.quantity as number};
  });
  const estimate = data.estimatedReadyAt == null ? null : timestamp(data.estimatedReadyAt);
  const riderIntegration = data.riderIntegration == null ? null : record(data.riderIntegration);
  return {
    orderId,
    status,
    storeName: requiredText(store.name, 120),
    items,
    totalMinor: data.totalMinor as number,
    currency: "PEN",
    createdAtEpochMillis: createdAt,
    updatedAtEpochMillis: updatedAt,
    estimatedReadyAtEpochMillis: estimate,
    riderAssigned: riderIntegration?.assignment != null,
    cancellationAllowed: status === "PENDING_CONFIRMATION",
  };
}

function record(value: unknown): Record<string, unknown> {
  if (value === null || typeof value !== "object" || Array.isArray(value)) {
    throw new Error("INVALID_ORDER_CONTEXT");
  }
  return value as Record<string, unknown>;
}

function timestamp(value: unknown): number {
  if (!(value instanceof Timestamp)) throw new Error("INVALID_ORDER_CONTEXT");
  return value.toMillis();
}

function requiredText(value: unknown, maxLength: number): string {
  if (typeof value !== "string" || !value.trim() || value.length > maxLength) {
    throw new Error("INVALID_ORDER_CONTEXT");
  }
  return value.replace(/[\r\n<>]/g, " ").trim();
}
