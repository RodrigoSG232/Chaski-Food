package com.chaskifood.app.feature.search.data.local

import com.chaskifood.app.core.session.AccountScopedStore
import com.chaskifood.app.feature.discover.domain.DiscoverableStore
import com.chaskifood.app.feature.search.domain.CacheLookup
import com.chaskifood.app.feature.search.domain.CachedOffer
import com.chaskifood.app.feature.search.domain.OFFER_CACHE_TTL_MILLIS
import com.chaskifood.app.feature.search.domain.OFFER_CACHE_CLOCK_SKEW_MILLIS
import com.chaskifood.app.feature.search.domain.OfferCacheRepository
import com.chaskifood.app.feature.search.domain.OfferCategory
import com.chaskifood.app.feature.search.domain.StoreOffer
import com.chaskifood.app.feature.search.domain.StoreOfferProduct
import com.chaskifood.app.feature.search.domain.isCacheUsable
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/** Versioned on-disk format of the public offer; any change bumps [PAYLOAD_VERSION] so old rows are ignored, not misread. */
@Serializable internal data class CachedStoreDto(val id: String, val businessId: String, val businessName: String,
    val businessCategory: String, val name: String, val address: String, val phone: String, val distanceKm: Double,
    val imageUrl: String? = null)
@Serializable internal data class CachedCategoryDto(val id: String, val name: String, val displayOrder: Int)
@Serializable internal data class CachedProductDto(val id: String, val businessId: String, val storeId: String, val storeName: String,
    val categoryId: String, val categoryName: String, val name: String, val description: String, val price: Double,
    val imageUrl: String? = null, val prepTimeMinutes: Int, val showInPromotions: Boolean)
@Serializable internal data class CachedOfferDto(val store: CachedStoreDto, val categories: List<CachedCategoryDto>, val products: List<CachedProductDto>)

@Singleton
class RoomOfferCacheRepository @Inject constructor(private val dao: OfferCacheDao) : OfferCacheRepository, AccountScopedStore {
    private val json = Json { ignoreUnknownKeys = false }

    override suspend fun save(ownerUid: String, addressId: String, addressVersion: Long, offers: List<StoreOffer>, now: Long) {
        require(ownerUid.isNotBlank() && addressId.isNotBlank())
        val payload = json.encodeToString(offers.map { it.toDto() })
        // Oversized: not cached, and the older snapshot is dropped too (it was contradicted by this newer answer).
        if (payload.length > MAX_PAYLOAD_CHARS) { dao.deleteForOwner(ownerUid); return }
        dao.save(OfferCacheEntity(ownerUid, addressId, addressVersion, PAYLOAD_VERSION, now, payload))
    }

    override suspend fun load(ownerUid: String, addressId: String, now: Long): CacheLookup {
        val row = dao.find(ownerUid) ?: return CacheLookup.None
        if (row.addressId != addressId) return CacheLookup.None // another address: never reused
        if (row.payloadVersion != PAYLOAD_VERSION) { dao.deleteForOwner(ownerUid); return CacheLookup.None }
        if (!isCacheUsable(row.fetchedAt, now)) { dao.deleteForOwner(ownerUid); return CacheLookup.Expired }
        return try {
            CacheLookup.Usable(CachedOffer(json.decodeFromString<List<CachedOfferDto>>(row.payload).map { it.toDomain() }, row.fetchedAt))
        } catch (_: Exception) { dao.deleteForOwner(ownerUid); CacheLookup.None } // corrupt payload is dropped, never partially shown
    }

    override suspend fun invalidateIfStale(ownerUid: String, addressId: String, addressVersion: Long) {
        val row = dao.find(ownerUid) ?: return
        if (row.addressId != addressId || row.addressVersion != addressVersion) dao.deleteForOwner(ownerUid)
    }

    override suspend fun prune(now: Long): Int = dao.purge(oldest = now - OFFER_CACHE_TTL_MILLIS, newest = now + OFFER_CACHE_CLOCK_SKEW_MILLIS)
    override suspend fun invalidate(ownerUid: String) = dao.deleteForOwner(ownerUid)
    override suspend fun clearAccount(uid: String) = dao.deleteForOwner(uid)

    internal companion object {
        const val PAYLOAD_VERSION = 1
        const val MAX_PAYLOAD_CHARS = 512 * 1024
    }
}

private fun StoreOffer.toDto() = CachedOfferDto(
    CachedStoreDto(store.id, store.businessId, store.businessName, store.businessCategory, store.name, store.address, store.phone,
        store.distanceKm, store.imageUrl),
    categories.map { CachedCategoryDto(it.id, it.name, it.displayOrder) },
    products.map { CachedProductDto(it.id, it.businessId, it.storeId, it.storeName, it.categoryId, it.categoryName, it.name,
        it.description, it.price, it.imageUrl, it.prepTimeMinutes, it.showInPromotions) },
)

private fun CachedOfferDto.toDomain() = StoreOffer(
    DiscoverableStore(store.id, store.businessId, store.businessName, store.businessCategory, store.name, store.address, store.phone,
        store.distanceKm, store.imageUrl),
    categories.map { OfferCategory(it.id, it.name, it.displayOrder) },
    products.map { StoreOfferProduct(it.id, it.businessId, it.storeId, it.storeName, it.categoryId, it.categoryName, it.name,
        it.description, it.price, it.imageUrl, it.prepTimeMinutes, it.showInPromotions) },
)
