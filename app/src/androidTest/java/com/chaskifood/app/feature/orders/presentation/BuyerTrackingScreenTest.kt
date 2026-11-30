package com.chaskifood.app.feature.orders.presentation

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.chaskifood.app.feature.orders.domain.*
import com.chaskifood.app.ui.theme.ChaskiTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** HU23: replaces BuyerTrackingCardTest; the map is disabled (no MapLibre/network in UI tests). */
@RunWith(AndroidJUnit4::class)
class BuyerTrackingScreenTest {
    @get:Rule val compose = createComposeRule()
    private fun tracking(status: String, stage: String, assigned: Boolean = false, outcome: String? = null,
        payment: BuyerTrackingPayment? = null) = BuyerTracking("a".repeat(64), status, stage, assigned,
        if (assigned) "Ana" else null, outcome, null, null, 1_800_000_000_000, payment = payment)
    private fun show(value: BuyerTracking) = compose.setContent {
        ChaskiTheme { BuyerTrackingContent(BuyerTrackingUiState(false, value), {}, {}, {}, mapEnabled = false) }
    }
    @Test fun withoutRiderShowsStateWithoutMap() {
        show(tracking("READY_FOR_PICKUP", "SEARCHING_RIDER"))
        compose.onNodeWithText("Tu pedido está listo").assertIsDisplayed()
        compose.onNodeWithContentDescription("Centrar el mapa").assertDoesNotExist()
    }
    @Test fun missingLocationAndEtaAreExplicitAfterPickup() {
        show(tracking("IN_DELIVERY", "ON_THE_WAY", true))
        compose.onNodeWithText("Llegada estimada no disponible").assertIsDisplayed()
        compose.onNodeWithText("Esperando la primera ubicación del repartidor.").assertIsDisplayed()
    }
    @Test fun unsuccessfulDeliveryIsNotShownAsDelivered() {
        show(tracking("COMPLETED", "COMPLETED", true, "UNSUCCESSFUL"))
        compose.onNodeWithText("Entrega no exitosa").assertIsDisplayed()
        compose.onNodeWithText("Entregado").assertDoesNotExist()
    }
    @Test fun deliveredUnderReviewNeverClaimsPayment() {
        show(tracking("COMPLETED", "COMPLETED", true, "SUCCESS", BuyerTrackingPayment(OrderPaymentMethod.CASH_ON_DELIVERY,
            OrderPaymentStatus.PENDING, 4680, null, true, false, null)))
        compose.onNodeWithText("Pago en revisión").assertIsDisplayed()
    }
    @Test fun unavailableTrackingOffersRetryAndDetail() {
        var retries = 0
        compose.setContent { ChaskiTheme {
            BuyerTrackingContent(BuyerTrackingUiState(false, message = "Sin conexión"), {}, { retries++ }, {}, mapEnabled = false)
        } }
        compose.onNodeWithText("Sin conexión").assertIsDisplayed()
        compose.onNodeWithText("Reintentar").performClick()
        compose.runOnIdle { assertEquals(1, retries) }
    }
}
