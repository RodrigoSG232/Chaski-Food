import assert from "node:assert/strict";
import test from "node:test";
import { OrderAssistantContext } from "../src/orderContext";
import { OrderAssistantRequest } from "../src/orderAssistantPolicy";
import { parseOrderAssistantModelResponse, vertexRequest } from "../src/vertexProvider";

const request: OrderAssistantRequest = {
  requestId: "155d6d1e-f2f2-4d68-95b6-6de0b7f7c722",
  orderId: "order_123",
  body: "¿Cuándo estará listo?",
  history: [],
};
const context: OrderAssistantContext = {
  orderId: "order_123",
  status: "PREPARING",
  storeName: "Local Centro",
  items: [{name: "Hamburguesa", quantity: 1}],
  totalMinor: 2500,
  currency: "PEN",
  createdAtEpochMillis: 1_000,
  updatedAtEpochMillis: 2_000,
  estimatedReadyAtEpochMillis: 1_800_000,
  riderAssigned: false,
  cancellationAllowed: false,
};

test("construye una petición con contexto permitido y reglas informativas", () => {
  const serialized = JSON.stringify(vertexRequest(request, context));
  assert.match(serialized, /CONTEXTO_PEDIDO/);
  assert.match(serialized, /No canceles/);
  assert.match(serialized, /PREPARING/);
  assert.doesNotMatch(serialized, /pickupCode|buyerSnapshot|dropoffSnapshot|phone|latitude/);
});

test("acepta únicamente una respuesta JSON breve", () => {
  assert.equal(parseOrderAssistantModelResponse('{"answer":" Tu pedido sigue en preparación. "}'),
    "Tu pedido sigue en preparación.");
  for (const invalid of [
    "texto libre",
    "{}",
    '{"answer":""}',
    '{"answer":"ok","action":"CANCEL"}',
    JSON.stringify({answer: "a".repeat(1501)}),
  ]) assert.throws(() => parseOrderAssistantModelResponse(invalid), /INVALID_MODEL_RESPONSE/);
});
