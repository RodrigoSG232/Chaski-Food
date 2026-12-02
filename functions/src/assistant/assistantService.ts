import { createHash } from "node:crypto";
import { Firestore, Timestamp } from "firebase-admin/firestore";
import { HttpsError } from "firebase-functions/v2/https";
import { AssistantReply, AssistantRequest } from "./assistantPolicy";
import { readAssistantCatalog } from "./assistantCatalog";
import { recommendWithVertex } from "./vertexProvider";

const hash = (text: string) => createHash("sha256").update(text).digest("hex");

/** One logical send reserves quota once. Replayed requests never repeat a paid model call. */
export async function answerAssistant(db: Firestore, uid: string, request: AssistantRequest, projectId: string, model: string,
  sources = {catalog: readAssistantCatalog, recommend: recommendWithVertex}): Promise<AssistantReply> {
  const now = Date.now();
  const date = new Date(now - 5 * 3600000).toISOString().slice(0, 10);
  const ref = db.doc(`assistant_requests/${hash(`${uid}:${request.requestId}`)}`);
  const projectQuota = db.doc(`assistant_usage/${date}`), userQuota = db.doc(`assistant_usage/${date}_${hash(uid)}`);
  const requestHash = hash(JSON.stringify(request));
  const previous = await db.runTransaction(async tx => {
    const [saved, global, personal] = await Promise.all([tx.get(ref), tx.get(projectQuota), tx.get(userQuota)]);
    if (saved.exists) {
      if (saved.get("requestHash") !== requestHash) throw new HttpsError("already-exists", "El identificador ya se usó para otro mensaje.");
      if (saved.get("status") === "DONE") return saved.get("reply") as AssistantReply;
      throw new HttpsError("unavailable", "Esta consulta no terminó. Puedes enviar un nuevo mensaje.");
    }
    const count = (doc: typeof global) => {
      const value = doc.exists ? doc.get("count") : 0;
      if (!Number.isSafeInteger(value) || value < 0) throw new HttpsError("unavailable", "No se pudo verificar el límite.");
      return value as number;
    };
    const total = count(global), used = count(personal);
    if (total >= 50 || used >= 10) throw new HttpsError("resource-exhausted", "Se alcanzó el límite diario del asistente.");
    tx.set(projectQuota, {count: total + 1}); tx.set(userQuota, {count: used + 1});
    tx.create(ref, {uid, requestHash, status: "PENDING", createdAt: Timestamp.fromMillis(now)});
    return null;
  });
  if (previous) return previous;
  try {
    const catalog = await sources.catalog(db, new Date(now));
    const result = catalog.length ? await sources.recommend(projectId, model, request, catalog) : {
      answer: "Por ahora no encontré productos disponibles en la muestra de locales abiertos. Revisa Buscar para comprobar la oferta de tu dirección.", offers: [],
    };
    const reply: AssistantReply = {contractVersion: 1, mode: catalog.length ? "GEMINI" : "CATALOG", ...result, generatedAtEpochMillis: Date.now()};
    await ref.update({status: "DONE", reply});
    return reply;
  } catch (error) {
    await ref.update({status: "FAILED"}).catch(() => {});
    // No prompts, model output, tokens, account IDs or provider response bodies in logs.
    const code = error instanceof Error && /^(VERTEX_\d{3}|INVALID_MODEL_RESPONSE|EMPTY_MODEL_RESPONSE|MODEL_NOT_CONFIGURED)$/.test(error.message)
      ? error.message : error instanceof Error && error.name === "TimeoutError" ? "VERTEX_TIMEOUT" : "ASSISTANT_FAILED";
    console.warn("foodAssistant provider failure", {code});
    throw new HttpsError("unavailable", "El asistente no pudo responder. Puedes continuar en Buscar.");
  }
}
