import { HttpsError } from "firebase-functions/v2/https";

export type AssistantTurn = { role: "user" | "assistant"; text: string };
export type AssistantRequest = { requestId: string; body: string; history: AssistantTurn[]; addressId?: string; addressVersion?: number };
export type AssistantOffer = { storeId: string; productId: string; storeName: string; productName: string; priceMinor: number };
export type AssistantStore = { storeId: string; name: string; distanceKm: number };
export type AssistantCatalog = { offers: AssistantOffer[]; stores: AssistantStore[]; partial: boolean };
export type AssistantReply = { contractVersion: 1; mode: "GEMINI" | "CATALOG"; answer: string;
  offers: AssistantOffer[]; stores: AssistantStore[]; generatedAtEpochMillis: number };

/** The client supplies conversation text, never prices or trusted catalog context. */
export function parseAssistantRequest(raw: unknown): AssistantRequest {
  const d = raw as Record<string, unknown> | null;
  if (!d || typeof d !== "object" || Array.isArray(d) ||
      Object.keys(d).some(k => !["requestId", "body", "history", "addressId", "addressVersion"].includes(k)) ||
      (d.addressId !== undefined && (typeof d.addressId !== "string" || !/^[A-Za-z0-9_-]{1,128}$/.test(d.addressId))) ||
      (d.addressVersion !== undefined && (!Number.isSafeInteger(d.addressVersion) || (d.addressVersion as number) < 0 || d.addressId === undefined)) ||
      typeof d.requestId !== "string" || !/^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/i.test(d.requestId) ||
      typeof d.body !== "string" || !d.body.trim() || d.body.length > 1000 ||
      !Array.isArray(d.history) || d.history.length > 8) throw new HttpsError("invalid-argument", "Mensaje inválido.");
  const history = d.history.map((turn: unknown) => {
    const t = turn as Record<string, unknown> | null;
    if (!t || typeof t !== "object" || Array.isArray(t) || Object.keys(t).some(k => !["role", "text"].includes(k)) ||
        !["user", "assistant"].includes(String(t.role)) || typeof t.text !== "string" ||
        !t.text.trim() || t.text.length > 1500) throw new HttpsError("invalid-argument", "Historial inválido.");
    return { role: t.role as AssistantTurn["role"], text: t.text.trim() };
  });
  return { requestId: d.requestId, body: d.body.trim(), history,
    ...(d.addressId !== undefined ? {addressId: d.addressId as string} : {}),
    ...(d.addressVersion !== undefined ? {addressVersion: d.addressVersion as number} : {}) };
}

/** The model may only select known offers. Names, prices and navigation IDs come from Firestore. */
export function parseAssistantSelection(text: string, catalog: AssistantOffer[], stores: AssistantStore[] = []):
  { answer: string; offers: AssistantOffer[]; stores: AssistantStore[] } {
  const d = JSON.parse(text) as { answer?: unknown; selections?: unknown; storeSelections?: unknown };
  const selectedStores = d?.storeSelections ?? [];
  if (!d || typeof d.answer !== "string" || !d.answer.trim() || d.answer.length > 1500 ||
      !Array.isArray(d.selections) || d.selections.length > 3 ||
      d.selections.some(i => !Number.isInteger(i) || i < 0 || i >= catalog.length) ||
      !Array.isArray(selectedStores) || selectedStores.length > 5 ||
      selectedStores.some(i => !Number.isInteger(i) || i < 0 || i >= stores.length) ||
      (d.selections.length > 0 && selectedStores.length > 0)) throw new Error("INVALID_MODEL_RESPONSE");
  return { answer: d.answer.trim(), offers: [...new Set<number>(d.selections)].map(i => catalog[i]),
    stores: [...new Set<number>(selectedStores)].map(i => stores[i]) };
}
