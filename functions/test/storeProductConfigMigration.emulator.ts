import { after, test } from "node:test";
import assert from "node:assert/strict";
import path from "node:path";
import os from "node:os";
import fs from "node:fs";
import { initializeApp, deleteApp } from "firebase-admin/app";
import { getFirestore, Timestamp } from "firebase-admin/firestore";

// N1: migración de updatedBy al destino privado, SOLO contra el emulador con datos sintéticos.
process.env.FIRESTORE_EMULATOR_HOST = "127.0.0.1:8089";
// eslint-disable-next-line @typescript-eslint/no-var-requires
const migration = require(path.join(__dirname, "..", "..", "test", "maintenance", "migrateStoreProductConfigEditors.cjs"));
const project = "demo-chaski-hu15"; const prefix = `n1-migration-${Date.now()}`;
const app = initializeApp({ projectId: project }, "n1-migration-tests");
const db = getFirestore(app);
after(async () => { await db.terminate(); await deleteApp(app); });

const updatedAt = Timestamp.fromMillis(1_700_000_000_000);
const config = (store: string, product: string, extra: object = {}) => ({ businessId: `${prefix}-b`, storeId: store, productId: product,
  price: 12, availability: "AVAILABLE", showInPromotions: true, updatedAt, ...extra });
// Aísla la prueba de otros documentos del emulador: la paginación arranca justo antes del prefijo propio.
let backups = 0;
const backupPath = () => path.join(os.tmpdir(), `${prefix}-${++backups}.backup.json`);
const args = (apply: boolean, limit = Infinity) => ({ apply, realProject: "", startAfter: `${prefix}`, limit, idPrefix: prefix, backupPath: backupPath() });
const mine = (paths: string[]) => paths.filter(p => p.includes(prefix));

test("rechaza aplicar contra un proyecto real o sin emulador", () => {
  assert.match(migration.resolveTarget({ apply: true, realProject: "real-project" }, {}).error, /no está permitido/);
  assert.match(migration.resolveTarget({ apply: false, realProject: "" }, {}).error, /FIRESTORE_EMULATOR_HOST/);
  assert.match(migration.resolveTarget({ apply: false, realProject: "" }, { FIRESTORE_EMULATOR_HOST: "x", GCLOUD_PROJECT: "otro" }).error, /demo-chaski-hu15/);
  assert.equal(migration.parseArgs(["--limit=0"]).limit, Infinity);
  assert.equal(migration.parseArgs([]).apply, false, "dry-run por defecto");
});

