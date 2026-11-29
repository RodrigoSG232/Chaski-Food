package com.chaskifood.app.feature.rating.domain

/** HU27: public aggregate of a store (store score only; the delivery score is never mixed in). */
data class StoreRating(val storeId: String, val count: Int, val average: Double?)

fun interface StoreRatingsReader {
    /** Batched (≤30 ids per request). null = could not be read: the screen shows no rating rather than a wrong one. */
    suspend fun ratings(storeIds: List<String>): Map<String, StoreRating>?
}
