import { test } from "node:test";
import assert from "node:assert/strict";
import { Timestamp } from "firebase-admin/firestore";
import type { Auth } from "firebase-admin/auth";
import type { Firestore } from "firebase-admin/firestore";
import { EvidenceVerifier, OrderIncidentService, VerifiedEvidence } from "../src/orders/orderIncidentService";
import { IncidentRequest } from "../src/orders/orderIncidentPolicy";
import { OrderHttpError } from "../src/orders/orderRequest";
import { EVIDENCE_ENABLED_CONFIG, IncidentEvidenceConfig, parseIncidentEvidenceConfig, inspectJpeg, MAX_EVIDENCE_BYTES, MAX_EVIDENCE_DIMENSION, projectPermit }
  from "../src/orders/incidentUploadPolicy";
import { EvidenceObjectStore, sha256Hex, verifyEvidenceObject } from "../src/orders/storageEvidenceVerifier";
import { EvidenceWriter, StoredEvidence } from "../src/orders/orderIncidentService";

/** Minimal in-memory Firestore: only what OrderIncidentService.report uses (doc/collection/where, tx get/create/set/update). */
class FakeDb {
  readonly data = new Map<string, Record<string, any>>();
  doc(path: string) { return new FakeDoc(this, path); }
  collection(path: string) { return new FakeQuery(this, path, []); }
  async runTransaction<T>(fn: (tx: any) => Promise<T>, options?: { readOnly?: boolean }): Promise<T> {
    const writes: Array<() => void> = [];
    const guard = () => { if (options?.readOnly) throw new Error("write in a read-only transaction"); };
    const tx = {
      get: async (target: FakeDoc | FakeQuery) => target.snapshot(),
      create: (ref: FakeDoc, value: Record<string, any>) => { guard(); writes.push(() => {
        if (this.data.has(ref.path)) throw new Error("ALREADY_EXISTS"); this.data.set(ref.path, { ...value }); }); },
      set: (ref: FakeDoc, value: Record<string, any>) => { guard(); writes.push(() => this.data.set(ref.path, { ...value })); },
      update: (ref: FakeDoc, value: Record<string, any>) => { guard(); writes.push(() =>
        this.data.set(ref.path, { ...this.data.get(ref.path), ...value })); },
    };
    const result = await fn(tx);
    writes.forEach(w => w());
    return result;
  }
}
class FakeDoc {
  constructor(private readonly db: FakeDb, readonly path: string) {}
  get id() { return this.path.split("/").pop()!; }
  collection(name: string) { return new FakeQuery(this.db, `${this.path}/${name}`, []); }
  snapshot() { const value = this.db.data.get(this.path); return { id: this.id, exists: !!value, data: () => value && { ...value } }; }
}
class FakeQuery {
  constructor(private readonly db: FakeDb, private readonly path: string, private readonly filters: Array<[string, unknown]>) {}
  doc(id: string) { return new FakeDoc(this.db, `${this.path}/${id}`); }
  where(field: string, _op: string, value: unknown) { return new FakeQuery(this.db, this.path, [...this.filters, [field, value]]); }
  limit() { return this; }
  snapshot() {
    const depth = this.path.split("/").length + 1;
    const docs = [...this.db.data.entries()].filter(([p, v]) => p.startsWith(`${this.path}/`) && p.split("/").length === depth &&
      this.filters.every(([f, value]) => v[f] === value))
      .map(([p, v]) => ({ id: p.split("/").pop()!, data: () => ({ ...v }), get: (f: string) => v[f] }));
    return { docs, size: docs.length };
  }
}

const NOW = 1_800_000_000_000;
const ORDER = "a".repeat(64), BUYER = "buyer-1", PERMIT = "11111111-2222-4333-8444-555555555555";
const OP = "3f1c2b9a-4d5e-4f60-8a7b-0c1d2e3f4a5b";
const PERMIT_PATH = `incident_upload_permits/${PERMIT}`;

