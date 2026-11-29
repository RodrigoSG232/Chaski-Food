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
