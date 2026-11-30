package com.chaskifood.app.feature.search.domain

/**
 * HU30 (D-D1): offline view of the PUBLIC offer. Showing cached data never authorizes a purchase: adding to the cart and
 * checkout require the offer to be reconfirmed online (the server also revalidates price and availability).
 */
const val OFFER_CACHE_TTL_MILLIS = 24L * 60 * 60 * 1000
/** Tolerance for small clock differences; a fetchedAt further in the future is treated as invalid. */
const val OFFER_CACHE_CLOCK_SKEW_MILLIS = 5L * 60 * 1000

data class CachedOffer(val offers: List<StoreOffer>, val fetchedAt: Long)

/** Result of reading the cache for exactly one account and selected address. */
sealed interface CacheLookup {
    data class Usable(val offer: CachedOffer) : CacheLookup
    /** There was a snapshot for this context but it is older than 24 h (or future-dated): removed, never shown. */
    data object Expired : CacheLookup
    data object None : CacheLookup
}

/** Pure validity rule (unit-tested): only a recent, non-future snapshot of the same account and address is usable. */
fun isCacheUsable(fetchedAt: Long, now: Long): Boolean =
    fetchedAt <= now + OFFER_CACHE_CLOCK_SKEW_MILLIS && now - fetchedAt <= OFFER_CACHE_TTL_MILLIS

interface OfferCacheRepository {
    /**
     * Saves the result of a COMPLETE authoritative read for the account and address version. An empty list is a valid
     * answer ("no stores / no products now") and REPLACES the previous snapshot: a contradicted offer is never kept.
     * Failed, partial or corrupt reads must not call this.
     */
    suspend fun save(ownerUid: String, addressId: String, addressVersion: Long, offers: List<StoreOffer>, now: Long)
    /** The snapshot of exactly this account and selected address (offline the version cannot be re-read). */
    suspend fun load(ownerUid: String, addressId: String, now: Long): CacheLookup
    /** Drops the snapshot when the selected address or its server version changed (called before any network read). */
    suspend fun invalidateIfStale(ownerUid: String, addressId: String, addressVersion: Long)
    /** Removes expired or future-dated snapshots (local maintenance, no network). */
    suspend fun prune(now: Long): Int
    suspend fun invalidate(ownerUid: String)
}
