package com.chaskifood.app.feature.orders.presentation

import com.chaskifood.app.feature.orders.domain.*
import org.junit.Assert.*
import org.junit.Test

/** HU23: business states, ETA, stale location and payment texts of the tracking screen (pure logic). */
class BuyerTrackingSheetTest {
    private val now = 1_800_000_000_000
    private fun t(status: String, stage: String, assigned: Boolean = true, position: BuyerTrackingPosition? = null,
        eta: Long? = null, outcome: String? = null, payment: BuyerTrackingPayment? = null) =
        BuyerTracking("a".repeat(64), status, stage, assigned, if (assigned) "Ana" else null, outcome, position, eta, now, payment = payment)
    private fun pos(ageMs: Long, accuracy: Double = 15.0) = BuyerTrackingPosition(-12.1, -77.0, accuracy, now - ageMs, now - ageMs)
    private fun pay(status: OrderPaymentStatus, source: BuyerPaymentSource? = null, review: Boolean = false, incomplete: Boolean = false,
        excess: BuyerPaymentExcess? = null) = BuyerTrackingPayment(OrderPaymentMethod.CASH_ON_DELIVERY, status, 4680, source, review, incomplete, excess)

    @Test fun beforeDeliveryThereIsNoMapAndNoConfirmedState() {
        for ((status, stage, assigned) in listOf(Triple("PENDING_CONFIRMATION", "PENDING_CONFIRMATION", false),
            Triple("PREPARING", "PREPARING", false), Triple("READY_FOR_PICKUP", "SEARCHING_RIDER", false),
            Triple("READY_FOR_PICKUP", "ACCEPTED", true), Triple("READY_FOR_PICKUP", "AT_MERCHANT", true),
            Triple("REJECTED", "REJECTED", false), Triple("CANCELLED", "CANCELLED", false)))
            assertFalse(status, trackingSheet(t(status, stage, assigned), now, false).showMap)
        assertTrue(trackingSheet(t("PREPARING", "PREPARING", false), now, false).lines.single().contains("no es la llegada"))
    }
    @Test fun inDeliveryShowsMapEtaAndStaleRules() {
        val live = trackingSheet(t("IN_DELIVERY", "ON_THE_WAY", position = pos(12_000), eta = now + 600_000), now, false)
        assertTrue(live.showMap); assertFalse(live.riderStale); assertTrue(live.lines.first().startsWith("Llegada estimada: "))
        val stale = trackingSheet(t("IN_DELIVERY", "ON_THE_WAY", position = pos(240_000), eta = now + 600_000), now, false)
        assertTrue(stale.riderStale); assertEquals("Llegada estimada no disponible", stale.lines.first()); assertNotNull(stale.warning)
        val offline = trackingSheet(t("IN_DELIVERY", "ON_THE_WAY", position = pos(5_000), eta = now + 600_000), now, true)
        assertEquals("Llegada estimada no disponible", offline.lines.first())
        val expired = trackingSheet(t("IN_DELIVERY", "ON_THE_WAY", position = pos(5_000), eta = now - 1), now, false)
        assertEquals("Llegada estimada no disponible", expired.lines.first())
    }
    @Test fun arrivalWithoutGpsNeverPlacesTheRider() {
        val sheet = trackingSheet(t("IN_DELIVERY", "AT_CUSTOMER"), now, false)
        assertEquals("Tu repartidor llegó", sheet.headline); assertTrue(sheet.showMap)
        assertTrue(sheet.lines.contains("Esperando la primera ubicación del repartidor."))
    }
    @Test fun terminalOutcomesAreDistinct() {
        assertEquals("Pedido entregado", trackingSheet(t("COMPLETED", "COMPLETED", outcome = "SUCCESS"), now, false).headline)
        assertEquals("No se pudo completar la entrega", trackingSheet(t("COMPLETED", "COMPLETED", outcome = "UNSUCCESSFUL"), now, false).headline)
        assertEquals("Pedido finalizado", trackingSheet(t("COMPLETED", "COMPLETED", false), now, false).headline)
    }
    @Test fun paymentTextIsNeutralAuthoritativeAndNeverClaimsAPayment() {
        assertNull(trackingPaymentText(t("IN_DELIVERY", "ON_THE_WAY")))
        assertTrue(trackingPaymentText(t("IN_DELIVERY", "AT_CUSTOMER", payment = pay(OrderPaymentStatus.PENDING)))!!.startsWith("Pago contra entrega: "))
        assertEquals("Pago registrado contra entrega", trackingPaymentText(t("COMPLETED", "COMPLETED", outcome = "SUCCESS",
            payment = pay(OrderPaymentStatus.PAID, BuyerPaymentSource.RIDER))))
        assertEquals("Pago en revisión", trackingPaymentText(t("COMPLETED", "COMPLETED", outcome = "SUCCESS",
            payment = pay(OrderPaymentStatus.PENDING, review = true))))
        assertEquals("Pago incompleto · saldo pendiente", trackingPaymentText(t("COMPLETED", "COMPLETED", outcome = "SUCCESS",
            payment = pay(OrderPaymentStatus.PENDING, incomplete = true))))
        assertEquals("Sin cobro: la entrega no se completó", trackingPaymentText(t("COMPLETED", "COMPLETED", outcome = "UNSUCCESSFUL",
            payment = pay(OrderPaymentStatus.PENDING))))
        assertEquals("Sin cobro: el pedido no se entregó", trackingPaymentText(t("CANCELLED", "CANCELLED", false, payment = pay(OrderPaymentStatus.PENDING))))
    }
}

class AccuracyRingTest {
    @Test fun haloIsAGeographicCircleInMeters() {
        val ring = accuracyRing(-12.1, -77.0, 100.0)
        assertEquals(49, ring.size); assertEquals(ring.first(), ring.last())
        // 100 m north of the center is ~0.000899° of latitude, independent of zoom (not a pixel radius).
        assertEquals(-12.1 + 100.0 / 111_195.0, ring.first().first, 1e-6)
        assertEquals(-77.0, ring.first().second, 1e-9)
    }
}
