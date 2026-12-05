package com.chaskifood.app.feature.orderassistant.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chaskifood.app.feature.cart.data.CartSessionSource
import com.chaskifood.app.feature.orderassistant.domain.OrderAssistantMessage
import com.chaskifood.app.feature.orderassistant.domain.OrderAssistantRepository
import com.chaskifood.app.feature.orderassistant.domain.OrderAssistantRequest
import com.chaskifood.app.feature.orderassistant.domain.OrderAssistantUnavailable
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class OrderAssistantUiState(
    val orderId: String,
    val input: String = "",
    val messages: List<OrderAssistantMessage> = emptyList(),
    val loadingHistory: Boolean = true,
    val clearingHistory: Boolean = false,
    val sending: Boolean = false,
    val error: String? = null,
    val canRetry: Boolean = false,
    val orderStatus: String? = null,
    val orderUpdatedAtEpochMillis: Long? = null,
)

@HiltViewModel
internal class OrderAssistantViewModel @Inject constructor(
    private val repository: OrderAssistantRepository,
    private val sessions: CartSessionSource,
    savedState: SavedStateHandle,
) : ViewModel() {
    private val orderId = savedState.get<String>("orderId")
        ?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,128}")) }
        .orEmpty()
    private val mutable = MutableStateFlow(OrderAssistantUiState(
        orderId = orderId,
        error = if (orderId.isBlank()) "No se pudo identificar el pedido." else null,
    ))
    val state = mutable.asStateFlow()
    private var job: Job? = null
    private var historyJob: Job? = null
    private var pending: OrderAssistantRequest? = null

    init {
        loadHistory()
        viewModelScope.launch {
            sessions.sessions.drop(1).collect {
                job?.cancel()
                historyJob?.cancel()
                pending = null
                mutable.value = OrderAssistantUiState(
                    orderId = orderId,
                    loadingHistory = it.uid != null && orderId.isNotBlank(),
                    error = if (it.uid == null) "Inicia sesión para consultar tu pedido." else null,
                )
                if (it.uid != null && orderId.isNotBlank()) loadHistory()
            }
        }
    }

    fun input(value: String) {
        mutable.update { it.copy(input = value.take(1_000)) }
    }

    fun send(value: String = mutable.value.input) {
        val text = value.trim()
        if (orderId.isBlank() || text.isBlank() || mutable.value.sending ||
            mutable.value.loadingHistory || mutable.value.clearingHistory) return
        val request = OrderAssistantRequest(
            requestId = UUID.randomUUID().toString(),
            orderId = orderId,
            text = text,
            history = mutable.value.messages.takeLast(8),
        )
        pending = request
        mutable.update {
            it.copy(
                input = "",
                messages = (it.messages + OrderAssistantMessage(request.requestId, text, fromUser = true)).takeLast(40),
            )
        }
        execute(request)
    }

    fun retry() {
        if (mutable.value.sending || mutable.value.loadingHistory || mutable.value.clearingHistory) return
        pending?.let(::execute) ?: loadHistory()
    }

    fun clearHistory() {
        if (orderId.isBlank() || mutable.value.messages.isEmpty() || mutable.value.sending ||
            mutable.value.loadingHistory || mutable.value.clearingHistory) return
        val expectedSession = sessions.current()
        if (expectedSession.uid == null) {
            mutable.update { it.copy(error = "Inicia sesión para consultar tu pedido.") }
            return
        }
        mutable.update { it.copy(clearingHistory = true, error = null, canRetry = false) }
        historyJob = viewModelScope.launch {
            try {
                repository.clearHistory(orderId)
                if (!sessions.isCurrent(expectedSession)) return@launch
                pending = null
                mutable.update { it.copy(messages = emptyList(), clearingHistory = false) }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                if (sessions.isCurrent(expectedSession)) {
                    mutable.update {
                        it.copy(
                            clearingHistory = false,
                            error = (error as? OrderAssistantUnavailable)?.message
                                ?: "No pudimos borrar la conversación.",
                            canRetry = false,
                        )
                    }
                }
            }
        }
    }

    private fun loadHistory() {
        if (orderId.isBlank()) {
            mutable.update { it.copy(loadingHistory = false) }
            return
        }
        val expectedSession = sessions.current()
        if (expectedSession.uid == null) {
            mutable.update { it.copy(loadingHistory = false, error = "Inicia sesión para consultar tu pedido.") }
            return
        }
        mutable.update { it.copy(loadingHistory = true, error = null, canRetry = false) }
        historyJob = viewModelScope.launch {
            try {
                val messages = repository.loadHistory(orderId)
                if (!sessions.isCurrent(expectedSession)) return@launch
                mutable.update { it.copy(messages = messages.takeLast(40), loadingHistory = false) }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                if (sessions.isCurrent(expectedSession)) {
                    mutable.update {
                        it.copy(
                            loadingHistory = false,
                            error = (error as? OrderAssistantUnavailable)?.message
                                ?: "No pudimos recuperar la conversación.",
                            canRetry = (error as? OrderAssistantUnavailable)?.retryable == true,
                        )
                    }
                }
            }
        }
    }

    private fun execute(request: OrderAssistantRequest) {
        val expectedSession = sessions.current()
        if (expectedSession.uid == null || !sessions.isCurrent(expectedSession)) {
            mutable.update { it.copy(error = "Inicia sesión para consultar tu pedido.") }
            return
        }
        mutable.update { it.copy(sending = true, error = null, canRetry = false) }
        job = viewModelScope.launch {
            try {
                val answer = repository.send(request)
                if (!sessions.isCurrent(expectedSession) || answer.order.orderId != orderId) return@launch
                mutable.update {
                    it.copy(
                        sending = false,
                        messages = (it.messages + OrderAssistantMessage(
                            UUID.randomUUID().toString(), answer.text, fromUser = false,
                        )).takeLast(40),
                        orderStatus = answer.order.status,
                        orderUpdatedAtEpochMillis = answer.order.updatedAtEpochMillis,
                    )
                }
                pending = null
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                if (sessions.isCurrent(expectedSession)) {
                    mutable.update {
                        it.copy(
                            sending = false,
                            error = (error as? OrderAssistantUnavailable)?.message
                                ?: "No pudimos consultar el asistente de pedidos.",
                            canRetry = (error as? OrderAssistantUnavailable)?.retryable == true,
                        )
                    }
                }
            }
        }
    }
}
