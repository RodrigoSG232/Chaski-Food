package com.chaskifood.app.feature.search.data

import com.chaskifood.app.core.network.NetworkStatus
import com.chaskifood.app.feature.discover.domain.AvailableStoresRepository
import com.chaskifood.app.feature.discover.domain.AvailableStoresState
import com.chaskifood.app.feature.discover.domain.DiscoverableStore
import com.chaskifood.app.feature.discover.domain.SelectedDeliveryAddress
import com.chaskifood.app.feature.search.data.local.OfferCacheDao
import com.chaskifood.app.feature.search.data.local.OfferCacheEntity
import com.chaskifood.app.feature.search.data.local.RoomOfferCacheRepository
import com.chaskifood.app.feature.search.domain.OFFER_CACHE_TTL_MILLIS
import com.chaskifood.app.feature.search.domain.OfferCacheContext
import com.chaskifood.app.feature.search.domain.OfferCategory
import com.chaskifood.app.feature.search.domain.OfferFeedState
import com.chaskifood.app.feature.search.domain.OfferFreshness
import com.chaskifood.app.feature.search.domain.StoreFeedState
import com.chaskifood.app.feature.search.domain.StoreOffer
import com.chaskifood.app.feature.search.domain.StoreOfferProduct
import com.chaskifood.app.feature.search.domain.StoreOfferRepository
import com.chaskifood.app.feature.search.domain.StoreOfferState
import com.chaskifood.app.feature.search.domain.allowsPurchase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** HU30: which reads replace the snapshot, when the snapshot may be shown, and that it never enables purchases. */
@OptIn(ExperimentalCoroutinesApi::class)
class CachingOfferFeedTest {
    private class Dao : OfferCacheDao {
        val rows = mutableMapOf<String, OfferCacheEntity>()
        override suspend fun save(entity: OfferCacheEntity) { rows[entity.ownerUid] = entity }
        override suspend fun find(ownerUid: String) = rows[ownerUid]
        override suspend fun deleteForOwner(ownerUid: String) { rows.remove(ownerUid) }
        override suspend fun purge(oldest: Long, newest: Long) = 0
    }
    private class Net(initial: Boolean) : NetworkStatus { val flow = MutableStateFlow(initial); override val online: Flow<Boolean> = flow }
    private class Ctx(var value: Pair<String, String>?) : OfferCacheContext { override suspend fun current() = value }
    private class Available(initial: AvailableStoresState) : AvailableStoresRepository {
        val states = MutableStateFlow(initial); override fun observeAvailableStores(): Flow<AvailableStoresState> = states
    }
    private class Offers : StoreOfferRepository {
        private val map = mutableMapOf<String, MutableStateFlow<StoreOfferState>>()
        fun state(id: String) = map.getOrPut(id) { MutableStateFlow(StoreOfferState.Loading) }
        override fun observeStoreOffer(storeId: String): Flow<StoreOfferState> = state(storeId)
    }

    private val dao = Dao()
    private val cache = RoomOfferCacheRepository(dao)
    private val now = 1_000_000_000L
    private val store = DiscoverableStore("s1", "b1", "Negocio", "Restaurante", "Local", "Av. Pública", "000", 1.0)
    private val offer = StoreOffer(store, listOf(OfferCategory("c", "Platos", 0)),
        listOf(StoreOfferProduct("p", "b1", "s1", "Local", "c", "Platos", "Ceviche", "", 15.0, null, 20)))
    private fun ready(version: Long = 1, addressId: String = "addr-1", vararg stores: DiscoverableStore = arrayOf(store)) =
        AvailableStoresState.Ready(SelectedDeliveryAddress(addressId, "Casa", "x", version), stores.toList())

    private class Env(val feed: CachingOfferFeed, val net: Net, val available: Available, val offers: Offers, val ctx: Ctx)
    private fun env(online: Boolean, available: AvailableStoresState = ready()): Env {
        val net = Net(online); val a = Available(available); val o = Offers(); val c = Ctx("uid-a" to "addr-1")
        return Env(CachingOfferFeed(a, o, cache, net, c).also { it.clock = { now } }, net, a, o, c)
    }
    private fun TestScope.collect(e: Env): MutableList<OfferFeedState> {
        val seen = mutableListOf<OfferFeedState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { e.feed.observeOffers().collect { seen += it } }
        return seen
    }

    @Test fun `a valid answer with results is Live and saved for the account and address version`() = runTest {
        val e = env(online = true); val seen = collect(e)
        e.offers.state("s1").value = StoreOfferState.Ready(offer)
        assertEquals(OfferFeedState.Ready(listOf(offer), OfferFreshness.Live), seen.last())
        assertEquals(1L, dao.rows["uid-a"]!!.addressVersion)
    }

    @Test fun `a valid answer without stores or without products replaces the previous snapshot`() = runTest {
        cache.save("uid-a", "addr-1", 1, listOf(offer), now - 1000)
        val e = env(online = true, available = ready(1, "addr-1", *emptyArray())); val seen = collect(e)
        assertEquals(OfferFeedState.Ready(emptyList(), OfferFreshness.Live), seen.last())
        assertEquals("[]", dao.rows["uid-a"]!!.payload)
        e.available.states.value = ready()
        e.offers.state("s1").value = StoreOfferState.Ready(offer.copy(products = emptyList()))
        e.net.flow.value = false
        e.available.states.value = AvailableStoresState.Error("x")
        assertTrue((seen.last() as OfferFeedState.Ready).offers.single().products.isEmpty()) // no product revived
    }

