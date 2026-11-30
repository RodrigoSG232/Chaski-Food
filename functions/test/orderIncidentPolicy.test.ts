import { test } from "node:test";
import assert from "node:assert/strict";
import { Timestamp } from "firebase-admin/firestore";
import { allowedIncidentTypes, incidentWindowOpen, INCIDENT_WINDOW_MILLIS, nextIncidentStatus, parseAdminIncidentCommand,
  parseIncidentRequest, projectIncident } from "../src/orders/orderIncidentPolicy";
import { OrderHttpError } from "../src/orders/orderRequest";
import { inspectJpeg, permitQuotaError, permitUsable } from "../src/orders/incidentUploadPolicy";

const op = "3f1c2b9a-4d5e-4f60-8a7b-0c1d2e3f4a5b";
const code = (fn: () => unknown) => { try { fn(); return "OK"; } catch (e) { return (e as OrderHttpError).code; } };

test("HU26 types depend on actor and real order state: an undelivered order never reports received products", () => {
  assert.deepEqual(allowedIncidentTypes({ status: "IN_DELIVERY" }, "BUYER"), ["DELIVERY_PROBLEM", "OTHER"]);
  assert.ok(allowedIncidentTypes({ status: "COMPLETED", riderIntegration: { deliveryOutcome: "SUCCESS" } }, "BUYER").includes("MISSING_ITEMS"));
  for (const order of [{ status: "COMPLETED", riderIntegration: { deliveryOutcome: "UNSUCCESSFUL" } }, { status: "CANCELLED" },
    { status: "REJECTED" }, { status: "PREPARING" }])
    for (const type of ["MISSING_ITEMS", "WRONG_ORDER", "DAMAGED_ORDER"] as const)
      assert.equal(allowedIncidentTypes(order, "BUYER").includes(type), false, `${order.status} ${type}`);
  assert.equal(allowedIncidentTypes({ status: "PENDING_CONFIRMATION" }, "STORE").length, 0);
  assert.ok(allowedIncidentTypes({ status: "READY_FOR_PICKUP" }, "STORE").includes("PICKUP_PROBLEM"));
  assert.equal(allowedIncidentTypes({ status: "COMPLETED", riderIntegration: { deliveryOutcome: "SUCCESS" } }, "STORE")
    .includes("MISSING_ITEMS"), false);
  assert.deepEqual(allowedIncidentTypes({ status: "COMPLETED", riderIntegration: { deliveryOutcome: "UNSUCCESSFUL" } }, "SYSTEM"),
    ["DELIVERY_FAILED"]);
});

test("the window stays open while active and closes seven days after the terminal status", () => {
  const at = 1_800_000_000_000;
  assert.equal(incidentWindowOpen({ status: "IN_DELIVERY" }, at), true);
  const done = { status: "COMPLETED", completedAt: Timestamp.fromMillis(at) };
  assert.equal(incidentWindowOpen(done, at + INCIDENT_WINDOW_MILLIS), true);
  assert.equal(incidentWindowOpen(done, at + INCIDENT_WINDOW_MILLIS + 1), false);
  assert.equal(incidentWindowOpen({ status: "CANCELLED" }, at), false); // no terminal time: closed, never guessed
});

