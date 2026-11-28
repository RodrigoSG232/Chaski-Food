package com.chaskifood.app.feature.business.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chaskifood.app.core.common.ApiResult
import com.chaskifood.app.feature.business.domain.BusinessRepository
import com.chaskifood.app.feature.business.domain.BusinessRequest
import com.chaskifood.app.feature.business.domain.BusinessStatus
import com.chaskifood.app.feature.business.domain.BusinessStore
import com.chaskifood.app.feature.business.domain.StoreManager
import com.chaskifood.app.feature.business.domain.StoreContinuityRequired
import com.chaskifood.app.feature.business.domain.RevocationResultUncertain
import com.chaskifood.app.feature.business.domain.normalizedRevocationReason
import com.chaskifood.app.feature.business.domain.StoreRepository
import com.chaskifood.app.feature.business.domain.StoreStatus
import com.chaskifood.app.feature.auth.domain.AuthRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface ManageStoresUiState {
    object Loading : ManageStoresUiState
    object NoBusinessFound : ManageStoresUiState
    object NotApproved : ManageStoresUiState
    data class Success(
        val business: BusinessRequest,
        val stores: List<BusinessStore>,
        val managers: List<StoreManager>,
    ) : ManageStoresUiState
    data class Error(val message: String) : ManageStoresUiState
}

