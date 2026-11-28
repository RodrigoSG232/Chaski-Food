package com.chaskifood.app.feature.search.domain

import com.chaskifood.app.feature.discover.domain.DiscoverableStore
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeDiscoveryTest {
    private fun store(id: String, km: Double) = DiscoverableStore(id, "b", "Negocio", "Comida", "Local $id", "Calle", "000", km)
    private fun product(id: String, store: String, featured: Boolean, category: String = "Hamburguesas", name: String = id) =
        StoreOfferProduct(id, "b", store, "Local $store", "cat-$category", category, name, "", 10.0, null, 15, featured)
    private fun offer(store: DiscoverableStore, vararg products: StoreOfferProduct) =
        StoreOffer(store, listOf(OfferCategory(PROMOTIONS_CATEGORY_ID, "Promociones", Int.MIN_VALUE), OfferCategory("cat-Hamburguesas", "Hamburguesas", 1)), products.toList())

    private val far = offer(store("far", 3.0), product("burger", "far", true), product("soda", "far", false))
    private val near = offer(store("near", 0.5), product("burger", "near", true), product("combo", "near", false, category = "Promociones"))

    @Test fun `featured offers keep the same product of two stores apart, nearest first, using the Promociones rule`() {
        val featured = featuredOffers(listOf(far, near))
        assertEquals(listOf("near" to "burger", "near" to "combo", "far" to "burger"), featured.map { it.storeId to it.id })
        assertEquals(3, featuredCount(listOf(far, near))) // exactly what "Ver todos" (Promociones filter) will list
    }

    @Test fun `featured list is limited and empty when no store highlighted products`() {
        assertEquals(1, featuredOffers(listOf(far, near), limit = 1).size)
        val plain = offer(store("x", 1.0), product("a", "x", false))
        assertEquals(emptyList<StoreOfferProduct>(), featuredOffers(listOf(plain))); assertEquals(0, featuredCount(listOf(plain)))
    }

    @Test fun `explore chips never include the synthetic Promociones entry`() {
        assertEquals(listOf("cat-Hamburguesas"), browsableCategories(near.categories).map { it.id })
    }
}
