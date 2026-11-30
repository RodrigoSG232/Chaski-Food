package com.chaskifood.app.feature.auth.presentation

import android.app.Activity
import com.chaskifood.app.core.common.ApiResult
import com.chaskifood.app.feature.auth.domain.AuthRepository
import com.chaskifood.app.feature.auth.domain.AuthUser
import com.chaskifood.app.feature.auth.domain.EmailVerificationStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EmailVerificationViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private var now = 1_000L
    private val auth = VerificationAuth()
    private fun viewModel() = EmailVerificationViewModel(auth) { now }

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun `resend sends a verification link, never a password reset, and applies a cooldown`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.resend(); runCurrent()
        assertEquals(1, auth.resends); assertEquals(0, auth.passwordResets)
        assertTrue(vm.uiState.value.message!!.contains("verificación"))
        vm.resend(); runCurrent()
        assertEquals(1, auth.resends) // within the cooldown: no second request
        now += EmailVerificationViewModel.RESEND_COOLDOWN_MILLIS
        vm.resend(); runCurrent()
        assertEquals(2, auth.resends)
    }

    @Test fun `repeated taps while a request is in flight send a single request`() = runTest(dispatcher) {
        val pending = CompletableDeferred<ApiResult<EmailVerificationStatus>>()
        auth.resendResult = { pending.await() }
        val vm = viewModel()
        vm.resend(); vm.resend(); vm.confirmVerified(); runCurrent()
        assertEquals(1, auth.resends); assertEquals(0, auth.refreshes); assertTrue(vm.uiState.value.busy)
        pending.complete(ApiResult.Success(EmailVerificationStatus.SENT)); runCurrent()
        assertFalse(vm.uiState.value.busy)
    }

    @Test fun `already verified account is reported as verified instead of sending a link`() = runTest(dispatcher) {
        auth.resendResult = { ApiResult.Success(EmailVerificationStatus.VERIFIED) }
        val vm = viewModel()
        vm.resend(); runCurrent()
        assertTrue(vm.uiState.value.verified)
        vm.resend(); runCurrent(); assertEquals(1, auth.resends)
    }

    @Test fun `confirm verified only marks verified after the reload confirms it`() = runTest(dispatcher) {
        auth.refreshResult = { ApiResult.Success(EmailVerificationStatus.UNVERIFIED) }
        val vm = viewModel()
        vm.confirmVerified(); runCurrent()
        assertFalse(vm.uiState.value.verified); assertFalse(vm.uiState.value.error)
        auth.refreshResult = { ApiResult.Success(EmailVerificationStatus.VERIFIED) }
        vm.confirmVerified(); runCurrent()
        assertTrue(vm.uiState.value.verified)
    }

    @Test fun `network, rate limit or expired session surface the repository message without verifying`() = runTest(dispatcher) {
        auth.refreshResult = { ApiResult.Failure("No pudimos comprobar tu correo.") }
        val vm = viewModel()
        vm.confirmVerified(); runCurrent()
        assertTrue(vm.uiState.value.error); assertFalse(vm.uiState.value.verified)
        assertEquals("No pudimos comprobar tu correo.", vm.uiState.value.message)
        assertFalse(vm.uiState.value.busy)
    }
}

private class VerificationAuth : AuthRepository {
    var resends = 0; var refreshes = 0; var passwordResets = 0
    var resendResult: suspend () -> ApiResult<EmailVerificationStatus> = { ApiResult.Success(EmailVerificationStatus.SENT) }
    var refreshResult: suspend () -> ApiResult<EmailVerificationStatus> = { ApiResult.Success(EmailVerificationStatus.UNVERIFIED) }
    override val currentUserFlow = MutableStateFlow<AuthUser?>(AuthUser("uid", "manager@example.test", "Responsable"))
    override suspend fun loginWithEmail(email: String, password: String): ApiResult<AuthUser> = error("unused")
    override suspend fun signUpWithEmail(email: String, password: String, displayName: String): ApiResult<AuthUser> = error("unused")
    override suspend fun signInWithGoogle(idToken: String): ApiResult<AuthUser> = error("unused")
    override suspend fun sendPhoneVerificationCode(activity: Activity, phoneNumber: String): ApiResult<String> = error("unused")
    override suspend fun verifyPhoneCode(verificationId: String, code: String): ApiResult<Unit> = error("unused")
    override suspend fun sendPasswordResetEmail(email: String): ApiResult<Unit> { passwordResets++; return ApiResult.Success(Unit) }
    override suspend fun resendEmailVerification(): ApiResult<EmailVerificationStatus> { resends++; return resendResult() }
    override suspend fun refreshEmailVerification(): ApiResult<EmailVerificationStatus> { refreshes++; return refreshResult() }
    override suspend fun updateProfile(displayName: String): ApiResult<Unit> = error("unused")
    override suspend fun signOut(): Boolean = true
}
