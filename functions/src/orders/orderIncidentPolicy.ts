import { Timestamp } from "firebase-admin/firestore";
import { digest } from "../access/commercialAccessPolicy";
import { OrderHttpError } from "./orderRequest";

/**
 * HU26: general incident of an order (every incident has an orderId). It never duplicates the existing specialised flows:
 * locked pickups (pickup-incidents) and collection discrepancies (collection-reviews) keep their own admin tools; money
 * problems reported here are only routed to that reconciliation, never resolved automatically.
 */
export const INCIDENT_TYPES = ["MISSING_ITEMS", "WRONG_ORDER", "DAMAGED_ORDER", "DELIVERY_PROBLEM", "PAYMENT_PROBLEM",
  "PICKUP_PROBLEM", "DELIVERY_FAILED", "OTHER"] as const;
export type IncidentType = typeof INCIDENT_TYPES[number];
export type ReporterRole = "BUYER" | "STORE" | "SYSTEM";
export const INCIDENT_WINDOW_MILLIS = 7 * 24 * 60 * 60 * 1000;
export const MAX_EVIDENCE = 3;
export const ACTIVE_INCIDENT_STATUSES = ["OPEN", "IN_REVIEW"] as const;
const UUID_V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const CONTROL_CHARS = /[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F]/;
const TERMINAL = ["COMPLETED", "CANCELLED", "REJECTED"];

/**
 * Matrix (real statuses of food_orders). An order that was never delivered cannot report received products; the store
 * never reports the buyer's reception; DELIVERY_FAILED is created only by the system from the Rider event.
 */
export function allowedIncidentTypes(order: Record<string, any>, role: ReporterRole): IncidentType[] {
  const status = order.status, outcome = order.riderIntegration?.deliveryOutcome;
  if (role === "BUYER") switch (status) {
    case "PENDING_CONFIRMATION": return ["OTHER"];
    case "PREPARING": case "READY_FOR_PICKUP": return ["OTHER"];
    case "IN_DELIVERY": return ["DELIVERY_PROBLEM", "OTHER"];
    case "COMPLETED": return outcome === "SUCCESS"
      ? ["MISSING_ITEMS", "WRONG_ORDER", "DAMAGED_ORDER", "DELIVERY_PROBLEM", "PAYMENT_PROBLEM", "OTHER"]
      : ["DELIVERY_PROBLEM", "PAYMENT_PROBLEM", "OTHER"];
    case "CANCELLED": case "REJECTED": return ["PAYMENT_PROBLEM", "OTHER"];
    default: return [];
  }
  if (role === "STORE") switch (status) {
    case "PREPARING": case "READY_FOR_PICKUP": return ["PICKUP_PROBLEM", "OTHER"];
    case "IN_DELIVERY": return ["PICKUP_PROBLEM", "DELIVERY_PROBLEM", "OTHER"];
    case "COMPLETED": return ["DELIVERY_PROBLEM", "PAYMENT_PROBLEM", "OTHER"];
    case "CANCELLED": case "REJECTED": return ["OTHER"];
    default: return [];
  }
  return status === "COMPLETED" && outcome === "UNSUCCESSFUL" ? ["DELIVERY_FAILED"] : [];
}

/** Open while the order is active and up to 7 days after its terminal status (server clock). */
export function incidentWindowOpen(order: Record<string, any>, nowMillis: number): boolean {
  if (!TERMINAL.includes(order.status)) return true;
  const at = [order.completedAt, order.cancelledAt, order.updatedAt].find(v => v instanceof Timestamp) as Timestamp | undefined;
  if (!at) return false;
  return nowMillis <= at.toMillis() + INCIDENT_WINDOW_MILLIS;
}

export type IncidentRequest = Readonly<{ operationId: string; type: IncidentType; description: string;
  evidencePermitId: string | null; evidenceSlots: string[] }>;
const invalid = () => new OrderHttpError("INVALID_REQUEST", 400);