test("requests: description 10-500, up to three distinct evidence slots, DELIVERY_FAILED reserved to the system", () => {
  assert.deepEqual(parseIncidentRequest({ operationId: op, type: "OTHER", description: "  Faltó una bebida  ", evidence: { permitId: "3f1c2b9a-4d5e-4f60-8a7b-0c1d2e3f4a5c", slots: ["2", "1"] } }),
    { operationId: op, type: "OTHER", description: "Faltó una bebida", evidencePermitId: "3f1c2b9a-4d5e-4f60-8a7b-0c1d2e3f4a5c", evidenceSlots: ["1", "2"] });
  for (const body of [{ operationId: op, type: "OTHER", description: "corto" },
    { operationId: op, type: "DELIVERY_FAILED", description: "Descripción válida" },
    { operationId: op, type: "OTHER", description: "Descripción válida", evidence: { permitId: "3f1c2b9a-4d5e-4f60-8a7b-0c1d2e3f4a5c", slots: ["1", "1"] } },
    { operationId: op, type: "OTHER", description: "Descripción válida", evidence: { permitId: "3f1c2b9a-4d5e-4f60-8a7b-0c1d2e3f4a5c", slots: ["1", "2", "3", "4"] } },
    { operationId: op, type: "OTHER", description: "Descripción válida", evidence: { permitId: "3f1c2b9a-4d5e-4f60-8a7b-0c1d2e3f4a5c", slots: ["../x"] } },
    { operationId: op, type: "OTHER", description: "Descripción válida", orderId: "x" }])
    assert.equal(code(() => parseIncidentRequest(body)), "INVALID_REQUEST", JSON.stringify(body));
});

test("upload permits: quota and usability are computed with the server clock", () => {
  const now = 1_000_000, active = { status: "ACTIVE", expiresAt: Timestamp.fromMillis(now + 1) };
  assert.equal(permitUsable(active, now), true);
  assert.equal(permitUsable({ ...active, expiresAt: Timestamp.fromMillis(now) }, now), false);
  assert.equal(permitUsable({ ...active, status: "CONSUMED" }, now), false);
  assert.equal(permitQuotaError([active], now), null);
  assert.equal(permitQuotaError([active, active], now), "UPLOAD_PERMIT_LIMIT");
  assert.equal(permitQuotaError(Array(6).fill({ status: "CONSUMED" }), now), "UPLOAD_PERMIT_LIMIT");
});

test("JPEG structure: SOI, frame header with sane dimensions and EOI; renamed or truncated files are rejected", () => {
  const sof = [0xff, 0xc0, 0x00, 0x11, 0x08, 0x00, 0x10, 0x00, 0x20, 0x03, 1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1];
  const valid = Uint8Array.from([0xff, 0xd8, ...sof, 0xff, 0xda, 0x00, 0x02, 0x00, 0xff, 0xd9]);
  assert.deepEqual(inspectJpeg(valid), { width: 32, height: 16 });
  assert.equal(inspectJpeg(valid.slice(0, valid.length - 2)), null, "truncated (no EOI)");
  assert.equal(inspectJpeg(Uint8Array.from([0xff, 0xd8, 0xff, 0xd9])), null, "no frame header");
  assert.equal(inspectJpeg(Buffer.from("not a jpeg at all")), null);
  const zero = Uint8Array.from(valid); zero[7] = 0; zero[8] = 0;
  assert.equal(inspectJpeg(zero), null, "zero height");
});

test("admin transitions never reopen a closed incident and require a note", () => {
  assert.equal(nextIncidentStatus("OPEN", "START_REVIEW"), "IN_REVIEW");
  assert.equal(nextIncidentStatus("IN_REVIEW", "RESOLVE"), "RESOLVED");
  assert.equal(nextIncidentStatus("OPEN", "DISMISS"), "DISMISSED");
  assert.equal(nextIncidentStatus("RESOLVED", "START_REVIEW"), null);
  assert.equal(nextIncidentStatus("DISMISSED", "RESOLVE"), null);
  assert.equal(code(() => parseAdminIncidentCommand({ operationId: op, action: "RESOLVE", note: "ok" })), "INVALID_REQUEST");
});

test("the reporter projection never exposes reporter uid, evidence paths or admin identity", () => {
  const view = JSON.stringify(projectIncident("i1", { orderId: "o", type: "OTHER", status: "OPEN", description: "x",
    reporterRole: "BUYER", reporterUid: "uid-secret", evidence: [{ path: "incident_evidence/uid-secret/o/1" }] }));
  assert.equal(view.includes("uid-secret"), false);
});
