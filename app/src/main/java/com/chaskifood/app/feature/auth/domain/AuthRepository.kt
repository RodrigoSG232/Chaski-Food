package com.chaskifood.app.feature.auth.domain

import android.app.Activity
import com.chaskifood.app.core.common.ApiResult
import kotlinx.coroutines.flow.Flow

interface AuthRepository {
    val currentUserFlow: Flow<AuthUser?>
    suspend fun loginWithEmail(email: String, password: String): ApiResult<AuthUser>
    suspend fun signUpWithEmail(email: String, password: String, displayName: String): ApiResult<AuthUser>
    suspend fun signInWithGoogle(idToken: String): ApiResult<AuthUser>
    suspend fun sendPhoneVerificationCode(activity: Activity, phoneNumber: String): ApiResult<String>
    suspend fun resendPhoneVerificationCode(activity: Activity, phoneNumber: String): ApiResult<String> =
        sendPhoneVerificationCode(activity, phoneNumber)
    suspend fun verifyPhoneCode(verificationId: String, code: String): ApiResult<Unit>
    suspend fun sendPasswordResetEmail(email: String): ApiResult<Unit>
    /** HU34: resends the verification link of the signed-in account; never a password reset. */
    suspend fun resendEmailVerification(): ApiResult<EmailVerificationStatus>
    /** HU34 «Ya verifiqué»: reloads the account and refreshes its token when it became verified. */
    suspend fun refreshEmailVerification(): ApiResult<EmailVerificationStatus>
    suspend fun updateProfile(displayName: String): ApiResult<Unit>
    /** Always closes the session. Returns false when the interrupted-sign-out protection could not be persisted. */
    suspend fun signOut(): Boolean
}

/** Result of the HU34 verification actions: the link was sent, or the account is already verified. */
enum class EmailVerificationStatus { SENT, UNVERIFIED, VERIFIED }
