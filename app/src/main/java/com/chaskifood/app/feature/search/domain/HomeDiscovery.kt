package com.chaskifood.app.feature.search.domain

/**
 * HU12 (propuesta D, Pencil K4xIc7): discovery content for Inicio, derived ONLY from the offer already loaded for the
 * selected address (the same data Buscar uses). No new queries, endpoints or Firestore attributes.
 *
 * "Destacado" reuses the store's own `showInPromotions` visibility flag: it means "the store chose to highlight this
 * product", never a discount, so no percentage or crossed-out price is derived from it.
 */
const val HOME_FEATURED_LIMIT = 10

/** Real categories to explore (the synthetic "Promociones" entry is reached through "Ver todos", not as a chip). */
fun browsableCategories(categories: List<OfferCategory>): List<OfferCategory> =
    categories.filter { it.id != PROMOTIONS_CATEGORY_ID }

/**
 * Featured offers: available products their store marked with showInPromotions. The same product sold by two stores
 * gives two offers (key = storeId + productId). Ordered by store distance, then name, so the list is stable.
 */
fun featuredOffers(offers: List<StoreOffer>, limit: Int = HOME_FEATURED_LIMIT): List<StoreOfferProduct> =
    offers.sortedBy { it.store.distanceKm }
        // Same membership rule as the Promociones search filter, so "Ver todos" shows exactly the complete set.
        .flatMap { offer -> offer.products.filter { offer.productBelongsToCategory(it, PROMOTIONS_CATEGORY_ID) }.sortedBy { it.name.lowercase() } }
        .distinctBy { it.storeId to it.id }
        .take(limit)

/** Total featured offers (for "Ver todos"), using the same membership rule as the Promociones search filter. */
fun featuredCount(offers: List<StoreOffer>): Int =
    offers.sumOf { offer -> offer.products.count { offer.productBelongsToCategory(it, PROMOTIONS_CATEGORY_ID) } }
