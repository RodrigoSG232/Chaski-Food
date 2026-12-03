import assert from "node:assert/strict";
import test from "node:test";
import { OrderAssistantContext, OrderContextReader, OrderDocumentSource } from "../src/orderContext";
import { OrderAssistantReply, OrderAssistantRequest } from "../src/orderAssistantPolicy";
import { answerOrderAssistant, OrderAssistantRequestStore } from "../src/orderAssistantService";

const request: OrderAssistantRequest = {
  requestId: "155d6d1e-f2f2-4d68-95b6-6de0b7f7c722",
  orderId: "order_123",
  body: "¿Qué significa su estado?",
  history: [],
};
const context: OrderAssistantContext = {
  orderId: "order_123", status: "PREPARING", storeName: "Local Centro",
  items: [{name: "Hamburguesa", quantity: 1}], totalMinor: 2500, currency: "PEN",
  createdAtEpochMillis: 1_000, updatedAtEpochMillis: 2_000, estimatedReadyAtEpochMillis: 1_800_000,
  riderAssigned: false, cancellationAllowed: false,
};

class ContextSource implements OrderDocumentSource {
  async get(): Promise<Record<string, unknown>> {
    const {Timestamp} = await import("firebase-admin/firestore");
    return {schemaVersion: 1, orderId: context.orderId, buyerUid: "buyer_1", status: context.status,
      storeSnapshot: {name: context.storeName}, items: context.items, totalMinor: context.totalMinor, currency: context.currency,
      createdAt: Timestamp.fromMillis(context.createdAtEpochMillis), updatedAt: Timestamp.fromMillis(context.updatedAtEpochMillis),
      estimatedReadyAt: Timestamp.fromMillis(context.estimatedReadyAtEpochMillis!), riderIntegration: null};
  }
}

class MemoryStore implements OrderAssistantRequestStore {
  status: "EMPTY" | "PENDING" | "FAILED" | "DONE" = "EMPTY";
  reply: OrderAssistantReply | null = null;
  requestId: string | null = null;
  async reserve(_uid: string, value: OrderAssistantRequest) {
    if (this.requestId && this.requestId !== JSON.stringify(value)) throw new Error("CONFLICT");
    this.requestId = JSON.stringify(value);
    if (this.status === "DONE") return {kind: "DONE" as const, reply: this.reply!};
    if (this.status === "PENDING") throw new Error("PENDING");
    this.status = "PENDING";
    return {kind: "NEW" as const};
  }
  async complete(_uid: string, _request: OrderAssistantRequest, reply: OrderAssistantReply) {
    this.status = "DONE"; this.reply = reply;
  }
  async fail() { this.status = "FAILED"; }
}

test("persiste y reutiliza una respuesta sin repetir el proveedor", async () => {
  const store = new MemoryStore();
  let providerCalls = 0;
  const reader = new OrderContextReader(new ContextSource());
  const provider = async () => { providerCalls++; return "Tu pedido está en preparación."; };
  const first = await answerOrderAssistant("buyer_1", request, reader, store, provider, () => 3_000);
  const replay = await answerOrderAssistant("buyer_1", request, reader, store, provider, () => 4_000);
  assert.deepEqual(replay, first);
  assert.equal(providerCalls, 1);
  assert.equal(first.order.status, "PREPARING");
  assert.equal(first.generatedAtEpochMillis, 3_000);
});

test("permite reintentar una consulta fallida con el mismo identificador", async () => {
  const store = new MemoryStore();
  const reader = new OrderContextReader(new ContextSource());
  let fail = true;
  const provider = async () => {
    if (fail) { fail = false; throw new Error("PROVIDER_FAILED"); }
    return "Respuesta recuperada.";
  };
  await assert.rejects(answerOrderAssistant("buyer_1", request, reader, store, provider));
  const result = await answerOrderAssistant("buyer_1", request, reader, store, provider, () => 5_000);
  assert.equal(result.answer, "Respuesta recuperada.");
  assert.equal(store.status, "DONE");
});
