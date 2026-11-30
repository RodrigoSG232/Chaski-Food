/**
 * HU03 (alternativa A): datos de contacto del comprador tomados de su perfil `users/{uid}`.
 * Única fuente para la revisión (respuesta de cotización) y para createOrder, de modo que el
 * consentimiento congelado en Android y la comprobación del servidor usan la misma normalización.
 */
export interface BuyerContact {
  /** Nombre del perfil; null indica que se usa el nombre de Authentication (regla vigente). */
  displayName: string | null;
  /** Teléfono de contacto E.164 peruano; null si falta, es inválido o tiene un formato antiguo. Sin respaldo a Auth. */
  phone: string | null;
}

/** Mismo formato que valida firestore.rules para `users/{uid}.phone` (HU03). */
export const PROFILE_PHONE_PATTERN = /^[+]519[0-9]{8}$/;

export function buyerContactFromProfile(profile: Record<string, unknown> | undefined): BuyerContact {
  const name = profile?.displayName;
  const phone = profile?.phone;
  return {
    displayName: typeof name === "string" && name.trim() ? name : null,
    phone: typeof phone === "string" && PROFILE_PHONE_PATTERN.test(phone) ? phone : null,
  };
}
