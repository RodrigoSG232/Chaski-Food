import assert from "node:assert/strict";
import test from "node:test";
import { Timestamp } from "firebase-admin/firestore";
import { HttpsError } from "firebase-functions/v2/https";
import { OrderContextReader, OrderDocumentSource } from "../src/orderContext";

const order = () => ({
  schemaVersion: 1,
  orderId: "order_123",
  buyerUid: "buyer_1",
  status: "PREPARING",
  storeSnapshot: {name: "Local Centro", phone: "+51999999999"},
  buyerSnapshot: {displayName: "Dato privado", phone: "+51988888888"},
  dropoffSnapshot: {addressText: "Dirección privada", location: {latitude: -12, longitude: -77}},
  items: [{name: "Hamburguesa", quantity: 2, unitPriceMinor: 1500}],
  totalMinor: 3500,
  currency: "PEN",
  createdAt: Timestamp.fromMillis(1_000),
  updatedAt: Timestamp.fromMillis(2_000),
  estimatedReadyAt: Timestamp.fromMillis(1_800_000),
  riderIntegration: {assignment: {id: "assignment_1"}, rider: {displayName: "Dato privado"}},
  pickupCode: "1234",
});

class MemorySource implements OrderDocumentSource {
  constructor(private readonly value: Record<string, unknown> | null) {}
  async get(): Promise<Record<string, unknown> | null> { return this.value; }
}

test("proyecta únicamente el contexto permitido de un pedido propio", async () => {
  const result = await new OrderContextReader(new MemorySource(order())).read("buyer_1", "order_123");
  assert.deepEqual(result, {
    orderId: "order_123",
    status: "PREPARING",
    storeName: "Local Centro",
    items: [{name: "Hamburguesa", quantity: 2}],
    totalMinor: 3500,
    currency: "PEN",
    createdAtEpochMillis: 1_000,
    updatedAtEpochMillis: 2_000,
    estimatedReadyAtEpochMillis: 1_800_000,
    riderAssigned: true,
    cancellationAllowed: false,
  });
  const serialized = JSON.stringify(result);
  ["pickupCode", "phone", "addressText", "latitude", "unitPriceMinor", "displayName"]
    .forEach(field => assert.equal(serialized.includes(field), false));
});

test("no distingue un pedido ajeno de uno inexistente", async () => {
  const foreign = new OrderContextReader(new MemorySource(order()));
  const missing = new OrderContextReader(new MemorySource(null));
  for (const operation of [foreign.read("other_buyer", "order_123"), missing.read("buyer_1", "order_123")]) {
    await assert.rejects(operation, error => error instanceof HttpsError && error.code === "not-found");
  }
});

test("rechaza un documento inconsistente sin filtrar detalles", async () => {
  const invalid = {...order(), totalMinor: -1};
  await assert.rejects(
    new OrderContextReader(new MemorySource(invalid)).read("buyer_1", "order_123"),
    error => error instanceof HttpsError && error.code === "unavailable" && !error.message.includes("totalMinor"),
  );
});
