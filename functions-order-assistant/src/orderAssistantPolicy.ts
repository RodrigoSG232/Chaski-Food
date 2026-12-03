import { HttpsError } from "firebase-functions/v2/https";

export type OrderAssistantTurn = {
  role: "user" | "assistant";
  text: string;
};

export type OrderAssistantRequest = {
  requestId: string;
  orderId: string;
  body: string;
  history: OrderAssistantTurn[];
};

export type OrderAssistantSummary = {
  orderId: string;
  status: string;
  updatedAtEpochMillis: number;
};

export type OrderAssistantReply = {
  contractVersion: 1;
  answer: string;
  order: OrderAssistantSummary;
  generatedAtEpochMillis: number;
};

const requestKeys = new Set(["requestId", "orderId", "body", "history"]);
const turnKeys = new Set(["role", "text"]);
const uuidV4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const documentId = /^[A-Za-z0-9_-]{1,128}$/;

export function parseOrderAssistantRequest(raw: unknown): OrderAssistantRequest {
  const data = record(raw);
  if (!data || Object.keys(data).some(key => !requestKeys.has(key)) ||
      typeof data.requestId !== "string" || !uuidV4.test(data.requestId) ||
      typeof data.orderId !== "string" || !documentId.test(data.orderId) ||
      typeof data.body !== "string" || !data.body.trim() || data.body.length > 1000 ||
      !Array.isArray(data.history) || data.history.length > 8) {
    throw invalidRequest();
  }
  const history = data.history.map(parseTurn);
  return {
    requestId: data.requestId,
    orderId: data.orderId,
    body: data.body.trim(),
    history,
  };
}

function parseTurn(raw: unknown): OrderAssistantTurn {
  const turn = record(raw);
  if (!turn || Object.keys(turn).some(key => !turnKeys.has(key)) ||
      (turn.role !== "user" && turn.role !== "assistant") ||
      typeof turn.text !== "string" || !turn.text.trim() || turn.text.length > 1500) {
    throw invalidRequest();
  }
  return {role: turn.role, text: turn.text.trim()};
}

function record(value: unknown): Record<string, unknown> | null {
  return value !== null && typeof value === "object" && !Array.isArray(value)
    ? value as Record<string, unknown>
    : null;
}

function invalidRequest(): HttpsError {
  return new HttpsError("invalid-argument", "La consulta del pedido no es válida.");
}
