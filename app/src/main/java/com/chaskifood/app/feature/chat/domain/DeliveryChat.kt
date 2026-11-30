package com.chaskifood.app.feature.chat.domain

import kotlinx.coroutines.flow.Flow

/** HU25: one conversation per order AND assignment; the server decides availability, sender, time and order. */
sealed interface ChatAvailability {
    /** Feature not enabled (CHASKI_DELIVERY_CHAT): never a functional chat for buyers. */
    data object Unavailable : ChatAvailability
    /** No accepted assignment yet (or released): nothing to write to. */
    data object NotStarted : ChatAvailability
    data class Open(val chatId: String, val riderName: String?) : ChatAvailability
    data class Closed(val chatId: String, val reason: String?) : ChatAvailability
}

data class ChatMessage(val messageId: String, val sequence: Long, val fromBuyer: Boolean, val text: String, val createdAtEpochMillis: Long?) {
    /** Server ids of buyer messages are "BUYER_<clientMessageId>": lets the screen match its own pending sends. */
    val clientMessageId: String? get() = messageId.removePrefix("BUYER_").takeIf { fromBuyer && messageId.startsWith("BUYER_") }
}

/** Live view of the conversation document + its last messages (listener bound to the screen lifecycle). */
data class ChatSnapshot(val status: String, val closedReason: String?, val messages: List<ChatMessage>, val hasOlder: Boolean)

sealed interface ChatResult<out T> {
    data class Ok<T>(val value: T) : ChatResult<T>
    data class Refused(val code: String) : ChatResult<Nothing>
    data object NotFound : ChatResult<Nothing>
    data object AccessDenied : ChatResult<Nothing>
    data object StaleSession : ChatResult<Nothing>
    /** No authoritative answer: the message MAY have reached the server. */
    data object Unavailable : ChatResult<Nothing>
}

/**
 * The server-side listener was refused (PERMISSION_DENIED): the buyer lost authorization to this conversation
 * (released/replaced assignment, other account, revoked access). It is NOT a network failure.
 */
class ChatAccessLost : Exception("CHAT_ACCESS_LOST")

const val MAX_CHAT_MESSAGE = 500

interface DeliveryChatRepository {
    suspend fun availability(orderId: String): ChatResult<ChatAvailability>
    /** [chatId] binds the send (and its retries) to the conversation it was written in: 409 CHAT_CHANGED otherwise. */
    suspend fun send(orderId: String, chatId: String, clientMessageId: String, text: String): ChatResult<ChatMessage>
    /** Server-confirmed snapshots only (D3): cached data of a previous session is never shown. */
    fun observe(chatId: String, limit: Int): Flow<ChatSnapshot>
}
