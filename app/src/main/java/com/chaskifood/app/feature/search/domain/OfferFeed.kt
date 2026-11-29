package com.chaskifood.app.feature.search.domain

import kotlinx.coroutines.flow.Flow

/** HU30: where the shown offer comes from. Only [Live] (a completed server read) allows adding to the cart. */
sealed interface OfferFreshness {
    data object Live : OfferFreshness
    /**
     * Public snapshot from a previous authoritative read. [reconnecting]: the network is back but the new read has
     * not completed yet, so the data is STILL the old one and purchase actions stay disabled.
     */
    data class Cached(val fetchedAt: Long, val reconnecting: Boolean) : OfferFreshness
}

val OfferFreshness.allowsPurchase: Boolean get() = this == OfferFreshness.Live

sealed interface OfferFeedState {
    data object Loading : OfferFeedState
    data object SignedOut : OfferFeedState
    data object AddressRequired : OfferFeedState
    data class Ready(val offers: List<StoreOffer>, val freshness: OfferFreshness) : OfferFeedState
    /** No connection and no usable snapshot; [expired] tells "older than 24 h" apart from "never saved". */
    data class Offline(val expired: Boolean) : OfferFeedState
    /** Failure WITH connection (server, permissions, invalid data): the cache is never used to hide it. */
    data class Error(val message: String) : OfferFeedState
}

sealed interface StoreFeedState {
    data object Loading : StoreFeedState
    data class Ready(val offer: StoreOffer, val freshness: OfferFreshness) : StoreFeedState
    data class Unavailable(val message: String) : StoreFeedState
    data class Offline(val expired: Boolean) : StoreFeedState
    data class Error(val message: String) : StoreFeedState
}

/** Single source of the offer state for Inicio, Buscar, store and product detail (live first, cache only offline). */
interface OfferFeed {
    fun observeOffers(): Flow<OfferFeedState>
    fun observeStore(storeId: String): Flow<StoreFeedState>
}

/** Account and LOCALLY selected address, readable without network (Firebase session + address selection). */
interface OfferCacheContext {
    suspend fun current(): Pair<String, String>?
}
