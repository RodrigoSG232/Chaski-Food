import { Firestore, Timestamp } from "firebase-admin/firestore";
import { HttpsError } from "firebase-functions/v2/https";
import { validId } from "../access/commercialAccessPolicy";
import { haversineKm } from "../delivery/deliveryQuoteStore";
import { validCoordinates } from "../delivery/routeReader";
import { evaluateEligibility } from "../eligibility/storeEligibilityPolicy";
import { effectivePriceMinor, withinStoreHours } from "../orders/orderValidation";
import { AssistantCatalog, AssistantOffer, AssistantRequest } from "./assistantPolicy";

/** Resolves only the authenticated user's saved address. Never returns its coordinates to the model. */
export async function readAssistantCatalog(db: Firestore, now: Date, uid: string,
  request: Pick<AssistantRequest, "addressId" | "addressVersion"> = {}): Promise<AssistantCatalog> {
  // Older APKs can use the account default; current APKs supply their device selection.
  const addressId = request.addressId ?? (await db.doc(`users/${uid}/preferences/delivery`).get()).get("defaultAddressId");
  if (!validId(addressId)) throw addressError("ADDRESS_REQUIRED");
  const address = await db.doc(`users/${uid}/addresses/${addressId}`).get();
  const destination = {latitude: address.get("location")?.lat, longitude: address.get("location")?.lng};
  if (!address.exists || !validCoordinates(destination)) throw addressError("ADDRESS_REQUIRED");
  const version = address.get("updatedAt");
  // Android's Address mapper uses Date.time (whole milliseconds), while Firestore can keep sub-millisecond precision.
  if (request.addressVersion !== undefined && (!(version instanceof Timestamp) || Math.floor(version.toMillis()) !== request.addressVersion)) {
    throw addressError("ADDRESS_CHANGED");
  }
  // Coverage follows the same radius policy as checkout. The bounded sample is never advertised as exhaustive.
  const snapshot = await db.collection("stores").where("status", "==", "ACTIVE").limit(101).get();
  const candidates = snapshot.docs.slice(0, 100).flatMap(store => {
    const s = store.data();
    const origin = {latitude: s.latitude, longitude: s.longitude}, radius = s.deliveryRadiusKm ?? 5;
    const name = publicName(s.name);
    if (!validId(s.businessId) || !name || s.operationalStatus !== "OPEN" || !validCoordinates(origin) ||
        typeof radius !== "number" || !Number.isFinite(radius) || radius <= 0) return [];
    const distanceKm = haversineKm(origin, destination);
    if (distanceKm > radius) return [];
    try { if (!withinStoreHours(s.operatingHours, now)) return []; } catch { return []; }
    return [{store, data: s, name, distanceKm}];
  });
  const businessIds = [...new Set(candidates.map(c => c.data.businessId as string))];
  const businesses = businessIds.length ? await db.getAll(...businessIds.map(id => db.doc(`business_requests/${id}`))) : [];
  const byBusiness = new Map(businesses.map(b => [b.id, b.data()]));
  const eligible = candidates.filter(c => {
    try {
      return evaluateEligibility(c.data, byBusiness.get(c.data.businessId)) === "ELIGIBLE";
    } catch { return false; }
  }).sort((a, b) => a.distanceKm - b.distanceKm || a.store.id.localeCompare(b.store.id));
  const nearest = eligible.slice(0, 12);
  const results = await Promise.all(nearest.map(async ({store, data: s, name: storeName}) => {
    const configs = await db.collection("store_product_configs").where("storeId", "==", store.id).limit(20).get();
    const published = configs.docs.filter(c => c.get("businessId") === s.businessId && c.get("availability") === "AVAILABLE" &&
      validId(c.get("productId")) && c.id === `${store.id}_${c.get("productId")}`);
    if (!published.length) return [];
    const products = await db.getAll(...published.map(c => db.doc(`products/${c.get("productId")}`)));
    const categoryIds = [...new Set(products.map(p => p.get("categoryId")).filter((id): id is string => validId(id)))];
    if (!categoryIds.length) return [];
    const categories = await db.getAll(...categoryIds.map(id => db.doc(`categories/${id}`)));
    const active = new Set(categories.filter(c => c.get("businessId") === s.businessId && c.get("isActive") === true).map(c => c.id));
    return products.flatMap((product, index): AssistantOffer[] => {
      if (product.get("businessId") !== s.businessId || product.get("isActive") !== true || !active.has(product.get("categoryId"))) return [];
      const productName = publicName(product.get("name"));
      if (!productName) return [];
      try { return [{storeId: store.id, productId: product.id, storeName, productName,
        priceMinor: effectivePriceMinor(published[index].get("price"))}]; } catch { return []; }
    }).slice(0, 8);
  }));
  return {offers: results.flat().slice(0, 48),
    stores: nearest.map(c => ({storeId: c.store.id, name: c.name, distanceKm: Math.round(c.distanceKm * 100) / 100})),
    partial: snapshot.size > 100 || eligible.length > 12};
}

function addressError(code: "ADDRESS_REQUIRED" | "ADDRESS_CHANGED"): HttpsError {
  return new HttpsError("failed-precondition", "Selecciona una dirección de entrega vigente.", {code});
}

function publicName(value: unknown): string | null {
  return typeof value === "string" && value.trim() ? value.replace(/[\r\n<>]/g, " ").trim().slice(0, 100) : null;
}
