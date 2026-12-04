#!/usr/bin/env node
/**
 * Emulator test suites (GUIA_DESARROLLO §2.2.1). Every test/*.emulator.ts belongs to exactly ONE suite; the unit test
 * emulatorSuites.test.ts fails if a file is unclassified or duplicated, so no suite can silently drop a test.
 *  - local:    auth + firestore (+ storage) only. Rules via REST, processors invoked directly, foodApi in-process
 *              (connectedHandler.fixture). Does NOT need the Functions emulator.
 *  - http:     calls foodApi/riderApi deployed in the Functions emulator (127.0.0.1:5001).
 *  - notifier: real integration with newOrderNotifier (Firestore trigger in the Functions emulator): waits for the
 *              event to reach its terminal state.
 * Usage (inside `firebase emulators:exec`, see package.json): node test/emulatorSuites.cjs <local|http|notifier>
 */
const SUITES = {
  local: [
    "assistantQuota",
    "businessSuspensionHttp", "businessSuspensionRace", "buyerNotifications", "catalogReadRules", "commercialConflicts", "dashboardHttp",
    "deliveryChat", "deliveryChatMaintenance", "deliveryChatRider", "deliveryChatRetention", "deliveryChatRules", "deliveryQuotePersistence", "incidentEvidenceAllowlist", "incidentEvidenceRules", "labSeed",
    "marketplaceSeed", "orderCancellation", "orderIncidentHttp", "orderNotifications.processor", "orderRatingHttp", "storeContinuity",
    "storeIncidentEvidence", "storeLifecycle", "storeProductConfigMigration",
  ],
  http: [
    "buyerOrdersHttp", "buyerTrackingHttp", "collectionReconciliation", "commercialAccessHttp", "commercialRules",
    "deliveryQuoteHttp", "orderNotifications.http", "riderApiProjection", "riderEndToEnd", "storeEligibilityHttp",
    "storeOrdersHttp",
  ],
  notifier: ["orderHttp", "orderNotifications.notifier"],
};
const TEST_ENV = {
  GCLOUD_PROJECT: "demo-chaski-hu15",
  FIRESTORE_EMULATOR_HOST: "127.0.0.1:8089",
  FIREBASE_AUTH_EMULATOR_HOST: "127.0.0.1:9099",
  STORAGE_EMULATOR_HOST: "http://127.0.0.1:9199",
};
module.exports = { SUITES, TEST_ENV };

if (require.main === module) {
  const suite = process.argv[2];
  if (!SUITES[suite]) { console.error(`Suite desconocida: ${suite}. Usa: ${Object.keys(SUITES).join(" | ")}`); process.exit(2); }
  const path = require("node:path");
  const files = SUITES[suite].map(name => path.join("lib", "test", `${name}.emulator.js`));
  // In series (--test-concurrency=1): the suites share one emulator and parallel runs produce false failures.
  const result = require("node:child_process").spawnSync(process.execPath, ["--test", "--test-concurrency=1", ...files],
    { stdio: "inherit", env: { ...process.env, ...TEST_ENV }, cwd: path.join(__dirname, "..") });
  process.exit(result.status ?? 1);
}
