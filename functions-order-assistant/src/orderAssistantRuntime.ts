import { App, getApps, initializeApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { defineBoolean, defineString } from "firebase-functions/params";
import { HttpsError } from "firebase-functions/v2/https";

export const runtimeAccount = defineString("ORDER_ASSISTANT_RUNTIME", {
  default: "order-assistant@chaski-food-9adba.iam.gserviceaccount.com",
});

export const assistantEnabled = defineBoolean("ORDER_ASSISTANT_ENABLED", {
  default: false,
});

export const assistantModel = defineString("ORDER_ASSISTANT_MODEL", {
  default: "gemini-3.8-flash",
  input: {
    text: {
      validationRegex: /^gemini-[a-z0-9.-]+$/,
      validationErrorMessage: "Configura un identificador válido de modelo Gemini.",
    },
  },
});

export function activeOrderAssistantApp(): {app: App; projectId: string} {
  const projectId = process.env.GCLOUD_PROJECT ?? process.env.GOOGLE_CLOUD_PROJECT;
  if (projectId !== "chaski-food-9adba" || !assistantEnabled.value()) {
    throw new HttpsError("failed-precondition", "El asistente de pedidos todavía no está activado.");
  }
  const app = getApps().find(candidate => candidate.name === "[DEFAULT]") ?? initializeApp({projectId});
  return {app, projectId};
}

export async function verifiedOrderAssistantUid(
  authorization: string | undefined,
  expectedUid: string,
  app: App,
): Promise<string> {
  const match = /^Bearer ([^ ]+)$/.exec(authorization ?? "");
  if (!match) throw new HttpsError("unauthenticated", "Vuelve a iniciar sesión.");
  try {
    const uid = (await getAuth(app).verifyIdToken(match[1], true)).uid;
    if (uid !== expectedUid) throw new Error("AUTH_UID_MISMATCH");
    return uid;
  } catch {
    throw new HttpsError("unauthenticated", "Vuelve a iniciar sesión.");
  }
}
