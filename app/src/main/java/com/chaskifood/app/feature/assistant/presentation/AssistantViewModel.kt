package com.chaskifood.app.feature.assistant.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chaskifood.app.feature.assistant.domain.*
import com.chaskifood.app.feature.cart.data.CartSessionSource
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class AssistantUiState(val input: String = "", val messages: List<AssistantMessage> = emptyList(),
    val sending: Boolean = false, val error: String? = null, val canRetry: Boolean = false)

@HiltViewModel
internal class AssistantViewModel @Inject constructor(
    private val repository: AssistantRepository, private val sessions: CartSessionSource,
) : ViewModel() {
    private val mutable = MutableStateFlow(AssistantUiState())
    val state = mutable.asStateFlow()
    private var job: Job? = null
    private var pending: AssistantRequest? = null
    private var session = sessions.current()
    init {
        viewModelScope.launch {
            sessions.sessions.collect { next ->
                if (next != session) {
                    job?.cancel(); session = next; pending = null
                    mutable.value = AssistantUiState(error = "La sesión cambió. La conversación anterior se cerró.")
                }
            }
        }
    }
    fun input(text: String) { mutable.update { it.copy(input = text.take(1000)) } }
    fun send(text: String = mutable.value.input) {
        val message = text.trim()
        if (message.isBlank() || mutable.value.sending) return
        val request = AssistantRequest(UUID.randomUUID().toString(), message, mutable.value.messages.takeLast(8))
        pending = request
        mutable.update { it.copy(input = "", messages = it.messages + AssistantMessage(request.requestId, message, true)) }
        execute(request)
    }
    fun retry() { if (!mutable.value.sending) pending?.let(::execute) }
    private fun execute(request: AssistantRequest) {
        val expected = sessions.current()
        if (expected.uid == null || expected != session) {
            mutable.update { it.copy(error = "Inicia sesión para usar el asistente.", sending = false) }; return
        }
        mutable.update { it.copy(sending = true, error = null, canRetry = false) }
        job = viewModelScope.launch {
            try {
                val reply = repository.send(request)
                if (!sessions.isCurrent(expected)) return@launch
                mutable.update { it.copy(sending = false, messages = (it.messages + AssistantMessage(
                    UUID.randomUUID().toString(), reply.text, false, reply.offers, reply.fromGemini)).takeLast(40)) }
                pending = null
            } catch (c: CancellationException) { throw c }
            catch (e: Exception) {
                if (sessions.isCurrent(expected)) mutable.update { it.copy(sending = false, canRetry = (e as? AssistantUnavailable)?.retryable == true,
                    error = (e as? AssistantUnavailable)?.message ?: "No pudimos consultar el asistente.") }
            }
        }
    }
}
