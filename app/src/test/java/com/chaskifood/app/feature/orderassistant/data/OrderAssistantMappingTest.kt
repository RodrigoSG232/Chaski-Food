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

    @Test
    fun `maps persisted exchanges into stable chat messages`() {
        val messages = mapOrderAssistantHistory(mapOf(
            "contractVersion" to 1,
            "orderId" to "order_123",
            "exchanges" to listOf(mapOf(
                "requestId" to "request_1",
                "question" to "¿Cuánto falta?",
                "answer" to "El pedido continúa en preparación.",
                "createdAtEpochMillis" to 3_000L,
            )),
        ), "order_123")
        assertEquals(2, messages.size)
        assertEquals("request_1:user", messages[0].id)
        assertEquals(true, messages[0].fromUser)
        assertEquals("request_1:assistant", messages[1].id)
        assertEquals(false, messages[1].fromUser)
    }

    @Test
    fun `rejects history for another order or duplicated exchanges`() {
        val exchange = mapOf(
            "requestId" to "request_1",
            "question" to "Estado",
            "answer" to "En preparación",
            "createdAtEpochMillis" to 3_000L,
        )
        assertThrows(IllegalArgumentException::class.java) {
            mapOrderAssistantHistory(mapOf(
                "contractVersion" to 1,
                "orderId" to "other",
                "exchanges" to emptyList<Any>(),
            ), "order_123")
        }
        assertThrows(IllegalStateException::class.java) {
            mapOrderAssistantHistory(mapOf(
                "contractVersion" to 1,
                "orderId" to "order_123",
                "exchanges" to listOf(exchange, exchange),
            ), "order_123")
        }
    }
}