test("dry-run no escribe; apply retira updatedBy, conserva el resto y updatedAt, preserva el editor y es reanudable", async () => {
  const legacy = `${prefix}-s1_p1`, clean = `${prefix}-s1_p2`, preexisting = `${prefix}-s1_p3`;
  await db.doc(`store_product_configs/${legacy}`).set(config(`${prefix}-s1`, "p1", { updatedBy: "editor-ficticio" }));
  await db.doc(`store_product_configs/${clean}`).set(config(`${prefix}-s1`, "p2"));
  await db.doc(`store_product_configs/${preexisting}`).set(config(`${prefix}-s1`, "p3", { updatedBy: "editor-antiguo" }));
  await db.doc(`store_product_config_editors/${preexisting}`).set({ configId: preexisting, lastEditorUid: "editor-reciente" });
  // Registros privados con fecha: uno anterior (se sobrescribe) y uno más reciente (se conserva); y un updatedAt inválido.
  const older = `${prefix}-s1_p4`, newer = `${prefix}-s1_p5`, noStamp = `${prefix}-s1_p6`;
  await db.doc(`store_product_configs/${older}`).set(config(`${prefix}-s1`, "p4", { updatedBy: "editor-nuevo" }));
  await db.doc(`store_product_config_editors/${older}`).set({ configId: older, storeId: `${prefix}-s1`, businessId: `${prefix}-b`,
    lastEditorUid: "editor-viejo", updatedAt: Timestamp.fromMillis(1_600_000_000_000) });
  await db.doc(`store_product_configs/${newer}`).set(config(`${prefix}-s1`, "p5", { updatedBy: "editor-legado" }));
  await db.doc(`store_product_config_editors/${newer}`).set({ configId: newer, storeId: `${prefix}-s1`, businessId: `${prefix}-b`,
    lastEditorUid: "editor-app", updatedAt: Timestamp.fromMillis(1_800_000_000_000) });
  await db.doc(`store_product_configs/${noStamp}`).set(config(`${prefix}-s1`, "p6", { updatedBy: "editor-x", updatedAt: "texto" }));

  const dry = await migration.migrate(db, args(false));
  assert.deepEqual(mine(dry.planned.map((p: any) => p.path)).sort(),
    [legacy, preexisting, older, newer, noStamp].map(id => `store_product_configs/${id}`).sort());
  assert.equal((await db.doc(`store_product_configs/${legacy}`).get()).get("updatedBy"), "editor-ficticio", "dry-run no escribe");
  assert.equal((await db.doc(`store_product_config_editors/${legacy}`).get()).exists, false);

  const before = (await db.doc(`store_product_configs/${legacy}`).get()).data()!;
  // Si el respaldo falla, no se escribe nada.
  await assert.rejects(migration.migrate(db, args(true), { writer: () => { throw new Error("disco lleno"); } }), /disco lleno/);
  assert.equal((await db.doc(`store_product_configs/${legacy}`).get()).get("updatedBy"), "editor-ficticio", "sin respaldo no escribe");
  const applyArgs = args(true);
  const applied = await migration.migrate(db, applyArgs);
  assert.equal(applied.errors, 0); assert.equal(applied.conflicts, 0);
  const backup = JSON.parse(fs.readFileSync(applyArgs.backupPath, "utf8")); fs.rmSync(applyArgs.backupPath);
  assert.equal(backup.entries.find((e: any) => e.configId === legacy).publicData.updatedBy, "editor-ficticio", "respaldo previo completo");
  const afterDoc = (await db.doc(`store_product_configs/${legacy}`).get()).data()!;
  const { updatedBy: _removed, ...rest } = before;
  assert.deepEqual(afterDoc, rest, "solo desaparece updatedBy; updatedAt y demás campos intactos");
  const editor = (await db.doc(`store_product_config_editors/${legacy}`).get()).data()!;
  assert.equal(editor.lastEditorUid, "editor-ficticio"); assert.equal(editor.storeId, `${prefix}-s1`);
  assert.ok(editor.updatedAt.isEqual(updatedAt), "updatedAt privado = fecha comercial de esa edición");
  assert.deepEqual(Object.keys(editor).sort(), ["businessId", "configId", "lastEditorUid", "storeId", "updatedAt"]);
  assert.equal((await db.doc(`store_product_config_editors/${older}`).get()).get("lastEditorUid"), "editor-nuevo", "sobrescribe el anterior");
  assert.equal((await db.doc(`store_product_config_editors/${newer}`).get()).get("lastEditorUid"), "editor-app", "no pisa el más reciente");
  assert.equal((await db.doc(`store_product_config_editors/${noStamp}`).get()).exists, false, "sin updatedAt Timestamp no se preserva");
  for (const id of [older, newer, noStamp]) assert.equal((await db.doc(`store_product_configs/${id}`).get()).get("updatedBy"), undefined);
  assert.equal((await db.doc(`store_product_config_editors/${preexisting}`).get()).get("lastEditorUid"), "editor-reciente", "no pisa el destino existente");
  assert.equal((await db.doc(`store_product_configs/${preexisting}`).get()).get("updatedBy"), undefined);

  const again = await migration.migrate(db, args(true));
  assert.deepEqual(mine(again.planned.map((p: any) => p.path)), [], "reanudar es idempotente");
});

