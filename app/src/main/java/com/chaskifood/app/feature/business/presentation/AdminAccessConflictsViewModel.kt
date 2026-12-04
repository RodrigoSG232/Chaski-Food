package com.chaskifood.app.feature.business.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chaskifood.app.feature.business.domain.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Resultado combinado: resuelto o conflicto restante, más pedidos que requieren atención si los hubo. */
data class ConflictResolutionResult(val conflictRemaining: Boolean, val ordersNeedingAttention: Int, val affectedOrders: List<AffectedOrder>)

data class AccessConflictsUiState(
    val listLoading: Boolean = true,
    val listError: String? = null,
    val items: List<AccessConflictSummary> = emptyList(),
    val nextCursor: String? = null,
    val loadingMore: Boolean = false,
    val selectedConflictId: String? = null,
    val detailLoading: Boolean = false,
    val detailError: String? = null,
    val detail: AccessConflictDetail? = null,
    val selectedAssignmentId: String? = null,
    val dialogOpen: Boolean = false,
    val reason: String = "",
    val acknowledged: Boolean = false,
    /** Lista devuelta por el servidor en el 409; prevalece sobre la del detalle (es más reciente). */
    val serverAffectedOrders: List<AffectedOrder>? = null,
    val processing: Boolean = false,
    val resolveError: String? = null,
    val result: ConflictResolutionResult? = null,
) {
    val selectedAssignment: ConflictAssignment? get() = detail?.assignments?.firstOrNull { it.assignmentId == selectedAssignmentId }
    val pendingOrders: List<AffectedOrder> get() = serverAffectedOrders ?: selectedAssignment?.affectedOrders.orEmpty()
    val requiresAcknowledgement: Boolean get() = pendingOrders.isNotEmpty() || (selectedAssignment?.ordersWithoutOtherManager ?: 0) > 0
    val reasonValid: Boolean get() = reason.trim().length in REASON_MIN..REASON_MAX
    val canConfirm: Boolean get() = !processing && selectedAssignment != null && reasonValid && (!requiresAcknowledgement || acknowledged)
    companion object { const val REASON_MIN = 10; const val REASON_MAX = 300 }
}

