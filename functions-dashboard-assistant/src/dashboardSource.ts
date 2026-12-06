import {createHash} from "node:crypto";
import {AnalysisError, AnalysisRequest, record, validId} from "./policy";

export type DashboardSnapshot = {scopeKey: string; metrics: Record<string, unknown>};
export type DashboardSource = (request: AnalysisRequest, bearer: string) => Promise<DashboardSnapshot>;
// Only existing GET endpoints are used. Neither the URL nor metrics can be supplied by Android.
const endpoint = "https://foodapi-u65lcqarqa-tl.a.run.app/api/v1/commercial/dashboard";
const views = ["sales", "operations", "products"] as const;

export function foodDashboardSource(fetcher: typeof fetch = fetch): DashboardSource {
  return async (request, bearer) => {
    const bodies = await Promise.all(views.map(async view => {
      const url = new URL(endpoint);
      url.searchParams.set("view", view); url.searchParams.set("businessId", request.businessId);
      url.searchParams.set("days", String(request.days));
      if (request.storeId) url.searchParams.set("storeId", request.storeId);
      const response = await fetcher(url, {method: "GET", headers: {Authorization: bearer},
        redirect: "error", signal: AbortSignal.timeout(15_000)});
      if (response.status === 401) throw new AnalysisError("unauthenticated", "Vuelve a iniciar sesión.");
      if (response.status === 403) throw new AnalysisError("permission-denied", "No tienes acceso a estos indicadores.");
      if (!response.ok) {
        const data = await response.json().catch(() => ({})) as {error?: string};
        const reason = ["DASHBOARD_LIMIT_EXCEEDED", "DATA_INCONSISTENT"].includes(data.error ?? "") ? data.error : undefined;
        throw new AnalysisError(reason ? "failed-precondition" : "unavailable",
          "No pudimos recuperar los indicadores completos.", reason);
      }
      return response.json();
    }));
    return projectDashboards(request, bodies);
  };
}

function invalid(): never { throw new AnalysisError("unavailable", "Los indicadores no son consistentes."); }
function object(value: unknown) { try { return record(value); } catch { return invalid(); } }
function count(value: unknown): number {
  if (!Number.isSafeInteger(value) || (value as number) < 0) invalid();
  return value as number;
}
function text(value: unknown): string {
  if (typeof value !== "string" || !value.trim() || value.length > 200) invalid();
  return value.replace(/[\r\n<>]/g, " ").trim();
}
function list(value: unknown, max = 3000): Record<string, unknown>[] {
  if (!Array.isArray(value) || value.length > max) invalid();
  return value.map(object);
}
function rate(value: unknown) {
  if (value === null) return null;
  if (typeof value !== "number" || !Number.isFinite(value) || value < 0 || value > 100) invalid();
  return value;
}
function timing(raw: unknown) {
  const d = object(raw), measured = count(d.measured), eligible = count(d.eligible);
  const medianSeconds = d.medianSeconds === null ? null : count(d.medianSeconds);
  if (measured > eligible || (medianSeconds === null) !== (measured === 0)) invalid();
  return {medianSeconds, measured, eligible};
}