test("precondición de concurrencia: si el público cambia tras la lectura, no se escribe nada y se reporta conflicto", async () => {
  const id = `${prefix}-s2_p1`;
  await db.doc(`store_product_configs/${id}`).set(config(`${prefix}-s2`, "p1", { updatedBy: "editor-ficticio" }));
  const realBatch = db.batch.bind(db);
  // Simula una escritura concurrente justo antes del commit del lote.
  (db as any).batch = () => { const batch = realBatch(); const commit = batch.commit.bind(batch);
    batch.commit = async () => { await db.doc(`store_product_configs/${id}`).update({ price: 15 }); return commit(); }; return batch; };
  try {
    const report = await migration.migrate(db, { ...args(true), startAfter: `${prefix}-s2` });
    fs.rmSync(report.backupPath, { force: true });
    assert.deepEqual(report.conflictPaths, [`store_product_configs/${id}`]);
  } finally { (db as any).batch = realBatch; }
  assert.equal((await db.doc(`store_product_configs/${id}`).get()).get("updatedBy"), "editor-ficticio");
  assert.equal((await db.doc(`store_product_config_editors/${id}`).get()).exists, false, "atómico: sin destino privado a medias");
  const retry = await migration.migrate(db, { ...args(true), startAfter: `${prefix}-s2` });
  fs.rmSync(retry.backupPath, { force: true });
  assert.equal(retry.migrated, 1);
});

// ---------------------------------------------------------------- modalidad PRODUCCIÓN (mismo código vía run(), proyecto demo)
const tmp = fs.mkdtempSync(path.join(os.tmpdir(), `${prefix}-prod-`));
after(() => fs.rmSync(tmp, { recursive: true, force: true }));
let files = 0;
const file = (ext: string) => path.join(tmp, `f${++files}.${ext}`);
const pub = (id: string) => db.doc(`store_product_configs/${id}`);
const priv = (id: string) => db.doc(`store_product_config_editors/${id}`);
const readText = (p: string) => fs.readFileSync(p, "utf8");
const seed = async (group: string, n: number, extra: (i: number) => object = () => ({})) => {
  const ids = Array.from({ length: n }, (_, i) => `${prefix}-${group}_p${String(i).padStart(2, "0")}`);
  for (const [i, id] of ids.entries()) await pub(id).set(config(`${prefix}-${group}`, `p${i}`, { updatedBy: `editor-sintetico-${group}-${i}`, ...extra(i) }));
  return ids;
};
const plan = async (group: string, limit: number) => {
  const manifestPath = file("migration-manifest.json");
  const report = await migration.run({ action: "PLAN", projectId: project, limit, startAfter: `${prefix}-${group}`, idPrefix: `${prefix}-${group}`, manifestPath }, db);
  return { manifestPath, report };
};
const apply = (manifestPath: string, limit: number, deps: object = {}, extra: object = {}) =>
  migration.run({ action: "APPLY_MANIFEST", projectId: project, limit, manifestPath, backupPath: file("backup.json"), ...extra }, db, deps);

test("PROD dry-run: no escribe y produce un manifiesto sin UID en claro", async () => {
  const ids = await seed("m1", 3);
  const { manifestPath, report } = await plan("m1", 25);
  assert.equal(report.dryRun, true); assert.equal(report.candidates, 3);
  for (const id of ids) { assert.match((await pub(id).get()).get("updatedBy"), /editor-sintetico/); assert.equal((await priv(id).get()).exists, false); }
  const text = readText(manifestPath);
  assert.doesNotMatch(text, /editor-sintetico/, "sin UID en claro");
  const manifest = JSON.parse(text);
  assert.deepEqual(manifest.entries.map((e: any) => e.configId), ids);
  assert.ok(manifest.entries.every((e: any) => e.updateTime.seconds > 0 && /^[0-9a-f]{64}$/.test(e.contentHash) && /^[0-9a-f]{64}$/.test(e.updatedByHash)));
});

