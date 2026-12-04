import { test } from "node:test";
import assert from "node:assert/strict";
import { Firestore, Timestamp, Transaction } from "firebase-admin/firestore";
import { assertExpectedChat, chatIdFor, DELIVERY_CHAT_CONTROL_PATH, deliveryChatControlEnabled, effectiveDeliveryChatEnabled, parseChatMessage } from "../src/orders/deliveryChatPolicy";
import { applyDeliveryChatLifecycle, closesDeliveryChat, DeliveryChatService } from "../src/orders/deliveryChatService";
import { OrderHttpError } from "../src/orders/orderRequest";

const OID = "a".repeat(64);
const op = "3f1c2b9a-4d5e-4f60-8a7b-0c1d2e3f4a5b";
const code = async (fn: () => unknown) => { try { await fn(); return "OK"; } catch (e) { return (e as OrderHttpError).code; } };
const CONTROL = DELIVERY_CHAT_CONTROL_PATH;
const v1 = chatIdFor(OID, { id: "asg-1", version: 1 }), v2 = chatIdFor(OID, { id: "asg-2", version: 2 });

test("expectedChatId is optional and validated", async () => {
  assert.deepEqual(parseChatMessage({ clientMessageId: op, text: " hola " }), { clientMessageId: op, text: "hola" });
  assert.equal(parseChatMessage({ clientMessageId: op, text: "hola", expectedChatId: v1 }).expectedChatId, v1);
  for (const bad of ["", "a/b", 5, null, "x".repeat(1501)])
    assert.equal(await code(() => parseChatMessage({ clientMessageId: op, text: "hola", expectedChatId: bad })), "INVALID_REQUEST");
  assert.equal(await code(() => parseChatMessage({ clientMessageId: op, text: "hola", other: 1 })), "INVALID_REQUEST");
});

test("a send created for another conversation is rejected with CHAT_CHANGED", async () => {
  assert.equal(await code(() => assertExpectedChat({ clientMessageId: op, text: "t", expectedChatId: v1 }, v2)), "CHAT_CHANGED");
  assert.equal(await code(() => assertExpectedChat({ clientMessageId: op, text: "t", expectedChatId: v2 }, v2)), "OK");
  assert.equal(await code(() => assertExpectedChat({ clientMessageId: op, text: "t" }, v2)), "OK");
});

/** Minimal in-memory Firestore double: only what DeliveryChatService/lifecycle touch. */
function fakeDb(docs: Record<string, any>) {
  const writes: string[] = [];
  const ref = (path: string): any => ({ path, id: path.split("/").pop(), collection: (c: string) => ({ doc: (d: string) => ref(`${path}/${c}/${d}`) }) });
  const tx: any = {
    get: async (r: any) => ({ data: () => docs[r.path], exists: r.path in docs }),
    create: (r: any, v: any) => { writes.push(`create ${r.path}`); docs[r.path] = v; },
    update: (r: any, v: any) => { writes.push(`update ${r.path}`); docs[r.path] = { ...docs[r.path], ...v }; },
    set: (r: any) => writes.push(`set ${r.path}`),
  };
  const db: any = { doc: ref, runTransaction: async (fn: (t: Transaction) => unknown) => fn(tx) };
  return { db: db as Firestore, tx: tx as Transaction, writes, docs };
}
const order = { schemaVersion: 1, orderId: OID, buyerUid: "buyer", status: "READY_FOR_PICKUP",
  riderIntegration: { assignment: { id: "asg-2", version: 2 } } };

test("a retry bound to the released assignment never lands in the new conversation", async () => {
  const { db, writes } = fakeDb({ [`food_orders/${OID}`]: order, [CONTROL]: { enabled: true, schemaVersion: 1 },
    [`delivery_chats/${v2}`]: { status: "OPEN", buyerUid: "buyer", messageCount: 0 } });
  const service = new DeliveryChatService(db, true, () => 1_800_000_000_000);
  assert.equal(await code(() => service.send("buyer", OID, { clientMessageId: op, text: "hola", expectedChatId: v1 })), "CHAT_CHANGED");
  assert.deepEqual(writes, []);
  const sent = await service.send("buyer", OID, { clientMessageId: op, text: "hola", expectedChatId: v2 });
  assert.equal(sent.replayed, false);
  const replay = await service.send("buyer", OID, { clientMessageId: op, text: "hola", expectedChatId: v2 });
  assert.equal(replay.replayed, true);
  assert.equal(await code(() => service.send("buyer", OID, { clientMessageId: op, text: "otro", expectedChatId: v2 })), "IDEMPOTENCY_CONFLICT");
});