export function projectDashboards(request: AnalysisRequest, raw: unknown[]): DashboardSnapshot {
  if (raw.length !== 3) invalid();
  const [sales, operations, products] = raw.map(object);
  let storeIds: string[] = [], names = new Map<string, string>();
  raw.forEach((_, i) => {
    const d = [sales, operations, products][i];
    if (d.contractVersion !== 2 || d.view !== views[i] || d.businessId !== request.businessId ||
        d.days !== request.days || d.storeId !== request.storeId || d.currency !== "PEN" || d.timeZone !== "America/Lima" ||
        count(d.generatedAtEpochMillis) === 0) invalid();
    const stores = list(d.stores);
    const currentNames = new Map(stores.map(s => {
      if (!validId(s.storeId)) invalid();
      return [s.storeId, text(s.name)] as const;
    }));
    if (currentNames.size !== stores.length || (request.storeId && !currentNames.has(request.storeId))) invalid();
    const ids = [...currentNames.keys()].sort();
    if (i === 0) { storeIds = ids; names = currentNames; }
    else if (JSON.stringify(ids) !== JSON.stringify(storeIds)) {
      throw new AnalysisError("failed-precondition", "La autorización cambió. Vuelve a abrir el dashboard.", "SCOPE_CHANGED");
    }
  });
  const salesMinor = count(sales.salesMinor), salesOrders = count(sales.salesOrders);
  const series = list(sales.series, 90).map(d => {
    if (typeof d.date !== "string" || !/^\d{4}-\d{2}-\d{2}$/.test(d.date)) invalid();
    return {date: d.date, salesMinor: count(d.salesMinor), salesOrders: count(d.salesOrders)};
  });
  if (series.length !== request.days || new Set(series.map(s => s.date)).size !== request.days ||
      series.reduce((sum, d) => sum + d.salesMinor, 0) !== salesMinor ||
      series.reduce((sum, d) => sum + d.salesOrders, 0) !== salesOrders || count(products.salesMinor) !== salesMinor) invalid();
  const byStore = list(sales.byStore).map(d => {
    if (!validId(d.storeId) || !names.has(d.storeId) || (request.storeId && d.storeId !== request.storeId)) invalid();
    return {name: names.get(d.storeId)!, salesMinor: count(d.salesMinor), salesOrders: count(d.salesOrders)};
  });
  if (byStore.reduce((sum, s) => sum + s.salesMinor, 0) !== salesMinor) invalid();
  const d = object(operations.decisions), e = object(operations.estimates), deliveries = object(operations.deliveries);
  const orders = count(d.orders), accepted = count(d.accepted), rejected = count(d.rejected), cancelled = count(d.cancelled);
  const compared = count(e.compared), withinInitial = count(e.withinInitial), withinCurrent = count(e.withinCurrent);
  const completed = count(deliveries.completed), success = count(deliveries.success), unsuccessful = count(deliveries.unsuccessful);
  const reasons = list(d.rejectionsByReason).map(r => ({reason: text(r.reason), count: count(r.count)}));
  if (accepted + rejected > orders || cancelled > orders || withinInitial > compared || withinCurrent > compared ||
      success + unsuccessful !== completed || reasons.reduce((sum, r) => sum + r.count, 0) !== rejected) invalid();
  const top = (value: unknown) => list(value, 10).map(p => ({name: text(p.name), units: count(p.units), amountMinor: count(p.amountMinor)}));
  const categories = list(products.byCategory).map(c => ({name: c.name === null ? "Categoría eliminada" : text(c.name),
    units: count(c.units), amountMinor: count(c.amountMinor)}));
  if (categories.reduce((sum, c) => sum + c.amountMinor, 0) !== salesMinor) invalid();
  const amounts = (value: unknown) => { const v = object(value); return {orders: count(v.orders), subtotalMinor: count(v.subtotalMinor)}; };
  const averageTicketMinor = sales.averageTicketMinor === null ? null : count(sales.averageTicketMinor);
  if ((averageTicketMinor === null) !== (salesOrders === 0)) invalid();
  const metrics = {
    days: request.days, timeZone: "America/Lima", currency: "PEN",
    scope: request.storeId ? names.get(request.storeId)! : "Todos los locales autorizados",
    storesInScope: request.storeId ? 1 : storeIds.length,
    sales: {salesMinor, salesOrders, averageTicketMinor, series,
      topStoresBySales: byStore.sort((a, b) => b.salesMinor - a.salesMinor).slice(0, 10),
      inReview: amounts(sales.inReview), notCollected: amounts(sales.notCollected),
      unsuccessfulDeliveries: count(sales.unsuccessfulDeliveries)},
    operations: {decisions: {orders, accepted, rejected, cancelled, acceptanceRate: rate(d.acceptanceRate), rejectionsByReason: reasons.slice(0, 10)},
      acceptanceTime: timing(operations.acceptanceTime), preparationTime: timing(operations.preparationTime),
      estimates: {compared, withinInitial, withinCurrent}, deliveries: {completed, success, unsuccessful, unsuccessfulRate: rate(deliveries.unsuccessfulRate)},
      pickupWait: timing(operations.pickupWait), deliveryTime: timing(operations.deliveryTime)},
    products: {salesMinor, distinctProductsSold: count(products.productsSold), topByUnits: top(products.topByUnits),
      topByAmount: top(products.topByAmount), totalCategories: categories.length, topCategories: categories.slice(0, 10)},
  };
  return {scopeKey: createHash("sha256").update(JSON.stringify(storeIds)).digest("hex"), metrics};
}
