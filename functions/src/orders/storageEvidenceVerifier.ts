import type { App } from "firebase-admin/app";
import { getStorage } from "firebase-admin/storage";
import { EvidenceVerifier, VerifiedEvidence } from "./orderIncidentService";
import { evidencePermitPath, inspectJpeg } from "./incidentUploadPolicy";

export const MAX_EVIDENCE_BYTES = 5 * 1024 * 1024;

/**
 * HU26 (D-B5): an evidence slot is accepted only if the object exists in the reporter's folder for that order, is at
 * most 5 MB and is a structurally valid JPEG (SOI, frame header with sane dimensions, EOI; not a full decode). The pinned
 * generation lets an admin detect a later replacement (storage.rules already forbid overwriting).
 */
export class StorageEvidenceVerifier implements EvidenceVerifier {
  constructor(private readonly app: App) {}

  async verify(uid: string, orderId: string, permitId: string, slot: string): Promise<VerifiedEvidence | null> {
    const path = evidencePermitPath(uid, orderId, permitId, slot);
    const file = getStorage(this.app).bucket().file(path);
    try {
      const [metadata] = await file.getMetadata();
      const size = Number(metadata.size);
      if (!Number.isSafeInteger(size) || size <= 0 || size > MAX_EVIDENCE_BYTES || metadata.contentType !== "image/jpeg") return null;
      // The pinned generation is downloaded, so the bytes checked are exactly the object that gets linked.
      const [bytes] = await getStorage(this.app).bucket().file(path, { generation: Number(metadata.generation) }).download();
      if (bytes.length !== size || !inspectJpeg(bytes)) return null;
      // No persistent public link: download tokens added by the client SDK would bypass Storage Rules, so they are
      // removed (metadata change only; the content generation stays the same).
      if (metadata.metadata?.firebaseStorageDownloadTokens)
        await file.setMetadata({ metadata: { firebaseStorageDownloadTokens: null } });
      return { slot, path, generation: String(metadata.generation), size };
    } catch (error) {
      // A missing object is invalid evidence; any other failure is infrastructure (503), never a silent rejection.
      if ((error as { code?: unknown }).code === 404) return null;
      throw error;
    }
  }
}

/** Bytes of exactly the linked generation, for the admin viewer. */
export async function readEvidence(app: App, path: string, generation: string): Promise<Buffer> {
  const [bytes] = await getStorage(app).bucket().file(path, { generation: Number(generation) }).download();
  return bytes;
}
