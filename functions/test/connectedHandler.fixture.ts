/** CLOUD policy with explicit demo SDK adapters. No Cloud initialization, credentials or routing calls. */
import assert from "node:assert/strict";
import { App } from "firebase-admin/app";
import { createFoodApiHandler } from "../src/foodApiHandler";
import { resolveRuntimeEnvironment } from "../src/runtimeEnvironment";
import { RiderActivation } from "../src/integration/riderActivation";
import { EVIDENCE_DISABLED_CONFIG, EVIDENCE_ENABLED_CONFIG, IncidentEvidenceConfig } from "../src/orders/incidentUploadPolicy";

export function connectedHttp(app: App, riderActivation?: RiderActivation, deliveryChat = false,
  incidentEvidence: boolean | IncidentEvidenceConfig = false) {
  const evidenceConfig = typeof incidentEvidence === "boolean" ? (incidentEvidence ? EVIDENCE_ENABLED_CONFIG : EVIDENCE_DISABLED_CONFIG) : incidentEvidence;
  assert.equal(app.options.projectId, "demo-chaski-hu15");
  assert.equal(process.env.FIRESTORE_EMULATOR_HOST, "127.0.0.1:8089");
  assert.equal(process.env.FIREBASE_AUTH_EMULATOR_HOST, "127.0.0.1:9099");
  const handler = createFoodApiHandler({
    runtime: () => resolveRuntimeEnvironment({ K_SERVICE: "foodapi", FUNCTION_TARGET: "foodApi", GCLOUD_PROJECT: "chaski-food-9adba" }, "foodApi"),
    app: () => app,
    routeReader: () => { throw new Error("REAL_ROUTE_FORBIDDEN_IN_CONNECTED_TEST"); },
    ...(riderActivation ? { riderActivation: () => riderActivation } : {}),
    deliveryChat: () => deliveryChat,
    incidentEvidence: () => evidenceConfig,
  });
  return async (token: string | undefined, route: string, body?: unknown, method?: string) => {
    const url = new URL(`http://localhost/api/v1${route}`);
    const result: { status: number; body: Record<string, any> } = { status: 200, body: {} };
    const response = { set() { return this; }, status(value: number) { result.status = value; return this; },
      json(value: Record<string, any>) { result.body = value; return this; }, end() { return this; },
      send(value: Buffer) { result.body = { bytes: value.length }; return this; } };
    // A Buffer body is sent like Functions delivers a raw upload: rawBody + Content-Type image/jpeg.
    const raw = Buffer.isBuffer(body);
    const request = { path: url.pathname, method: method ?? (body === undefined ? "GET" : "POST"), body, rawBody: raw ? body : undefined,
      query: Object.fromEntries(url.searchParams), get: (name: string) => name.toLowerCase() === "content-type"
        ? (raw ? "image/jpeg" : "application/json") : token ? `Bearer ${token}` : undefined };
    await handler(request as unknown as Parameters<typeof handler>[0], response as unknown as Parameters<typeof handler>[1]);
    return result;
  };
}
