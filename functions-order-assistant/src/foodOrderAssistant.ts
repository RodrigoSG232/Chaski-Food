import { getApps, initializeApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getFirestore } from "firebase-admin/firestore";
import { defineBoolean, defineString } from "firebase-functions/params";
import { HttpsError, onCall } from "firebase-functions/v2/https";
import { FirestoreOrderDocumentSource, OrderContextReader } from "./orderContext";
import { parseOrderAssistantRequest } from "./orderAssistantPolicy";
import { answerOrderAssistant, FirestoreOrderAssistantRequestStore } from "./orderAssistantService";
import { vertexOrderAssistantProvider } from "./vertexProvider";

const runtimeAccount = defineString("ORDER_ASSISTANT_RUNTIME", {
  default: "order-assistant@chaski-food-9adba.iam.gserviceaccount.com",
});

const assistantEnabled = defineBoolean("ORDER_ASSISTANT_ENABLED", {
  default: false,
});

const assistantModel = defineString("ORDER_ASSISTANT_MODEL", {
  default: "gemini-3.8-flash",
  input: {
    text: {
      validationRegex: /^gemini-[a-z0-9.-]+$/,
      validationErrorMessage: "Configura un identificador válido de modelo Gemini.",
    },
  },
});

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
  const projectId = process.env.GCLOUD_PROJECT ?? process.env.GOOGLE_CLOUD_PROJECT;
  if (projectId !== "chaski-food-9adba" || !assistantEnabled.value()) {
    throw new HttpsError("failed-precondition", "El asistente de pedidos todavía no está activado.");
  }
  const app = getApps().find(candidate => candidate.name === "[DEFAULT]") ?? initializeApp({projectId});
  try {
    const uid = await verifiedUid(request.rawRequest.get("authorization"), app.name);
    if (uid !== request.auth.uid) throw new HttpsError("unauthenticated", "Vuelve a iniciar sesión.");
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

async function verifiedUid(authorization: string | undefined, appName: string): Promise<string> {
  const match = /^Bearer ([^ ]+)$/.exec(authorization ?? "");
  if (!match) throw new HttpsError("unauthenticated", "Vuelve a iniciar sesión.");
  try {
    const app = getApps().find(candidate => candidate.name === appName);
    if (!app) throw new Error("APP_NOT_INITIALIZED");
    return (await getAuth(app).verifyIdToken(match[1], true)).uid;
  } catch {
    throw new HttpsError("unauthenticated", "Vuelve a iniciar sesión.");
  }
}