function setup(onVerify?: (db: FakeDb) => void, config: IncidentEvidenceConfig = EVIDENCE_ENABLED_CONFIG) {
  const db = new FakeDb();
  db.data.set(`food_orders/${ORDER}`, { orderId: ORDER, schemaVersion: 1, buyerUid: BUYER, status: "IN_DELIVERY", storeId: "s1", businessId: "b1" });
  db.data.set(PERMIT_PATH, { uid: BUYER, orderId: ORDER, role: "BUYER", storeId: null, status: "ACTIVE",
    expiresAt: Timestamp.fromMillis(NOW + 60_000) });
  const calls: string[] = [];
  const verifier: EvidenceVerifier = { async verify(uid, orderId, permitId, slot): Promise<VerifiedEvidence> {
    calls.push(slot); onVerify?.(db);
    return { slot, path: `incident_evidence/${uid}/${orderId}/${permitId}/${slot}`, generation: "7", size: 100 };
  } };
  const service = new OrderIncidentService(db as unknown as Firestore, {} as Auth, verifier, () => NOW, null, config);
  return { db, calls, service };
}
const request = (over: Partial<IncidentRequest> = {}): IncidentRequest => ({ operationId: OP, type: "DELIVERY_PROBLEM",
  description: "El repartidor no llego a la direccion.", evidencePermitId: PERMIT, evidenceSlots: ["1", "2"], ...over });
const buyer = (uid = BUYER) => ({ role: "BUYER" as const, uid });
async function code(promise: Promise<unknown>) { try { await promise; return "OK"; } catch (e) { return (e as OrderHttpError).code; } }

test("report checks identity and order access BEFORE any Storage verification", async () => {
  const { calls, service } = setup();
  assert.equal(await code(service.report(buyer("intruder"), null, ORDER, request())), "ORDER_NOT_FOUND");
  assert.equal(await code(service.report(buyer(), null, "b".repeat(64), request())), "ORDER_NOT_FOUND");
  assert.deepEqual(calls, [], "Storage was never touched for an unauthorized actor");
});

test("report rejects a foreign, expired or consumed permit before downloading anything", async () => {
  const { db, calls, service } = setup();
  db.data.set(PERMIT_PATH, { ...db.data.get(PERMIT_PATH), uid: "someone-else" });
  assert.equal(await code(service.report(buyer(), null, ORDER, request())), "EVIDENCE_INVALID");
  db.data.set(PERMIT_PATH, { ...db.data.get(PERMIT_PATH), uid: BUYER, expiresAt: Timestamp.fromMillis(NOW - 1) });
  assert.equal(await code(service.report(buyer(), null, ORDER, request())), "UPLOAD_PERMIT_EXPIRED");
  db.data.set(PERMIT_PATH, { ...db.data.get(PERMIT_PATH), expiresAt: Timestamp.fromMillis(NOW + 1000), status: "CONSUMED" });
  assert.equal(await code(service.report(buyer(), null, ORDER, request())), "UPLOAD_PERMIT_EXPIRED");
  assert.deepEqual(calls, []);
});

test("a successful report verifies each slot once, links the evidence and consumes the permit", async () => {
  const { db, calls, service } = setup();
  const result = await service.report(buyer(), null, ORDER, request());
  assert.equal(result.replayed, false);
  assert.deepEqual(calls, ["1", "2"]);
  assert.equal(db.data.get(PERMIT_PATH)?.status, "CONSUMED");
  assert.equal(db.data.get(`food_orders/${ORDER}/incidents/${OP}`)?.evidence.length, 2);
});

test("idempotent replay returns the incident without verifying Storage again, but with CURRENT access control", async () => {
  const { db, calls, service } = setup();
  await service.report(buyer(), null, ORDER, request());
  calls.length = 0;
  const again = await service.report(buyer(), null, ORDER, request());
  assert.equal(again.replayed, true);
  assert.deepEqual(calls, [], "no Storage download on a replay (the permit is already CONSUMED and that is fine)");
  assert.equal(await code(service.report(buyer(), null, ORDER, request({ description: "Otra descripcion distinta." }))),
    "IDEMPOTENCY_CONFLICT");
  db.data.set(`food_orders/${ORDER}`, { ...db.data.get(`food_orders/${ORDER}`), buyerUid: "new-owner" });
  assert.equal(await code(service.report(buyer(), null, ORDER, request())), "ORDER_NOT_FOUND", "a replay never bypasses access");
  assert.deepEqual(calls, []);
});

