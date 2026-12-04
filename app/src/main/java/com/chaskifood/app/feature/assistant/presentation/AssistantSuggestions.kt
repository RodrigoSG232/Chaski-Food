package com.chaskifood.app.feature.assistant.presentation

import com.chaskifood.app.feature.assistant.domain.AssistantMessage
import java.math.BigDecimal

internal data class AssistantSuggestion(val label: String, val message: String = label)

/** Follow-ups carry the visible cards' context: callable history contains text, not product/store cards. */
internal fun assistantSuggestions(messages: List<AssistantMessage>): List<AssistantSuggestion> {
    val lastReply = messages.lastOrNull { !it.fromUser }
    if (!lastReply?.offers.isNullOrEmpty()) {
        val offers = checkNotNull(lastReply).offers
        val products = offers.joinToString { "«${it.productName}» de «${it.storeName}»" }
        val cheapest = offers.minOf { it.priceMinor }
        return buildList {
            if (cheapest > 1) {
                val price = BigDecimal.valueOf(cheapest, 2).toPlainString()
                add(AssistantSuggestion("Algo más económico",
                    "¿Tienes opciones de comida por menos de S/ $price? Mantén las preferencias que indiqué."))
            }
            add(AssistantSuggestion("Otro tipo de comida",
                "Quiero otro tipo de comida, distinto de $products. Mantén el presupuesto y las preferencias que indiqué."))
            add(AssistantSuggestion("Más opciones",
                "Muéstrame otras opciones de comida distintas de $products, con el mismo presupuesto y preferencias. Si no hay más opciones disponibles, indícamelo."))
        }
    }
    if (!lastReply?.stores.isNullOrEmpty()) {
        val stores = checkNotNull(lastReply).stores.joinToString { "«${it.name}»" }
        return listOf(
            AssistantSuggestion("¿Qué puedo comer allí?",
                "¿Qué puedo comer en $stores? Recomiéndame productos disponibles respetando mi presupuesto y preferencias."),
            AssistantSuggestion("Opciones económicas",
                "Muéstrame las opciones de comida más económicas de $stores. Respeta el presupuesto y las preferencias que indiqué."),
            AssistantSuggestion("Otros locales",
                "¿Hay otros locales abiertos con cobertura para mi dirección, diferentes de $stores? Si no hay más en el catálogo consultado, indícamelo."),
        )
    }
    return listOf(
        AssistantSuggestion("Almuerzo por menos de S/ 25"),
        AssistantSuggestion("¿Qué locales están abiertos?"),
    )
}
