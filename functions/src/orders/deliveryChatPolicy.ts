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
