package com.chaskifood.app.feature.search.domain

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * HU13 (C2): real search filters applied over the COMPLETE offer of the stores that deliver to the selected address
 * (the search loads every available store offer, without pagination). Prices are the store's own price in PEN and are
 * compared in céntimos to avoid floating-point surprises. No backend and no routing calls: distance is the store
 * distance already computed for discovery, never a per-product route.
 */
enum class OfferSort { DEFAULT, PRICE_ASC, PRICE_DESC, NEAREST_STORE, FASTEST_PREPARATION }

data class OfferFilters(
    val minPriceCents: Long? = null,
    val maxPriceCents: Long? = null,
    val sort: OfferSort = OfferSort.DEFAULT,
) {
    val isRangeValid: Boolean get() = minPriceCents == null || maxPriceCents == null || minPriceCents <= maxPriceCents
    /** Number of active filters shown on the "Filtros · N" chip (the category chip is counted by the screen). */
    val activeCount: Int get() = listOfNotNull(minPriceCents, maxPriceCents).size.coerceAtMost(1) +
        (if (sort != OfferSort.DEFAULT) 1 else 0)
}

const val MAX_FILTER_PRICE_CENTS = 99_999_99L // S/ 99,999.99: above any catalog price, keeps the input bounded

/**
 * Parses a price typed by the buyer ("12", "12.5", "12,50"). Blank → null (no bound). Negative, more than two decimals
 * or above [MAX_FILTER_PRICE_CENTS] → [PriceInput.Invalid].
 */
sealed interface PriceInput {
    data object Empty : PriceInput
    data class Valid(val cents: Long) : PriceInput
    data object Invalid : PriceInput
}

fun parsePriceInput(raw: String): PriceInput {
    val text = raw.trim().replace(',', '.')
    if (text.isEmpty()) return PriceInput.Empty
    if (!Regex("""\d{1,7}(\.\d{1,2})?""").matches(text)) return PriceInput.Invalid
    val cents = BigDecimal(text).movePointRight(2).setScale(0, RoundingMode.UNNECESSARY).toLong()
    return if (cents > MAX_FILTER_PRICE_CENTS) PriceInput.Invalid else PriceInput.Valid(cents)
}

fun priceCents(price: Double): Long = BigDecimal.valueOf(price).setScale(2, RoundingMode.HALF_UP).movePointRight(2).toLong()

/**
 * Applies the price range and the order to the products. Stores matching the query stay listed (sorted by distance),
 * but when a price bound is active only stores that still have a matching product are kept, so both lists agree.
 * Ties are broken by name, store and id so the order is stable between recompositions.
 */
fun OfferSearchResults.filteredBy(filters: OfferFilters): OfferSearchResults {
    if (!filters.isRangeValid) return OfferSearchResults(emptyList(), emptyList())
    val products = products.filter { product ->
        val cents = priceCents(product.price)
        (filters.minPriceCents == null || cents >= filters.minPriceCents) &&
            (filters.maxPriceCents == null || cents <= filters.maxPriceCents)
    }
    val distance = stores.associate { it.id to it.distanceKm }
    val tieBreak = compareBy<StoreOfferProduct>({ it.name.lowercase() }, { it.storeName.lowercase() }, { it.id })
    val sorted = when (filters.sort) {
        OfferSort.DEFAULT -> products
        OfferSort.PRICE_ASC -> products.sortedWith(compareBy<StoreOfferProduct> { priceCents(it.price) }.then(tieBreak))
        OfferSort.PRICE_DESC -> products.sortedWith(compareByDescending<StoreOfferProduct> { priceCents(it.price) }.then(tieBreak))
        // A product whose store has no computed distance goes last instead of being placed with an invented value.
        OfferSort.NEAREST_STORE -> products.sortedWith(compareBy<StoreOfferProduct> { distance[it.storeId] ?: Double.MAX_VALUE }.then(tieBreak))
        OfferSort.FASTEST_PREPARATION -> products.sortedWith(compareBy<StoreOfferProduct> { it.prepTimeMinutes }.then(tieBreak))
    }
    val priceBound = filters.minPriceCents != null || filters.maxPriceCents != null
    val storeIds = sorted.mapTo(mutableSetOf()) { it.storeId }
    return OfferSearchResults(stores = if (priceBound) stores.filter { it.id in storeIds } else stores, products = sorted)
}