    @Test fun `an incomplete or failed read online never touches the snapshot nor shows it`() = runTest {
        cache.save("uid-a", "addr-1", 1, listOf(offer), now - 1000)
        val before = dao.rows["uid-a"]
        val second = store.copy(id = "s2")
        val e = env(online = true, available = ready(1, "addr-1", store, second)); val seen = collect(e)
        e.offers.state("s1").value = StoreOfferState.Ready(offer.copy(products = emptyList()))
        assertEquals(before, dao.rows["uid-a"]) // s2 still loading: partial, not saved
        e.offers.state("s2").value = StoreOfferState.Error("Datos inválidos") // corrupt / permission error while online
        assertEquals(OfferFeedState.Error("Datos inválidos"), seen.last())
        assertEquals(before, dao.rows["uid-a"])
        e.available.states.value = AvailableStoresState.Error("Permiso denegado") // auth problem with connection: no cache
        assertEquals(OfferFeedState.Error("Permiso denegado"), seen.last())
    }

    @Test fun `offline the snapshot is shown marked and never allows purchases`() = runTest {
        cache.save("uid-a", "addr-1", 1, listOf(offer), now - 60_000)
        val e = env(online = false, available = AvailableStoresState.Error("Sin red")); val seen = collect(e)
        val shown = seen.last() as OfferFeedState.Ready
        assertEquals(OfferFreshness.Cached(now - 60_000, reconnecting = false), shown.freshness)
        assertFalse(shown.freshness.allowsPurchase)
    }

    @Test fun `offline without snapshot or with an expired one tells both cases apart`() = runTest {
        val e = env(online = false, available = AvailableStoresState.Error("Sin red")); val seen = collect(e)
        assertEquals(OfferFeedState.Offline(expired = false), seen.last())
        cache.save("uid-a", "addr-1", 1, listOf(offer), now - OFFER_CACHE_TTL_MILLIS - 1)
        val e2 = env(online = false, available = AvailableStoresState.Error("Sin red")); val seen2 = collect(e2)
        assertEquals(OfferFeedState.Offline(expired = true), seen2.last())
        assertNull(dao.rows["uid-a"])
    }

    @Test fun `reconnecting keeps the old data marked until the new read completes`() = runTest {
        cache.save("uid-a", "addr-1", 1, listOf(offer), now - 60_000)
        val e = env(online = false, available = AvailableStoresState.Error("Sin red")); val seen = collect(e)
        e.available.states.value = AvailableStoresState.Loading
        e.net.flow.value = true // network is back, server answer not received yet
        val pending = seen.last() as OfferFeedState.Ready
        assertEquals(OfferFreshness.Cached(now - 60_000, reconnecting = true), pending.freshness)
        assertFalse(pending.freshness.allowsPurchase)
        e.available.states.value = ready()
        e.offers.state("s1").value = StoreOfferState.Ready(offer)
        assertEquals(OfferFreshness.Live, (seen.last() as OfferFeedState.Ready).freshness)
    }

    @Test fun `same address id with a new server version or another address drops the snapshot`() = runTest {
        cache.save("uid-a", "addr-1", 1, listOf(offer), now - 60_000)
        val e = env(online = true, available = ready(version = 2)); collect(e)
        assertNull(dao.rows["uid-a"]) // edited on this device: same id, new updatedAt
        cache.save("uid-a", "addr-1", 2, listOf(offer), now)
        e.available.states.value = ready(version = 2, addressId = "addr-2")
        assertNull(dao.rows["uid-a"]) // another selected address
    }

    @Test fun `another account or a late answer of a previous context is never saved nor read`() = runTest {
        cache.save("uid-a", "addr-1", 1, listOf(offer), now - 60_000)
        val e = env(online = true); val seen = collect(e)
        e.ctx.value = "uid-a" to "addr-2" // selection changed before the old read completed
        e.offers.state("s1").value = StoreOfferState.Ready(offer)
        assertEquals(1L, dao.rows["uid-a"]!!.addressVersion); assertEquals(now - 60_000, dao.rows["uid-a"]!!.fetchedAt)
        // Account change: the real address book first stops emitting the previous account (SignedOut/Loading/Error).
        e.available.states.value = AvailableStoresState.Error("x"); e.ctx.value = "uid-b" to "addr-1"; e.net.flow.value = false
        assertEquals(OfferFeedState.Offline(expired = false), seen.last())
    }

    @Test fun `store and product detail fall back to the snapshot only offline`() = runTest {
        cache.save("uid-a", "addr-1", 1, listOf(offer), now - 60_000)
        val e = env(online = false)
        val seen = mutableListOf<StoreFeedState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { e.feed.observeStore("s1").collect { seen += it } }
        e.offers.state("s1").value = StoreOfferState.Error("Sin red")
        assertEquals(StoreFeedState.Ready(offer, OfferFreshness.Cached(now - 60_000, false)), seen.last())
        e.net.flow.value = true
        e.offers.state("s1").value = StoreOfferState.Error("Permiso denegado")
        assertEquals(StoreFeedState.Error("Permiso denegado"), seen.last())
        e.offers.state("s1").value = StoreOfferState.Ready(offer)
        assertEquals(StoreFeedState.Ready(offer, OfferFreshness.Live), seen.last())
    }
}
