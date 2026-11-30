@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.chaskifood.app.feature.search.data

import com.chaskifood.app.core.network.NetworkStatus
import com.chaskifood.app.feature.address.data.local.AddressSelectionStore
import com.chaskifood.app.feature.discover.domain.AvailableStoresRepository
import com.chaskifood.app.feature.discover.domain.AvailableStoresState
import com.chaskifood.app.feature.search.domain.CacheLookup
import com.chaskifood.app.feature.search.domain.CachedOffer
import com.chaskifood.app.feature.search.domain.OfferCacheContext
import com.chaskifood.app.feature.search.domain.OfferCacheRepository
import com.chaskifood.app.feature.search.domain.OfferFeed
import com.chaskifood.app.feature.search.domain.OfferFeedState
import com.chaskifood.app.feature.search.domain.OfferFreshness
import com.chaskifood.app.feature.search.domain.StoreFeedState
import com.chaskifood.app.feature.search.domain.StoreOffer
import com.chaskifood.app.feature.search.domain.StoreOfferRepository
import com.chaskifood.app.feature.search.domain.StoreOfferState
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import javax.inject.Inject
import javax.inject.Singleton

/** Outcome of one live read, before deciding whether the cache may be shown. */
internal sealed interface LiveOffers {
    data object Loading : LiveOffers
    data object SignedOut : LiveOffers
    data object AddressRequired : LiveOffers
    data class Complete(val addressId: String, val addressVersion: Long, val offers: List<StoreOffer>) : LiveOffers
    data class Failure(val message: String) : LiveOffers
}

/**
 * HU30 (D-D1): the network decides nothing about freshness; it only decides whether a FAILED read is a connection loss
 * (fall back to the public snapshot of this account + selected address) or an error to show. A complete read always
 * replaces the snapshot (also when empty); partial or failed reads never touch it. Every connectivity change restarts
 * the live read, so a listener silently holding old data while offline never passes as current, and reconnecting keeps
 * the old data marked until the new read completes. Late results of an older context are cancelled by flatMapLatest.
 */
@Singleton
class CachingOfferFeed @Inject constructor(
    private val availableStores: AvailableStoresRepository,
    private val storeOffers: StoreOfferRepository,
    private val cache: OfferCacheRepository,
    private val network: NetworkStatus,
    private val context: OfferCacheContext,
) : OfferFeed {
    internal var clock: () -> Long = System::currentTimeMillis

    private suspend fun lookup(): CacheLookup =
        context.current()?.let { (uid, addressId) -> cache.load(uid, addressId, clock()) } ?: CacheLookup.None

    override fun observeOffers(): Flow<OfferFeedState> = network.online.flatMapLatest { online ->
        flow {
            var shown: CachedOffer? = if (online) (lookup() as? CacheLookup.Usable)?.offer else null
            suspend fun fromCache(): OfferFeedState = when (val found = lookup()) {
                is CacheLookup.Usable -> {
                    shown = found.offer
                    OfferFeedState.Ready(found.offer.offers, OfferFreshness.Cached(found.offer.fetchedAt, reconnecting = false))
                }
                CacheLookup.Expired -> OfferFeedState.Offline(expired = true)
                CacheLookup.None -> OfferFeedState.Offline(expired = false)
            }
            liveOffers().collect { live ->
                val previous = shown
                emit(when (live) {
                    LiveOffers.Loading -> when {
                        !online -> fromCache()
                        previous != null -> OfferFeedState.Ready(previous.offers, OfferFreshness.Cached(previous.fetchedAt, reconnecting = true))
                        else -> OfferFeedState.Loading
                    }
                    LiveOffers.SignedOut -> OfferFeedState.SignedOut
                    LiveOffers.AddressRequired -> OfferFeedState.AddressRequired
                    is LiveOffers.Complete -> {
                        // Saved only for the context that is STILL selected locally (a late answer of another one is not).
                        context.current()?.takeIf { it.second == live.addressId }?.let { (uid, _) ->
                            cache.save(uid, live.addressId, live.addressVersion, live.offers, clock())
                        }
                        shown = null
                        OfferFeedState.Ready(live.offers, OfferFreshness.Live)
                    }
                    is LiveOffers.Failure -> if (online) OfferFeedState.Error(live.message) else fromCache()
                })
            }
        }
    }

    internal fun liveOffers(): Flow<LiveOffers> = availableStores.observeAvailableStores().flatMapLatest { available ->
        when (available) {
            AvailableStoresState.Loading -> flowOf(LiveOffers.Loading)
            AvailableStoresState.SignedOut -> flowOf(LiveOffers.SignedOut)
            AvailableStoresState.AddressRequired -> flowOf(LiveOffers.AddressRequired)
            is AvailableStoresState.Error -> flowOf(LiveOffers.Failure(available.message))
            is AvailableStoresState.Ready -> flow {
                val address = available.selectedAddress
                // Before any offer read: a snapshot of another address or an older version of this one is dropped.
                context.current()?.let { (uid, _) -> cache.invalidateIfStale(uid, address.id, address.version) }
                val flows = available.stores.map { storeOffers.observeStoreOffer(it.id) }
                if (flows.isEmpty()) emit(LiveOffers.Complete(address.id, address.version, emptyList()))
                else combine(flows) { states ->
                    val error = states.filterIsInstance<StoreOfferState.Error>().firstOrNull()
                    when {
                        error != null -> LiveOffers.Failure(error.message)
                        states.any { it == StoreOfferState.Loading } -> LiveOffers.Loading // partial: never saved
                        else -> LiveOffers.Complete(address.id, address.version,
                            states.filterIsInstance<StoreOfferState.Ready>().map { it.offer })
                    }
                }.collect { emit(it) }
            }
        }
    }

    override fun observeStore(storeId: String): Flow<StoreFeedState> = network.online.flatMapLatest { online ->
        flow {
            suspend fun fromCache(reconnecting: Boolean): StoreFeedState = when (val found = lookup()) {
                is CacheLookup.Usable -> found.offer.offers.firstOrNull { it.store.id == storeId }
                    ?.let { StoreFeedState.Ready(it, OfferFreshness.Cached(found.offer.fetchedAt, reconnecting)) }
                    ?: StoreFeedState.Unavailable("Este local no está en la información guardada. Conéctate para consultarlo.")
                CacheLookup.Expired -> StoreFeedState.Offline(expired = true)
                CacheLookup.None -> StoreFeedState.Offline(expired = false)
            }
            var hadCache = online && lookup() is CacheLookup.Usable
            storeOffers.observeStoreOffer(storeId).collect { state ->
                emit(when (state) {
                    StoreOfferState.Loading ->
                        if (!online || hadCache) fromCache(reconnecting = online) else StoreFeedState.Loading
                    is StoreOfferState.Ready -> { hadCache = false; StoreFeedState.Ready(state.offer, OfferFreshness.Live) }
                    is StoreOfferState.StoreUnavailable -> StoreFeedState.Unavailable(state.message)
                    is StoreOfferState.Error -> if (online) StoreFeedState.Error(state.message) else fromCache(reconnecting = false)
                })
            }
        }
    }
}

class FirebaseOfferCacheContext @Inject constructor(
    private val auth: FirebaseAuth,
    private val selection: AddressSelectionStore,
) : OfferCacheContext {
    override suspend fun current(): Pair<String, String>? {
        val uid = auth.currentUser?.uid ?: return null
        val addressId = selection.observe(uid).first() ?: return null
        return uid to addressId
    }
}
