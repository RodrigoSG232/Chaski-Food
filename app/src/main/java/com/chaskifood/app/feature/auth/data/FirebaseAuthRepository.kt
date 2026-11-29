package com.chaskifood.app.feature.auth.data

import android.app.Activity
import com.chaskifood.app.core.common.ApiResult
import com.chaskifood.app.core.datastore.SessionDataStore
import com.chaskifood.app.core.firebase.FirebaseErrorMessages
import com.chaskifood.app.feature.auth.domain.AuthRepository
import com.chaskifood.app.feature.auth.domain.AuthUser
import com.chaskifood.app.feature.auth.domain.EmailVerificationStatus
import com.google.firebase.FirebaseException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.PhoneAuthCredential
import com.google.firebase.auth.PhoneAuthOptions
import com.google.firebase.auth.PhoneAuthProvider
import com.google.firebase.auth.userProfileChangeRequest
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.tasks.await
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class FirebaseAuthRepository @Inject constructor(
    private val firebaseAuth: FirebaseAuth,
    private val sessionDataStore: SessionDataStore,
    private val profileStore: FirebaseUserProfileStore,
    private val notifications:com.chaskifood.app.core.notifications.NotificationCoordinator,
    private val signOutMarker: SignOutMarkerStore,
    private val localData: com.chaskifood.app.core.session.SessionLocalDataCleaner,
) : AuthRepository {

    private var resendToken: PhoneAuthProvider.ForceResendingToken? = null
    private var resendPhone: String? = null
    private var resendUserId: String? = null
    // verificationId -> UID that requested it. In memory only: after process death a new code is required (fail closed).
    private val verificationOwners = java.util.concurrent.ConcurrentHashMap<String, String>()

    override val currentUserFlow: Flow<AuthUser?> = callbackFlow<FirebaseUser?> {
        val listener = FirebaseAuth.IdTokenListener { auth -> trySend(auth.currentUser) }
        firebaseAuth.addIdTokenListener(listener)
        awaitClose { firebaseAuth.removeIdTokenListener(listener) }
    }.mapLatest { user ->
        if (user == null) null else {
            val mapped = user.toAuthUser()
            if (firebaseAuth.currentUser?.uid == user.uid) mapped else null
        }
    }

    override suspend fun loginWithEmail(email: String, password: String): ApiResult<AuthUser> {
        return try {
            val result = firebaseAuth.signInWithEmailAndPassword(email, password).await()
            signOutMarker.clearAfterSignIn()
            val firebaseUser = result.user
            val user = firebaseUser?.toAuthUser()
            if (user != null && firebaseUser != null) {
                profileStore.ensure(firebaseUser)
                val token = firebaseUser.getIdToken(false).await().token ?: ""
                sessionDataStore.setSession(user.uid)
                ApiResult.Success(user)
            } else {
                ApiResult.Failure("No se pudo obtener la información del usuario.")
            }
        } catch (e: FirebaseAuthInvalidCredentialsException) {
            ApiResult.Failure("Correo o contraseña incorrectos.")
        } catch (e: FirebaseFirestoreException) {
            ApiResult.Failure("Se inició sesión, pero no se pudo preparar tu perfil. Inténtalo de nuevo.", e)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            ApiResult.Failure("No se pudo iniciar sesión. Revisa tus credenciales y conexión.", e)
        }
    }

    override suspend fun signUpWithEmail(email: String, password: String, displayName: String): ApiResult<AuthUser> {
        val normalizedName = displayName.trim()
        if (normalizedName.isBlank() || normalizedName.length > 200) {
            return ApiResult.Failure("El nombre debe tener entre 1 y 200 caracteres.")
        }
        var accountCreated = false
        return try {
            val result = firebaseAuth.createUserWithEmailAndPassword(email, password).await()
            signOutMarker.clearAfterSignIn()
            accountCreated = true
            result.user?.sendEmailVerification()
            val firebaseUser = result.user
            if (firebaseUser != null) {
                firebaseUser.updateProfile(userProfileChangeRequest { this.displayName = normalizedName }).await()
                profileStore.updateDisplayName(firebaseUser, normalizedName)
                val user = firebaseUser.toAuthUser().copy(displayName = normalizedName)
                val token = firebaseUser.getIdToken(false).await().token ?: ""
                sessionDataStore.setSession(user.uid)
                ApiResult.Success(user)
            } else {
                ApiResult.Failure("No se pudo registrar el usuario.")
            }
        } catch (e: FirebaseAuthUserCollisionException) {
            // HU01: email-already-in-use. La colisión siempre es «correo ya registrado» al crear con correo.
            ApiResult.Failure(SignUpErrorMessages.EMAIL_ALREADY_REGISTERED, e)
        } catch (e: com.google.firebase.auth.FirebaseAuthException) {
            ApiResult.Failure(
                if (accountCreated) "La cuenta se creó, pero no se pudo completar el perfil. Inicia sesión y edita tu nombre si hace falta."
                else SignUpErrorMessages.forCode(e.errorCode),
                e,
            )
        } catch (e: FirebaseFirestoreException) {
            ApiResult.Failure("La cuenta se creó, pero no se pudo guardar el perfil. Inicia sesión para reintentarlo.", e)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            ApiResult.Failure(
                if (accountCreated) "La cuenta se creó, pero no se pudo completar el perfil. Inicia sesión y edita tu nombre si hace falta."
                else SignUpErrorMessages.GENERIC,
                e,
            )
        }
    }

    override suspend fun signInWithGoogle(idToken: String): ApiResult<AuthUser> {
        return try {
            val credential = GoogleAuthProvider.getCredential(idToken, null)
            val result = firebaseAuth.signInWithCredential(credential).await()
            signOutMarker.clearAfterSignIn()
            val firebaseUser = result.user
            val user = firebaseUser?.toAuthUser()
            if (user != null && firebaseUser != null) {
                profileStore.ensure(firebaseUser)
                val token = firebaseUser.getIdToken(false).await().token ?: ""
                sessionDataStore.setSession(user.uid)
                ApiResult.Success(user)
            } else {
                ApiResult.Failure("No se pudo iniciar sesión con Google.")
            }
        } catch (e: FirebaseAuthUserCollisionException) {
            ApiResult.Failure("Este correo ya está asociado a otra cuenta.")
        } catch (e: FirebaseFirestoreException) {
            ApiResult.Failure("Se inició sesión con Google, pero no se pudo preparar tu perfil. Inténtalo de nuevo.", e)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            ApiResult.Failure(FirebaseErrorMessages.userMessage(e, "Error al iniciar sesión con Google."), e)
        }
    }

    override suspend fun sendPhoneVerificationCode(
        activity: Activity,
        phoneNumber: String,
    ): ApiResult<String> = sendPhoneCode(activity, phoneNumber, forceResend = false)

    override suspend fun resendPhoneVerificationCode(
        activity: Activity,
        phoneNumber: String,
    ): ApiResult<String> = sendPhoneCode(activity, phoneNumber, forceResend = true)

    private suspend fun sendPhoneCode(
        activity: Activity,
        phoneNumber: String,
        forceResend: Boolean,
    ): ApiResult<String> = suspendCancellableCoroutine { continuation ->
        // D2-H2: the phone only links to the signed-in email account. Without a session no SMS is requested,
        // so automatic verification can never create a phone-only account either.
        val requestedUser = firebaseAuth.currentUser ?: run {
            continuation.resume(ApiResult.Failure(PHONE_SIGN_IN_REQUIRED))
            return@suspendCancellableCoroutine
        }
        val options = PhoneAuthOptions.newBuilder(firebaseAuth)
            .setPhoneNumber(phoneNumber)
            .setTimeout(60L, TimeUnit.SECONDS)
            .setActivity(activity)
            .setCallbacks(object : PhoneAuthProvider.OnVerificationStateChangedCallbacks() {
                override fun onVerificationCompleted(credential: PhoneAuthCredential) {
                    if (firebaseAuth.currentUser?.uid != requestedUser.uid) {
                        if (continuation.isActive) continuation.resume(ApiResult.Failure(PHONE_SESSION_CHANGED))
                        return
                    }
                    requestedUser.linkWithCredential(credential).addOnCompleteListener { completed ->
                        if (completed.isSuccessful) {
                            if (firebaseAuth.currentUser?.uid != completed.result?.user?.uid) {
                                if (continuation.isActive) continuation.resume(ApiResult.Failure(PHONE_SESSION_CHANGED))
                                return@addOnCompleteListener
                            }
                            val verifiedUser = completed.result?.user ?: return@addOnCompleteListener
                            verifiedUser.getIdToken(true).addOnCompleteListener {
                                profileStore.ensureTask(verifiedUser).addOnCompleteListener { saved ->
                                    if (continuation.isActive) {
                                        continuation.resume(if (saved.isSuccessful) ApiResult.Success("")
                                            else ApiResult.Failure("No se pudo guardar tu perfil. Inténtalo de nuevo.", saved.exception))
                                    }
                                }
                            }
                        } else if (continuation.isActive) {
                            continuation.resume(ApiResult.Failure("No se pudo verificar automáticamente el teléfono.", completed.exception))
                        }
                    }
                }

                override fun onVerificationFailed(e: FirebaseException) {
                    if (continuation.isActive) {
                        continuation.resume(
                            ApiResult.Failure(
                                when (e) {
                                    is FirebaseTooManyRequestsException -> "Se alcanzó el límite de solicitudes SMS. Espera unos minutos antes de volver a intentar."
                                    is FirebaseAuthInvalidCredentialsException -> "Revisa el número y el código de país antes de solicitar otro SMS."
                                    else -> "No se pudo enviar el SMS. Revisa tu conexión y vuelve a intentar."
                                },
                                e,
                            ),
                        )
                    }
                }

                override fun onCodeSent(
                    verificationId: String,
                    token: PhoneAuthProvider.ForceResendingToken,
                ) {
                    if (firebaseAuth.currentUser?.uid != requestedUser.uid) {
                        if (continuation.isActive) continuation.resume(ApiResult.Failure(PHONE_SESSION_CHANGED))
                        return
                    }
                    resendToken = token
                    resendPhone = phoneNumber
                    resendUserId = requestedUser.uid
                    verificationOwners[verificationId] = requestedUser.uid
                    if (continuation.isActive) {
                        continuation.resume(ApiResult.Success(verificationId))
                    }
                }
            })
            .apply {
                if (forceResend && resendPhone == phoneNumber && resendUserId == requestedUser.uid) {
                    resendToken?.let { setForceResendingToken(it) }
                }
            }
            .build()

        PhoneAuthProvider.verifyPhoneNumber(options)
    }

    override suspend fun verifyPhoneCode(
        verificationId: String,
        code: String,
    ): ApiResult<Unit> {
        return try {
            // D2-H2: never sign in with the phone credential; without a session there is nothing to link to.
            val currentUser = firebaseAuth.currentUser ?: return ApiResult.Failure(PHONE_SIGN_IN_REQUIRED)
            // The code may only link to the UID that requested it, never to a later session (logout/relogin).
            if (verificationOwners[verificationId] != currentUser.uid) return ApiResult.Failure(PHONE_SESSION_CHANGED)
            val credential = PhoneAuthProvider.getCredential(verificationId, code)
            currentUser.linkWithCredential(credential).await()
            verificationOwners.remove(verificationId)
            if (firebaseAuth.currentUser?.uid != currentUser.uid) return ApiResult.Failure(PHONE_SESSION_CHANGED)
            firebaseAuth.currentUser?.let { user ->
                profileStore.ensure(user)
                val token = user.getIdToken(false).await().token ?: error("No se pudo renovar la sesión.")
                sessionDataStore.setSession(user.uid)
            }
            ApiResult.Success(Unit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            ApiResult.Failure(when {
                e is FirebaseAuthInvalidCredentialsException && e.errorCode == "ERROR_SESSION_EXPIRED" ->
                    "El código SMS venció. Solicita uno nuevo con Reenviar código SMS."
                e is FirebaseAuthInvalidCredentialsException -> "El código SMS no es válido. Revísalo o solicita uno nuevo."
                e is FirebaseTooManyRequestsException -> "Demasiados intentos. Espera unos minutos y vuelve a intentar."
                else -> "No se pudo verificar el código. Revisa tu conexión y vuelve a intentar."
            }, e)
        }
    }

    override suspend fun sendPasswordResetEmail(email: String): ApiResult<Unit> {
        return try {
            firebaseAuth.sendPasswordResetEmail(email).await()
            ApiResult.Success(Unit)
        } catch (e: FirebaseAuthInvalidUserException) {
            ApiResult.Success(Unit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            ApiResult.Failure(FirebaseErrorMessages.userMessage(e, "Error al enviar el correo de recuperación."), e)
        }
    }

    override suspend fun resendEmailVerification(): ApiResult<EmailVerificationStatus> = verificationAction { user ->
        // Already verified (e.g. in another device): refresh the token instead of sending a useless link.
        if (user.isEmailVerified) EmailVerificationStatus.VERIFIED
        else { user.sendEmailVerification().await(); EmailVerificationStatus.SENT }
    }

    override suspend fun refreshEmailVerification(): ApiResult<EmailVerificationStatus> = verificationAction { user ->
        if (user.isEmailVerified) EmailVerificationStatus.VERIFIED else EmailVerificationStatus.UNVERIFIED
    }

    /** Reloads the current account first; a verified account refreshes its ID token so backend checks see the claim. */
    private suspend fun verificationAction(action: suspend (FirebaseUser) -> EmailVerificationStatus): ApiResult<EmailVerificationStatus> {
        val user = firebaseAuth.currentUser ?: return ApiResult.Failure("Inicia sesión para verificar tu correo.")
        if (user.email.isNullOrBlank()) return ApiResult.Failure("Tu cuenta no tiene un correo para verificar.")
        return try {
            user.reload().await()
            // The account may have changed while reloading: never act on behalf of a previous session.
            if (firebaseAuth.currentUser?.uid != user.uid) return ApiResult.Failure("La sesión cambió. Vuelve a intentarlo.")
            if (user.isEmailVerified) user.getIdToken(true).await()
            ApiResult.Success(action(user))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: FirebaseTooManyRequestsException) {
            ApiResult.Failure("Ya enviamos varios correos. Espera unos minutos antes de pedir otro.", e)
        } catch (e: FirebaseAuthInvalidUserException) {
            ApiResult.Failure("Tu sesión ya no es válida. Vuelve a iniciar sesión.", e)
        } catch (e: Exception) {
            ApiResult.Failure("No pudimos comprobar tu correo. Revisa tu conexión y vuelve a intentarlo.", e)
        }
    }

    override suspend fun updateProfile(displayName: String): ApiResult<Unit> {
        if (displayName.isBlank() || displayName.length > 200) {
            return ApiResult.Failure("El nombre debe tener entre 1 y 200 caracteres.")
        }
        return try {
            val user = firebaseAuth.currentUser
            if (user != null) {
                val profileUpdates = userProfileChangeRequest {
                    this.displayName = displayName
                }
                user.updateProfile(profileUpdates).await()
                profileStore.updateDisplayName(user, displayName)
                user.getIdToken(true).await()
                ApiResult.Success(Unit)
            } else {
                ApiResult.Failure("No hay una sesión de usuario activa.")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: FirebaseFirestoreException) {
            ApiResult.Failure("El nombre cambió en tu cuenta, pero no se guardó en el perfil. Inténtalo de nuevo.", e)
        } catch (e: Exception) {
            ApiResult.Failure(FirebaseErrorMessages.userMessage(e, "Error al actualizar el perfil."), e)
        }
    }

    override suspend fun signOut(): Boolean {
        // Durable before anything else: if the process dies before the SDK persists signOut, startup completes it.
        // A failed marker never blocks the sign-out; it is reported so the UI can warn about the residual risk.
        val uid = firebaseAuth.currentUser?.uid
        val protected = uid?.let(signOutMarker::markSigningOut) ?: true
        notifications.beforeSignOut()
        localData.beforeSignOut() // D-D2: bounded check of pending Firestore writes; never blocks offline
        firebaseAuth.signOut()
        sessionDataStore.clearSession()
        uid?.let { localData.afterSignOut(it) } // D-D4: account-scoped local data of the previous account
        return protected
    }

    private suspend fun FirebaseUser.toAuthUser(): AuthUser {
        val isAdmin = try { getIdToken(false).await().claims["admin"] == true }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { false }
        return AuthUser(uid = uid, email = email, displayName = displayName,
            phoneNumber = phoneNumber, isAdmin = isAdmin, emailVerified = isEmailVerified)
    }

    internal companion object {
        const val PHONE_SIGN_IN_REQUIRED = "Inicia sesión primero para verificar tu teléfono."
        const val PHONE_SESSION_CHANGED = "La sesión cambió durante la verificación. Solicita un nuevo código SMS."
    }
}
