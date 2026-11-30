package com.chaskifood.app.feature.auth.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chaskifood.app.core.common.ApiResult
import com.chaskifood.app.feature.auth.domain.AuthRepository
import com.chaskifood.app.feature.auth.domain.EmailVerificationStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * HU34 verification actions shown where a commercial access needs a verified email (RECONCILIATION panel, Account).
 * [verified] becomes true only after a reload confirms it; the screen then asks the shared access context to refresh,
 * so permissions are always recomputed by the backend and never inferred here.
 */
data class EmailVerificationUiState(
    val busy: Boolean = false,
    val message: String? = null,
    val error: Boolean = false,
    val verified: Boolean = false,
    val resendAvailableAtMillis: Long = 0L,
)

@HiltViewModel
class EmailVerificationViewModel internal constructor(
    private val auth: AuthRepository,
    private val nowMillis: () -> Long,
) : ViewModel() {
    @Inject constructor(auth: AuthRepository) : this(auth, System::currentTimeMillis)

    private val mutable = MutableStateFlow(EmailVerificationUiState())
    val uiState: StateFlow<EmailVerificationUiState> = mutable.asStateFlow()

    /** Sends a new link; ignores taps while busy or during the local cooldown (Firebase also rate-limits). */
    fun resend() {
        val state = mutable.value
        if (state.busy || state.verified) return
        if (nowMillis() < state.resendAvailableAtMillis) {
            mutable.update { it.copy(message = "Ya enviamos un enlace. Espera un momento antes de pedir otro.", error = false) }
            return
        }
        run(auth::resendEmailVerification) { status ->
            when (status) {
                EmailVerificationStatus.SENT -> mutable.update { it.copy(busy = false, error = false,
                    message = "Te enviamos un nuevo enlace de verificación. Revisa tu bandeja y la carpeta de spam.",
                    resendAvailableAtMillis = nowMillis() + RESEND_COOLDOWN_MILLIS) }
                else -> verifiedOrPending(status)
            }
        }
    }

    /** «Ya verifiqué»: reloads the account; only a confirmed verification marks the state as verified. */
    fun confirmVerified() {
        if (mutable.value.busy) return
        run(auth::refreshEmailVerification, ::verifiedOrPending)
    }

    private fun verifiedOrPending(status: EmailVerificationStatus) = mutable.update {
        if (status == EmailVerificationStatus.VERIFIED)
            it.copy(busy = false, error = false, verified = true, message = "Correo verificado. Actualizando tus permisos…")
        else it.copy(busy = false, error = false, message = "Aún no vemos tu correo verificado. Abre el enlace del correo y vuelve a intentarlo.")
    }

    private fun run(call: suspend () -> ApiResult<EmailVerificationStatus>, onSuccess: (EmailVerificationStatus) -> Unit) {
        mutable.update { it.copy(busy = true, message = null, error = false) }
        viewModelScope.launch {
            when (val result = call()) {
                is ApiResult.Success -> onSuccess(result.data)
                is ApiResult.Failure -> mutable.update { it.copy(busy = false, error = true, message = result.message) }
            }
        }
    }

    internal companion object { const val RESEND_COOLDOWN_MILLIS = 60_000L }
}
