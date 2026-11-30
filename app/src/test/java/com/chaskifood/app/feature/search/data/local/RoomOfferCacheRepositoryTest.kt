package com.chaskifood.app.feature.search.data.local

import com.chaskifood.app.feature.discover.domain.DiscoverableStore
import com.chaskifood.app.feature.search.domain.CacheLookup
import com.chaskifood.app.feature.search.domain.OFFER_CACHE_TTL_MILLIS
import com.chaskifood.app.feature.search.domain.OfferCategory
import com.chaskifood.app.feature.search.domain.StoreOffer
import com.chaskifood.app.feature.search.domain.StoreOfferProduct
import com.chaskifood.app.feature.search.domain.isCacheUsable
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** HU30 (D-D1): isolation by account and address, expiry, clock skew, versions, size and invalid snapshots. */
class RoomOfferCacheRepositoryTest {
    private class FakeDao : OfferCacheDao {
        val rows = mutableMapOf<String, OfferCacheEntity>()
        override suspend fun save(entity: OfferCacheEntity) { rows[entity.ownerUid] = entity }
        override suspend fun find(ownerUid: String) = rows[ownerUid]
        override suspend fun deleteForOwner(ownerUid: String) { rows.remove(ownerUid) }
        override suspend fun purge(oldest: Long, newest: Long): Int {
            val gone = rows.values.filter { it.fetchedAt < oldest || it.fetchedAt > newest }.map { it.ownerUid }
            gone.forEach(rows::remove); return gone.size
        }
    }
    private val dao = FakeDao()
    private val cache = RoomOfferCacheRepository(dao)
    private val store = DiscoverableStore("s", "b", "Negocio", "Comida", "Local", "Av. Pública 1", "000", 1.2, null)
    private val offer = StoreOffer(store, listOf(OfferCategory("c", "Hamburguesas", 1)),
        listOf(StoreOfferProduct("p", "b", "s", "Local", "c", "Hamburguesas", "Burger", "", 12.5, null, 15, true)))
    private val now = 1_000_000_000L

    private suspend fun usable(uid: String, addr: String, at: Long) = (cache.load(uid, addr, at) as? CacheLookup.Usable)?.offer

    @Test fun `round trip keeps the public offer for the same account and address only`() = runTest {
        cache.save("uid-a", "addr-1", 7, listOf(offer), now)
        assertEquals(listOf(offer), usable("uid-a", "addr-1", now + 1000)!!.offers)
        assertEquals(CacheLookup.None, cache.load("uid-a", "addr-2", now)) // another address of the same account
        assertEquals(CacheLookup.None, cache.load("uid-b", "addr-1", now)) // another account
    }

    @Test fun `expired, future-dated, other version or corrupt snapshots are dropped, never shown`() = runTest {
        cache.save("uid-a", "addr-1", 7, listOf(offer), now)
        assertEquals(CacheLookup.Expired, cache.load("uid-a", "addr-1", now + OFFER_CACHE_TTL_MILLIS + 1)); assertTrue(dao.rows.isEmpty())
        cache.save("uid-a", "addr-1", 7, listOf(offer), now + 60 * 60 * 1000) // saved "in the future" (clock moved back)
        assertEquals(CacheLookup.Expired, cache.load("uid-a", "addr-1", now)); assertTrue(dao.rows.isEmpty())
        dao.save(OfferCacheEntity("uid-a", "addr-1", 7, 999, now, "[]")); assertEquals(CacheLookup.None, cache.load("uid-a", "addr-1", now))
        dao.save(OfferCacheEntity("uid-a", "addr-1", 7, RoomOfferCacheRepository.PAYLOAD_VERSION, now, "{not json"))
        assertEquals(CacheLookup.None, cache.load("uid-a", "addr-1", now)); assertTrue(dao.rows.isEmpty())
    }

    @Test fun `a valid empty answer (no stores or no products) replaces the previous offer`() = runTest {
        cache.save("uid-a", "addr-1", 7, listOf(offer), now)
        cache.save("uid-a", "addr-1", 7, emptyList(), now + 10) // no stores now
        assertEquals(emptyList<StoreOffer>(), usable("uid-a", "addr-1", now + 20)!!.offers)
        cache.save("uid-a", "addr-1", 7, listOf(offer.copy(products = emptyList())), now + 30) // store without products
        assertTrue(usable("uid-a", "addr-1", now + 40)!!.offers.single().products.isEmpty())
    }

    @Test fun `an oversized answer drops the older snapshot instead of keeping a contradicted one`() = runTest {
        cache.save("uid-a", "addr-1", 7, listOf(offer), now)
        val huge = offer.copy(products = List(4000) { offer.products.single().copy(id = "p$it", description = "x".repeat(200)) })
        cache.save("uid-a", "addr-1", 7, listOf(huge), now + 1)
        assertTrue(dao.rows.isEmpty())
    }

    @Test fun `editing the address on this device (same id, new version) or selecting another invalidates`() = runTest {
        cache.save("uid-a", "addr-1", 7, listOf(offer), now)
        cache.invalidateIfStale("uid-a", "addr-1", 7); assertNotNull(usable("uid-a", "addr-1", now))
        cache.invalidateIfStale("uid-a", "addr-1", 8); assertTrue(dao.rows.isEmpty())
        cache.save("uid-a", "addr-1", 8, listOf(offer), now)
        cache.invalidateIfStale("uid-a", "addr-2", 1); assertTrue(dao.rows.isEmpty())
        cache.save("uid-a", "addr-1", 8, listOf(offer), now)
        cache.save("uid-a", "addr-2", 1, listOf(offer), now + 30) // one context per account
        assertEquals(CacheLookup.None, cache.load("uid-a", "addr-1", now + 40)); assertEquals(1, dao.rows.size)
    }

    @Test fun `sign-out clears only that account and prune removes expired rows`() = runTest {
        cache.save("uid-a", "addr-1", 7, listOf(offer), now); cache.save("uid-b", "addr-9", 1, listOf(offer), now - OFFER_CACHE_TTL_MILLIS - 1)
        cache.clearAccount("uid-a"); assertFalse(dao.rows.containsKey("uid-a")); assertTrue(dao.rows.containsKey("uid-b"))
        assertEquals(1, cache.prune(now)); assertTrue(dao.rows.isEmpty())
    }

    @Test fun `usable window is 24 hours with a small clock tolerance`() {
        assertTrue(isCacheUsable(now, now + OFFER_CACHE_TTL_MILLIS))
        assertFalse(isCacheUsable(now, now + OFFER_CACHE_TTL_MILLIS + 1))
        assertTrue(isCacheUsable(now + 60_000, now)); assertFalse(isCacheUsable(now + 10 * 60_000, now))
    }
}
