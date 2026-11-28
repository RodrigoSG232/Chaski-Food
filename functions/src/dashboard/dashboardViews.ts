import { Timestamp } from "firebase-admin/firestore";
import { OrderHttpError } from "../orders/orderRequest";
import { validId } from "../access/commercialAccessPolicy";
import type { DashboardOrder } from "./dashboardPolicy";

/**
 * HU28 v2 (D-C1): three differentiated dashboards over the same authorized window and stores.
 * - sales: orders COMPLETED in the window (sale = SUCCESS + PAID, by subtotalMinor only).
 * - operations: decisions/preparation over orders CREATED in the window; delivery over orders COMPLETED in it.
 * - products: the product lines of the sales of the window, grouped by stable productId / historical categoryId.
 * Corrupt data fails closed (503 DATA_INCONSISTENT); absent optional timestamps only reduce the reported coverage.
 */
export type DashboardView = "sales" | "operations" | "products";
export const DASHBOARD_VIEWS: readonly DashboardView[] = ["sales", "operations", "products"];
const limaOffset = 5 * 60 * 60 * 1000;
const TOP = 10;

function corrupt(): never { throw new OrderHttpError("DATA_INCONSISTENT", 503, true); }
function day(value: Timestamp): string { return new Date(value.toMillis() - limaOffset).toISOString().slice(0, 10); }
function base(row: DashboardOrder, businessId: string): Record<string, unknown> {
  const d = row.data;
  if (d.schemaVersion !== 1 || d.orderId !== row.id || d.businessId !== businessId || !validId(d.storeId) ||
      !(d.createdAt instanceof Timestamp) || !Number.isSafeInteger(d.subtotalMinor) ||
      (d.subtotalMinor as number) < 0 || d.currency !== "PEN") corrupt();
  return d;
}
/** Optional timestamp: absent → null; present but not a Timestamp → corrupt. */
function optionalTime(value: unknown): Timestamp | null {
  if (value === undefined || value === null) return null;
  if (!(value instanceof Timestamp)) corrupt();
  return value;
}
function safeAdd(a: number, b: number) { const next = a + b; if (!Number.isSafeInteger(next)) corrupt(); return next; }
export function median(values: number[]): number | null {
  if (!values.length) return null;
  const sorted = [...values].sort((a, b) => a - b), mid = Math.floor(sorted.length / 2);
  return sorted.length % 2 ? sorted[mid] : Math.round((sorted[mid - 1] + sorted[mid]) / 2);
}
/** Elapsed seconds between two timestamps; a negative interval means corrupt ordering. */
function seconds(from: Timestamp, to: Timestamp) {
  const ms = to.toMillis() - from.toMillis();
  if (ms < 0) corrupt();
  return Math.round(ms / 1000);
}
function timing(values: number[], eligible: number) { return { medianSeconds: median(values), measured: values.length, eligible }; }

type Completed = { d: Record<string, unknown>; completedAt: Timestamp; outcome: "SUCCESS" | "UNSUCCESSFUL";
  sale: boolean; review: "OPEN" | "NOT_FULLY_COLLECTED" | null };
/** Same rules as the v1 sales aggregation (dashboardPolicy.aggregateDashboard), reused by every v2 view. */
function classifyCompleted(row: DashboardOrder, businessId: string, dates: Set<string>): Completed {
  const d = base(row, businessId), completedAt = d.completedAt;
  if (!(completedAt instanceof Timestamp) || !dates.has(day(completedAt))) corrupt();
  const outcome = (d.riderIntegration as { deliveryOutcome?: unknown } | undefined)?.deliveryOutcome;
  if (d.status !== "COMPLETED" || (outcome !== "SUCCESS" && outcome !== "UNSUCCESSFUL")) corrupt();
  if (outcome === "UNSUCCESSFUL") return { d, completedAt, outcome, sale: false, review: null };
  const review = d.collectionReview as { status?: unknown; resolution?: { outcome?: unknown } } | undefined;
  if (d.paymentStatus === "PENDING" && review?.status === "OPEN") return { d, completedAt, outcome, sale: false, review: "OPEN" };
  if (d.paymentStatus === "PENDING" && review?.status === "RESOLVED" && review.resolution?.outcome === "NOT_FULLY_COLLECTED")
    return { d, completedAt, outcome, sale: false, review: "NOT_FULLY_COLLECTED" };
  if (d.paymentStatus !== "PAID") corrupt();
  return { d, completedAt, outcome, sale: true, review: null };
}
function authorizedRows(rows: DashboardOrder[], storeIds: string[]) {
  const authorized = new Set(storeIds);
  return rows.filter(row => authorized.has(row.data.storeId as string));
}

