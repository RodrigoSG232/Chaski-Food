package com.chaskifood.app.feature.profile.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chaskifood.app.core.common.ApiResult
import com.chaskifood.app.core.common.UiState
import com.chaskifood.app.feature.auth.domain.AuthRepository
import com.chaskifood.app.feature.auth.domain.AuthUser
import com.chaskifood.app.feature.profile.domain.ContactPhone
import com.chaskifood.app.feature.profile.domain.ContactPhoneInput
import com.chaskifood.app.feature.profile.domain.ProfileContactRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ProfileViewModel @Inject constructor(
    private val authRepository: AuthRepository,
    private val unsentRatings: com.chaskifood.app.feature.rating.domain.UnsentRatings =
        com.chaskifood.app.feature.rating.domain.UnsentRatings { 0 },
    private val contactRepository: ProfileContactRepository = NoContactRepository,
) : ViewModel() {

    /** HU03: teléfono de contacto guardado (E.164). [loaded] = false mientras no haya una lectura válida. */
    data class ContactPhoneState(val loaded: Boolean = false, val stored: String? = null, val loadError: String? = null)

    private val _contactPhone = MutableStateFlow(ContactPhoneState())
    val contactPhone: StateFlow<ContactPhoneState> = _contactPhone.asStateFlow()

    fun loadContactPhone() {
        viewModelScope.launch {
            _contactPhone.value = when (val result = contactRepository.currentPhone()) {
                is ApiResult.Success -> ContactPhoneState(loaded = true, stored = result.data)
                is ApiResult.Failure -> ContactPhoneState(loaded = false, loadError = result.message)
            }
        }
    }

    /** HU27: before signing out, warn when this account has ratings not yet confirmed (they are removed locally). */
    fun checkBeforeSignOut(warn: (Int) -> Unit, proceed: () -> Unit) {
        viewModelScope.launch {
            val count = runCatching { unsentRatings.count() }.getOrDefault(0)
            if (count > 0) warn(count) else proceed()
        }
    }

    val currentUser: StateFlow<AuthUser?> = authRepository.currentUserFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = null,
        )

    private val _uiState = MutableStateFlow<UiState<Unit?>>(UiState.Success(null))
    val uiState: StateFlow<UiState<Unit?>> = _uiState.asStateFlow()

    /**
     * Guarda el nombre y, si [phoneText] no es null y el teléfono ya se cargó, el teléfono de contacto.
     * La validación vive en el dominio ([ContactPhone]); aquí solo se orquesta.
     */
    fun updateProfile(displayName: String, onSuccess: () -> Unit) = updateProfile(displayName, null, onSuccess)

    fun updateProfile(displayName: String, phoneText: String?, onSuccess: () -> Unit) {
        if (_uiState.value is UiState.Loading) return
        val trimmedName = displayName.trim()
        if (trimmedName.isBlank()) {
            _uiState.value = UiState.Error("El nombre completo no puede estar vacío.") {
                _uiState.value = UiState.Success(null)
            }
            return
        }
        if (trimmedName.length > 200) {
            _uiState.value = UiState.Error("El nombre no puede superar 200 caracteres.") {
                _uiState.value = UiState.Success(null)
            }
            return
        }

        val phoneChange: String? = when {
            phoneText == null || !_contactPhone.value.loaded -> null
            else -> when (val parsed = ContactPhone.parse(phoneText)) {
                is ContactPhoneInput.Invalid -> {
                    _uiState.value = UiState.Error(parsed.message) { _uiState.value = UiState.Success(null) }
                    return
                }
                is ContactPhoneInput.Valid -> parsed.e164
            }
        }
        val changePhone = phoneText != null && _contactPhone.value.loaded && phoneChange != _contactPhone.value.stored

        _uiState.value = UiState.Loading
        viewModelScope.launch {
            when (val result = authRepository.updateProfile(trimmedName)) {
                is ApiResult.Success -> {
                    if (changePhone) {
                        when (val phoneResult = contactRepository.updatePhone(phoneChange)) {
                            is ApiResult.Success -> _contactPhone.value = ContactPhoneState(loaded = true, stored = phoneChange)
                            is ApiResult.Failure -> {
                                _uiState.value = UiState.Error("Se guardó el nombre, pero no el teléfono. ${phoneResult.message.orEmpty()}".trim()) {
                                    _uiState.value = UiState.Success(null)
                                }
                                return@launch
                            }
                        }
                    }
                    _uiState.value = UiState.Success(Unit)
                    onSuccess()
                }
                is ApiResult.Failure -> {
                    _uiState.value = UiState.Error(result.message) {
                        _uiState.value = UiState.Success(null)
                    }
                }
            }
        }
    }

    /** [onSignedOut] receives false when the sign-out could not be protected against an immediate process death. */
    fun signOut(onSignedOut: (protected: Boolean) -> Unit) {
        viewModelScope.launch {
            onSignedOut(authRepository.signOut())
        }
    }

    companion object {
        private val NoContactRepository = object : ProfileContactRepository {
            override suspend fun currentPhone(): ApiResult<String?> = ApiResult.Failure("Teléfono no disponible.")
            override suspend fun updatePhone(e164: String?): ApiResult<Unit> = ApiResult.Failure("Teléfono no disponible.")
        }
        /** Application-context toast so the warning survives the navigation that follows the sign-out. */
        fun warnIfUnprotected(context: android.content.Context, protected: Boolean) {
            if (!protected) android.widget.Toast.makeText(context.applicationContext, SIGN_OUT_UNPROTECTED, android.widget.Toast.LENGTH_LONG).show()
        }
        const val SIGN_OUT_UNPROTECTED = "Cerraste sesión, pero no se pudo confirmar en este dispositivo. Si al volver a abrir la app sigues dentro, cierra sesión otra vez."
    }
}