@HiltViewModel
class ManageStoresViewModel @Inject constructor(
    private val storeRepository: StoreRepository,
    private val businessRepository: BusinessRepository,
    private val authRepository: AuthRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow<ManageStoresUiState>(ManageStoresUiState.Loading)
    val uiState: StateFlow<ManageStoresUiState> = _uiState.asStateFlow()

    private val _actionMessage = MutableStateFlow<String?>(null)
    val actionMessage: StateFlow<String?> = _actionMessage.asStateFlow()

    private val _saving = MutableStateFlow(false)
    val saving = _saving.asStateFlow()

    private var observation: Job? = null

    init { loadData() }

    fun clearActionMessage() { _actionMessage.value = null }

    /** HU34 (Pencil pjNO4): explicit outcome of the last revocation, so the screen shows the approved state. */
    private val _revocation = MutableStateFlow<RevocationOutcome?>(null)
    val revocation: StateFlow<RevocationOutcome?> = _revocation.asStateFlow()
    fun clearRevocation() { _revocation.value = null }

    fun loadData() {
        observation?.cancel()
        observation = viewModelScope.launch {
            _uiState.value = ManageStoresUiState.Loading
            authRepository.currentUserFlow.collectLatest { user ->
                if (user == null) {
                    _uiState.value = ManageStoresUiState.Error("Usuario no autenticado.")
                } else businessRepository.getBusinessRequest(user.uid).collectLatest { businessResult ->
                    when (businessResult) {
                        is ApiResult.Failure -> _uiState.value = ManageStoresUiState.Error(businessResult.message ?: "No se pudo cargar el negocio.")
                        is ApiResult.Success -> {
                            val business = businessResult.data
                            when {
                                business == null -> _uiState.value = ManageStoresUiState.NoBusinessFound
                                business.status != BusinessStatus.APPROVED -> _uiState.value = ManageStoresUiState.NotApproved
                                else -> combine(storeRepository.getStoresByBusiness(business.id),
                                    storeRepository.getManagersByBusiness(business.id)) { stores, managers ->
                                    when {
                                        stores is ApiResult.Failure -> ManageStoresUiState.Error(stores.message ?: "No se pudieron cargar los locales.")
                                        managers is ApiResult.Failure -> ManageStoresUiState.Error(managers.message ?: "No se pudieron cargar los responsables.")
                                        else -> ManageStoresUiState.Success(business,
                                            (stores as ApiResult.Success).data, (managers as ApiResult.Success).data)
                                    }
                                }.collect { _uiState.value = it }
                            }
                        }
                    }
                }
            }
        }
    }

    fun saveStore(
        id: String,
        businessId: String,
        name: String,
        address: String,
        latitudeStr: String,
        longitudeStr: String,
        phone: String,
        status: StoreStatus,
        imageUrl: String? = null,
        onComplete: () -> Unit,
    ) {
        if (_saving.value) return
        val trimmedName = name.trim()
        val trimmedAddress = address.trim()
        val trimmedPhone = phone.trim()
        val latitude = latitudeStr.toDoubleOrNull()
        val longitude = longitudeStr.toDoubleOrNull()

        if (trimmedName.isBlank() || trimmedAddress.isBlank()) {
            _actionMessage.value = "Por favor completa el nombre y la dirección del local."
            return
        }

        if (latitude == null || longitude == null || !latitude.isFinite() || !longitude.isFinite() ||
            latitude !in -90.0..90.0 || longitude !in -180.0..180.0) {
            _actionMessage.value = "Ingresa coordenadas de latitud y longitud válidas."
            return
        }

        if (trimmedPhone.isBlank() || trimmedPhone.length < 7) {
            _actionMessage.value = "Ingresa un número de teléfono de contacto válido."
            return
        }

        val state = _uiState.value as? ManageStoresUiState.Success ?: return
        if (state.business.id != businessId) { _actionMessage.value = "Negocio no autorizado."; return }
        val existing = state.stores.find { it.id == id }
        if (id.isNotBlank() && existing == null) { _actionMessage.value = "El local ya no está disponible."; return }
        _saving.value = true
        viewModelScope.launch {
            try {
                val store = (existing ?: BusinessStore(businessId = businessId)).copy(
                    id = id,
                    businessId = businessId,
                    name = trimmedName,
                    imageUrl = imageUrl,
                    address = trimmedAddress,
                    latitude = latitude,
                    longitude = longitude,
                    phone = trimmedPhone,
                    status = if (existing?.status == StoreStatus.SUSPENDED) StoreStatus.SUSPENDED else status,
                )

                val result = if (id.isBlank()) {
                    storeRepository.createStore(store)
                } else {
                    storeRepository.updateStore(store)
                }

                when (result) {
                    is ApiResult.Success -> {
                        _actionMessage.value = if (id.isBlank()) "Local registrado con éxito." else "Local actualizado con éxito."
                        onComplete()
                    }
                    is ApiResult.Failure -> {
                        _actionMessage.value = result.message
                    }
                }
            } finally { _saving.value = false }
        }
    }

    /**
     * HU34: ordinary revocation through foodApi (REVOKE). The backend blocks it when the store would keep orders that
     * need attention without another verified manager (D-C10). An uncertain result is reported neutrally; the live
     * store_managers listener then shows the authoritative state before any retry.
     */
    fun revokeManager(manager: StoreManager, onComplete: () -> Unit) {
        if (_saving.value) return
        val state = _uiState.value as? ManageStoresUiState.Success ?: return
        if (manager.businessId != state.business.id) return
        _saving.value = true
        viewModelScope.launch {
            try {
                when (val result = storeRepository.revokeManager(manager.businessId, manager.email)) {
                    is ApiResult.Success -> {
                        _actionMessage.value = "${manager.displayName} ya no tiene acceso a los locales de tu negocio."
                        _revocation.value = RevocationOutcome.Done(manager.displayName, urgent = false, ordersNeedingAttention = 0)
                        onComplete()
                    }
                    is ApiResult.Failure -> failed(manager, result)
                }
            } finally { _saving.value = false }
        }
    }

    /**
     * D-C10 security revocation: never blocked by waiting orders. The reason follows the backend rule; a retry with the
     * same data reuses the stored attempt (same operationId), so an uncertain result is never applied twice.
     */
    fun revokeManagerUrgently(manager: StoreManager, rawReason: String, onComplete: () -> Unit) {
        if (_saving.value) return
        val state = _uiState.value as? ManageStoresUiState.Success ?: return
        if (manager.businessId != state.business.id) return
        val reason = normalizedRevocationReason(rawReason) ?: run {
            _actionMessage.value = "Escribe un motivo de entre 10 y 300 caracteres."; return
        }
        _saving.value = true
        viewModelScope.launch {
            try {
                when (val result = storeRepository.revokeManagerUrgently(manager.businessId, manager.email, reason)) {
                    is ApiResult.Success -> {
                        _actionMessage.value = "Acceso de ${manager.displayName} revocado. Motivo registrado."
                        _revocation.value = RevocationOutcome.Done(manager.displayName, urgent = true, ordersNeedingAttention = result.data)
                        onComplete()
                    }
                    is ApiResult.Failure -> failed(manager, result)
                }
            } finally { _saving.value = false }
        }
    }

    private fun failed(manager: StoreManager, failure: ApiResult.Failure) {
        _actionMessage.value = failure.message
        _revocation.value = when (failure.cause) {
            is StoreContinuityRequired -> RevocationOutcome.Blocked(manager.id)
            is RevocationResultUncertain -> RevocationOutcome.Uncertain(manager.id)
            else -> null
        }
    }

    fun assignManager(
        managerId: String,
        businessId: String,
        email: String,
        fullName: String,
        phone: String,
        assignedStoreIds: List<String>,
        onComplete: () -> Unit,
    ) {
        if (_saving.value) return
        val trimmedEmail = email.trim().lowercase()
        val trimmedName = fullName.trim()

        if (trimmedEmail.isBlank() || trimmedName.isBlank()) {
            _actionMessage.value = "Ingresa el correo y nombre completo del responsable."
            return
        }

        val state = _uiState.value as? ManageStoresUiState.Success ?: return
        if (state.business.id != businessId || assignedStoreIds.any { id -> state.stores.none { it.id == id } }) {
            _actionMessage.value = "Selecciona únicamente locales de tu negocio."
            return
        }
        if (!android.util.Patterns.EMAIL_ADDRESS.matcher(trimmedEmail).matches()) {
            _actionMessage.value = "Ingresa un correo válido."
            return
        }
        if (assignedStoreIds.isEmpty()) {
            _actionMessage.value = "Selecciona al menos un local para asignar al responsable."
            return
        }

        _saving.value = true
        viewModelScope.launch {
            try {
                val manager = StoreManager(
                    id = managerId,
                    businessId = businessId,
                    email = trimmedEmail,
                    fullName = trimmedName,
                    phone = phone.trim(),
                    assignedStoreIds = assignedStoreIds,
                )

                when (val result = storeRepository.assignManager(manager)) {
                    is ApiResult.Success -> {
                        _actionMessage.value = "Responsable asignado con éxito."
                        onComplete()
                    }
                    is ApiResult.Failure -> {
                        _actionMessage.value = result.message
                    }
                }
            } finally { _saving.value = false }
        }
    }
}

/** HU34 (pjNO4) states after a revocation attempt. */
sealed interface RevocationOutcome {
    /** [ordersNeedingAttention] is 0..100 where 100 means "100 or more" (urgent revocations only). */
    data class Done(val name: String, val urgent: Boolean, val ordersNeedingAttention: Int) : RevocationOutcome
    data class Blocked(val managerId: String) : RevocationOutcome
    /** Transport failure: the list (live listener) shows the authoritative state; a retry reuses the same attempt. */
    data class Uncertain(val managerId: String) : RevocationOutcome
}

internal val StoreManager.displayName: String get() = fullName.ifBlank { email }