test("closing events close an existing chat even with the flag disabled, without orphan documents", () => {
  const at = Timestamp.fromMillis(1);
  for (const [type, exists, expected] of [["ASSIGNMENT_RELEASED", true, [`update delivery_chats/${v2}`]],
    ["COMPLETED_SUCCESSFULLY", true, [`update delivery_chats/${v2}`]], ["COMPLETED_UNSUCCESSFULLY", false, []],
    ["ASSIGNMENT_ACCEPTED", false, []]] as const) {
    const { db, tx, writes } = fakeDb({});
    applyDeliveryChatLifecycle(tx, db, false, order, type, { id: "asg-2", version: 2 }, "rider", at, exists);
    assert.deepEqual(writes, expected, type);
  }
  const { db, tx, writes } = fakeDb({});
  applyDeliveryChatLifecycle(tx, db, true, order, "ASSIGNMENT_ACCEPTED", { id: "asg-2", version: 2 }, "rider", at, false);
  assert.deepEqual(writes, [`create delivery_chats/${v2}`]);
  assert.equal(closesDeliveryChat("ASSIGNMENT_ACCEPTED"), false);
});

test("D-B7 flag DISABLED with a chat still OPEN: no chatId offered, no sends, no new chats, closing still works", async () => {
  const { db, tx, writes } = fakeDb({ [`food_orders/${OID}`]: order,
    [`delivery_chats/${v2}`]: { status: "OPEN", buyerUid: "buyer", messageCount: 3 } });
  const service = new DeliveryChatService(db, false, () => 1_800_000_000_000);
  // Status hides the open conversation, so the client never (re)starts its message listener and drops what it showed.
  assert.deepEqual(await service.current("buyer", OID), { contractVersion: 1, status: "UNAVAILABLE", chatId: null, riderName: null });
  assert.equal(await code(() => service.send("buyer", OID, { clientMessageId: op, text: "hola", expectedChatId: v2 })), "CHAT_UNAVAILABLE");
  const at = Timestamp.fromMillis(1_800_000_000_000);
  applyDeliveryChatLifecycle(tx, db, false, order, "ASSIGNMENT_ACCEPTED", { id: "asg-3", version: 3 }, "rider", at, false);
  assert.deepEqual(writes, []);
  applyDeliveryChatLifecycle(tx, db, false, order, "COMPLETED_SUCCESSFULLY", { id: "asg-2", version: 2 }, "rider", at, true);
  assert.deepEqual(writes, [`update delivery_chats/${v2}`]);
});

test("F7: the chat is enabled only when BOTH the env guard and system_config/delivery_chat.enabled === true agree", () => {
  for (const bad of [undefined, {}, { enabled: false }, { enabled: "true" }, { enabled: 1 }, { enabled: null }])
    assert.equal(deliveryChatControlEnabled(bad as any), false, JSON.stringify(bad));
  assert.equal(deliveryChatControlEnabled({ enabled: true, schemaVersion: 1 }), true);
  assert.equal(effectiveDeliveryChatEnabled(true, { enabled: true }), true);
  assert.equal(effectiveDeliveryChatEnabled(false, { enabled: true }), false, "env alone can only restrict");
  assert.equal(effectiveDeliveryChatEnabled(true, undefined), false, "missing document disables");
  assert.equal(effectiveDeliveryChatEnabled(true, { enabled: false }), false);
});

test("F7: with the env ENABLED but the control document disabled or missing, nothing is offered nor written", async () => {
  for (const control of [undefined, { enabled: false }, { enabled: "true" }]) {
    const docs: Record<string, any> = { [`food_orders/${OID}`]: order,
      [`delivery_chats/${v2}`]: { status: "OPEN", buyerUid: "buyer", messageCount: 0 } };
    if (control) docs[CONTROL] = control;
    const { db, writes } = fakeDb(docs);
    const service = new DeliveryChatService(db, true, () => 1_800_000_000_000);
    assert.equal((await service.current("buyer", OID)).status, "UNAVAILABLE");
    assert.equal(await code(() => service.send("buyer", OID, { clientMessageId: op, text: "hola", expectedChatId: v2 })), "CHAT_UNAVAILABLE");
    assert.deepEqual(writes, []);
  }
  const { db } = fakeDb({ [`food_orders/${OID}`]: order, [CONTROL]: { enabled: true },
    [`delivery_chats/${v2}`]: { status: "OPEN", buyerUid: "buyer", messageCount: 0 } });
  assert.equal((await new DeliveryChatService(db, true).current("buyer", OID)).status, "OPEN");
});
