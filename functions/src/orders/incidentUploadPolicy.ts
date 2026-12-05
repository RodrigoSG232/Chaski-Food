import { Timestamp } from "firebase-admin/firestore";
import { OrderHttpError } from "./orderRequest";

/**
 * HU26 (option B, server upload): temporary upload permit. foodApi authorizes the permit with the real order access policy
 * and later receives each photo itself (PUT .../incident-uploads/{permitId}/slots/{slot}, raw image/jpeg) and writes it
 * privately to Storage with the Admin SDK. Clients never touch incident_evidence/ (storage.rules deny everything). A
 * permit never authorizes anything else: the report revalidates the actor, and a consumed permit cannot be reused.
 */
export const PERMIT_TTL_MILLIS = 15 * 60 * 1000;
export const MAX_ACTIVE_PERMITS = 2;
export const MAX_PERMITS_PER_ORDER = 6;
export const PERMIT_SLOTS = ["1", "2", "3"] as const;
export const UUID_V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

export function parsePermitRequest(value: unknown): { permitId: string } {
  if (!value || typeof value !== "object" || Array.isArray(value)) throw new OrderHttpError("INVALID_REQUEST", 400);
  const body = value as Record<string, unknown>;
  if (Object.keys(body).join(",") !== "permitId" || typeof body.permitId !== "string" || !UUID_V4.test(body.permitId))
    throw new OrderHttpError("INVALID_REQUEST", 400);
  return { permitId: body.permitId };
}

export const evidencePermitPath = (uid: string, orderId: string, permitId: string, slot: string) =>
  `incident_evidence/${uid}/${orderId}/${permitId}/${slot}`;

/** ACTIVE and not expired (server clock). */
export function permitUsable(permit: Record<string, any> | undefined, nowMillis: number): boolean {
  return !!permit && permit.status === "ACTIVE" && permit.expiresAt instanceof Timestamp && permit.expiresAt.toMillis() > nowMillis;
}

/** Generation limits: at most 2 usable permits at a time and 6 in total per user and order (no unbounded uploads). */
export function permitQuotaError(existing: Record<string, any>[], nowMillis: number): string | null {
  if (existing.length >= MAX_PERMITS_PER_ORDER) return "UPLOAD_PERMIT_LIMIT";
  if (existing.filter(p => permitUsable(p, nowMillis)).length >= MAX_ACTIVE_PERMITS) return "UPLOAD_PERMIT_LIMIT";
  return null;
}

export function projectPermit(permitId: string, permit: Record<string, any>) {
  return { contractVersion: 1, permitId, status: permit.status, slots: [...PERMIT_SLOTS],
    // No Storage path: the client uploads through foodApi and never learns where (or under which uid) objects live.
    expiresAtEpochMillis: permit.expiresAt instanceof Timestamp ? permit.expiresAt.toMillis() : null };
}

/**
 * Largest side accepted for evidence. Android's JpegEncoder (core/media) always re-encodes to at most 1200 px per side;
 * the server accepts exactly that contract, so an image produced outside the app's encoder (larger, potentially
 * expensive to decode for the admin viewer) is rejected. If the encoder limit changes, change both together.
 */
export const MAX_EVIDENCE_DIMENSION = 1200;

/**
 * Structural JPEG check (not a full decode): SOI at the start, EOI at the end, and a start-of-frame segment with
 * plausible dimensions found by walking the marker segments. Rejects renamed files, truncated uploads and junk.
 */
export function inspectJpeg(buffer: Uint8Array): { width: number; height: number } | null {
  const n = buffer.length;
  if (n < 4 || buffer[0] !== 0xff || buffer[1] !== 0xd8) return null;
  let end = n;
  while (end > 2 && buffer[end - 1] === 0x00) end--; // tolerate trailing zero padding only
  if (buffer[end - 2] !== 0xff || buffer[end - 1] !== 0xd9) return null;
  let i = 2;
  while (i + 4 <= n) {
    if (buffer[i] !== 0xff) return null;
    let marker = buffer[i + 1];
    while (marker === 0xff && i + 2 < n) { i++; marker = buffer[i + 1]; }
    if (marker === 0xd9 || marker === 0xda) return null; // image data before any frame header
    if (marker >= 0xd0 && marker <= 0xd7) { i += 2; continue; }
    const length = (buffer[i + 2] << 8) | buffer[i + 3];
    if (length < 2 || i + 2 + length > n) return null;
    const isSof = marker >= 0xc0 && marker <= 0xcf && marker !== 0xc4 && marker !== 0xc8 && marker !== 0xcc;
    if (isSof) {
      if (length < 7) return null;
      const height = (buffer[i + 5] << 8) | buffer[i + 6], width = (buffer[i + 7] << 8) | buffer[i + 8];
      return width >= 1 && height >= 1 && width <= MAX_EVIDENCE_DIMENSION && height <= MAX_EVIDENCE_DIMENSION ? { width, height } : null;
    }
    i += 2 + length;
  }
  return null;
}