test("PROD escritura con manifiesto: tanda de 5, reanudación, idempotencia, updatedAt intacto y privado más reciente conservado", async () => {
  const ids = await seed("m2", 8);
  await priv(ids[6]).set({ configId: ids[6], storeId: `${prefix}-m2`, businessId: `${prefix}-b`, lastEditorUid: "editor-app",
    updatedAt: Timestamp.fromMillis(1_800_000_000_000) });
  const before = new Map<string, any>();
  for (const id of ids) before.set(id, (await pub(id).get()).data());
  const { manifestPath } = await plan("m2", 25);
  const first = await apply(manifestPath, 5);
  assert.equal(first.migrated, 5); assert.equal(first.conflicts, 0); assert.equal(first.stopped, null);
  assert.equal(migration.readValidBackup(first.backupPath).entryCount, 5, "respaldo releído: solo la tanda");
  assert.ok(fs.existsSync(first.journalPath));
  for (const id of ids.slice(5)) assert.ok((await pub(id).get()).get("updatedBy"), "fuera de la tanda: intacto");
  const second = await apply(manifestPath, 25);
  assert.equal(second.alreadyMigrated, 5, "reanudación por manifiesto omite los migrados"); assert.equal(second.migrated, 3);
  assert.equal(second.privateKept, 1);
  for (const id of ids) {
    const { updatedBy: _gone, ...rest } = before.get(id);
    assert.deepEqual((await pub(id).get()).data(), rest, "solo desaparece updatedBy; updatedAt y demás intactos");
  }
  assert.equal((await priv(ids[0]).get()).get("lastEditorUid"), "editor-sintetico-m2-0");
  assert.ok((await priv(ids[0]).get()).get("updatedAt").isEqual(updatedAt));
  assert.equal((await priv(ids[6]).get()).get("lastEditorUid"), "editor-app", "privado más reciente conservado");
  const third = await apply(manifestPath, 25);
  assert.equal(third.migrated, 0); assert.equal(third.alreadyMigrated, 8, "idempotente"); assert.equal(third.backupPath, null);
  const ids2 = await seed("m3", 4);
  const p3 = await plan("m3", 25);
  const resumed = await apply(p3.manifestPath, 25, {}, { startAfter: ids2[1] });
  assert.equal(resumed.skippedByStartAfter, 2, "--start-after también reanuda"); assert.equal(resumed.migrated, 2);
  assert.ok((await pub(ids2[0]).get()).get("updatedBy"));
});

test("PROD manifiesto desactualizado → CONFLICT sin escribir; N conflictos seguidos detienen la tanda", async () => {
  const ids = await seed("m4", 4);
  const { manifestPath } = await plan("m4", 25);
  await pub(ids[0]).update({ price: 99 });
  await pub(ids[1]).update({ updatedBy: "editor-sintetico-otro" });
  const report = await apply(manifestPath, 25, {}, { maxConflicts: 2 });
  assert.deepEqual(report.conflictPaths, [ids[0], ids[1]].map(id => `store_product_configs/${id}`));
  assert.equal(report.stopped, "MAX_CONSECUTIVE_CONFLICTS(2)"); assert.equal(report.migrated, 0); assert.equal(report.backupPath, null);
  for (const id of ids) { assert.ok((await pub(id).get()).get("updatedBy"), "nada escrito"); assert.equal((await priv(id).get()).exists, false); }
  const fresh = await apply(manifestPath, 25); // tope por defecto (3): migra los intactos y reporta los dos conflictos
  assert.equal(fresh.migrated, 2); assert.equal(fresh.conflicts, 2);
  assert.equal((await pub(ids[0]).get()).get("price"), 99);
});

test("PROD concurrencia entre lectura y commit → CONFLICT atómico; error no CONFLICT detiene la tanda", async () => {
  const ids = await seed("m5", 3);
  const { manifestPath } = await plan("m5", 25);
  const report = await apply(manifestPath, 25, { beforeCommit: async (id: string) => {
    if (id === ids[0]) await pub(id).update({ price: 15 });
    if (id === ids[1]) throw new Error("fallo sintético de red");
  } });
  assert.deepEqual(report.conflictPaths, [`store_product_configs/${ids[0]}`]);
  assert.equal(report.errors, 1); assert.equal(report.stopped, "ERROR"); assert.equal(report.migrated, 0);
  assert.ok((await pub(ids[0]).get()).get("updatedBy")); assert.equal((await priv(ids[0]).get()).exists, false, "atómico");
  assert.ok((await pub(ids[2]).get()).get("updatedBy"), "tras el error no se sigue");
});

