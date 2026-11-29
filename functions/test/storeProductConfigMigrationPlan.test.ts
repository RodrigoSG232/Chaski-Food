import { test } from "node:test";
import assert from "node:assert/strict";
import path from "node:path";
import { Timestamp } from "firebase-admin/firestore";

// N1 opción B: decisiones puras de la migración (sin emulador ni red).
// eslint-disable-next-line @typescript-eslint/no-var-requires
const migration = require(path.join(__dirname, "..", "..", "test", "maintenance", "migrateStoreProductConfigEditors.cjs"));
const t = (ms: number) => Timestamp.fromMillis(ms);

test("preserva el editor solo con updatedBy textual no vacío y updatedAt Timestamp", () => {
  assert.equal(migration.planFor({ updatedBy: "u", updatedAt: t(10) }, null).reason, "CREATE");
  for (const data of [{ updatedBy: "", updatedAt: t(10) }, { updatedBy: "  ", updatedAt: t(10) }, { updatedBy: 7, updatedAt: t(10) },
    { updatedBy: "u", updatedAt: 10 }, { updatedBy: "u" }]) {
    assert.deepEqual(migration.planFor(data, null), { writePrivate: false, reason: "INVALID_EDITOR" });
  }
});

test("no sobrescribe un registro privado igual, más reciente o no comparable", () => {
  const pub = { updatedBy: "u", updatedAt: t(10) };
  assert.equal(migration.planFor(pub, { updatedAt: t(9) }).reason, "OVERWRITE_OLDER");
  assert.equal(migration.planFor(pub, { updatedAt: t(10) }).writePrivate, false);
  assert.equal(migration.planFor(pub, { updatedAt: t(11) }).writePrivate, false);
  assert.equal(migration.planFor(pub, { lastEditorUid: "x" }).writePrivate, false);
});

test("--apply exige respaldo .backup.json y dry-run es el modo por defecto", () => {
  const env = { FIRESTORE_EMULATOR_HOST: "127.0.0.1:8089" };
  assert.match(migration.resolveTarget({ apply: true, realProject: "", backupPath: "respaldo.json" }, env).error, /backup/);
  assert.equal(migration.resolveTarget({ apply: true, realProject: "", backupPath: "x.backup.json" }, env).projectId, "demo-chaski-hu15");
  const args = migration.parseArgs([]);
  assert.equal(args.apply, false); assert.match(args.backupPath, /\.backup\.json$/);
});