/** Largest accepted evidence object (same limit as the commercial images). */
export const MAX_EVIDENCE_BYTES = 5 * 1024 * 1024;
export const EVIDENCE_CONTENT_TYPE = "image/jpeg";

/**
 * Effective switch (F3). CHASKI_INCIDENT_EVIDENCE = DISABLED (default) | ALLOWLIST | ENABLED.
 * - DISABLED (absent, empty or ANY other value): permits, uploads and reports WITH photos answer 403 EVIDENCE_DISABLED;
 *   reports WITHOUT photos keep working.
 * - ALLOWLIST: restricted validation inside the real project. Only a uid listed in CHASKI_INCIDENT_EVIDENCE_ALLOWLIST
 *   (comma separated, synthetic accounts only) AND only on an order whose business is marked synthetic (see
 *   syntheticBusiness) can obtain permits, upload, link photos or report with photos. Everybody else sees DISABLED.
 *   Fail-closed: an empty list, an invalid uid or more than MAX_ALLOWLIST entries turn the whole mode into DISABLED.
 * - ENABLED: every authorized actor (the order/permit/assignment/role checks always apply).
 * The configuration lives in the function's environment (not in Firestore): no client can read or write it, it costs no
 * extra read per request, and reverting is a redeploy/update of one variable.
 */
export type IncidentEvidenceMode = "DISABLED" | "ALLOWLIST" | "ENABLED";
export type IncidentEvidenceConfig = Readonly<{ mode: IncidentEvidenceMode; allowlist: ReadonlySet<string> }>;
export const MAX_ALLOWLIST = 20;
export const EVIDENCE_DISABLED_CONFIG: IncidentEvidenceConfig = Object.freeze({ mode: "DISABLED", allowlist: new Set<string>() });
export const EVIDENCE_ENABLED_CONFIG: IncidentEvidenceConfig = Object.freeze({ mode: "ENABLED", allowlist: new Set<string>() });
const FIREBASE_UID = /^[A-Za-z0-9_-]{1,128}$/;

export function parseIncidentEvidenceConfig(mode: string | undefined, allowlist: string | undefined): IncidentEvidenceConfig {
  if (mode === "ENABLED") return EVIDENCE_ENABLED_CONFIG;
  if (mode !== "ALLOWLIST") return EVIDENCE_DISABLED_CONFIG;
  const uids = (allowlist ?? "").split(",").map(u => u.trim()).filter(u => u.length > 0);
  if (uids.length === 0 || uids.length > MAX_ALLOWLIST || uids.some(u => !FIREBASE_UID.test(u))) return EVIDENCE_DISABLED_CONFIG;
  return Object.freeze({ mode: "ALLOWLIST", allowlist: new Set(uids) });
}

/** Can this uid use photos at all? (ALLOWLIST still requires a synthetic business, checked against the order.) */
export function evidenceAllowedForUid(config: IncidentEvidenceConfig, uid: string): boolean {
  return config.mode === "ENABLED" || (config.mode === "ALLOWLIST" && config.allowlist.has(uid));
}

/**
 * Synthetic business marker, using EXISTING fields of business_requests/{businessId} written only by the Admin SDK
 * (rules: create false; admin updates limited to status/review keys): labScenario == true (lab seed) or the marketplace
 * seed namespace. A real business never carries them.
 */
export function syntheticBusiness(business: Record<string, any> | undefined): boolean {
  return !!business && (business.labScenario === true || business.seedNamespace === "marketplace-demo");
}

/** Path parameters of a server upload: a v4 permit id and one of the three slots. Anything else is a 400. */
export function parseUploadTarget(permitId: string, slot: string): { permitId: string; slot: string } {
  if (!UUID_V4.test(permitId) || !(PERMIT_SLOTS as readonly string[]).includes(slot)) throw new OrderHttpError("INVALID_REQUEST", 400);
  return { permitId, slot };
}

/** Body contract: exactly image/jpeg (no parameters), 1 byte .. 5 MB, structurally valid JPEG <= 1200 px. */
export function validateEvidenceBytes(contentType: string | undefined, bytes: unknown): Buffer {
  if ((contentType ?? "").trim().toLowerCase() !== EVIDENCE_CONTENT_TYPE || !Buffer.isBuffer(bytes))
    throw new OrderHttpError("UNSUPPORTED_MEDIA_TYPE", 415);
  if (bytes.length > MAX_EVIDENCE_BYTES) throw new OrderHttpError("EVIDENCE_TOO_LARGE", 413);
  if (bytes.length === 0 || !inspectJpeg(bytes)) throw new OrderHttpError("EVIDENCE_INVALID", 422);
  return bytes;
}