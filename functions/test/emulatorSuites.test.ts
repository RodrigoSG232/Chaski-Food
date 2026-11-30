import { test } from "node:test";
import assert from "node:assert/strict";
import { readdirSync } from "node:fs";
import { join } from "node:path";

// lib/test/emulatorSuites.test.js -> functions/test (sources, so a new file is never missed).
const root = join(__dirname, "..", "..");
// eslint-disable-next-line @typescript-eslint/no-var-requires
const { SUITES } = require(join(root, "test", "emulatorSuites.cjs")) as { SUITES: Record<string, string[]> };

test("every *.emulator.ts belongs to exactly one emulator suite", () => {
  const sources = readdirSync(join(root, "test")).filter(f => f.endsWith(".emulator.ts")).map(f => f.replace(".emulator.ts", "")).sort();
  const classified = Object.values(SUITES).flat();
  assert.deepEqual([...classified].sort(), sources, "unclassified or missing emulator files");
  assert.equal(new Set(classified).size, classified.length, "a file is in more than one suite");
  assert.deepEqual(SUITES.notifier, ["orderHttp"], "the real notifier integration must keep its own suite");
});
