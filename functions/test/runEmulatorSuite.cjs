// Lanzador multiplataforma de las suites del emulador (Windows cmd no admite el prefijo VAR=x de npm).
// Fija las variables de GUIA_DESARROLLO §2.2.1 en el proceso de la CLI (el emulador de Functions las hereda)
// y ejecuta `firebase emulators:exec` con los servicios que necesita cada suite. Solo proyecto demo-chaski-hu15.
const { spawnSync } = require("node:child_process");

const suites = {
  local: { only: "auth,firestore,storage", env: {} },
  http: { only: "auth,firestore,storage,functions", env: { CHASKI_RIDER_ACTIVATION: "general", CHASKI_ROUTE_FIXTURE: "enabled",
    CHASKI_NOTIFICATIONS_FIXTURE: "enabled", CHASKI_INCIDENT_EVIDENCE: "ENABLED" } },
  notifier: { only: "auth,firestore,storage,functions", env: { CHASKI_RIDER_ACTIVATION: "general", CHASKI_ROUTE_FIXTURE: "enabled",
    CHASKI_NOTIFICATIONS_FIXTURE: "enabled", CHASKI_INCIDENT_EVIDENCE: "ENABLED" } },
};
const name = process.argv[2];
const suite = suites[name];
if (!suite) { console.error(`Suite desconocida: ${name}. Usa: ${Object.keys(suites).join(", ")}`); process.exit(2); }
const result = spawnSync("npx", ["firebase", "emulators:exec", "--only", suite.only, "--project", "demo-chaski-hu15",
  // With shell:true (needed for npx on Windows) the script must be quoted to stay a single argument.
  "--config", "../firebase.json", `"node test/emulatorSuites.cjs ${name}"`],
  { stdio: "inherit", shell: process.platform === "win32", env: { ...process.env, ...suite.env } });
process.exit(result.status ?? 1);