test("the write transaction revalidates: a permit consumed while Storage was being checked is refused", async () => {
  const { db, service } = setup(d => d.data.set(PERMIT_PATH, { ...d.data.get(PERMIT_PATH), status: "CONSUMED" }));
  assert.equal(await code(service.report(buyer(), null, ORDER, request())), "UPLOAD_PERMIT_EXPIRED");
  assert.equal(db.data.has(`food_orders/${ORDER}/incidents/${OP}`), false);
});

test("a report without photos never calls Storage", async () => {
  const { calls, service } = setup();
  const result = await service.report(buyer(), null, ORDER, request({ evidencePermitId: null, evidenceSlots: [] }));
  assert.equal(result.replayed, false);
  assert.deepEqual(calls, []);
});

// ---- JPEG dimensions coherent with Android's JpegEncoder (max 1200 px per side) ----
function jpegOf(width: number, height: number) {
  const sof = [0xff, 0xc0, 0x00, 0x11, 0x08, height >> 8, height & 0xff, width >> 8, width & 0xff, 0x03, 1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1];
  return Buffer.from([0xff, 0xd8, ...sof, 0xff, 0xda, 0x00, 0x02, 0x00, 0xff, 0xd9]);
}
test("inspectJpeg accepts exactly the JpegEncoder contract (<= 1200 px per side)", () => {
  assert.equal(MAX_EVIDENCE_DIMENSION, 1200);
  assert.deepEqual(inspectJpeg(jpegOf(1200, 900)), { width: 1200, height: 900 });
  assert.deepEqual(inspectJpeg(jpegOf(675, 1200)), { width: 675, height: 1200 });
  assert.equal(inspectJpeg(jpegOf(1201, 800)), null);
  assert.equal(inspectJpeg(jpegOf(800, 4000)), null);
});

// ---- Storage verification: token removal conditioned on generation + metageneration ----
function fakeStore(meta: Record<string, any>, bytes: Buffer, removal: () => void, after?: Record<string, any>) {
  const removals: Array<[string, string]> = [];
  let reads = 0;
  const store: EvidenceObjectStore = {
    metadata: async () => (reads++ === 0 || !after ? meta : after),
    download: async (_p, generation) => { assert.equal(generation, String(meta.generation)); return bytes; },
    removeDownloadTokens: async (_p, g, m) => { removals.push([g, m]); removal(); },
  };
  return { store, removals };
}
const okJpeg = jpegOf(32, 16);
const okSha = sha256Hex(okJpeg);
const baseMeta = { size: okJpeg.length, contentType: "image/jpeg", generation: "1700", metageneration: "1", metadata: { sha256: okSha } };
const tokened = { ...baseMeta, metadata: { sha256: okSha, firebaseStorageDownloadTokens: "t" } };

test("verification removes download tokens only for the verified generation and metageneration", async () => {
  const { store, removals } = fakeStore(tokened, okJpeg, () => {});
  assert.deepEqual(await verifyEvidenceObject(store, "p", "1"), { slot: "1", path: "p", generation: "1700", size: okJpeg.length, sha256: okSha });
  assert.deepEqual(removals, [["1700", "1"]]);
  const clean = fakeStore(baseMeta, okJpeg, () => {});
  assert.ok(await verifyEvidenceObject(clean.store, "p", "1"));
  assert.deepEqual(clean.removals, [], "no token, no metadata write");
});

test("a failed precondition is accepted only if the same generation no longer has a token", async () => {
  const fail = () => { throw Object.assign(new Error("precondition"), { code: 412 }); };
  const raced = fakeStore(tokened, okJpeg, fail, { ...baseMeta, metageneration: "2", metadata: { sha256: okSha } });
  assert.ok(await verifyEvidenceObject(raced.store, "p", "1"), "a concurrent retry already removed it");
  const stillTokened = fakeStore(tokened, okJpeg, fail, { ...tokened, metageneration: "2" });
  assert.equal(await verifyEvidenceObject(stillTokened.store, "p", "1"), null);
  const replaced = fakeStore(tokened, okJpeg, fail, { ...baseMeta, generation: "1800", metadata: { sha256: okSha } });
  assert.equal(await verifyEvidenceObject(replaced.store, "p", "1"), null);
});