@HiltViewModel
class AdminAccessConflictsViewModel @Inject constructor(
    private val repository: AccessConflictRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(AccessConflictsUiState())
    val state: StateFlow<AccessConflictsUiState> = _state.asStateFlow()
    private var listJob: Job? = null
    private var detailJob: Job? = null

    init { refreshList() }

    fun refreshList() {
        listJob?.cancel()
        _state.update { it.copy(listLoading = true, listError = null) }
        listJob = viewModelScope.launch {
            try {
                val page = repository.list(null)
                _state.update { it.copy(listLoading = false, items = page.items, nextCursor = page.nextCursor) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { _state.update { it.copy(listLoading = false, listError = message(e)) } }
        }
    }

    /** Pagina aunque la página anterior viniera vacía (el servidor filtra candidatos y aún puede quedar cursor). */
    fun loadMore() {
        val cursor = _state.value.nextCursor ?: return
        if (_state.value.loadingMore || _state.value.listLoading) return
        _state.update { it.copy(loadingMore = true, listError = null) }
        listJob = viewModelScope.launch {
            try {
                val page = repository.list(cursor)
                _state.update { s -> s.copy(loadingMore = false, nextCursor = page.nextCursor,
                    items = (s.items + page.items).distinctBy { it.conflictId }) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { _state.update { it.copy(loadingMore = false, listError = message(e)) } }
        }
    }

    fun openConflict(conflictId: String) {
        _state.update { it.copy(selectedConflictId = conflictId, detail = null, selectedAssignmentId = null, result = null) }
        loadDetail()
    }

    fun closeConflict() {
        if (_state.value.processing) return
        detailJob?.cancel()
        _state.update { it.copy(selectedConflictId = null, detail = null, detailError = null, selectedAssignmentId = null,
            dialogOpen = false, result = null) }
    }

    fun loadDetail() {
        val id = _state.value.selectedConflictId ?: return
        detailJob?.cancel()
        _state.update { it.copy(detailLoading = true, detailError = null) }
        detailJob = viewModelScope.launch {
            try {
                val detail = repository.detail(id)
                _state.update { s -> s.copy(detailLoading = false, detail = detail,
                    selectedAssignmentId = s.selectedAssignmentId?.takeIf { sel -> detail.assignments.any { it.assignmentId == sel } }) }
            } catch (e: CancellationException) { throw e }
            catch (e: AccessConflictFailure) {
                // Ya no existe el conflicto (p. ej. tras resolverlo): no es un error si hay resultado que mostrar.
                if (e.code == "CONFLICT_NOT_FOUND") _state.update { it.copy(detailLoading = false, detail = null,
                    detailError = if (it.result == null) "Este conflicto ya no existe." else null) }
                else _state.update { it.copy(detailLoading = false, detailError = message(e)) }
            } catch (e: Exception) { _state.update { it.copy(detailLoading = false, detailError = message(e)) } }
        }
    }

    fun selectAssignment(assignmentId: String) {
        if (_state.value.processing) return
        _state.update { it.copy(selectedAssignmentId = assignmentId, serverAffectedOrders = null, acknowledged = false, result = null) }
    }

    fun openDialog() {
        if (_state.value.selectedAssignment == null) return
        _state.update { it.copy(dialogOpen = true, resolveError = null, acknowledged = false, serverAffectedOrders = null) }
    }
    fun dismissDialog() { if (!_state.value.processing) _state.update { it.copy(dialogOpen = false, resolveError = null) } }
    fun updateReason(value: String) { if (!_state.value.processing) _state.update { it.copy(reason = value.take(AccessConflictsUiState.REASON_MAX + 50)) } }
    fun setAcknowledged(value: Boolean) { if (!_state.value.processing) _state.update { it.copy(acknowledged = value) } }

    fun confirm() {
        val s = _state.value
        if (!s.canConfirm) return
        val detail = s.detail ?: return
        val assignment = s.selectedAssignment ?: return
        _state.update { it.copy(processing = true, resolveError = null) }
        val request = ResolveConflictRequest(detail.conflictId, detail.email, assignment.businessId, detail.revision,
            s.reason.trim(), s.requiresAcknowledgement && s.acknowledged)
        viewModelScope.launch {
            try {
                when (val outcome = repository.resolve(request)) {
                    is ResolveConflictOutcome.Resolved -> {
                        _state.update { it.copy(processing = false, dialogOpen = false, reason = "", acknowledged = false,
                            serverAffectedOrders = null, selectedAssignmentId = null,
                            result = ConflictResolutionResult(outcome.conflictRemaining, outcome.ordersNeedingAttention, outcome.affectedOrders)) }
                        refreshList(); loadDetail()
                    }
                    is ResolveConflictOutcome.ConfirmationRequired -> _state.update { it.copy(processing = false,
                        serverAffectedOrders = outcome.affectedOrders, acknowledged = false,
                        resolveError = "Hay pedidos que quedarían sin responsable. Revisa la lista actual y confirma explícitamente.") }
                }
            } catch (e: CancellationException) { _state.update { it.copy(processing = false) }; throw e }
            catch (e: Exception) {
                _state.update { it.copy(processing = false, resolveError = message(e)) }
                if ((e as? AccessConflictFailure)?.code in setOf("STALE_REVISION", "CONFLICT_NOT_FOUND")) loadDetail()
            }
        }
    }

    private fun message(e: Exception): String = when ((e as? AccessConflictFailure)?.code) {
        "FORBIDDEN" -> "Solo un administrador con correo verificado puede gestionar conflictos."
        "AUTHENTICATION_REQUIRED" -> "La sesión expiró. Vuelve a iniciar sesión."
        "STALE_REVISION" -> "Los permisos cambiaron mientras revisabas. Se actualizó el detalle; vuelve a revisarlo."
        "CONFLICT_NOT_FOUND" -> "El conflicto ya no existe o cambió. Se actualizó el detalle."
        "INVALID_REQUEST" -> "Datos no válidos. Revisa el motivo (10 a 300 caracteres)."
        "OPERATION_ID_REUSED" -> "La operación anterior tenía otros datos. Actualiza y vuelve a intentarlo."
        "INDEX_INCONSISTENT", "RECONCILIATION_REQUIRED", "DATA_INCONSISTENT" -> "Los datos de acceso requieren reconciliación. No se aplicó ningún cambio."
        "RESULT_UNCERTAIN" -> "No se pudo confirmar el resultado. Reintenta: se reutilizará la misma operación, sin duplicarla."
        else -> "No se pudo conectar con el servicio. Inténtalo de nuevo."
    }
}
