package com.chaskifood.app.feature.assistant.domain

internal data class AssistantOffer(val storeId: String, val productId: String, val storeName: String,
    val productName: String, val priceMinor: Long)
internal data class AssistantMessage(val id: String, val text: String, val fromUser: Boolean,
    val offers: List<AssistantOffer> = emptyList(), val fromGemini: Boolean = false)
internal data class AssistantRequest(val requestId: String, val text: String, val history: List<AssistantMessage>)
internal data class AssistantAnswer(val text: String, val offers: List<AssistantOffer>, val fromGemini: Boolean)

internal interface AssistantRepository {
    suspend fun send(request: AssistantRequest): AssistantAnswer
}

internal class AssistantUnavailable(message: String, val retryable: Boolean = false) : Exception(message)
