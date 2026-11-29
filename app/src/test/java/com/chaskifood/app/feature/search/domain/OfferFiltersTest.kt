package com.chaskifood.app.feature.search.domain

import com.chaskifood.app.feature.discover.domain.DiscoverableStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfferFiltersTest {
    private fun store(id: String, km: Double) = DiscoverableStore(id, "b", "Negocio", "Comida", "Local $id", "Calle", "000", km)
    private fun product(id: String, store: String, price: Double, prep: Int, name: String = id) =
        StoreOfferProduct(id, "b", store, "Local $store", "cat", "Categoría", name, "", price, null, prep)
    private val results = OfferSearchResults(
        stores = listOf(store("near", 0.8), store("far", 3.2)),
        products = listOf(product("a", "far", 12.0, 20), product("b", "near", 24.9, 10), product("c", "near", 12.0, 15),
            product("d", "far", 0.1 + 0.2, 5)), // 0.30000000000000004 must count as S/ 0.30
    )

    @Test fun `price input accepts PEN with up to two decimals and rejects negatives or noise`() {
        assertEquals(PriceInput.Empty, parsePriceInput("  "))
        assertEquals(PriceInput.Valid(1250), parsePriceInput("12,5"))
        assertEquals(PriceInput.Valid(1250), parsePriceInput("12.50"))
        for (bad in listOf("-1", "1.234", "abc", "1e3", "100000000")) assertEquals(bad, PriceInput.Invalid, parsePriceInput(bad))
    }

    @Test fun `min only, max only, both and none filter on the store price in cents`() {
        assertEquals(setOf("b"), results.filteredBy(OfferFilters(minPriceCents = 1300)).products.map { it.id }.toSet())
        assertEquals(setOf("a", "c", "d"), results.filteredBy(OfferFilters(maxPriceCents = 1200)).products.map { it.id }.toSet())
        assertEquals(setOf("d"), results.filteredBy(OfferFilters(30, 30)).products.map { it.id }.toSet())
        assertEquals(4, results.filteredBy(OfferFilters()).products.size)
    }

    @Test fun `invalid range never shows results and is not counted as applicable`() {
        val inverted = OfferFilters(minPriceCents = 4000, maxPriceCents = 3000)
        assertFalse(inverted.isRangeValid)
        assertTrue(results.filteredBy(inverted).products.isEmpty())
    }

    @Test fun `orders are deterministic, ties broken by name, store and id`() {
        assertEquals(listOf("d", "a", "c", "b"), results.filteredBy(OfferFilters(sort = OfferSort.PRICE_ASC)).products.map { it.id })
        assertEquals(listOf("b", "a", "c", "d"), results.filteredBy(OfferFilters(sort = OfferSort.PRICE_DESC)).products.map { it.id })
        assertEquals(listOf("b", "c", "a", "d"), results.filteredBy(OfferFilters(sort = OfferSort.NEAREST_STORE)).products.map { it.id })
        assertEquals(listOf("d", "b", "c", "a"), results.filteredBy(OfferFilters(sort = OfferSort.FASTEST_PREPARATION)).products.map { it.id })
        assertEquals(results.products, results.filteredBy(OfferFilters()).products) // DEFAULT keeps the search order
    }

    @Test fun `fastest preparation orders HU10 bounds 1 and 1440 and breaks ties by name`() {
        val bounds = OfferSearchResults(stores = listOf(store("near", 0.8)), products = listOf(
            product("slow", "near", 10.0, 1440), product("z", "near", 10.0, 1, name = "Zeta"),
            product("y", "near", 10.0, 1, name = "Alfa"), product("mid", "near", 10.0, 30)))
        assertEquals(listOf("y", "z", "mid", "slow"),
            bounds.filteredBy(OfferFilters(sort = OfferSort.FASTEST_PREPARATION)).products.map { it.id })
    }

    @Test fun `a product whose store has no distance goes last instead of using an invented distance`() {
        val orphan = results.copy(products = results.products + product("z", "unknown", 1.0, 1))
        assertEquals("z", orphan.filteredBy(OfferFilters(sort = OfferSort.NEAREST_STORE)).products.last().id)
    }

    @Test fun `a price bound keeps only stores that still offer a matching product`() {
        assertEquals(listOf("near"), results.filteredBy(OfferFilters(minPriceCents = 2000)).stores.map { it.id })
        assertEquals(2, results.filteredBy(OfferFilters(sort = OfferSort.PRICE_ASC)).stores.size) // sort alone keeps all
    }

    @Test fun `active count shows price range and sort once each`() {
        assertEquals(0, OfferFilters().activeCount)
        assertEquals(2, OfferFilters(100, 200, OfferSort.PRICE_ASC).activeCount)
    }
}