export function salesView(input: { businessId: string; storeIds: string[]; dates: string[]; completed: DashboardOrder[] }) {
  const dates = new Set(input.dates);
  const series = new Map(input.dates.map(date => [date, { date, salesMinor: 0, salesOrders: 0 }]));
  const byStore = new Map(input.storeIds.map(storeId => [storeId, { storeId, salesMinor: 0, salesOrders: 0 }]));
  const inReview = { orders: 0, subtotalMinor: 0 }, notCollected = { orders: 0, subtotalMinor: 0 };
  let salesMinor = 0, salesOrders = 0, unsuccessful = 0;
  for (const row of authorizedRows(input.completed, input.storeIds)) {
    const c = classifyCompleted(row, input.businessId, dates), subtotal = c.d.subtotalMinor as number;
    if (c.outcome === "UNSUCCESSFUL") { unsuccessful++; continue; }
    if (c.review === "OPEN") { inReview.orders++; inReview.subtotalMinor = safeAdd(inReview.subtotalMinor, subtotal); continue; }
    if (c.review === "NOT_FULLY_COLLECTED") { notCollected.orders++; notCollected.subtotalMinor = safeAdd(notCollected.subtotalMinor, subtotal); continue; }
    const bucket = series.get(day(c.completedAt))!, store = byStore.get(c.d.storeId as string)!;
    bucket.salesMinor = safeAdd(bucket.salesMinor, subtotal); bucket.salesOrders++;
    store.salesMinor = safeAdd(store.salesMinor, subtotal); store.salesOrders++;
    salesMinor = safeAdd(salesMinor, subtotal); salesOrders++;
  }
  return { view: "sales" as const, salesMinor, salesOrders,
    averageTicketMinor: salesOrders ? Math.round(salesMinor / salesOrders) : null,
    series: [...series.values()], byStore: [...byStore.values()], inReview, notCollected, unsuccessfulDeliveries: unsuccessful };
}

export function operationsView(input: { businessId: string; storeIds: string[]; dates: string[];
  created: DashboardOrder[]; completed: DashboardOrder[] }) {
  const dates = new Set(input.dates);
  let orders = 0, accepted = 0, rejected = 0, cancelled = 0, withinInitial = 0, withinCurrent = 0, compared = 0;
  const reasons = new Map<string, number>(), acceptance: number[] = [], preparation: number[] = [];
  for (const row of authorizedRows(input.created, input.storeIds)) {
    const d = base(row, input.businessId), createdAt = d.createdAt as Timestamp;
    if (!dates.has(day(createdAt))) corrupt();
    orders++;
    const acceptedAt = optionalTime(d.acceptedAt), rejectedAt = optionalTime(d.rejectedAt), readyAt = optionalTime(d.readyAt);
    if (acceptedAt && rejectedAt) corrupt();
    if (d.status === "CANCELLED") cancelled++;
    if (rejectedAt) {
      rejected++;
      const reason = typeof d.rejectionReason === "string" && d.rejectionReason ? d.rejectionReason : "NOT_RECORDED";
      reasons.set(reason, (reasons.get(reason) ?? 0) + 1);
    }
    if (!acceptedAt) continue;
    accepted++;
    acceptance.push(seconds(createdAt, acceptedAt));
    if (!readyAt) continue;
    preparation.push(seconds(acceptedAt, readyAt));
    // HU19 keeps the initial estimate in estimatedPreparationMinutes; HU20 extensions only move estimatedReadyAt.
    const initial = d.estimatedPreparationMinutes, current = optionalTime(d.estimatedReadyAt);
    if (Number.isSafeInteger(initial) && current) {
      compared++;
      if (readyAt.toMillis() <= acceptedAt.toMillis() + (initial as number) * 60_000) withinInitial++;
      if (readyAt.toMillis() <= current.toMillis()) withinCurrent++;
    }
  }
  let success = 0, unsuccessful = 0;
  const pickupWait: number[] = [], delivery: number[] = [];
  const completedRows = authorizedRows(input.completed, input.storeIds);
  for (const row of completedRows) {
    const c = classifyCompleted(row, input.businessId, dates);
    if (c.outcome === "SUCCESS") success++; else unsuccessful++;
    // D-C3: pickedUpAt exists only for orders picked up after it was introduced; never inferred for older orders.
    const pickedUpAt = optionalTime(c.d.pickedUpAt), readyAt = optionalTime(c.d.readyAt);
    if (!pickedUpAt) continue;
    if (readyAt) pickupWait.push(seconds(readyAt, pickedUpAt));
    delivery.push(seconds(pickedUpAt, c.completedAt));
  }
  return { view: "operations" as const,
    decisions: { orders, accepted, rejected, cancelled,
      acceptanceRate: accepted + rejected ? Math.round(accepted * 10000 / (accepted + rejected)) / 100 : null,
      rejectionsByReason: [...reasons.entries()].map(([reason, count]) => ({ reason, count }))
        .sort((a, b) => b.count - a.count || a.reason.localeCompare(b.reason)) },
    acceptanceTime: timing(acceptance, accepted),
    preparationTime: timing(preparation, accepted),
    estimates: { compared, withinInitial, withinCurrent },
    deliveries: { completed: success + unsuccessful, success, unsuccessful,
      unsuccessfulRate: success + unsuccessful ? Math.round(unsuccessful * 10000 / (success + unsuccessful)) / 100 : null },
    pickupWait: timing(pickupWait, completedRows.length),
    deliveryTime: timing(delivery, completedRows.length) };
}