test("verification rejects oversized dimensions, wrong type and size mismatch; 404 is invalid, other errors propagate", async () => {
  const big = jpegOf(4000, 3000);
  assert.equal(await verifyEvidenceObject(fakeStore({ ...baseMeta, size: big.length }, big, () => {}).store, "p", "1"), null);
  assert.equal(await verifyEvidenceObject(fakeStore({ ...baseMeta, contentType: "image/png" }, okJpeg, () => {}).store, "p", "1"), null);
  assert.equal(await verifyEvidenceObject(fakeStore({ ...baseMeta, size: 9 }, okJpeg, () => {}).store, "p", "1"), null);
  const missing: EvidenceObjectStore = { metadata: async () => { throw Object.assign(new Error("nf"), { code: 404 }); },
    download: async () => Buffer.alloc(0), removeDownloadTokens: async () => {} };
  assert.equal(await verifyEvidenceObject(missing, "p", "1"), null);
  const down: EvidenceObjectStore = { ...missing, metadata: async () => { throw Object.assign(new Error("unavailable"), { code: 503 }); } };
  await assert.rejects(verifyEvidenceObject(down, "p", "1"));
});

test("verification links only objects written by foodApi: missing or different SHA-256 metadata is rejected", async () => {
  assert.equal(await verifyEvidenceObject(fakeStore({ ...baseMeta, metadata: {} }, okJpeg, () => {}).store, "p", "1"), null);
  assert.equal(await verifyEvidenceObject(fakeStore({ ...baseMeta, metadata: { sha256: "0".repeat(64) } }, okJpeg, () => {}).store, "p", "1"), null);
});

// ---- Server upload (option B): one photo per request, private create-only write, idempotent by SHA-256 ----
class FakeWriter implements EvidenceWriter {
  readonly objects = new Map<string, StoredEvidence>();
  writes = 0; private generation = 100;
  constructor(private readonly onWrite?: () => void, private readonly raceWith?: StoredEvidence) {}
  async find(path: string) { return this.objects.get(path) ?? null; }
  async createOnly(path: string, bytes: Buffer, sha256: string) {
    this.writes++;
    if (this.raceWith) { this.objects.set(path, this.raceWith); throw Object.assign(new Error("precondition"), { code: 412 }); }
    if (this.objects.has(path)) throw Object.assign(new Error("precondition"), { code: 412 });
    const stored = { generation: String(++this.generation), size: bytes.length, sha256 };
    this.objects.set(path, stored); this.onWrite?.();
    return stored;
  }
}
function uploadSetup(onWrite?: (db: FakeDb) => void, raceWith?: StoredEvidence, config: IncidentEvidenceConfig = EVIDENCE_ENABLED_CONFIG) {
  const { db } = setup();
  const writer = new FakeWriter(() => onWrite?.(db), raceWith);
  const verifier: EvidenceVerifier = { async verify() { return null; } };
  const service = new OrderIncidentService(db as unknown as Firestore, {} as Auth, verifier, () => NOW, writer, config);
  const put = (body: unknown = okJpeg, over: { uid?: string; permit?: string; slot?: string; type?: string } = {}) =>
    service.uploadEvidence(buyer(over.uid), null, ORDER, over.permit ?? PERMIT, over.slot ?? "1", over.type ?? "image/jpeg", body);
  return { db, writer, put, service };
}
const evidencePath = (slot = "1") => `incident_evidence/${BUYER}/${ORDER}/${PERMIT}/${slot}`;

