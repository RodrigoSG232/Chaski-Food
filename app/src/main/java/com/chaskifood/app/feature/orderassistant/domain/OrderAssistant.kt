package com.chaskifood.app.feature.orderassistant.domain

data class OrderAssistantMessage(
    val id: String,
    val text: String,
    val fromUser: Boolean,
) {
    init {
        require(id.isNotBlank())
        require(text.isNotBlank() && text.length <= 1_500)
    }
}

data class OrderAssistantRequest(
    val requestId: String,
    val orderId: String,
    val text: String,
    val history: List<OrderAssistantMessage>,
) {
    init {
        require(requestId.isNotBlank() && orderId.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        require(text.isNotBlank() && text.length <= 1_000 && history.size <= 8)
    }
}

data class OrderAssistantOrder(
    val orderId: String,
    val status: String,
    val updatedAtEpochMillis: Long,
) {
    init {
        require(orderId.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        require(status.isNotBlank() && status.length <= 40)
        require(updatedAtEpochMillis > 0)
    }
}

data class OrderAssistantAnswer(
    val text: String,
    val order: OrderAssistantOrder,
    val generatedAtEpochMillis: Long,
) {
    init {
        require(text.isNotBlank() && text.length <= 1_500)
        require(generatedAtEpochMillis > 0)
    }
}

interface OrderAssistantRepository {
    suspend fun send(request: OrderAssistantRequest): OrderAssistantAnswer
    suspend fun loadHistory(orderId: String): List<OrderAssistantMessage>
    suspend fun clearHistory(orderId: String)
}

class OrderAssistantUnavailable(
    message: String,
    val retryable: Boolean = false,
) : Exception(message)
