@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.chaskifood.app.feature.chat.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chaskifood.app.core.network.NetworkStatus
import com.chaskifood.app.feature.chat.domain.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

/** Local send state; only the server listener turns a message into "Enviado". */
enum class SendState { SENDING, UNCERTAIN, REJECTED, OFFLINE }
data class OutgoingMessage(val clientMessageId: String, val text: String, val state: SendState)

sealed interface ChatScreenState {
    data object Loading : ChatScreenState
    data object Unavailable : ChatScreenState
    data object NotStarted : ChatScreenState
    /** Closed: messages are NOT shown afterwards (approved policy), only the reason. */
    data class Closed(val reason: String?) : ChatScreenState
    data class Open(val riderName: String?, val messages: List<ChatMessage>, val hasOlder: Boolean) : ChatScreenState
    data class Error(val message: String) : ChatScreenState
}

data class DeliveryChatUiState(val screen: ChatScreenState = ChatScreenState.Loading, val outgoing: List<OutgoingMessage> = emptyList(),
    val draft: String = "", val limitReached: Boolean = false, val online: Boolean = true)

@HiltViewModel
class DeliveryChatViewModel @Inject constructor(
    private val repository: DeliveryChatRepository, saved: SavedStateHandle, network: NetworkStatus,
) : ViewModel() {
    private val orderId = saved.get<String>("orderId").orEmpty()
    private val _state = MutableStateFlow(DeliveryChatUiState())
    val state = _state.asStateFlow()
    private var listener: Job? = null
    private var chatId: String? = null
    private var limit = PAGE

    init {
        viewModelScope.launch { network.online.collect { online -> _state.update { it.copy(online = online) } } }
        refresh()
    }

    /** Re-reads availability (also after a release: a new assignment means a NEW conversation). */
    fun refresh() = viewModelScope.launch {
        when (val r = repository.availability(orderId)) {
            is ChatResult.Ok -> when (val a = r.value) {
                ChatAvailability.Unavailable -> show(ChatScreenState.Unavailable)
                ChatAvailability.NotStarted -> show(ChatScreenState.NotStarted)
                is ChatAvailability.Closed -> show(ChatScreenState.Closed(a.reason))
                is ChatAvailability.Open -> listen(a.chatId, a.riderName)
            }
            ChatResult.Unavailable -> show(ChatScreenState.Error("No pudimos abrir la conversación. Revisa tu conexión."))
            else -> show(ChatScreenState.Error("No tienes acceso a esta conversación."))
        }
    }

    private fun show(screen: ChatScreenState) {
        listener?.cancel(); listener = null; chatId = null
        _state.update { it.copy(screen = screen, outgoing = if (screen is ChatScreenState.Open) it.outgoing else emptyList()) }
    }

    private fun listen(id: String, riderName: String?) {
        if (chatId == id && listener?.isActive == true) return
        listener?.cancel(); chatId = id
        // Pending sends of ANOTHER conversation (previous assignment) never move to the new one.
        _state.update { it.copy(outgoing = emptyList(), limitReached = false) }
        listener = viewModelScope.launch {
            repository.observe(id, limit).catch { show(ChatScreenState.Error("La conversación ya no está disponible.")) }.collect { snap ->
                if (snap.status != "OPEN") { show(ChatScreenState.Closed(snap.closedReason)); return@collect }
                val confirmed = snap.messages.mapNotNull { it.clientMessageId }.toSet()
                _state.update { s -> s.copy(screen = ChatScreenState.Open(riderName, snap.messages, snap.hasOlder),
                    outgoing = s.outgoing.filterNot { it.clientMessageId in confirmed }) }
            }
        }
    }

    fun loadOlder() { val id = chatId ?: return; val rider = (_state.value.screen as? ChatScreenState.Open)?.riderName
        limit += PAGE; listener?.cancel(); listener = null; chatId = null; listen(id, rider) }

    fun edit(text: String) { if (text.length <= MAX_CHAT_MESSAGE) _state.update { it.copy(draft = text) } }

    fun send() {
        val text = _state.value.draft.trim()
        if (text.isEmpty() || _state.value.limitReached || _state.value.screen !is ChatScreenState.Open) return
        val message = OutgoingMessage(UUID.randomUUID().toString(), text, SendState.SENDING)
        _state.update { it.copy(draft = "", outgoing = it.outgoing + message) }
        deliver(message)
    }

    /** Explicit retry with the SAME clientMessageId and text: the server never stores it twice. */
    fun retry(clientMessageId: String) { _state.value.outgoing.firstOrNull { it.clientMessageId == clientMessageId }?.let { deliver(it) } }
    fun discard(clientMessageId: String) = _state.update { s -> s.copy(outgoing = s.outgoing.filterNot { it.clientMessageId == clientMessageId }) }

    private fun deliver(message: OutgoingMessage) {
        if (!_state.value.online) { mark(message.clientMessageId, SendState.OFFLINE); return } // nothing was sent
        mark(message.clientMessageId, SendState.SENDING)
        viewModelScope.launch {
            when (val r = repository.send(orderId, message.clientMessageId, message.text)) {
                is ChatResult.Ok -> Unit // the listener confirms it ("Enviado")
                is ChatResult.Refused -> when (r.code) {
                    "CHAT_LIMIT_REACHED" -> { mark(message.clientMessageId, SendState.REJECTED); _state.update { it.copy(limitReached = true) } }
                    "CHAT_CLOSED", "CHAT_UNAVAILABLE" -> { mark(message.clientMessageId, SendState.REJECTED); refresh() }
                    else -> mark(message.clientMessageId, SendState.REJECTED)
                }
                ChatResult.Unavailable -> mark(message.clientMessageId, SendState.UNCERTAIN)
                else -> { mark(message.clientMessageId, SendState.REJECTED); refresh() }
            }
        }
    }

    private fun mark(id: String, state: SendState) =
        _state.update { s -> s.copy(outgoing = s.outgoing.map { if (it.clientMessageId == id) it.copy(state = state) else it }) }

    private companion object { const val PAGE = 50 }
}
