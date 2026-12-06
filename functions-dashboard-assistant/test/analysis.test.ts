import assert from "node:assert/strict";
import test from "node:test";
import {foodDashboardSource, projectDashboards} from "../src/dashboardSource";
import {AnalysisError, AnalysisRequest, parseRequest} from "../src/policy";
import {DashboardAnalyst} from "../src/service";
import {analysisPrompt, parseAnalysisAnswer} from "../src/vertex";
import {readableMetrics} from "../src/presentation";

const request: AnalysisRequest = {requestId: "155d6d1e-f2f2-4d68-95b6-6de0b7f7c722", businessId: "business",
  days: 7, storeId: null, body: "Resume mis indicadores", history: []};

function dashboards() {
  const header = {contractVersion: 2, businessId: "business", days: 7, storeId: null,
    generatedAtEpochMillis: 1000, timeZone: "America/Lima", currency: "PEN", stores: [{storeId: "store", name: "Local Centro"}]};
  const timing = {medianSeconds: 120, measured: 1, eligible: 1};
  return [
    {...header, view: "sales", salesMinor: 2500, salesOrders: 1, averageTicketMinor: 2500,
      series: Array.from({length: 7}, (_, i) => ({date: `2026-12-0${i + 1}`, salesMinor: i === 6 ? 2500 : 0, salesOrders: i === 6 ? 1 : 0})),
      byStore: [{storeId: "store", salesMinor: 2500, salesOrders: 1}], inReview: {orders: 0, subtotalMinor: 0},
      notCollected: {orders: 0, subtotalMinor: 0}, unsuccessfulDeliveries: 0},
    {...header, view: "operations", decisions: {orders: 2, accepted: 1, rejected: 1, cancelled: 0, acceptanceRate: 50,
      rejectionsByReason: [{reason: "STORE_BUSY", count: 1}]}, acceptanceTime: timing, preparationTime: timing,
      estimates: {compared: 1, withinInitial: 1, withinCurrent: 1},
      deliveries: {completed: 1, success: 1, unsuccessful: 0, unsuccessfulRate: 0}, pickupWait: timing, deliveryTime: timing},
    {...header, view: "products", salesMinor: 2500, productsSold: 1,
      topByUnits: [{name: "Pollo", units: 2, amountMinor: 2500}], topByAmount: [{name: "Pollo", units: 2, amountMinor: 2500}],
      byCategory: [{name: "Platos", units: 2, amountMinor: 2500}]},
  ];
}

test("contrato estricto rechaza métricas suministradas por el cliente y periodos inválidos", () => {
  assert.deepEqual(parseRequest(request), request);
  assert.throws(() => parseRequest({...request, metrics: {salesMinor: 99999}}), AnalysisError);
  assert.throws(() => parseRequest({...request, days: 365}), AnalysisError);
  assert.throws(() => parseRequest({...request, storeId: "../foreign"}), AnalysisError);
});

test("proyecta solo indicadores coherentes del negocio y ámbito solicitado", () => {
  const bodies = dashboards();
  Object.assign(bodies[0], {buyerUid: "PRIVATE_UID", address: "PRIVATE_ADDRESS"});
  const snapshot = projectDashboards(request, bodies);
  const serialized = JSON.stringify(snapshot.metrics);
  assert.ok(serialized.includes("Pollo"));
  assert.ok(!serialized.includes("PRIVATE_"));
  assert.ok(!serialized.includes("businessId"));
  assert.throws(() => projectDashboards({...request, businessId: "foreign"}, bodies), AnalysisError);
  Object.assign(bodies[2], {salesMinor: 3000});
  assert.throws(() => projectDashboards(request, bodies), AnalysisError);
});

