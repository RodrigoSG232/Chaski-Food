import { test } from "node:test";
import assert from "node:assert/strict";
import path from "node:path";
import { CLOSED_REASON_FEATURE_DISABLED } from "../src/orders/deliveryChatPolicy";

// eslint-disable-next-line @typescript-eslint/no-var-requires
const script = require(path.join(__dirname, "..", "..", "test", "maintenance", "closeDeliveryChats.cjs"));
const emu = { FIRESTORE_EMULATOR_HOST: "127.0.0.1:8089" };
const args = (...a: string[]) => script.parseArgs(a);

test("F7 script writes the same closedReason as the backend policy", () => {
  assert.equal(script.REASON, CLOSED_REASON_FEATURE_DISABLED);
  const at = { t: 1 };
  assert.deepEqual(script.closurePatch(at), { status: "CLOSED", closedReason: "FEATURE_DISABLED", closedAt: at, updatedAt: at });
});

test("F7 script is dry-run by default and needs the literal project plus flag confirmation to close", () => {
  assert.deepEqual(script.resolveTarget(args(), emu), { projectId: "demo-chaski-hu15", mode: "EMULATOR", close: false });
  assert.match(script.resolveTarget(args("--confirm-close=demo-chaski-hu15"), emu).error, /flag-disabled-confirmed/);
  assert.match(script.resolveTarget(args("--flag-disabled-confirmed", "--confirm-close=otro"), emu).error, /exactamente/);
  assert.equal(script.resolveTarget(args("--flag-disabled-confirmed", "--confirm-close=demo-chaski-hu15"), emu).close, true);
  assert.match(script.resolveTarget(args("--apply"), emu).error, /desconocidos/);
});

test("F7 script refuses ambiguous targets before connecting", () => {
  assert.match(script.resolveTarget(args(), {}).error, /FIRESTORE_EMULATOR_HOST/);
  assert.match(script.resolveTarget(args(), { ...emu, GCLOUD_PROJECT: "chaski-food-9adba" }).error, /solo se admite/);
  assert.match(script.resolveTarget(args("--project=chaski-food-9adba"), emu).error, /--production/);
  assert.match(script.resolveTarget(args("--production", "--project=otro"), {}).error, /literal/);
  assert.match(script.resolveTarget(args("--production", "--project=chaski-food-9adba"), emu).error, /emulador/);
  assert.deepEqual(script.resolveTarget(args("--production", "--project=chaski-food-9adba"), {}),
    { projectId: "chaski-food-9adba", mode: "PRODUCTION", close: false });
  assert.match(script.resolveTarget(args("--production", "--project=chaski-food-9adba", "--flag-disabled-confirmed",
    "--confirm-close=demo-chaski-hu15"), {}).error, /exactamente chaski-food-9adba/);
});
