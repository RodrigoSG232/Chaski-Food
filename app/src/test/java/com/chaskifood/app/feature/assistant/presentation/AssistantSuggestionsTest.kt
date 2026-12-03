package com.chaskifood.app.feature.assistant.presentation

import com.chaskifood.app.feature.assistant.domain.AssistantMessage
import com.chaskifood.app.feature.assistant.domain.AssistantOffer
import com.chaskifood.app.feature.assistant.domain.AssistantStore
import org.junit.Assert.*
import org.junit.Test

class AssistantSuggestionsTest {
    @Test fun `food follow-ups use the lowest exact price and identify the previously suggested food`() {
        val offers = listOf(
            AssistantOffer("store", "a", "Local A", "Plato A", 1550),
            AssistantOffer("store", "b", "Local A", "Plato B", 2099),
        )
        val suggestions = assistantSuggestions(listOf(AssistantMessage("reply", "Opciones", false, offers)))
        val cheaper = suggestions.single { it.label == "Algo más económico" }.message
        assertTrue(cheaper.contains("menos de S/ 15.50")); assertFalse(cheaper.contains("20.99"))
        val alternatives = suggestions.single { it.label == "Más opciones" }.message
        for (offer in offers) {
            assertTrue(alternatives.contains(offer.productName)); assertTrue(alternatives.contains(offer.storeName))
        }
        assertTrue(suggestions.all { it.message.length in 1..1000 })
        val cent = offers.first().copy(priceMinor = 1)
        assertFalse(assistantSuggestions(listOf(AssistantMessage("cent", "Opción", false, listOf(cent))))
            .any { it.label == "Algo más económico" })
    }

    @Test fun `store follow-ups carry the latest stores within the request limit and clear with the conversation`() {
        val old = AssistantMessage("food", "Comida", false,
            listOf(AssistantOffer("old", "product", "Local anterior", "Plato anterior", 2000)))
        val stores = (1..5).map { AssistantStore("store-$it", "Local $it " + "x".repeat(90), it.toDouble()) }
        val latest = AssistantMessage("stores", "Locales", false, stores = stores)
        val suggestions = assistantSuggestions(listOf(old, latest, AssistantMessage("pending", "Gracias", true)))
        for (suggestion in suggestions) {
            assertTrue(suggestion.message.length in 1..1000)
            assertTrue(stores.all { suggestion.message.contains(it.name) })
            assertFalse(suggestion.message.contains("Plato anterior"))
        }
        assertTrue(suggestions.single { it.label == "Otros locales" }.message.contains("diferentes de"))
        val cleared = assistantSuggestions(emptyList())
        assertFalse(cleared.any { suggestion -> stores.any { suggestion.message.contains(it.name) } })
        assertEquals(cleared, assistantSuggestions(listOf(latest, AssistantMessage("thanks", "De nada", false))))
    }
}
