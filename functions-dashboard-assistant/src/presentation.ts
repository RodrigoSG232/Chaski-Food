import {record} from "./policy";

const integers = new Intl.NumberFormat("es-PE", {maximumFractionDigits: 0});
const decimals = new Intl.NumberFormat("es-PE", {maximumFractionDigits: 2});
const unavailable = "Dato no disponible";
const rows = (value: unknown) => (value as unknown[]).map(record);

function money(value: unknown): string {
  if (value == null) return unavailable;
  const minor = value as number;
  return `S/ ${integers.format(Math.floor(minor / 100))}.${String(minor % 100).padStart(2, "0")}`;
}
function percentage(value: unknown, missing: string): string {
  return value == null ? missing : `${decimals.format(value as number)} %`;
}
function duration(seconds: number): string {
  if (seconds === 0) return "Menos de 1 minuto";
  if (seconds < 60) return `${seconds} segundos`;
  const minutes = Math.floor(seconds / 60), rest = seconds % 60;
  return `${minutes} min${rest ? ` ${rest} s` : ""}`;
}
function timing(value: unknown): Record<string, unknown> {
  const data = record(value), measured = data.measured as number, eligible = data.eligible as number;
  return {
    "Tiempo de referencia": data.medianSeconds == null
      ? eligible === 0 ? "Aún no hay pedidos que permitan medir este tiempo" : "Aún no se registraron tiempos para estos pedidos"
      : duration(data.medianSeconds as number),
    "Pedidos con registro de tiempo": `${integers.format(measured)} de ${integers.format(eligible)}`,
  };
}
const reasons: Record<string, string> = {
  STORE_BUSY: "Local ocupado", PRODUCT_UNAVAILABLE: "Producto no disponible", CLOSING_SOON: "Local próximo al cierre",
  OTHER: "Otro motivo", NOT_RECORDED: "Sin motivo registrado",
};

/** Presentation only: all calculations and authorization remain in the existing dashboard API. */
export function readableMetrics(metrics: Record<string, unknown>): Record<string, unknown> {
  const sales = record(metrics.sales), operations = record(metrics.operations), products = record(metrics.products);
  const decisions = record(operations.decisions), estimates = record(operations.estimates), deliveries = record(operations.deliveries);
  const amounts = (value: unknown) => { const d = record(value); return {"Pedidos": d.orders, "Importe de productos": money(d.subtotalMinor)}; };
  const productRows = (value: unknown) => {
    const entries = rows(value);
    return entries.length ? entries.map(p => ({"Producto": p.name, "Unidades vendidas": p.units, "Ventas de productos": money(p.amountMinor)}))
      : "Aún no hay ventas de productos para mostrar un ranking";
  };
  const stores = rows(sales.topStoresBySales).filter(s => (s.salesOrders as number) > 0);
  const rejections = rows(decisions.rejectionsByReason), categories = rows(products.topCategories);
  return {
    "Periodo consultado": `Últimos ${metrics.days} días calendario de Lima, incluido hoy`,
    "Locales consultados": metrics.scope,
    "Cantidad de locales incluidos": metrics.storesInScope,
    "Ventas": {
      "Ventas de productos entregados y cobrados": money(sales.salesMinor),
      "Pedidos con venta": sales.salesOrders,
      "Venta promedio por pedido": sales.averageTicketMinor == null ? "Aún no hay ventas para calcularla" : money(sales.averageTicketMinor),
      "Ventas por día": rows(sales.series).map(d => ({"Fecha": (d.date as string).split("-").reverse().join("/"),
        "Ventas": money(d.salesMinor), "Pedidos con venta": d.salesOrders})),
      "Hasta 10 locales con más ventas": stores.length ? stores.map(s => ({"Local": s.name, "Ventas": money(s.salesMinor),
        "Pedidos con venta": s.salesOrders})) : "Aún no hay locales con ventas registradas",
      "Cobros pendientes de revisión": amounts(sales.inReview),
      "Pedidos conciliados sin cobro completo": amounts(sales.notCollected),
      "Entregas no exitosas": sales.unsuccessfulDeliveries,
    },
    "Operación": {
      "Pedidos creados en el periodo": decisions.orders,
      "Pedidos aceptados": decisions.accepted, "Pedidos rechazados": decisions.rejected,
      "Pedidos cancelados por el cliente": decisions.cancelled,
      "Porcentaje de aceptación": percentage(decisions.acceptanceRate, "Todavía no hay pedidos aceptados o rechazados para calcularlo"),
      "Hasta 10 motivos de rechazo": rejections.length ? rejections.map(r => ({"Motivo": reasons[r.reason as string] ?? "Otro motivo registrado",
        "Pedidos": r.count})) : "No se registraron rechazos",
      "Tiempo para aceptar un pedido": timing(operations.acceptanceTime),
      "Tiempo de preparación": timing(operations.preparationTime),
      "Cumplimiento de preparación": {
        "Pedidos listos con tiempos comparables": estimates.compared,
        "Listos dentro de la estimación inicial": estimates.withinInitial,
        "Listos dentro de la estimación actualizada": estimates.withinCurrent,
      },
      "Entregas terminadas en el periodo": deliveries.completed,
      "Entregas exitosas": deliveries.success, "Entregas no exitosas": deliveries.unsuccessful,
      "Porcentaje de entregas no exitosas": percentage(deliveries.unsuccessfulRate, "Aún no hay entregas terminadas para calcularlo"),
      "Espera para el recojo": timing(operations.pickupWait), "Tiempo de reparto": timing(operations.deliveryTime),
    },
    "Productos": {
      "Ventas de productos": money(products.salesMinor), "Productos diferentes vendidos": products.distinctProductsSold,
      "Hasta 10 productos con más unidades vendidas": productRows(products.topByUnits),
      "Hasta 10 productos con mayor importe vendido": productRows(products.topByAmount),
      "Cantidad de categorías con ventas": products.totalCategories,
      "Hasta 10 categorías con más ventas": categories.length ? categories.map(c => ({"Categoría": c.name,
        "Unidades vendidas": c.units, "Ventas": money(c.amountMinor)})) : "Aún no hay ventas por categoría",
    },
  };
}

/** A final display guard also covers technical absence markers copied from an earlier chat turn. */
export function readableAnswer(answer: string): string {
  const text = answer.trim()
    .replace(/\(\s*(?:null|undefined|nan)\s*\)/gi, "(sin datos disponibles)")
    .replace(/\b(?:null|undefined|nan)\b/gi, "dato no disponible")
    .replace(/\*\*([^*\n]+)\*\*/g, "$1")
    .replace(/^\s{0,3}#{1,6}\s+/gm, "")
    .replace(/^\s*[-*]\s+/gm, "• ");
  if (text.length <= 2500) return text;
  return text.slice(0, 2499).replace(/\s+\S*$/, "").trimEnd() + "…";
}
