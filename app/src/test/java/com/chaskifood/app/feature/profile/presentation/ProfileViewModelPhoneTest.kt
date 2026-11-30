package com.chaskifood.app.feature.profile.presentation

import android.app.Activity
import com.chaskifood.app.core.common.ApiResult
import com.chaskifood.app.core.common.UiState
import com.chaskifood.app.feature.auth.domain.AuthRepository
import com.chaskifood.app.feature.auth.domain.AuthUser
import com.chaskifood.app.feature.profile.domain.ContactPhone
import com.chaskifood.app.feature.profile.domain.ProfileContactRepository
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProfileViewModelPhoneTest {
    private val dispatcher = StandardTestDispatcher()
    private val auth = NameAuth()
    private val contacts = FakeContacts()
    private fun viewModel() = ProfileViewModel(auth, { 0 }, contacts)

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun `valid phone is saved normalized`() = runTest(dispatcher) {
        val vm = viewModel(); vm.loadContactPhone(); runCurrent()
        var saved = false
        vm.updateProfile("Ana", "+51 912 345 678") { saved = true }; runCurrent()
        assertTrue(saved)
        assertEquals(listOf<String?>("+51912345678"), contacts.writes)
        assertEquals("+51912345678", vm.contactPhone.value.stored)
    }

    @Test fun `invalid phone is rejected before any write`() = runTest(dispatcher) {
        val vm = viewModel(); vm.loadContactPhone(); runCurrent()
        vm.updateProfile("Ana", "12345") {}; runCurrent()
        assertEquals(ContactPhone.INVALID_MESSAGE, (vm.uiState.value as UiState.Error).message)
        assertEquals(0, auth.updates); assertTrue(contacts.writes.isEmpty())
    }

    @Test fun `unchanged phone is not rewritten and empty removes it`() = runTest(dispatcher) {
        contacts.stored = "+51987654321"
        val vm = viewModel(); vm.loadContactPhone(); runCurrent()
        vm.updateProfile("Ana", "987 654 321") {}; runCurrent()
        assertTrue(contacts.writes.isEmpty())
        vm.updateProfile("Ana", "") {}; runCurrent()
        assertEquals(listOf<String?>(null), contacts.writes)
    }

    @Test fun `phone is never written when it could not be read first`() = runTest(dispatcher) {
        contacts.readFails = true
        val vm = viewModel(); vm.loadContactPhone(); runCurrent()
        vm.updateProfile("Ana", "987654321") {}; runCurrent()
        assertTrue(contacts.writes.isEmpty()); assertEquals(1, auth.updates)
    }
}

private class FakeContacts : ProfileContactRepository {
    var stored: String? = null
    var readFails = false
    val writes = mutableListOf<String?>()
    override suspend fun currentPhone(): ApiResult<String?> = if (readFails) ApiResult.Failure("x") else ApiResult.Success(stored)
    override suspend fun updatePhone(e164: String?): ApiResult<Unit> { writes += e164; stored = e164; return ApiResult.Success(Unit) }
}

private class NameAuth : AuthRepository {
    var updates = 0
    override val currentUserFlow = MutableStateFlow<AuthUser?>(null)
    override suspend fun loginWithEmail(email: String, password: String): ApiResult<AuthUser> = error("unused")
    override suspend fun verifyPhoneCode(verificationId: String, code: String): ApiResult<Unit> = error("unused")
    override suspend fun signUpWithEmail(email: String, password: String, displayName: String): ApiResult<AuthUser> = error("unused")
    override suspend fun signInWithGoogle(idToken: String): ApiResult<AuthUser> = error("unused")
    override suspend fun sendPhoneVerificationCode(activity: Activity, phoneNumber: String): ApiResult<String> = error("unused")
    override suspend fun sendPasswordResetEmail(email: String): ApiResult<Unit> = error("unused")
    override suspend fun resendEmailVerification() = error("unused")
    override suspend fun refreshEmailVerification() = error("unused")
    override suspend fun updateProfile(displayName: String): ApiResult<Unit> { updates++; return ApiResult.Success(Unit) }
    override suspend fun signOut(): Boolean = true
}
