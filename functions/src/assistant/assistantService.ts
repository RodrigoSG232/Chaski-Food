import { createHash } from "node:crypto";
import { Firestore, Timestamp } from "firebase-admin/firestore";
import { HttpsError } from "firebase-functions/v2/https";
import { AssistantReply, AssistantRequest } from "./assistantPolicy";
import { readAssistantCatalog } from "./assistantCatalog";
import { recommendWithVertex } from "./vertexProvider";

const hash = (text: string) => createHash("sha256").update(text).digest("hex");

/** One logical send is registered once. Replayed requests never repeat a paid model call. */
export async function answerAssistant(db: Firestore, uid: string, request: AssistantRequest, projectId: string, model: string,
  sources = {catalog: readAssistantCatalog, recommend: recommendWithVertex}): Promise<AssistantReply> {
  const now = Date.now();
  const ref = db.doc(`assistant_requests/${hash(`${uid}:${request.requestId}`)}`);
  const requestHash = hash(JSON.stringify(request));
  const previous = await db.runTransaction(async tx => {
    const saved = await tx.get(ref);
    if (saved.exists) {
      if (saved.get("requestHash") !== requestHash) throw new HttpsError("already-exists", "El identificador ya se usó para otro mensaje.");
      if (saved.get("status") === "DONE") return saved.get("reply") as AssistantReply;
      throw new HttpsError("unavailable", "Esta consulta no terminó. Puedes enviar un nuevo mensaje.");
    }
    tx.create(ref, {uid, requestHash, status: "PENDING", createdAt: Timestamp.fromMillis(now)});
    return null;
  });
  if (previous) return previous;
  try {
    const catalog = await sources.catalog(db, new Date(now), uid, request);
    const available = catalog.stores.length > 0;
    const result = available ? await sources.recommend(projectId, model, request, catalog) : {
      answer: "No encontré locales abiertos con cobertura para tu dirección en la muestra consultada. Puedes revisar más opciones en Buscar o cambiar la dirección seleccionada.", offers: [], stores: [],
    };
    const reply: AssistantReply = {contractVersion: 1, mode: available ? "GEMINI" : "CATALOG", ...result, generatedAtEpochMillis: Date.now()};
    await ref.update({status: "DONE", reply});
    return reply;
  } catch (error) {
    await ref.update({status: "FAILED"}).catch(() => {});
    if (error instanceof HttpsError) throw error;
    // No prompts, model output, tokens, account IDs or provider response bodies in logs.
    const code = error instanceof Error && /^(VERTEX_\d{3}|INVALID_MODEL_RESPONSE|EMPTY_MODEL_RESPONSE|MODEL_NOT_CONFIGURED)$/.test(error.message)
      ? error.message : error instanceof Error && error.name === "TimeoutError" ? "VERTEX_TIMEOUT" : "ASSISTANT_FAILED";
    console.warn("foodAssistant provider failure", {code});
    throw new HttpsError("unavailable", "El asistente no pudo responder. Puedes continuar en Buscar.");
  }
}
