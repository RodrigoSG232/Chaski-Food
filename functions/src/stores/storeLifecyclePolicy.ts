import { CommercialAccessError, validId } from "../access/commercialAccessPolicy";

/**
 * F8 (alternativa A): validación pura de las operaciones de ciclo de vida de un local (crear, ACTIVE/INACTIVE del
 * propietario, SUSPENDED/ACTIVE administrativo). Sin Firestore: lo prueba storeLifecyclePolicy.test.ts.
 */
export const DAYS = ["MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY"] as const;
export type OperatingHours = { dayOfWeek: string; openTime: string; closeTime: string; enabled: boolean };
export type NewStore = {
  name: string; imageUrl: string; address: string; latitude: number; longitude: number;
  deliveryRadiusKm: number; phone: string; status: "ACTIVE" | "INACTIVE"; operatingHours: OperatingHours[];
};
export type CreateStoreCommand = { operationId: string; businessId: string; storeId: string; store: NewStore };
export type OwnerStatusCommand = { operationId: string; storeId: string; status: "ACTIVE" | "INACTIVE" };
export type AdminStatusCommand = { operationId: string; storeId: string; status: "ACTIVE" | "SUSPENDED"; reason: string | null };

const invalid = () => new CommercialAccessError("INVALID_REQUEST", 400);
const record = (body: unknown): Record<string, unknown> => {
  if (!body || typeof body !== "object" || Array.isArray(body)) throw invalid();
  return body as Record<string, unknown>;
};
const exactKeys = (raw: Record<string, unknown>, allowed: string[]) => {
  if (Object.keys(raw).sort().join(",") !== [...allowed].sort().join(",")) throw invalid();
};
export const validOperationId = (value: unknown): value is string => typeof value === "string" && /^[A-Za-z0-9-]{8,64}$/.test(value);
const text = (value: unknown, max: number, allowEmpty = false): string => {
  if (typeof value !== "string") throw invalid();
  const trimmed = value.trim();
  if ((!allowEmpty && !trimmed) || trimmed.length > max) throw invalid();
  return trimmed;
};
const number = (value: unknown, min: number, max: number, exclusiveMin = false): number => {
  if (typeof value !== "number" || !Number.isFinite(value) || value > max || (exclusiveMin ? value <= min : value < min)) throw invalid();
  return value;
};
const minutes = (value: unknown): number | null => {
  const match = typeof value === "string" ? /^([01]\d|2[0-3]):([0-5]\d)$/.exec(value) : null;
  return match ? Number(match[1]) * 60 + Number(match[2]) : null;
};

/** Mismo criterio que validOperatingHours de Android: 7 días distintos, horas HH:MM y jornada habilitada no vacía. */
export function parseOperatingHours(value: unknown): OperatingHours[] {
  if (!Array.isArray(value) || value.length !== DAYS.length) throw invalid();
  const hours = value.map(entry => {
    const raw = record(entry);
    exactKeys(raw, ["dayOfWeek", "openTime", "closeTime", "enabled"]);
    if (!DAYS.includes(raw.dayOfWeek as typeof DAYS[number]) || typeof raw.enabled !== "boolean") throw invalid();
    const open = minutes(raw.openTime), close = minutes(raw.closeTime);
    if (open === null || close === null || (raw.enabled && open === close)) throw invalid();
    return { dayOfWeek: raw.dayOfWeek as string, openTime: raw.openTime as string, closeTime: raw.closeTime as string, enabled: raw.enabled };
  });
  if (new Set(hours.map(h => h.dayOfWeek)).size !== DAYS.length) throw invalid();
  return hours;
}

export function parseCreateStoreCommand(body: unknown): CreateStoreCommand {
  const raw = record(body);
  exactKeys(raw, ["operationId", "businessId", "storeId", "store"]);
  if (!validOperationId(raw.operationId) || !validId(raw.businessId) || !validId(raw.storeId)) throw invalid();
  const store = record(raw.store);
  exactKeys(store, ["name", "imageUrl", "address", "latitude", "longitude", "deliveryRadiusKm", "phone", "status", "operatingHours"]);
  const imageUrl = text(store.imageUrl, 2048, true);
  if (imageUrl && !imageUrl.startsWith("https://")) throw invalid();
  if (store.status !== "ACTIVE" && store.status !== "INACTIVE") throw invalid();
  return {
    operationId: raw.operationId, businessId: raw.businessId, storeId: raw.storeId,
    store: {
      name: text(store.name, 120), imageUrl, address: text(store.address, 300),
      latitude: number(store.latitude, -90, 90), longitude: number(store.longitude, -180, 180),
      deliveryRadiusKm: number(store.deliveryRadiusKm, 0, 50, true), phone: text(store.phone, 30, true),
      status: store.status, operatingHours: parseOperatingHours(store.operatingHours),
    },
  };
}

export function parseOwnerStatusCommand(storeId: string, body: unknown): OwnerStatusCommand {
  const raw = record(body);
  exactKeys(raw, ["operationId", "status"]);
  if (!validId(storeId) || !validOperationId(raw.operationId) || (raw.status !== "ACTIVE" && raw.status !== "INACTIVE")) throw invalid();
  return { operationId: raw.operationId, storeId, status: raw.status };
}

export function parseAdminStatusCommand(storeId: string, body: unknown): AdminStatusCommand {
  const raw = record(body);
  const keys = Object.keys(raw).sort().join(",");
  if (keys !== "operationId,status" && keys !== "operationId,reason,status") throw invalid();
  if (!validId(storeId) || !validOperationId(raw.operationId) || (raw.status !== "ACTIVE" && raw.status !== "SUSPENDED")) throw invalid();
  const reason = raw.reason === undefined || raw.reason === null ? null : text(raw.reason, 500);
  if (raw.status === "SUSPENDED" && !reason) throw invalid();
  return { operationId: raw.operationId, storeId, status: raw.status, reason };
}

/**
 * Transición del propietario. Un local SUSPENDED solo lo reactiva un administrador; activar exige negocio APPROVED
 * (lo garantiza requireApprovedOwner dentro de la misma transacción). Devuelve false si ya está en el estado pedido.
 */
export function ownerTransition(previous: unknown, target: "ACTIVE" | "INACTIVE"): boolean {
  if (previous === "SUSPENDED") throw new CommercialAccessError("STORE_SUSPENDED");
  if (previous !== "ACTIVE" && previous !== "INACTIVE") throw new CommercialAccessError("DATA_INCONSISTENT", 503);
  return previous !== target;
}

/**
 * Transición administrativa (misma matriz que tenía firestore.rules): ACTIVE|INACTIVE → SUSPENDED y SUSPENDED → ACTIVE,
 * esta última solo con el negocio APPROVED. Cualquier otro estado previo significa que la lista del admin quedó vieja.
 */
export function adminTransition(previous: unknown, target: "ACTIVE" | "SUSPENDED", businessStatus: unknown): void {
  if (target === "SUSPENDED" && previous !== "ACTIVE" && previous !== "INACTIVE") throw new CommercialAccessError("STORE_STATE_CHANGED");
  if (target === "ACTIVE") {
    if (previous !== "SUSPENDED") throw new CommercialAccessError("STORE_STATE_CHANGED");
    if (businessStatus !== "APPROVED") throw new CommercialAccessError("BUSINESS_NOT_APPROVED");
  }
}
