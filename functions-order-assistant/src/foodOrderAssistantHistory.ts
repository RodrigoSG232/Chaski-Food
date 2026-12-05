import { getFirestore } from "firebase-admin/firestore";
import { HttpsError, onCall } from "firebase-functions/v2/https";
import { FirestoreOrderDocumentSource, OrderContextReader } from "./orderContext";
import {
  FirestoreOrderAssistantHistoryStore,
  parseOrderAssistantHistoryRequest,
} from "./orderAssistantHistory";
import {
  activeOrderAssistantApp,
  runtimeAccount,
  verifiedOrderAssistantUid,
} from "./orderAssistantRuntime";

export const foodOrderAssistantHistory = onCall({
  region: "southamerica-west1",
  serviceAccount: runtimeAccount,
  invoker: "public",
  maxInstances: 1,
  concurrency: 4,
  timeoutSeconds: 30,
}, async request => {
  if (!request.auth) throw new HttpsError("unauthenticated", "Inicia sesión para consultar tu pedido.");
  const input = parseOrderAssistantHistoryRequest(request.data);
  const {app} = activeOrderAssistantApp();
  try {
    const uid = await verifiedOrderAssistantUid(
      request.rawRequest.get("authorization"),
      request.auth.uid,
      app,
    );
    const db = getFirestore(app);
    await new OrderContextReader(new FirestoreOrderDocumentSource(db)).read(uid, input.orderId);
    const store = new FirestoreOrderAssistantHistoryStore(db);
    if (input.action === "CLEAR") {
      await store.clear(uid, input.orderId);
      return {contractVersion: 1, orderId: input.orderId, exchanges: []};
    }
    return {
      contractVersion: 1,
      orderId: input.orderId,
      exchanges: await store.list(uid, input.orderId),
    };
  } catch (error) {
    if (error instanceof HttpsError) throw error;
    console.warn("foodOrderAssistantHistory request failed", {code: "ORDER_ASSISTANT_HISTORY_FAILED"});
    throw new HttpsError("unavailable", "No pudimos consultar el historial del asistente.");
  }
});
