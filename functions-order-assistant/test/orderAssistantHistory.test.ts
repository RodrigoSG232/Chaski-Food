import assert from "node:assert/strict";
import test from "node:test";
import { Timestamp } from "firebase-admin/firestore";
import { HttpsError } from "firebase-functions/v2/https";
import {
  parseOrderAssistantHistoryRequest,
  parseStoredOrderAssistantExchange,
} from "../src/orderAssistantHistory";

test("acepta únicamente las operaciones de historial conocidas", () => {
  assert.deepEqual(parseOrderAssistantHistoryRequest({action: "LIST", orderId: "order_123"}), {
    action: "LIST",
    orderId: "order_123",
  });
  assert.deepEqual(parseOrderAssistantHistoryRequest({action: "CLEAR", orderId: "order_123"}), {
    action: "CLEAR",
    orderId: "order_123",
  });
});

test("rechaza operaciones, rutas y campos inesperados", () => {
  const invalid = [
    {action: "DELETE", orderId: "order_123"},
    {action: "LIST", orderId: "orders/other"},
    {action: "LIST", orderId: "order_123", uid: "buyer_1"},
    null,
  ];
  invalid.forEach(value => assert.throws(
    () => parseOrderAssistantHistoryRequest(value),
    error => error instanceof HttpsError && error.code === "invalid-argument",
  ));
});

test("proyecta un intercambio persistido sin exponer metadatos internos", () => {
  assert.deepEqual(parseStoredOrderAssistantExchange({
    schemaVersion: 1,
    uid: "buyer_1",
    orderId: "order_123",
    requestId: "155d6d1e-f2f2-4d68-95b6-6de0b7f7c722",
    question: "¿Cuánto falta?",
    answer: "El pedido continúa en preparación.",
    createdAt: Timestamp.fromMillis(3_000),
    expiresAt: Timestamp.fromMillis(4_000),
  }), {
    requestId: "155d6d1e-f2f2-4d68-95b6-6de0b7f7c722",
    question: "¿Cuánto falta?",
    answer: "El pedido continúa en preparación.",
    createdAtEpochMillis: 3_000,
  });
});

test("rechaza un intercambio incompleto o sobredimensionado", () => {
  const base = {
    schemaVersion: 1,
    requestId: "request_1",
    question: "Estado",
    answer: "En preparación",
    createdAt: Timestamp.fromMillis(3_000),
  };
  assert.throws(() => parseStoredOrderAssistantExchange({...base, answer: ""}));
  assert.throws(() => parseStoredOrderAssistantExchange({...base, question: "x".repeat(1_001)}));
  assert.throws(() => parseStoredOrderAssistantExchange({...base, createdAt: 3_000}));
});