test("consulta únicamente GET de foodApi con la sesión original y no llama al modelo si se deniega acceso", async () => {
  const calls: {url: string; options?: RequestInit}[] = [];
  const bodies = dashboards();
  const source = foodDashboardSource((async (url: string | URL, options?: RequestInit) => {
    calls.push({url: String(url), options});
    const view = new URL(String(url)).searchParams.get("view");
    return new Response(JSON.stringify(bodies.find(d => d.view === view)), {status: 200});
  }) as typeof fetch);
  await source(request, "Bearer verified-test-token");
  assert.equal(calls.length, 3);
  assert.ok(calls.every(c => c.options?.method === "GET" &&
    (c.options.headers as Record<string, string>).Authorization === "Bearer verified-test-token" &&
    c.url.startsWith("https://foodapi-u65lcqarqa-tl.a.run.app/api/v1/commercial/dashboard?")));
  let modelCalls = 0;
  const denied = foodDashboardSource((async () => new Response("{}", {status: 403})) as typeof fetch);
  const analyst = new DashboardAnalyst(denied, async () => { modelCalls++; return "No debe ejecutarse"; });
  await assert.rejects(analyst.answer("owner", "Bearer test", request), {code: "permission-denied"});
  assert.equal(modelCalls, 0);
});

test("reutiliza una respuesta durante el proceso pero verifica de nuevo el ámbito antes de devolverla", async () => {
  let sourceCalls = 0, modelCalls = 0, scopeKey = "store-one";
  const analyst = new DashboardAnalyst(async () => { sourceCalls++; return {scopeKey, metrics: {salesMinor: 2500}}; },
    async () => { modelCalls++; return "Se registraron S/ 25.00 en ventas."; }, () => 1000);
  const [first, replay] = await Promise.all([analyst.answer("owner", "Bearer test", request), analyst.answer("owner", "Bearer test", request)]);
  assert.deepEqual(first, replay);
  assert.equal(modelCalls, 1);
  assert.equal(sourceCalls, 2);
  scopeKey = "store-two";
  await assert.rejects(analyst.answer("owner", "Bearer test", request), {reason: "SCOPE_CHANGED"});
  assert.equal(modelCalls, 1);
});

test("el prompt distingue medianas, cobertura y límites; la respuesta del modelo tiene contrato acotado", () => {
  const prompt = JSON.stringify(analysisPrompt(request, projectDashboards(request, dashboards()).metrics));
  assert.ok(prompt.includes("medianas"));
  assert.ok(prompt.includes("no pronostiques"));
  assert.equal(parseAnalysisAnswer({answer: " Resumen válido "}), "Resumen válido");
  assert.throws(() => parseAnalysisAnswer({answer: "Resumen", execute: "cancel"}), AnalysisError);
  assert.throws(() => parseAnalysisAnswer({answer: "a".repeat(2501)}), AnalysisError);
});

test("presenta ausencias, soles, tiempos y motivos sin exponer campos técnicos ni confundirlos con ceros", () => {
  const snapshot = projectDashboards(request, dashboards());
  const sales = snapshot.metrics.sales as Record<string, unknown>;
  const operations = snapshot.metrics.operations as Record<string, unknown>;
  sales.salesMinor = 125099;
  sales.averageTicketMinor = null;
  operations.acceptanceTime = {medianSeconds: null, measured: 0, eligible: 2};
  operations.preparationTime = {medianSeconds: 90, measured: 1, eligible: 2};
  const readable = readableMetrics(snapshot.metrics), serialized = JSON.stringify(readable);
  assert.ok(serialized.includes("S/ 1,250.99"));
  assert.ok(serialized.includes("Aún no hay ventas para calcularla"));
  assert.ok(serialized.includes("Aún no se registraron tiempos"));
  assert.ok(serialized.includes("1 min 30 s"));
  assert.ok(serialized.includes("Local ocupado"));
  assert.ok(!serialized.includes("medianSeconds"));
  assert.ok(!serialized.includes("salesMinor"));
  assert.ok(!serialized.includes(":null"));
  assert.equal((readable["Operación"] as Record<string, unknown>)["Pedidos cancelados por el cliente"], 0);
});

test("limpia marcadores técnicos y Markdown de la respuesta visible sin cambiar importes ni ceros", () => {
  const answer = parseAnalysisAnswer({answer: "**Resumen**\n- Ventas: S/ 25.00\n- Cancelados: 0\n- Preparación: (null)\n- Reparto: undefined"});
  assert.ok(answer.includes("• Ventas: S/ 25.00"));
  assert.ok(answer.includes("Cancelados: 0"));
  assert.ok(answer.includes("sin datos disponibles"));
  assert.ok(!/\b(null|undefined|nan)\b/i.test(answer));
  assert.ok(!answer.includes("**"));
});
