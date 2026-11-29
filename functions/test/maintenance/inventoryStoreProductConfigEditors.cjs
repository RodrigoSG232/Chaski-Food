#!/usr/bin/env node
/*
 * Vive en test/ (excluido del paquete de deploy): en scripts/ rompería verify:package.
 * N1 (dry-run, SOLO LECTURA): inventaría los documentos públicos de store_product_configs que aún
 * contienen `updatedBy` (UID del editor). No escribe, no borra ni migra nada.
 *
 * Por defecto exige el emulador (FIRESTORE_EMULATOR_HOST) y el proyecto demo-chaski-hu15.
 * Contra un proyecto real solo corre con autorización humana explícita y el flag
 *   --read-real-project=<projectId>
 * y nunca imprime los UID: solo rutas de documento y totales.
 *
 * Uso (emulador):
 *   FIRESTORE_EMULATOR_HOST=127.0.0.1:8089 node test/maintenance/inventoryStoreProductConfigEditors.cjs
 */
"use strict";

const { initializeApp, deleteApp } = require("firebase-admin/app");
const { getFirestore } = require("firebase-admin/firestore");

const DEMO_PROJECT = "demo-chaski-hu15";
const realFlag = process.argv.find(arg => arg.startsWith("--read-real-project="));
const realProject = realFlag ? realFlag.split("=")[1] : "";
const emulator = process.env.FIRESTORE_EMULATOR_HOST || "";

if (!realProject && !emulator) {
  console.error("Abortado: define FIRESTORE_EMULATOR_HOST o usa --read-real-project=<id> con autorización explícita.");
  process.exit(2);
}
if (realProject && emulator) {
  console.error("Abortado: --read-real-project no puede combinarse con FIRESTORE_EMULATOR_HOST.");
  process.exit(2);
}
const projectId = realProject || process.env.GCLOUD_PROJECT || DEMO_PROJECT;
if (!realProject && projectId !== DEMO_PROJECT) {
  console.error(`Abortado: en emulador solo se admite ${DEMO_PROJECT}.`);
  process.exit(2);
}

async function main() {
  const app = initializeApp({ projectId }, "n1-inventory");
  const db = getFirestore(app);
  try {
    let total = 0; let withEditor = 0; const paths = []; const editors = new Set();
    // Paginación por id para no cargar la colección entera en una sola respuesta.
    let last = null;
    for (;;) {
      let page = db.collection("store_product_configs").orderBy("__name__").limit(500);
      if (last) page = page.startAfter(last);
      const snapshot = await page.get();
      if (snapshot.empty) break;
      for (const doc of snapshot.docs) {
        total++;
        if (doc.get("updatedBy") !== undefined) {
          withEditor++; paths.push(doc.ref.path); editors.add(String(doc.get("updatedBy")));
        }
      }
      last = snapshot.docs[snapshot.docs.length - 1];
    }
    console.log(JSON.stringify({ mode: realProject ? "REAL_READ_ONLY" : "EMULATOR", projectId, dryRun: true,
      totalConfigs: total, withUpdatedBy: withEditor, distinctEditors: editors.size, paths }, null, 2));
  } finally {
    await deleteApp(app);
  }
}

main().catch(error => { console.error(error instanceof Error ? error.message : error); process.exit(1); });
