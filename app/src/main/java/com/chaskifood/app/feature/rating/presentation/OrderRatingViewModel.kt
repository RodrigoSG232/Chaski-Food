package com.chaskifood.app.feature.rating.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chaskifood.app.core.network.NetworkStatus
import com.chaskifood.app.feature.rating.domain.DeliveryOutcome
import com.chaskifood.app.feature.rating.domain.OrderRatingRepository
import com.chaskifood.app.feature.rating.domain.PendingRating
import com.chaskifood.app.feature.rating.domain.PendingRatingState
import com.chaskifood.app.feature.rating.domain.RatingDraft
import com.chaskifood.app.feature.rating.domain.RatingResult
import com.chaskifood.app.feature.rating.domain.RatingStatus
import com.chaskifood.app.feature.rating.domain.SubmitOutcome
import com.chaskifood.app.feature.rating.domain.SubmittedRating
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

/** HU27 screen states (j9l6i). Only [Registered] means the server stored the rating. */
sealed interface RatingUiState {
    data object Loading : RatingUiState
    data class Form(val outcome: DeliveryOutcome, val deadlineEpochMillis: Long, val draft: RatingDraft,
        val confirming: Boolean = false, val submitting: Boolean = false, val message: String? = null) : RatingUiState {
        val canReview: Boolean get() = draft.storeScore in 1..5 && (outcome == DeliveryOutcome.UNSUCCESSFUL || draft.deliveryScore != null) &&
            draft.isValid
    }
    /** Saved on this phone, not confirmed. [online]=false: waiting for connection (never shown as "Sincronizando"). */
    data class Pending(val pending: PendingRating, val online: Boolean) : RatingUiState
    data class Registered(val rating: SubmittedRating, val elsewhere: Boolean) : RatingUiState
    data object WindowClosed : RatingUiState
    data object NotRateable : RatingUiState
    data class Unavailable(val message: String) : RatingUiState
}

@HiltViewModel
class OrderRatingViewModel @Inject constructor(
    private val repository: OrderRatingRepository, private val savedState: SavedStateHandle, network: NetworkStatus,
) : ViewModel() {
    private val orderId: String = savedState.get<String>("orderId").orEmpty()
    private val _state = MutableStateFlow<RatingUiState>(RatingUiState.Loading)
    val state = _state.asStateFlow()
    private var eligible: RatingStatus.Eligible? = null
    private var submittedHere = false
    private var loadJob: Job? = null

    /** Stable id of THIS rating attempt: a retry after process death reuses it; a discard starts a new one. */
    private val operationId: String get() = savedState.get<String>(OP) ?: UUID.randomUUID().toString().also { savedState[OP] = it }

    init {
        viewModelScope.launch {
            combine(repository.observePending(orderId), network.online) { pending, online -> pending to online }.collect { (pending, online) ->
                if (pending != null) _state.value = RatingUiState.Pending(pending, online)
                else if (_state.value is RatingUiState.Pending) load() // confirmed or discarded: re-read the server
            }
        }
        load()
    }

    fun load() {
        loadJob?.cancel()
        if (_state.value !is RatingUiState.Form) _state.value = RatingUiState.Loading
        loadJob = viewModelScope.launch {
            if (_state.value is RatingUiState.Pending) return@launch
            _state.value = when (val r = repository.status(orderId)) {
                is RatingResult.Ok -> when (val s = r.value) {
                    is RatingStatus.Eligible -> { eligible = s
                        (_state.value as? RatingUiState.Form)?.copy(outcome = s.outcome, deadlineEpochMillis = s.deadlineEpochMillis)
                            ?: RatingUiState.Form(s.outcome, s.deadlineEpochMillis, RatingDraft(0, null, null)) }
                    is RatingStatus.Rated -> RatingUiState.Registered(s.rating, elsewhere = !submittedHere)
                    RatingStatus.WindowClosed -> RatingUiState.WindowClosed
                    RatingStatus.NotRateable -> RatingUiState.NotRateable
                }
                RatingResult.NotFound -> RatingUiState.NotRateable
                // D3: offline nothing private is shown from cache; the rating cannot start without a server answer.
                else -> RatingUiState.Unavailable("No pudimos consultar el pedido. Revisa tu conexión y vuelve a intentarlo.")
            }
        }
    }

    fun edit(draft: RatingDraft) { (_state.value as? RatingUiState.Form)?.let { _state.value = it.copy(draft = draft, message = null) } }
    fun review(confirming: Boolean) { (_state.value as? RatingUiState.Form)?.takeIf { it.canReview || !confirming }?.let { _state.value = it.copy(confirming = confirming) } }

    fun submit() {
        val form = _state.value as? RatingUiState.Form ?: return
        val eligibility = eligible ?: return
        if (!form.canReview || form.submitting) return
        _state.value = form.copy(submitting = true, message = null)
        submittedHere = true
        viewModelScope.launch {
            when (val r = repository.submit(orderId, operationId, form.draft, eligibility)) {
                is RatingResult.Ok -> when (val outcome = r.value) {
                    is SubmitOutcome.Registered -> { savedState.remove<String>(OP); _state.value = RatingUiState.Registered(outcome.rating, false) }
                    SubmitOutcome.AlreadyRatedDifferently -> load()
                    SubmitOutcome.WindowClosed -> _state.value = RatingUiState.WindowClosed
                    SubmitOutcome.NotRateable -> _state.value = RatingUiState.NotRateable
                    SubmitOutcome.DeliveryScoreRequired, SubmitOutcome.Invalid ->
                        _state.value = form.copy(submitting = false, confirming = false, message = "Revisa las puntuaciones.")
                }
                // Unknown result: the pending row (observed above) takes over the screen; nothing claims "not registered".
                RatingResult.Unavailable -> Unit
                RatingResult.NotFound -> _state.value = RatingUiState.NotRateable
                RatingResult.AuthenticationRequired, RatingResult.StaleSession ->
                    _state.value = RatingUiState.Unavailable("Tu sesión cambió. Vuelve a entrar para valorar este pedido.")
            }
        }
    }

    fun retryPending() = viewModelScope.launch { repository.retryPending(orderId) }

    /** Local only: a rating the server may already have stored is never reverted by discarding it here. */
    fun discardPending() = viewModelScope.launch {
        repository.discardPending(orderId)
        savedState.remove<String>(OP)
        _state.value = RatingUiState.Loading
        load()
    }

    private companion object { const val OP = "rating_operation_id" }
}

/** Text of the pending row, honest about what is known. */
fun pendingMessage(p: PendingRating, online: Boolean): String = when (p.state) {
    PendingRatingState.PENDING -> if (online) "Sincronizando… Aún no está registrada."
        else "Sin conexión. Guardamos tu valoración en este teléfono y la enviaremos cuando haya red; no podemos garantizar que sea antes del plazo."
    PendingRatingState.FAILED -> "No pudimos confirmar el envío después de varios intentos. Es posible que ya se haya registrado; reintenta para comprobarlo."
    PendingRatingState.EXPIRED -> "El plazo para valorar terminó antes de poder enviarla. No se registró."
    PendingRatingState.CONFLICT -> "Este pedido ya tiene otra valoración registrada (por ejemplo, desde otro dispositivo)."
    PendingRatingState.REJECTED -> "El pedido ya no admite valoración."
}