test("upload: identity, access and permit are checked BEFORE the body and before any Storage write", async () => {
  const { db, writer, put } = uploadSetup();
  assert.equal(await code(put(okJpeg, { uid: "intruder" })), "ORDER_NOT_FOUND");
  assert.equal(await code(put(Buffer.from("not a jpeg"), { uid: "intruder" })), "ORDER_NOT_FOUND", "no body oracle for strangers");
  assert.equal(await code(put(okJpeg, { permit: "22222222-2222-4333-8444-555555555555" })), "EVIDENCE_INVALID", "unknown permit");
  db.data.set(PERMIT_PATH, { ...db.data.get(PERMIT_PATH), expiresAt: Timestamp.fromMillis(NOW - 1) });
  assert.equal(await code(put()), "UPLOAD_PERMIT_EXPIRED");
  db.data.set(PERMIT_PATH, { ...db.data.get(PERMIT_PATH), expiresAt: Timestamp.fromMillis(NOW + 60_000), status: "CONSUMED" });
  assert.equal(await code(put()), "UPLOAD_PERMIT_EXPIRED");
  assert.equal(writer.writes, 0);
});

test("upload: strict path parameters, content type, 5 MB limit and JPEG structure", async () => {
  const { writer, put } = uploadSetup();
  assert.equal(await code(put(okJpeg, { slot: "4" })), "INVALID_REQUEST");
  assert.equal(await code(put(okJpeg, { slot: "../1" })), "INVALID_REQUEST");
  assert.equal(await code(put(okJpeg, { permit: "not-a-uuid" })), "INVALID_REQUEST");
  assert.equal(await code(put(okJpeg, { type: "image/png" })), "UNSUPPORTED_MEDIA_TYPE");
  assert.equal(await code(put(okJpeg, { type: "image/jpeg; name=x" })), "UNSUPPORTED_MEDIA_TYPE", "no parameters or metadata");
  assert.equal(await code(put(okJpeg.toString("base64"))), "UNSUPPORTED_MEDIA_TYPE", "binary body only, never base64 text");
  assert.equal(await code(put(Buffer.alloc(MAX_EVIDENCE_BYTES + 1))), "EVIDENCE_TOO_LARGE");
  assert.equal(await code(put(Buffer.alloc(0))), "EVIDENCE_INVALID");
  assert.equal(await code(put(jpegOf(4000, 3000))), "EVIDENCE_INVALID", "over 1200 px");
  assert.equal(writer.writes, 0);
});

test("upload: writes once to the server-derived path with the server SHA-256; same photo again returns the same result", async () => {
  const { writer, put } = uploadSetup();
  const first = await put();
  assert.deepEqual(first, { contractVersion: 1, slot: "1", generation: "101", sha256: okSha, size: okJpeg.length, replayed: false });
  assert.deepEqual([...writer.objects.keys()], [evidencePath()]);
  assert.equal(JSON.stringify(first).includes("incident_evidence"), false, "no paths or URLs in the answer");
  const again = await put();
  assert.equal(again.replayed, true); assert.equal(again.generation, "101");
  assert.equal(writer.writes, 1, "a lost-response retry never writes again");
  assert.equal(await code(put(jpegOf(40, 20))), "EVIDENCE_SLOT_TAKEN", "a different photo never overwrites the slot");
  assert.equal(writer.objects.get(evidencePath())?.sha256, okSha);
});

test("upload: a concurrent write of the same slot resolves by hash (same = result, different = 409)", async () => {
  const same = uploadSetup(undefined, { generation: "900", size: okJpeg.length, sha256: okSha });
  assert.equal((await same.put()).generation, "900");
  const other = uploadSetup(undefined, { generation: "901", size: 10, sha256: "f".repeat(64) });
  assert.equal(await code(other.put()), "EVIDENCE_SLOT_TAKEN");
});

test("upload: access lost DURING the write answers an error; the object stays private and unlinked (orphan)", async () => {
  const { writer, put } = uploadSetup(d => d.data.set(PERMIT_PATH, { ...d.data.get(PERMIT_PATH), status: "CONSUMED" }));
  assert.equal(await code(put()), "UPLOAD_PERMIT_EXPIRED");
  assert.equal(writer.objects.size, 1, "Firestore and Storage are not atomic: the orphan is left for the dry-run script");
  const revoked = uploadSetup(d => d.data.set(`food_orders/${ORDER}`, { ...d.data.get(`food_orders/${ORDER}`), buyerUid: "new-owner" }));
  assert.equal(await code(revoked.put()), "ORDER_NOT_FOUND");
});

