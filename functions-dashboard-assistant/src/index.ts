import {getApps, initializeApp} from "firebase-admin/app";
import {getAuth} from "firebase-admin/auth";
import {defineBoolean, defineString} from "firebase-functions/params";
import {HttpsError, onCall} from "firebase-functions/v2/https";
import {foodDashboardSource} from "./dashboardSource";
import {AnalysisError, parseRequest} from "./policy";
import {DashboardAnalyst} from "./service";
import {vertexAnalysis} from "./vertex";

const enabled = defineBoolean("DASHBOARD_ASSISTANT_ENABLED", {default: false});
const model = defineString("DASHBOARD_ASSISTANT_MODEL", {default: "gemini-3.8-flash"});
const account = defineString("DASHBOARD_ASSISTANT_RUNTIME", {
  default: "dashboard-assistant@chaski-food-9adba.iam.gserviceaccount.com",
});
let analyst: DashboardAnalyst | undefined;

// Dedicated codebase and identity. No writes to Firestore, no changes to existing APIs.
export const foodDashboardAssistant = onCall({region: "southamerica-west1", serviceAccount: account,
  invoker: "public", maxInstances: 1, concurrency: 4, timeoutSeconds: 60}, async request => {
  if (!request.auth) throw new HttpsError("unauthenticated", "Inicia sesión para consultar tus indicadores.");
  const project = process.env.GCLOUD_PROJECT ?? process.env.GOOGLE_CLOUD_PROJECT;
  if (project !== "chaski-food-9adba" || !enabled.value()) {
    throw new HttpsError("failed-precondition", "El asistente comercial todavía no está activado.");
  }
  try {
    const input = parseRequest(request.data), bearer = request.rawRequest.get("authorization") ?? "";
    const match = /^Bearer ([^ ]+)$/.exec(bearer);
    if (!match) throw new AnalysisError("unauthenticated", "Vuelve a iniciar sesión.");
    const app = getApps().find(a => a.name === "[DEFAULT]") ?? initializeApp({projectId: project});
    let uid: string;
    try { uid = (await getAuth(app).verifyIdToken(match[1], true)).uid; }
    catch { throw new AnalysisError("unauthenticated", "Vuelve a iniciar sesión."); }
    if (uid !== request.auth.uid) throw new AnalysisError("unauthenticated", "La sesión cambió.");
    analyst ??= new DashboardAnalyst(foodDashboardSource(), vertexAnalysis(project, model.value()));
    return await analyst.answer(uid, bearer, input);
  } catch (error) {
    if (error instanceof AnalysisError) {
      // Only diagnostic codes are logged, never questions, tokens or commercial metrics.
      if (error.code === "unavailable") console.warn("dashboardAssistant unavailable", {code: error.reason ?? "ANALYSIS_UNAVAILABLE"});
      throw new HttpsError(error.code, error.message, error.reason ? {code: error.reason} : undefined);
    }
    console.warn("dashboardAssistant failed", {code: "ANALYSIS_FAILED"});
    throw new HttpsError("unavailable", "No pudimos analizar los indicadores. Inténtalo nuevamente.");
  }
});
