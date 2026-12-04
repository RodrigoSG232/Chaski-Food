import { Timestamp } from "firebase-admin/firestore";
import { validId } from "../access/commercialAccessPolicy";
import { OrderHttpError } from "./orderRequest";

/**
 * HU25 (D-B7): one conversation per order AND assignment (orderId + assignmentId + assignmentVersion), so a released
 * or replaced courier keeps no access to the new conversation. Messages are written only by the backend; the buyer
 * reads them with a Firestore listener restricted by rules. Activation is explicit (fail-safe, DISABLED by default)
 * while Chaski Rider cannot take part yet (RID-05).
 */
export const MAX_MESSAGE_LENGTH = 500;
export const MESSAGE_PAGE = 50;
export const MAX_MESSAGES_PER_CHAT = 500;
const UUID_V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const CONTROL_CHARS = /[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F]/;

export function deliveryChatEnabled(value: string | undefined): boolean { return value === "ENABLED"; }

/**
 * F7 (D-B7, aprobado): interruptor AUTORITATIVO en Firestore, `system_config/delivery_chat`
 * `{ enabled: boolean, updatedAt: Timestamp, schemaVersion: 1 }`, escrito solo con Admin SDK (reglas: write false).
 * Las reglas exigen `enabled == true` para leer mensajes y foodApi/riderApi leen el mismo documento. La variable
 * CHASKI_DELIVERY_CHAT queda como protección adicional RESTRICTIVA: el chat está habilitado solo si AMBOS lo están;
 * ninguno de los dos puede habilitarlo por sí solo. Documento ausente o inválido = deshabilitado (fail-safe).
 */
export const DELIVERY_CHAT_CONTROL_PATH = "system_config/delivery_chat";
export function deliveryChatControlEnabled(data: Record<string, unknown> | undefined): boolean {
  return !!data && data.enabled === true;
}
export function effectiveDeliveryChatEnabled(envEnabled: boolean, control: Record<string, unknown> | undefined): boolean {
  return envEnabled && deliveryChatControlEnabled(control);
}

/**
 * F7 retención (aprobada): los mensajes de un chat CERRADO se purgan 15 días después de `closedAt`, salvo excepciones
 * (incidencia OPEN/IN_REVIEW del pedido, revisión de cobro OPEN o excedente PENDING_REFUND). El documento del chat se
 * conserva como metadato de auditoría. Lo aplica `test/maintenance/purgeDeliveryChatMessages.cjs` (manual, sin cron).
 */
export const DELIVERY_CHAT_RETENTION_DAYS = 15;

export const CLOSED_REASON_FEATURE_DISABLED = "FEATURE_DISABLED";
export const CHAT_CLOSED_REASONS = ["RIDER_RELEASED", "DELIVERY_FINISHED", CLOSED_REASON_FEATURE_DISABLED] as const;

export function chatIdFor(orderId: string, assignment: { id: string; version: number }): string {
  if (!validId(assignment.id) || !Number.isSafeInteger(assignment.version) || assignment.version < 1)
    throw new OrderHttpError("DATA_INCONSISTENT", 503, true);
  return `${orderId}_${assignment.id}_v${assignment.version}`.slice(0, 1500);
}

/** OPEN only for the CURRENT assignment while it is still active (before pickup or in delivery). */
export function chatShouldBeOpen(order: Record<string, any>): boolean {
  const assignment = order.riderIntegration?.assignment;
  return !!assignment && (order.status === "READY_FOR_PICKUP" || order.status === "IN_DELIVERY");
}

/**
 * expectedChatId (optional) binds a send/retry to the conversation the client was showing: the endpoint is per order,
 * so without it a retry created for a released assignment could land in the conversation of the new courier.
 */