test("upload: no writer configured means disabled", async () => {
  const { db } = setup();
  const service = new OrderIncidentService(db as unknown as Firestore, {} as Auth, { async verify() { return null; } }, () => NOW,
    null, EVIDENCE_ENABLED_CONFIG);
  assert.equal(await code(service.uploadEvidence(buyer(), null, ORDER, PERMIT, "1", "image/jpeg", okJpeg)), "EVIDENCE_DISABLED");
});

// ---- F3: DISABLED (default) | ALLOWLIST | ENABLED ----
test("F3 config parsing is fail-closed", () => {
  for (const mode of [undefined, "", "enabled", "allowlist", "ON", "TRUE", " ENABLED"])
    assert.equal(parseIncidentEvidenceConfig(mode, "lab-buyer").mode, "DISABLED", String(mode));
  assert.equal(parseIncidentEvidenceConfig("ENABLED", undefined).mode, "ENABLED");
  assert.equal(parseIncidentEvidenceConfig("ALLOWLIST", undefined).mode, "DISABLED", "empty list");
  assert.equal(parseIncidentEvidenceConfig("ALLOWLIST", " , ").mode, "DISABLED");
  assert.equal(parseIncidentEvidenceConfig("ALLOWLIST", "ok-uid,bad/uid").mode, "DISABLED", "one invalid uid disables all");
  assert.equal(parseIncidentEvidenceConfig("ALLOWLIST", Array.from({ length: 21 }, (_, i) => `u${i}`).join(",")).mode, "DISABLED");
  const parsed = parseIncidentEvidenceConfig("ALLOWLIST", " lab-buyer , lab-store ");
  assert.equal(parsed.mode, "ALLOWLIST"); assert.deepEqual([...parsed.allowlist], ["lab-buyer", "lab-store"]);
});

const ALLOW_BUYER = parseIncidentEvidenceConfig("ALLOWLIST", BUYER);
const ALLOW_OTHER = parseIncidentEvidenceConfig("ALLOWLIST", "someone-else");
const markSynthetic = (db: FakeDb, value: Record<string, unknown> = { labScenario: true }) =>
  db.data.set("business_requests/b1", { status: "APPROVED", ...value });
const NEW_PERMIT = "33333333-2222-4333-8444-555555555555";

test("F3 DISABLED (default config): permit, upload and report WITH photos refused; report without photos works", async () => {
  const { db, calls, service } = setup(undefined, parseIncidentEvidenceConfig(undefined, undefined));
  markSynthetic(db);
  assert.equal(await code(service.createPermit(buyer(), null, ORDER, NEW_PERMIT)), "EVIDENCE_DISABLED");
  assert.equal(await code(service.report(buyer(), null, ORDER, request())), "EVIDENCE_DISABLED");
  assert.equal((await service.list(buyer(), null, ORDER)).evidenceEnabled, false);
  const up = uploadSetup(undefined, undefined, parseIncidentEvidenceConfig(undefined, undefined));
  assert.equal(await code(up.put()), "EVIDENCE_DISABLED"); assert.equal(up.writer.writes, 0);
  assert.equal((await service.report(buyer(), null, ORDER, request({ evidencePermitId: null, evidenceSlots: [] }))).replayed, false);
  assert.deepEqual(calls, []);
});

test("F3 ALLOWLIST: a uid NOT listed is refused at every endpoint, even on a synthetic business", async () => {
  const { db, calls, service } = setup(undefined, ALLOW_OTHER);
  markSynthetic(db);
  assert.equal(await code(service.createPermit(buyer(), null, ORDER, NEW_PERMIT)), "EVIDENCE_DISABLED");
  assert.equal(db.data.has(`incident_upload_permits/${NEW_PERMIT}`), false);
  assert.equal(await code(service.createPermit(buyer(), null, ORDER, PERMIT)), "EVIDENCE_DISABLED", "nor a retry of an existing permit");
  assert.equal(await code(service.report(buyer(), null, ORDER, request())), "EVIDENCE_DISABLED");
  assert.equal(await code(service.report(buyer(), null, ORDER, request({ evidenceSlots: [] }))), "EVIDENCE_DISABLED", "permit alone");
  assert.equal((await service.list(buyer(), null, ORDER)).evidenceEnabled, false);
  const up = uploadSetup(d => markSynthetic(d), undefined, ALLOW_OTHER);
  markSynthetic(up.db);
  assert.equal(await code(up.put()), "EVIDENCE_DISABLED"); assert.equal(up.writer.writes, 0);
  assert.deepEqual(calls, [], "Storage never touched");
  assert.equal((await service.report(buyer(), null, ORDER, request({ evidencePermitId: null, evidenceSlots: [] }))).replayed, false,
    "a report without photos keeps working");
});

