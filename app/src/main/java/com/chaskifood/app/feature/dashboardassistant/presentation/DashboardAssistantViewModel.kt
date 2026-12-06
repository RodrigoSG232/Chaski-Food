package com.chaskifood.app.feature.dashboardassistant.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chaskifood.app.feature.dashboard.domain.DashboardContext
import com.chaskifood.app.feature.dashboardassistant.domain.*
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class DashboardAssistantUiState(
    val days: Int = 7,
    val oneStore: Boolean = false,
    val authorized: Boolean = false,
    val input: String = "",
    val messages: List<AnalysisMessage> = emptyList(),
    val sending: Boolean = false,
    val error: String? = null,
    val canRetry: Boolean = false,
)

@HiltViewModel
internal class DashboardAssistantViewModel @Inject constructor(
    private val repository: DashboardAnalysisRepository,
    private val access: DashboardAnalysisAccess,
    savedState: SavedStateHandle,
) : ViewModel() {
    private val businessId = savedState.get<String>("businessId").orEmpty()
    private val days = savedState.get<Int>("days") ?: 7
    private val storeId = savedState.get<String>("selectedStoreId")
    private val mutable = MutableStateFlow(DashboardAssistantUiState(days = days, oneStore = storeId != null))
    val state = mutable.asStateFlow()
    private var context: DashboardContext? = null
    private var job: Job? = null
    private var pending: DashboardAnalysisRequest? = null
    private var generation = 0L

    init {
        val id = Regex("[A-Za-z0-9_-]{1,128}")
        if (!id.matches(businessId) || days !in setOf(7, 30, 90) || (storeId != null && !id.matches(storeId))) {
            mutable.update { it.copy(error = "No se pudo identificar el dashboard.") }
        } else viewModelScope.launch {
            access.observe(businessId, storeId).collect { next ->
                if (next != context || (next == null && mutable.value.error == null)) {
                    generation++; job?.cancel(); pending = null; context = next
                    mutable.value = DashboardAssistantUiState(days = days, oneStore = storeId != null,
                        authorized = next != null, error = if (next == null) "No hay autorización vigente para consultar estos indicadores." else null)
                }
            }
        }
    }

    fun input(value: String) { mutable.update { it.copy(input = value.take(1000)) } }

    fun send(value: String = mutable.value.input) {
        val text = value.trim()
        if (text.isBlank() || text.length > 1000 || mutable.value.sending || !mutable.value.authorized) return
        val expected = context ?: return
        if (access.current(businessId, storeId) != expected) { revoke(); return }
        val request = DashboardAnalysisRequest(UUID.randomUUID().toString(), expected, days, storeId,
            text, mutable.value.messages.takeLast(8))
        pending = request
        mutable.update { it.copy(input = "", messages = (it.messages + AnalysisMessage(request.requestId, text, true)).takeLast(40)) }
        execute(request)
    }

    fun retry() { if (!mutable.value.sending && mutable.value.authorized) pending?.let(::execute) }

    fun newConversation() {
        generation++; job?.cancel(); pending = null
        mutable.update { it.copy(input = "", messages = emptyList(), sending = false, error = null, canRetry = false) }
    }

    private fun revoke() {
        generation++; job?.cancel(); pending = null; context = null
        mutable.value = DashboardAssistantUiState(days = days, oneStore = storeId != null,
            error = "La autorización cambió. Vuelve al dashboard.")
    }

    private fun execute(request: DashboardAnalysisRequest) {
        if (context != request.context || access.current(businessId, storeId) != request.context) { revoke(); return }
        val ticket = generation
        mutable.update { it.copy(sending = true, error = null, canRetry = false) }
        job = viewModelScope.launch {
            try {
                val answer = repository.send(request)
                if (ticket != generation || context != request.context || access.current(businessId, storeId) != request.context) return@launch
                mutable.update { it.copy(sending = false,
                    messages = (it.messages + AnalysisMessage("${request.requestId}:answer", answer.text, false)).takeLast(40)) }
                pending = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (ticket != generation || context != request.context || access.current(businessId, storeId) != request.context) return@launch
                val failure = error as? DashboardAnalysisUnavailable
                if (failure?.denied == true) { revoke(); return@launch }
                mutable.update { it.copy(sending = false, error = failure?.message ?: "No pudimos analizar los indicadores.",
                    canRetry = failure?.retryable == true) }
            }
        }
    }
}
