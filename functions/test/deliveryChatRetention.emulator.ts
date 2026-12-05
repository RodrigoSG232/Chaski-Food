import { after, test } from "node:test";
import assert from "node:assert/strict";
import path from "node:path";
import { initializeApp, deleteApp } from "firebase-admin/app";
import { getFirestore, Timestamp } from "firebase-admin/firestore";

// F7 retención: purga manual de mensajes de chats cerrados hace > 15 días, con datos sintéticos (solo Firestore).
// eslint-disable-next-line @typescript-eslint/no-var-requires
const script = require(path.join(__dirname, "..", "..", "test", "maintenance", "purgeDeliveryChatMessages.cjs"));
process.env.FIRESTORE_EMULATOR_HOST = "127.0.0.1:8089";
const app = initializeApp({ projectId: "demo-chaski-hu15" }, "f7-chat-retention");
const db = getFirestore(app), prefix = `f7r-${Date.now()}`, DAY = 86_400_000, NOW = Date.now();
after(async () => { await db.terminate(); await deleteApp(app); });

async function seed(k: string, daysAgo: number, orderExtra: Record<string, unknown> = {}, messages = 3) {
  const orderId = `${prefix}-${k}`, chatId = `${orderId}_asg_v1`;
  await db.doc(`food_orders/${orderId}`).set({ schemaVersion: 1, orderId, status: "COMPLETED", ...orderExtra });
  await db.doc(`delivery_chats/${chatId}`).set({ schemaVersion: 1, orderId, buyerUid: "buyer-ficticio", status: "CLOSED",
    closedReason: "DELIVERY_FINISHED", closedAt: Timestamp.fromMillis(NOW - daysAgo * DAY), messageCount: messages });
  for (let i = 1; i <= messages; i++)
    await db.doc(`delivery_chats/${chatId}/messages/m${i}`).set({ senderRole: "BUYER", text: "Texto ficticio", sequence: i });
  return { orderId, chatId };
}
const count = async (chatId: string) => (await db.collection(`delivery_chats/${chatId}/messages`).get()).size;

test("F7 dry-run lists eligible chats and message counts without writing; purge deletes only messages", async () => {
  const old = await seed("old", 20), recent = await seed("recent", 3), incident = await seed("incident", 20),
    review = await seed("review", 20, { collectionReview: { status: "OPEN" } }),
    refund = await seed("refund", 20, { collectionReview: { status: "RESOLVED", resolution: { excessStatus: "PENDING_REFUND" } } });
  await db.doc(`food_orders/${incident.orderId}/incidents/i1`).set({ status: "IN_REVIEW" });

  const lines: string[] = [];
  const dry = await script.run(db, { purge: false, Timestamp, nowMs: NOW, log: (l: string) => lines.push(l) });
  assert.ok(lines.includes(`ELIGIBLE ${old.chatId} messages=3`));
  for (const [c, r] of [[incident, "ACTIVE_INCIDENT"], [review, "COLLECTION_REVIEW_OPEN"], [refund, "REFUND_PENDING"]] as const)
    assert.ok(lines.includes(`RETAINED ${c.chatId} ${r}`), r);
  assert.equal(lines.some(l => l.includes(recent.chatId)), false);
  assert.equal(lines.join("\n").includes("buyer-ficticio") || lines.join("\n").includes("Texto ficticio"), false);
  assert.equal(dry.purgedChats, 0); assert.equal(await count(old.chatId), 3);

  const done = await script.run(db, { purge: true, Timestamp, nowMs: NOW, log: () => undefined });
  assert.ok(done.purgedChats >= 1);
  assert.equal(await count(old.chatId), 0);
  for (const c of [recent, incident, review, refund]) assert.equal(await count(c.chatId), 3, c.chatId);
  const meta = (await db.doc(`delivery_chats/${old.chatId}`).get()).data()!;
  assert.equal(meta.status, "CLOSED"); assert.equal(meta.closedReason, "DELIVERY_FINISHED"); assert.equal(meta.messageCount, 3);
  assert.equal(meta.messagesPurgedCount, 3); assert.ok(meta.messagesPurgedAt instanceof Timestamp);

  const lines2: string[] = [];
  await script.run(db, { purge: true, Timestamp, nowMs: NOW, log: (l: string) => lines2.push(l) });
  assert.equal(lines2.some(l => l.includes(old.chatId)), false, "idempotent: already purged chats are skipped");
});

test("F7 purge never touches OPEN chats", async () => {
  const c = await seed("open", 40);
  await db.doc(`delivery_chats/${c.chatId}`).update({ status: "OPEN" });
  await script.run(db, { purge: true, Timestamp, nowMs: NOW, log: () => undefined });
  assert.equal(await count(c.chatId), 3);
});
