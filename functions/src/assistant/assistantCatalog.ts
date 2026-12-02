import { Firestore } from "firebase-admin/firestore";
import { validId } from "../access/commercialAccessPolicy";
import { evaluateEligibility } from "../eligibility/storeEligibilityPolicy";
import { effectivePriceMinor, withinStoreHours } from "../orders/orderValidation";
import { AssistantOffer } from "./assistantPolicy";

/** Bounded sample of public offers. No addresses, editor UIDs or order data enter the model. */
export async function readAssistantCatalog(db: Firestore, now: Date): Promise<AssistantOffer[]> {
  const stores = await db.collection("stores").where("status", "==", "ACTIVE").limit(12).get();
  const results = await Promise.all(stores.docs.map(async store => {
    const s = store.data();
    if (!validId(s.businessId) || s.operationalStatus !== "OPEN") return [];
    const business = await db.doc(`business_requests/${s.businessId}`).get();
    try {
      if (evaluateEligibility(s, business.data()) !== "ELIGIBLE" || !withinStoreHours(s.operatingHours, now)) return [];
    } catch { return []; }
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
      const storeName = publicName(s.name), productName = publicName(product.get("name"));
      if (!storeName || !productName) return [];
      try { return [{storeId: store.id, productId: product.id, storeName, productName,
        priceMinor: effectivePriceMinor(published[index].get("price"))}]; } catch { return []; }
    }).slice(0, 8);
  }));
  return results.flat().slice(0, 48);
}

function publicName(value: unknown): string | null {
  return typeof value === "string" && value.trim() ? value.replace(/[\r\n<>]/g, " ").trim().slice(0, 100) : null;
}