export type ChatMessageRequest = Readonly<{ clientMessageId: string; text: string; expectedChatId?: string }>;
const CHAT_ID = /^[A-Za-z0-9_-]{1,1500}$/;
export function parseChatMessage(value: unknown): ChatMessageRequest {
  const invalid = () => new OrderHttpError("INVALID_REQUEST", 400);
  if (!value || typeof value !== "object" || Array.isArray(value)) throw invalid();
  const body = value as Record<string, unknown>;
  const keys = Object.keys(body).sort().join(",");
  if (keys !== "clientMessageId,text" && keys !== "clientMessageId,expectedChatId,text") throw invalid();
  if (body.expectedChatId !== undefined && (typeof body.expectedChatId !== "string" || !CHAT_ID.test(body.expectedChatId))) throw invalid();
  if (typeof body.clientMessageId !== "string" || !UUID_V4.test(body.clientMessageId) || typeof body.text !== "string") throw invalid();
  const text = body.text.trim();
  if (text.length < 1 || text.length > MAX_MESSAGE_LENGTH || CONTROL_CHARS.test(text)) throw invalid();
  return body.expectedChatId === undefined ? { clientMessageId: body.clientMessageId, text }
    : { clientMessageId: body.clientMessageId, text, expectedChatId: body.expectedChatId as string };
}

/** Buyer view of the conversation: no rider id, phone or buyer identity. */
/** 409 CHAT_CHANGED when the send was created for another conversation (previous assignment). */
export function assertExpectedChat(request: ChatMessageRequest, chatId: string): void {
  if (request.expectedChatId !== undefined && request.expectedChatId !== chatId) throw new OrderHttpError("CHAT_CHANGED", 409);
}

export function projectChat(chatId: string | null, data: Record<string, any> | undefined, enabled: boolean, riderName: string | null) {
  if (!enabled) return { contractVersion: 1, status: "UNAVAILABLE", chatId: null, riderName: null };
  if (!chatId || !data) return { contractVersion: 1, status: "NOT_STARTED", chatId: null, riderName: null };
  return { contractVersion: 1, status: data.status, chatId, riderName: data.status === "OPEN" ? riderName : null,
    closedReason: data.closedReason ?? null };
}

export function projectMessage(id: string, data: Record<string, any>) {
  return { messageId: id, sequence: data.sequence, senderRole: data.senderRole, text: data.text,
    createdAtEpochMillis: data.createdAt instanceof Timestamp ? data.createdAt.toMillis() : null };
}

/**
 * HU25 lado repartidor (riderApi, contrato R1.4 §6). Todo lo de aquí es puro y sin HTTP: los parsers lanzan
 * INVALID_REQUEST con el estado que usa riderApi (400 query, 422 cuerpo) y el adaptador traduce los estados internos.
 */
export type RiderChatCaller = Readonly<{ assignmentId: string; assignmentVersion: number; riderId: string }>;
export type RiderChatQuery = RiderChatCaller & Readonly<{ afterSequence: number; limit: number }>;
export type RiderChatMessageRequest = RiderChatCaller & Readonly<{ clientMessageId: string; text: string }>;
const RIDER_REF = /^[A-Za-z0-9_-]{1,100}$/;
const QUERY_INT = /^(0|[1-9][0-9]{0,8})$/;
const RIDER_QUERY_KEYS = ["afterSequence", "assignmentId", "assignmentVersion", "limit", "riderId"];
const RIDER_QUERY_REQUIRED = ["assignmentId", "assignmentVersion", "riderId"];

