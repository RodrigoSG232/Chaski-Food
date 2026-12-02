import { getApps } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getFirestore } from "firebase-admin/firestore";
import { onCall, HttpsError } from "firebase-functions/v2/https";
import { defineString } from "firebase-functions/params";
import { AuthenticationRequired, verifyBuyerToken } from "../auth/verifyBuyerToken";
import { initializeRuntimeApp, resolveRuntimeEnvironment } from "../runtimeEnvironment";
import { parseAssistantRequest } from "./assistantPolicy";
import { answerAssistant } from "./assistantService";

const runtimeAccount = defineString("FOOD_ASSISTANT_RUNTIME", {default: "food-assistant@chaski-food-9adba.iam.gserviceaccount.com"});

export const foodAssistant = onCall({region: "southamerica-west1", serviceAccount: runtimeAccount,
  invoker: "public", maxInstances: 1, concurrency: 4, timeoutSeconds: 60}, async request => {
  if (!request.auth) throw new HttpsError("unauthenticated", "Inicia sesión para usar el asistente.");
  const input = parseAssistantRequest(request.data);
  const runtime = resolveRuntimeEnvironment(process.env, "foodAssistant");
  // Never send emulator data to a paid AI provider or use real credentials in LOCAL.
  if (runtime.mode === "LOCAL" || process.env.FOOD_ASSISTANT_ENABLED !== "true")
    throw new HttpsError("failed-precondition", "El asistente todavía no está activado en este entorno.");
  if (!process.env.FOOD_ASSISTANT_TEST_UID || request.auth.uid !== process.env.FOOD_ASSISTANT_TEST_UID)
    throw new HttpsError("permission-denied", "Esta cuenta todavía no está habilitada para el piloto.");
  const app = getApps().find(a => a.name === "[DEFAULT]") ?? initializeRuntimeApp(runtime);
  if (app.options.projectId !== runtime.projectId) throw new HttpsError("unavailable", "Configuración no disponible.");
  try {
    const uid = await verifyBuyerToken(getAuth(app), request.rawRequest.get("authorization"));
    if (uid !== request.auth.uid) throw new AuthenticationRequired();
    return await answerAssistant(getFirestore(app), uid, input, runtime.projectId, process.env.FOOD_GEMINI_MODEL ?? "gemini-3.8-flash");
  } catch (error) {
    if (error instanceof HttpsError) throw error;
    if (error instanceof AuthenticationRequired) throw new HttpsError("unauthenticated", "Vuelve a iniciar sesión.");
    console.warn("foodAssistant request failed");
    throw new HttpsError("unavailable", "No pudimos consultar el asistente.");
  }
});