test("F3 ALLOWLIST: a listed uid works only on a synthetic business (existing Admin-only markers)", async () => {
  const { db, service } = setup(undefined, ALLOW_BUYER);
  assert.equal(await code(service.createPermit(buyer(), null, ORDER, NEW_PERMIT)), "EVIDENCE_DISABLED", "no marker = real business");
  assert.equal((await service.list(buyer(), null, ORDER)).evidenceEnabled, false);
  markSynthetic(db, { labScenario: "true" });
  assert.equal(await code(service.createPermit(buyer(), null, ORDER, NEW_PERMIT)), "EVIDENCE_DISABLED", "exact boolean only");
  markSynthetic(db, { seedNamespace: "other" });
  assert.equal(await code(service.createPermit(buyer(), null, ORDER, NEW_PERMIT)), "EVIDENCE_DISABLED");
  markSynthetic(db, { seedNamespace: "marketplace-demo" });
  assert.equal((await service.list(buyer(), null, ORDER)).evidenceEnabled, true);
  markSynthetic(db);
  assert.equal((await service.createPermit(buyer(), null, ORDER, NEW_PERMIT)).status, "ACTIVE");
  assert.equal((await service.report(buyer(), null, ORDER, request())).replayed, false);
  const up = uploadSetup(undefined, undefined, ALLOW_BUYER);
  markSynthetic(up.db);
  assert.equal((await up.put()).replayed, false);
});

test("F3 ALLOWLIST keeps every other authorization: a listed uid on someone else's order is still ORDER_NOT_FOUND", async () => {
  const { db, service } = setup(undefined, parseIncidentEvidenceConfig("ALLOWLIST", `${BUYER},intruder`));
  markSynthetic(db);
  assert.equal(await code(service.createPermit(buyer("intruder"), null, ORDER, NEW_PERMIT)), "ORDER_NOT_FOUND");
  assert.equal(await code(service.report(buyer("intruder"), null, ORDER, request())), "ORDER_NOT_FOUND");
  db.data.set(PERMIT_PATH, { ...db.data.get(PERMIT_PATH), expiresAt: Timestamp.fromMillis(NOW - 1) });
  assert.equal(await code(service.report(buyer(), null, ORDER, request())), "UPLOAD_PERMIT_EXPIRED");
});

test("F3 disabling DURING an upload (marker removed) is honored by the post-write revalidation", async () => {
  const up = uploadSetup(d => d.data.delete("business_requests/b1"), undefined, ALLOW_BUYER);
  markSynthetic(up.db);
  assert.equal(await code(up.put()), "EVIDENCE_DISABLED");
  assert.equal(up.writer.objects.size, 1, "private orphan left for the dry-run script");
});

test("F3 ENABLED: any authorized actor, no synthetic marker required", async () => {
  const { service } = setup(undefined, parseIncidentEvidenceConfig("ENABLED", undefined));
  assert.equal((await service.list(buyer(), null, ORDER)).evidenceEnabled, true);
  assert.equal((await service.createPermit(buyer(), null, ORDER, NEW_PERMIT)).status, "ACTIVE");
});

test("permit projection exposes no Storage path or uid", () => {
  const projected = projectPermit(PERMIT, { uid: BUYER, orderId: ORDER, status: "ACTIVE", expiresAt: Timestamp.fromMillis(NOW) });
  assert.equal(JSON.stringify(projected).includes(BUYER), false);
  assert.equal("pathPrefix" in projected, false);
});
