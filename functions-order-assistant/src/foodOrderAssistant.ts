import { getFirestore } from "firebase-admin/firestore";
import { HttpsError, onCall } from "firebase-functions/v2/https";
import { FirestoreOrderDocumentSource, OrderContextReader } from "./orderContext";
import { parseOrderAssistantRequest } from "./orderAssistantPolicy";
import {
  activeOrderAssistantApp,
  assistantModel,
  runtimeAccount,
  verifiedOrderAssistantUid,
} from "./orderAssistantRuntime";
import { answerOrderAssistant, FirestoreOrderAssistantRequestStore } from "./orderAssistantService";
import { vertexOrderAssistantProvider } from "./vertexProvider";

export const foodOrderAssistant = onCall({
  region: "southamerica-west1",
  serviceAccount: runtimeAccount,
  invoker: "public",
  maxInstances: 1,
  concurrency: 4,
  timeoutSeconds: 60,
}, async request => {
  if (!request.auth) throw new HttpsError("unauthenticated", "Inicia sesión para consultar tu pedido.");
  const input = parseOrderAssistantRequest(request.data);
  const {app, projectId} = activeOrderAssistantApp();
  try {
    const uid = await verifiedOrderAssistantUid(
      request.rawRequest.get("authorization"),
      request.auth.uid,
      app,
    );
    const db = getFirestore(app);
    return await answerOrderAssistant(
      uid,
      input,
      new OrderContextReader(new FirestoreOrderDocumentSource(db)),
      new FirestoreOrderAssistantRequestStore(db),
      vertexOrderAssistantProvider(projectId, assistantModel.value()),
    );
  } catch (error) {
    if (error instanceof HttpsError) throw error;
    const code = error instanceof Error && /^(VERTEX_\d{3}|INVALID_MODEL_RESPONSE|EMPTY_MODEL_RESPONSE|MODEL_NOT_CONFIGURED)$/.test(error.message)
      ? error.message
      : error instanceof Error && error.name === "TimeoutError" ? "VERTEX_TIMEOUT" : "ORDER_ASSISTANT_FAILED";
    console.warn("foodOrderAssistant request failed", {code});
    throw new HttpsError("unavailable", "No pudimos consultar el asistente de pedidos.");
  }
});