/** Exactamente assignmentId, assignmentVersion, riderId (+ afterSequence ≥0 por defecto 0, limit 1–50 por defecto 50). */
export function parseRiderChatQuery(query: Record<string, unknown>): RiderChatQuery {
  const invalid = () => new OrderHttpError("INVALID_REQUEST", 400);
  const keys = Object.keys(query);
  if (keys.some(key => !RIDER_QUERY_KEYS.includes(key)) || RIDER_QUERY_REQUIRED.some(key => !keys.includes(key))) throw invalid();
  if (keys.some(key => typeof query[key] !== "string")) throw invalid(); // repetido (array) u objeto
  const text = (key: string) => query[key] as string;
  const integer = (key: string, fallback: number) => {
    if (query[key] === undefined) return fallback;
    if (!QUERY_INT.test(text(key))) throw invalid();
    return Number(text(key));
  };
  if (!RIDER_REF.test(text("assignmentId")) || !RIDER_REF.test(text("riderId"))) throw invalid();
  const assignmentVersion = integer("assignmentVersion", 0), afterSequence = integer("afterSequence", 0), limit = integer("limit", MESSAGE_PAGE);
  if (assignmentVersion < 1 || limit < 1 || limit > MESSAGE_PAGE) throw invalid();
  return { assignmentId: text("assignmentId"), assignmentVersion, riderId: text("riderId"), afterSequence, limit };
}

/** Claves exactas {schemaVersion:1, assignmentId, assignmentVersion, riderId, clientMessageId, text}; texto como el comprador. */
export function parseRiderChatMessage(value: unknown): RiderChatMessageRequest {
  const invalid = () => new OrderHttpError("INVALID_REQUEST", 422);
  if (!value || typeof value !== "object" || Array.isArray(value)) throw invalid();
  const body = value as Record<string, unknown>;
  if (Object.keys(body).sort().join(",") !== "assignmentId,assignmentVersion,clientMessageId,riderId,schemaVersion,text") throw invalid();
  if (body.schemaVersion !== 1 || typeof body.assignmentId !== "string" || !RIDER_REF.test(body.assignmentId) ||
      typeof body.riderId !== "string" || !RIDER_REF.test(body.riderId) ||
      !Number.isSafeInteger(body.assignmentVersion) || (body.assignmentVersion as number) < 1) throw invalid();
  let message: ChatMessageRequest;
  try { message = parseChatMessage({ clientMessageId: body.clientMessageId, text: body.text }); } catch { throw invalid(); }
  return { assignmentId: body.assignmentId, assignmentVersion: body.assignmentVersion as number, riderId: body.riderId,
    clientMessageId: message.clientMessageId, text: message.text };
}

/** Misma regla que tracking: la asignación (id+versión) y el repartidor deben ser los VIGENTES del pedido. */
export function isCurrentRiderAssignment(order: Record<string, any>, caller: RiderChatCaller): boolean {
  const integration = order.riderIntegration, assignment = integration?.assignment;
  return !!assignment && assignment.id === caller.assignmentId && assignment.version === caller.assignmentVersion &&
    integration.rider?.id === caller.riderId;
}

/** Estado de la conversación ya autorizada: sin chat = aún no iniciado (o cerrado si el pedido ya no admite chat). */
export type ConversationState = "OPEN" | "CLOSED" | "NOT_STARTED";
export function resolveConversationState(order: Record<string, any>, chat: Record<string, any> | undefined): ConversationState {
  const orderOpen = chatShouldBeOpen(order);
  if (!chat) return orderOpen ? "NOT_STARTED" : "CLOSED";
  return chat.status === "OPEN" && orderOpen ? "OPEN" : "CLOSED";
}

/** Vista del repartidor: fechas ISO 8601 con ms, nunca datos del comprador. */
export function projectRiderMessage(id: string, data: Record<string, any>) {
  return { messageId: id, sequence: data.sequence, senderRole: data.senderRole, text: data.text,
    createdAt: data.createdAt instanceof Timestamp ? data.createdAt.toDate().toISOString() : null };
}

/** `rows` llega ordenado por sequence asc con hasta limit+1 elementos (el sobrante solo indica hasMore). */
export function pageMessages(rows: ReadonlyArray<{ id: string; data: Record<string, any> }>, afterSequence: number, limit: number) {
  const page = rows.filter(row => row.data.sequence > afterSequence).slice(0, limit);
  return { messages: page.map(row => projectRiderMessage(row.id, row.data)),
    nextAfterSequence: page.length ? page[page.length - 1].data.sequence as number : afterSequence,
    hasMore: rows.filter(row => row.data.sequence > afterSequence).length > limit };
}