type ProductTotals = { productId: string; name: string; categoryId: string; units: number; amountMinor: number; lastSeen: number };
export function productsView(input: { businessId: string; storeIds: string[]; dates: string[]; completed: DashboardOrder[];
  categoryNames: Map<string, string> }) {
  const dates = new Set(input.dates), products = new Map<string, ProductTotals>();
  // Categories by the categoryId stored in each order line (historical), never by the product's current category.
  const categories = new Map<string, { categoryId: string; name: string | null; units: number; amountMinor: number }>();
  let salesMinor = 0;
  for (const row of authorizedRows(input.completed, input.storeIds)) {
    const c = classifyCompleted(row, input.businessId, dates);
    if (!c.sale) continue;
    const items = c.d.items;
    if (!Array.isArray(items) || !items.length) corrupt();
    let lines = 0;
    for (const raw of items as Record<string, unknown>[]) {
      const { productId, categoryId, name, quantity, unitPriceMinor, lineTotalMinor } = raw ?? {};
      if (!validId(productId) || !validId(categoryId) || typeof name !== "string" || !name.trim() ||
          !Number.isSafeInteger(quantity) || (quantity as number) < 1 || !Number.isSafeInteger(unitPriceMinor) ||
          (unitPriceMinor as number) < 0 || BigInt(quantity as number) * BigInt(unitPriceMinor as number) !== BigInt(lineTotalMinor as number)) corrupt();
      lines = safeAdd(lines, lineTotalMinor as number);
      const category = categories.get(categoryId as string) ??
        { categoryId: categoryId as string, name: input.categoryNames.get(categoryId as string) ?? null, units: 0, amountMinor: 0 };
      category.units = safeAdd(category.units, quantity as number);
      category.amountMinor = safeAdd(category.amountMinor, lineTotalMinor as number);
      categories.set(categoryId as string, category);
      const at = c.completedAt.toMillis(), current = products.get(productId as string);
      if (!current) products.set(productId as string, { productId: productId as string, name: (name as string).trim(),
        categoryId: categoryId as string, units: quantity as number, amountMinor: lineTotalMinor as number, lastSeen: at });
      else {
        current.units = safeAdd(current.units, quantity as number);
        current.amountMinor = safeAdd(current.amountMinor, lineTotalMinor as number);
        // The most recent snapshot names the product (it may have been renamed); grouping stays by productId.
        if (at >= current.lastSeen) { current.lastSeen = at; current.name = (name as string).trim(); current.categoryId = categoryId as string; }
      }
    }
    // The authoritative sale amount is the subtotal: product lines must add up to it exactly.
    if (lines !== c.d.subtotalMinor) corrupt();
    salesMinor = safeAdd(salesMinor, lines);
  }
  const all = [...products.values()].map(({ lastSeen: _ignored, ...p }) => p);
  const top = (key: "units" | "amountMinor") => [...all].sort((a, b) => b[key] - a[key] || a.name.localeCompare(b.name)).slice(0, TOP);
  return { view: "products" as const, salesMinor, productsSold: all.length,
    topByUnits: top("units"), topByAmount: top("amountMinor"),
    byCategory: [...categories.values()].sort((a, b) => b.amountMinor - a.amountMinor || a.categoryId.localeCompare(b.categoryId)) };
}
