export type Turn = {role: "user" | "assistant"; text: string};
export type AnalysisRequest = {
  requestId: string; businessId: string; days: number; storeId: string | null; body: string; history: Turn[];
};
export type AnalysisReply = {
  contractVersion: 1; answer: string; businessId: string; days: number; storeId: string | null;
  generatedAtEpochMillis: number;
};
type ErrorCode = "invalid-argument" | "unauthenticated" | "permission-denied" | "failed-precondition" |
  "unavailable" | "already-exists" | "resource-exhausted";
export class AnalysisError extends Error {
  constructor(readonly code: ErrorCode, message: string, readonly reason?: string) { super(message); }
}
export const validId = (value: unknown): value is string =>
  typeof value === "string" && /^[A-Za-z0-9_-]{1,128}$/.test(value);
export function record(raw: unknown): Record<string, unknown> {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) throw new AnalysisError("invalid-argument", "Datos inválidos.");
  return raw as Record<string, unknown>;
}
export function parseRequest(raw: unknown): AnalysisRequest {
  const d = record(raw);
  const fields = new Set(["requestId", "businessId", "days", "storeId", "body", "history"]);
  if (Object.keys(d).some(key => !fields.has(key)) || typeof d.requestId !== "string" ||
      !/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(d.requestId) ||
      !validId(d.businessId) || ![7, 30, 90].includes(d.days as number) ||
      (d.storeId !== null && !validId(d.storeId)) || typeof d.body !== "string" ||
      !d.body.trim() || d.body.length > 1000 || !Array.isArray(d.history) || d.history.length > 8) {
    throw new AnalysisError("invalid-argument", "La consulta comercial no es válida.");
  }
  const history = d.history.map(rawTurn => {
    const turn = record(rawTurn);
    if (Object.keys(turn).some(key => key !== "role" && key !== "text") ||
        (turn.role !== "user" && turn.role !== "assistant") || typeof turn.text !== "string" ||
        !turn.text.trim() || turn.text.length > 2500) {
      throw new AnalysisError("invalid-argument", "El historial no es válido.");
    }
    return {role: turn.role, text: turn.text.trim()} as Turn;
  });
  return {requestId: d.requestId, businessId: d.businessId, days: d.days as number,
    storeId: d.storeId as string | null, body: d.body.trim(), history};
}
