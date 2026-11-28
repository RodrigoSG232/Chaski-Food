package com.chaskifood.app.feature.dashboard.data

import com.chaskifood.app.core.access.domain.AccessProvenance
import com.chaskifood.app.feature.dashboard.domain.*
import com.chaskifood.app.feature.dashboard.presentation.categoryLabels
import com.chaskifood.app.feature.dashboard.presentation.coverage
import com.chaskifood.app.feature.dashboard.presentation.minutes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DashboardMappingTest {
    private val context = DashboardContext("uid", 1, "business", 3, AccessProvenance(null, 0, 0))
    private val stores = listOf(DashboardStoreResponse("a", "Local A"), DashboardStoreResponse("b", "Local B"))
    private fun sales(salesMinor: Long = 4800, orders: Int = 2, ticket: Long? = 2400, view: String = "sales", version: Int = 2,
                      inReview: Int = 0) = SalesResponse(version, view, "business", 2, null, 0, "America/Lima", "PEN", stores,
        salesMinor, orders, ticket, listOf(SalesDayResponse("2026-11-27", 0, 0), SalesDayResponse("2026-11-28", salesMinor, orders)),
        listOf(StoreSalesResponse("a", salesMinor, orders), StoreSalesResponse("b", 0, 0)), OrdersAmountResponse(inReview, inReview * 700L),
        OrdersAmountResponse(0, 0), 0)

    @Test fun `sales view maps the approved contract`() {
        val data = mapView(sales(), context, 2, null) as SalesData
        assertEquals(4800, data.salesMinor); assertEquals(2400L, data.averageTicketMinor); assertTrue(data.hasAnyActivity)
    }

    @Test fun `zero sales with an order under review is activity, not an empty period`() {
        val data = mapView(sales(0, 0, null, inReview = 1), context, 2, null) as SalesData
        assertEquals(0, data.salesMinor); assertTrue(data.hasAnyActivity)
        assertFalse((mapView(sales(0, 0, null), context, 2, null) as SalesData).hasAnyActivity)
    }

    @Test fun `responses that break the contract are rejected instead of shown partially`() {
        for (bad in listOf(sales(version = 1), sales(view = "products"), sales(ticket = null), sales(salesMinor = 4800, orders = 0, ticket = null)))
            assertThrows(IllegalArgumentException::class.java) { mapView(bad, context, 2, null) }
        assertThrows(IllegalArgumentException::class.java) { mapView(sales(), context, 7, null) } // another period
        assertThrows(IllegalArgumentException::class.java) { mapView(sales(), context, 2, "a") }  // another store filter
    }

    private fun operations(acceptance: TimingResponse) = OperationsResponse(2, "operations", "business", 2, null, 0, "America/Lima", "PEN",
        stores, DecisionsResponse(6, 3, 2, 1, 60.0, listOf(RejectionResponse("NOT_RECORDED", 1), RejectionResponse("STORE_BUSY", 1))),
        acceptance, TimingResponse(900, 2, 3), EstimatesResponse(2, 1, 2), DeliveriesResponse(3, 2, 1, 33.33),
        TimingResponse(null, 0, 3), TimingResponse(2400, 2, 3))

    @Test fun `operations keep coverage and never turn a missing median into zero minutes`() {
        val data = mapView(operations(TimingResponse(240, 3, 3)), context, 2, null) as OperationsData
        assertNull(data.pickupWait.medianSeconds)
        assertEquals("Sin datos", minutes(data.pickupWait)); assertEquals("mediana · 0/3", coverage(data.pickupWait))
        assertEquals("4 min", minutes(data.acceptanceTime)); assertEquals("< 1 min", minutes(Timing(20, 1, 1)))
        // A median reported without samples (or samples without median) breaks the contract.
        assertThrows(IllegalArgumentException::class.java) { mapView(operations(TimingResponse(0, 0, 3)), context, 2, null) }
        assertThrows(IllegalArgumentException::class.java) { mapView(operations(TimingResponse(null, 2, 3)), context, 2, null) }
    }

    @Test fun `products keep the historical category even when it no longer exists`() {
        val body = ProductsResponse(2, "products", "business", 2, null, 0, "America/Lima", "PEN", stores, 3700, 2,
            listOf(ProductSalesResponse("burger", "Burger doble", "cat-a", 3, 3100)), listOf(ProductSalesResponse("burger", "Burger doble", "cat-a", 3, 3100)),
            listOf(CategorySalesResponse("cat-a", "Hamburguesas", 3, 3100), CategorySalesResponse("cat-b", null, 2, 600)))
        val data = mapView(body, context, 2, null) as ProductsData
        assertNull(data.byCategory.last().name); assertEquals("cat-b", data.byCategory.last().categoryId)
        assertThrows(IllegalArgumentException::class.java) { mapView(body.copy(salesMinor = 9999), context, 2, null) }
    }

    @Test fun `several deleted categories keep distinguishable labels`() {
        val rows = listOf(CategorySales("a", "Bebidas", 1, 100), CategorySales("x", null, 1, 50), CategorySales("y", null, 1, 40))
        assertEquals(listOf("Bebidas", "Categoría eliminada 1", "Categoría eliminada 2"), categoryLabels(rows))
        assertEquals(listOf("Categoría eliminada"), categoryLabels(listOf(CategorySales("x", null, 1, 50))))
    }
}
