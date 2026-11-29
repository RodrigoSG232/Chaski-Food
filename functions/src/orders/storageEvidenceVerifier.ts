import type { App } from "firebase-admin/app";
import { getStorage } from "firebase-admin/storage";
import { createHash } from "node:crypto";
import { EvidenceVerifier, EvidenceWriter, StoredEvidence, VerifiedEvidence } from "./orderIncidentService";
import { EVIDENCE_CONTENT_TYPE, evidencePermitPath, inspectJpeg, MAX_EVIDENCE_BYTES } from "./incidentUploadPolicy";

export { MAX_EVIDENCE_BYTES };
/** Custom metadata key holding the SHA-256 (hex) computed by foodApi over the exact bytes it wrote. */
export const SHA256_METADATA_KEY = "sha256";
export const sha256Hex = (bytes: Uint8Array) => createHash("sha256").update(bytes).digest("hex");

type ObjectMetadata = Readonly<{ size?: unknown; contentType?: unknown; generation?: unknown; metageneration?: unknown;
  metadata?: Record<string, unknown> | null }>;

/** Minimal Storage port (lets the verification rules be unit-tested without the emulator). */
export interface EvidenceObjectStore {
  /** Current live object metadata; throws an error with code 404 when it does not exist. */
  metadata(path: string): Promise<ObjectMetadata>;
  /** Bytes of exactly that generation. */
  download(path: string, generation: string): Promise<Buffer>;
  /** Removes download tokens only if the object is still that generation AND metageneration (else code 412). */
  removeDownloadTokens(path: string, generation: string, metageneration: string): Promise<void>;
}

const code = (error: unknown) => (error as { code?: unknown }).code;
const hasToken = (m: ObjectMetadata) => !!m.metadata?.firebaseStorageDownloadTokens;

/**
 * HU26 (D-B5): an evidence slot is accepted only if the object exists in the reporter's folder for that order, is at
 * most 5 MB, is a structurally valid JPEG (SOI, frame header with sane dimensions, EOI; not a full decode) AND carries the
 * SHA-256 that foodApi recorded when IT wrote the object (so only server-written objects can be linked). The pinned
 * generation lets an admin detect a later replacement (clients cannot write there at all; the server never overwrites).
 */
export async function verifyEvidenceObject(store: EvidenceObjectStore, path: string, slot: string): Promise<VerifiedEvidence | null> {
  try {
    const metadata = await store.metadata(path);
    const size = Number(metadata.size), generation = String(metadata.generation ?? "");
    if (!Number.isSafeInteger(size) || size <= 0 || size > MAX_EVIDENCE_BYTES || metadata.contentType !== "image/jpeg" ||
        !/^\d+$/.test(generation)) return null;
    // The pinned generation is downloaded, so the bytes checked are exactly the object that gets linked.
    const bytes = await store.download(path, generation);
    if (bytes.length !== size || !inspectJpeg(bytes)) return null;
    const sha256 = sha256Hex(bytes);
    if (metadata.metadata?.[SHA256_METADATA_KEY] !== sha256) return null;
    // Defensive only: the server writes objects without download tokens. Should one appear (legacy client upload, manual
    // console action), it is removed (metadata change only), conditioned on generation + metageneration.
    if (hasToken(metadata)) {
      try {
        await store.removeDownloadTokens(path, generation, String(metadata.metageneration ?? ""));
      } catch (error) {
        if (code(error) !== 412) throw error;
        // Precondition failed: accept only if it is still the SAME generation and the token is already gone
        // (e.g. a concurrent retry of the same report removed it). Anything else is not the verified object.
        const again = await store.metadata(path);
        if (String(again.generation) !== generation || hasToken(again)) return null;
      }
    }
    return { slot, path, generation, size, sha256 };
  } catch (error) {
    // A missing object is invalid evidence; any other failure is infrastructure (503), never a silent rejection.
    if (code(error) === 404) return null;
    throw error;
  }
}

export class StorageEvidenceVerifier implements EvidenceVerifier, EvidenceWriter {
  private readonly store: EvidenceObjectStore;
  private readonly bucket: () => ReturnType<ReturnType<typeof getStorage>["bucket"]>;
  constructor(app: App) {
    const bucket = this.bucket = () => getStorage(app).bucket();
    this.store = {
      metadata: async path => (await bucket().file(path).getMetadata())[0] as ObjectMetadata,
      download: async (path, generation) => (await bucket().file(path, { generation: Number(generation) }).download())[0],
      removeDownloadTokens: async (path, generation, metageneration) => {
        await bucket().file(path, { generation: Number(generation) }).setMetadata(
          { metadata: { firebaseStorageDownloadTokens: null } },
          { ifGenerationMatch: generation, ifMetagenerationMatch: metageneration });
      },
    };
  }

  verify(uid: string, orderId: string, permitId: string, slot: string): Promise<VerifiedEvidence | null> {
    return verifyEvidenceObject(this.store, evidencePermitPath(uid, orderId, permitId, slot), slot);
  }

  async find(path: string): Promise<StoredEvidence | null> {
    try {
      const [m] = await this.bucket().file(path).getMetadata();
      const sha = m.metadata?.[SHA256_METADATA_KEY];
      return { generation: String(m.generation ?? ""), size: Number(m.size), sha256: typeof sha === "string" ? sha : null };
    } catch (error) {
      if (code(error) === 404) return null;
      throw error;
    }
  }

  /**
   * Create-only private write: ifGenerationMatch 0 (never overwrites; an existing object fails with 412), fixed content
   * type, no download token (the Admin SDK does not add one), the server-computed SHA-256 in custom metadata, and an MD5
   * transfer check. Returns the new generation.
   */
  async createOnly(path: string, bytes: Buffer, sha256: string): Promise<StoredEvidence> {
    const file = this.bucket().file(path);
    await file.save(bytes, { resumable: false, validation: "md5", contentType: EVIDENCE_CONTENT_TYPE,
      metadata: { contentType: EVIDENCE_CONTENT_TYPE, cacheControl: "private, no-store", metadata: { [SHA256_METADATA_KEY]: sha256 } },
      preconditionOpts: { ifGenerationMatch: 0 } });
    const generation = String(file.metadata?.generation ?? "");
    if (!/^\d+$/.test(generation)) {
      const stored = await this.find(path);
      if (!stored) throw new Error("EVIDENCE_WRITE_NOT_VISIBLE");
      return stored;
    }
    return { generation, size: bytes.length, sha256 };
  }
}

/** Bytes of exactly the linked generation, for the admin viewer. */
export async function readEvidence(app: App, path: string, generation: string): Promise<Buffer> {
  const [bytes] = await getStorage(app).bucket().file(path, { generation: Number(generation) }).download();
  return bytes;
}