test("PROD respaldo inválido o no escribible → no escribe; manifiesto de otro proyecto rechazado", async () => {
  const ids = await seed("m6", 2);
  const { manifestPath } = await plan("m6", 25);
  const tampered = (p: string) => (p.endsWith(".backup.json") ? readText(p).replace(/"configId": "[^"]+"/, '"configId": "otro"') : readText(p));
  await assert.rejects(apply(manifestPath, 25, { reader: tampered }), /checksum/);
  await assert.rejects(apply(manifestPath, 25, { reader: (p: string) => (p.endsWith(".backup.json") ? "{" : readText(p)) }), /ilegible/);
  await assert.rejects(apply(manifestPath, 25, { writer: () => { throw new Error("disco lleno"); } }), /disco lleno/);
  for (const id of ids) { assert.ok((await pub(id).get()).get("updatedBy")); assert.equal((await priv(id).get()).exists, false); }
  await assert.rejects(migration.run({ action: "APPLY_MANIFEST", projectId: "chaski-food-9adba", limit: 5, manifestPath, backupPath: file("backup.json") }, db), /otro proyecto/);
});

test("PROD recuperación: restaura lo intacto y rechaza lo modificado después", async () => {
  const ids = await seed("m7", 3);
  const preexisting = { configId: ids[1], storeId: `${prefix}-m7`, businessId: `${prefix}-b`, lastEditorUid: "editor-viejo",
    updatedAt: Timestamp.fromMillis(1_600_000_000_000) };
  await priv(ids[1]).set(preexisting);
  const original = new Map<string, any>();
  for (const id of ids) original.set(id, (await pub(id).get()).data());
  const { manifestPath } = await plan("m7", 25);
  const applied = await apply(manifestPath, 25);
  assert.equal(applied.migrated, 3); assert.equal(applied.privateOverwritten, 1);
  await pub(ids[2]).update({ price: 50 }); // cambio posterior a la migración
  const rec = await migration.run({ action: "RECOVER", projectId: project, limit: 25, backupPath: applied.backupPath }, db);
  assert.equal(rec.restored, 2); assert.deepEqual(rec.modifiedPaths, [`store_product_configs/${ids[2]}`]);
  assert.deepEqual((await pub(ids[0]).get()).data(), original.get(ids[0]), "público restaurado");
  assert.equal((await priv(ids[0]).get()).exists, false, "privado creado por la migración se borra");
  assert.deepEqual((await priv(ids[1]).get()).data(), preexisting, "privado previo restaurado");
  assert.equal((await pub(ids[2]).get()).get("updatedBy"), undefined, "no toca lo modificado");
  assert.equal((await priv(ids[2]).get()).get("lastEditorUid"), "editor-sintetico-m7-2");
  const again = await migration.run({ action: "RECOVER", projectId: project, limit: 25, backupPath: applied.backupPath }, db);
  assert.equal(again.restored, 0, "recuperar de nuevo no pisa"); assert.equal(again.alreadyRestored, 2); assert.equal(again.modifiedAfterMigration, 1);
  assert.doesNotMatch(JSON.stringify(rec), /editor-/, "informe sin UID");
});

// ---------------------------------------------------------------- revisión independiente (I1–I3)
const recoverRun = (backupPath: string, deps: object = {}, projectId = project) =>
  migration.run({ action: "RECOVER", projectId, limit: 25, backupPath }, db, deps);

test("I1 storeId inválido: se reporta INVALID_SCOPE y no se migra", async () => {
  const ids = await seed("i1", 2, i => (i === 0 ? { storeId: "" } : {}));
  const { manifestPath, report } = await plan("i1", 25);
  assert.equal(report.byReason.INVALID_SCOPE, 1);
  const applied = await apply(manifestPath, 25);
  assert.equal(applied.invalidScope, 1); assert.equal(applied.migrated, 1);
  assert.equal((await pub(ids[0]).get()).get("updatedBy"), "editor-sintetico-i1-0", "no se retira updatedBy");
  assert.equal((await priv(ids[0]).get()).exists, false, "no se escribe privado");
  assert.equal(migration.readValidBackup(applied.backupPath).entryCount, 1, "el inválido no entra en el respaldo");
});

test("I2 diario: sin UID, PENDING→CONFIRMED; fallo tras commit no cuenta como error y recover verifica el estado real", async () => {
  const ids = await seed("i2", 3);
  const { manifestPath } = await plan("i2", 25);
  const realWrite = (target: string, data: any) => { const tmpFile = `${target}.tmp`; fs.writeFileSync(tmpFile, JSON.stringify(data)); fs.renameSync(tmpFile, target); };
  // Falla la confirmación del segundo documento (después de su commit).
  const journalWriter = (target: string, data: any) => {
    if (data.entries.length === 2 && data.entries[1].status === "CONFIRMED") throw new Error("disco lleno sintético");
    realWrite(target, data);
  };
  const report = await apply(manifestPath, 25, { journalWriter });
  assert.equal(report.migrated, 2); assert.equal(report.errors, 0, "no se cuenta a la vez como migrado y error");
  assert.equal(report.journalFailures, 1); assert.equal(report.stopped, "JOURNAL_ERROR");
  assert.ok((await pub(ids[2]).get()).get("updatedBy"), "la tanda se detiene");
  const text = readText(report.journalPath);
  assert.doesNotMatch(text, /editor-sintetico/, "diario sin UID");
  const journal = JSON.parse(text);
  assert.deepEqual(journal.entries.map((e: any) => e.status), ["CONFIRMED", "PENDING"]);
  assert.equal(journal.projectId, project);
  // I3: el diario/respaldo deben corresponder al proyecto y al respaldo indicado.
  await assert.rejects(recoverRun(report.backupPath, {}, "chaski-food-9adba"), /no pertenece a este proyecto/);
  const moved = file("backup.json"); fs.copyFileSync(report.backupPath, moved); fs.copyFileSync(report.journalPath, migration.journalPathFor(moved));
  await assert.rejects(recoverRun(moved), /no corresponde a este respaldo/);
  const rec = await recoverRun(report.backupPath);
  assert.equal(rec.restored, 2, "restaura también el PENDING verificado contra el estado real");
  for (const id of ids.slice(0, 2)) { assert.match((await pub(id).get()).get("updatedBy"), /editor-sintetico/); assert.equal((await priv(id).get()).exists, false); }
  const again = await recoverRun(report.backupPath);
  assert.equal(again.alreadyRestored, 1); assert.equal(again.notMigrated, 1); assert.equal(again.restored, 0);
});

test("I2 conflictos del privado: OVERWRITE modificado entre lectura y commit y creación concurrente (ALREADY_EXISTS)", async () => {
  const ids = await seed("i3", 2);
  await priv(ids[0]).set({ configId: ids[0], storeId: `${prefix}-i3`, businessId: `${prefix}-b`, lastEditorUid: "editor-viejo",
    updatedAt: Timestamp.fromMillis(1_600_000_000_000) });
  const { manifestPath } = await plan("i3", 25);
  const report = await apply(manifestPath, 25, { beforeCommit: async (id: string) => {
    if (id === ids[0]) await priv(id).update({ lastEditorUid: "editor-concurrente" });
    if (id === ids[1]) await priv(id).create({ configId: id, storeId: `${prefix}-i3`, businessId: `${prefix}-b`, lastEditorUid: "editor-concurrente", updatedAt });
  } });
  assert.deepEqual(report.conflictPaths, ids.map(id => `store_product_configs/${id}`));
  assert.equal(report.migrated, 0); assert.equal(report.errors, 0);
  for (const id of ids) {
    assert.ok((await pub(id).get()).get("updatedBy"), "público intacto (atómico)");
    assert.equal((await priv(id).get()).get("lastEditorUid"), "editor-concurrente", "privado concurrente no pisado");
  }
  assert.deepEqual(JSON.parse(readText(report.journalPath)).entries.map((e: any) => e.status), ["CONFLICT", "CONFLICT"]);
});

test("manifiesto: inventario vinculado por hash; alterarlo se rechaza", async () => {
  await seed("i4", 2);
  const { manifestPath } = await plan("i4", 25);
  const manifest = JSON.parse(readText(manifestPath));
  assert.match(manifest.inventoryHash, /^[0-9a-f]{64}$/);
  const forged = file("migration-manifest.json");
  fs.writeFileSync(forged, JSON.stringify({ ...manifest, inventoryHash: "0".repeat(64) }));
  await assert.rejects(apply(forged, 25), /inventario/);
});
