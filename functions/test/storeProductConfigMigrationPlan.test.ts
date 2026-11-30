import { test } from "node:test";
import assert from "node:assert/strict";
import path from "node:path";
import { Timestamp } from "firebase-admin/firestore";

// N1 opción B: decisiones puras de la migración (sin emulador ni red).
// eslint-disable-next-line @typescript-eslint/no-var-requires
const migration = require(path.join(__dirname, "..", "..", "test", "maintenance", "migrateStoreProductConfigEditors.cjs"));
const t = (ms: number) => Timestamp.fromMillis(ms);
const scope = { storeId: "s", businessId: "b" };

test("preserva el editor solo con updatedBy textual no vacío y updatedAt Timestamp", () => {
  assert.equal(migration.planFor({ ...scope, updatedBy: "u", updatedAt: t(10) }, null).reason, "CREATE");
  for (const data of [{ updatedBy: "", updatedAt: t(10) }, { updatedBy: "  ", updatedAt: t(10) }, { updatedBy: 7, updatedAt: t(10) },
    { updatedBy: "u", updatedAt: 10 }, { updatedBy: "u" }]) {
    assert.deepEqual(migration.planFor({ ...scope, ...data }, null), { writePrivate: false, reason: "INVALID_EDITOR" });
  }
});

test("no sobrescribe un registro privado igual, más reciente o no comparable", () => {
  const pub = { ...scope, updatedBy: "u", updatedAt: t(10) };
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

test("producción: proyecto literal, sin emulador, confirmación, manifiesto y límite obligatorios", () => {
  const P = migration.PRODUCTION_PROJECT;
  const r = (argv: string[], env: object = {}) => migration.resolveTarget(migration.parseArgs(argv), env);
  const base = ["--production", `--project=${P}`, "--limit=5", "--manifest=t.migration-manifest.json"];
  assert.equal(r(base).action, "PLAN", "dry-run por defecto");
  assert.equal(r(base).projectId, P);
  assert.match(r(["--production", "--project=otro-proyecto", "--limit=5", "--manifest=t.migration-manifest.json"]).error, /solo admite/);
  assert.match(r(["--production", "--limit=5", "--manifest=t.migration-manifest.json"]).error, /solo admite/);
  assert.match(r(base, { FIRESTORE_EMULATOR_HOST: "127.0.0.1:8089" }).error, /emulador/);
  assert.match(r(base, { FIREBASE_AUTH_EMULATOR_HOST: "x" }).error, /emulador/);
  assert.match(r(base, { GCLOUD_PROJECT: "demo-chaski-hu15" }).error, /GCLOUD_PROJECT/);
  assert.match(r(["--production", `--project=${P}`, "--manifest=t.migration-manifest.json"]).error, /--limit es obligatorio/);
  assert.match(r(["--production", `--project=${P}`, "--limit=26", "--manifest=t.migration-manifest.json"]).error, /--limit/);
  assert.match(r(["--production", `--project=${P}`, "--limit=5"]).error, /--manifest/);
  assert.match(r([...base, "--apply"]).error, /--confirm-write/);
  assert.match(r([...base, "--backup=x.backup.json"]).error, /falta --confirm-write/);
  assert.match(r([...base, "--confirm-write=otro"]).error, /exactamente/);
  assert.match(r([...base, `--confirm-write=${P}`]).error, /--backup/);
  assert.equal(r([...base, `--confirm-write=${P}`, "--backup=x.backup.json"]).action, "APPLY_MANIFEST");
  assert.match(r(["--production", `--project=${P}`, "--limit=5", "--recover", "--backup=x.backup.json"]).error, /--confirm-write/);
  assert.equal(r(["--production", `--project=${P}`, "--limit=5", "--recover", "--backup=x.backup.json", `--confirm-write=${P}`]).action, "RECOVER");
  assert.match(r(["--confirm-write=x"], { FIRESTORE_EMULATOR_HOST: "h" }).error, /solo se admiten con --production/);
  assert.match(r(["--read-real-project=x", "--manifest=t.migration-manifest.json"]).error, /--production/);
});

test("sin storeId/businessId textual no vacío: INVALID_SCOPE, no se migra ni se escribe privado", () => {
  for (const bad of [{ storeId: "", businessId: "b" }, { storeId: "s", businessId: "  " }, { storeId: 7, businessId: "b" }, { businessId: "b" }]) {
    assert.deepEqual(migration.planFor({ ...bad, updatedBy: "u", updatedAt: t(10) }, null), { writePrivate: false, migrate: false, reason: "INVALID_SCOPE" });
  }
});
