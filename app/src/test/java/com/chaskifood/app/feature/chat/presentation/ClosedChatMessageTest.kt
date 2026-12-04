package com.chaskifood.app.feature.chat.presentation

import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClosedChatMessageTest {
    @Test fun featureDisabledIsNotPresentedAsFinishedDelivery() {
        val disabled = closedChatMessage("FEATURE_DISABLED")
        assertNotEquals(closedChatMessage("DELIVERY_FINISHED"), disabled)
        assertTrue(disabled.contains("desactivó"))
    }

    @Test fun releaseAndUnknownReasonsKeepTheirTexts() {
        assertTrue(closedChatMessage("RIDER_RELEASED").contains("repartidor anterior"))
        assertTrue(closedChatMessage(null).contains("La entrega terminó"))
    }
}