/** Evidence = slots "1".."3" uploaded under ONE upload permit of this reporter and order (see incidentUploadPolicy). */
export function parseIncidentRequest(value: unknown): IncidentRequest {
  if (!value || typeof value !== "object" || Array.isArray(value)) throw invalid();
  const body = value as Record<string, unknown>;
  if (Object.keys(body).some(key => !["description", "evidence", "operationId", "type"].includes(key))) throw invalid();
  if (typeof body.operationId !== "string" || !UUID_V4.test(body.operationId)) throw invalid();
  if (typeof body.type !== "string" || !(INCIDENT_TYPES as readonly string[]).includes(body.type) || body.type === "DELIVERY_FAILED") throw invalid();
  if (typeof body.description !== "string") throw invalid();
  const description = body.description.trim();
  if (description.length < 10 || description.length > 500 || CONTROL_CHARS.test(description)) throw invalid();
  let permitId: string | null = null, slots: string[] = [];
  if (body.evidence !== undefined && body.evidence !== null) {
    const e = body.evidence as Record<string, unknown>;
    if (typeof e !== "object" || Array.isArray(e) || Object.keys(e).sort().join(",") !== "permitId,slots") throw invalid();
    if (typeof e.permitId !== "string" || !UUID_V4.test(e.permitId) || !Array.isArray(e.slots)) throw invalid();
    const ids = e.slots;
    if (ids.length < 1 || ids.length > MAX_EVIDENCE || new Set(ids).size !== ids.length ||
        !ids.every(id => typeof id === "string" && /^[1-3]$/.test(id))) throw invalid();
    permitId = e.permitId; slots = [...ids as string[]].sort();
  }
  return { operationId: body.operationId, type: body.type as IncidentType, description, evidencePermitId: permitId, evidenceSlots: slots };
}

export function incidentPayloadHash(request: IncidentRequest): string {
  return digest({ type: request.type, description: request.description, permitId: request.evidencePermitId, slots: request.evidenceSlots });
}

/** One ACTIVE incident per order, role and type; a resolved one frees the key so a later new report is possible. */
export function activeKey(role: ReporterRole, type: IncidentType): string { return `${role}_${type}`; }

export type IncidentTransition = "START_REVIEW" | "RESOLVE" | "DISMISS";
export type AdminIncidentCommand = Readonly<{ operationId: string; action: IncidentTransition; note: string }>;
export function parseAdminIncidentCommand(value: unknown): AdminIncidentCommand {
  if (!value || typeof value !== "object" || Array.isArray(value)) throw invalid();
  const body = value as Record<string, unknown>;
  if (Object.keys(body).sort().join(",") !== "action,note,operationId") throw invalid();
  if (typeof body.operationId !== "string" || !UUID_V4.test(body.operationId)) throw invalid();
  if (body.action !== "START_REVIEW" && body.action !== "RESOLVE" && body.action !== "DISMISS") throw invalid();
  if (typeof body.note !== "string") throw invalid();
  const note = body.note.trim();
  if (note.length < 5 || note.length > 300 || CONTROL_CHARS.test(note)) throw invalid();
  return { operationId: body.operationId, action: body.action, note };
}

/** Valid transitions: OPEN→IN_REVIEW; OPEN|IN_REVIEW→RESOLVED|DISMISSED. Terminal states never reopen. */
export function nextIncidentStatus(current: unknown, action: IncidentTransition): "IN_REVIEW" | "RESOLVED" | "DISMISSED" | null {
  if (action === "START_REVIEW") return current === "OPEN" ? "IN_REVIEW" : null;
  if (current !== "OPEN" && current !== "IN_REVIEW") return null;
  return action === "RESOLVE" ? "RESOLVED" : "DISMISSED";
}

/** Reporter view: never the identity of other reporters or the admin who resolved it. */
export function projectIncident(id: string, data: Record<string, any>) {
  const ms = (v: unknown) => v instanceof Timestamp ? v.toMillis() : null;
  return { incidentId: id, orderId: data.orderId, type: data.type, status: data.status, description: data.description,
    reporterRole: data.reporterRole, evidenceCount: Array.isArray(data.evidence) ? data.evidence.length : 0,
    resolutionNote: data.status === "RESOLVED" || data.status === "DISMISSED" ? data.resolutionNote ?? null : null,
    createdAtEpochMillis: ms(data.createdAt), updatedAtEpochMillis: ms(data.updatedAt) };
}
