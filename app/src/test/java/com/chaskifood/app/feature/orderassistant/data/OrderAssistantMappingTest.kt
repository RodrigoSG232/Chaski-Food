package com.chaskifood.app.feature.orderassistant.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class OrderAssistantMappingTest {
    @Test
    fun `maps a valid versioned reply`() {
        val answer = mapOrderAssistantReply(mapOf(
            "contractVersion" to 1,
            "answer" to " Tu pedido está en preparación. ",
            "order" to mapOf(
                "orderId" to "order_123",
                "status" to "PREPARING",
                "updatedAtEpochMillis" to 2_000L,
            ),
            "generatedAtEpochMillis" to 3_000L,
        ), "order_123")
        assertEquals("Tu pedido está en preparación.", answer.text)
        assertEquals("PREPARING", answer.order.status)
        assertEquals(3_000L, answer.generatedAtEpochMillis)
    }

    @Test
    fun `rejects a reply for another order or an imprecise timestamp`() {
        val base = mapOf(
            "contractVersion" to 1,
            "answer" to "Respuesta",
            "order" to mapOf(
                "orderId" to "other_order",
                "status" to "PREPARING",
                "updatedAtEpochMillis" to 2_000L,
            ),
            "generatedAtEpochMillis" to 3_000L,
        )
        assertThrows(IllegalArgumentException::class.java) { mapOrderAssistantReply(base, "order_123") }
        val imprecise = base + ("order" to ((base["order"] as Map<*, *>) + ("orderId" to "order_123") +
            ("updatedAtEpochMillis" to 2_000.5)))
        assertThrows(IllegalArgumentException::class.java) { mapOrderAssistantReply(imprecise, "order_123") }
    }
}
