package com.chaskifood.app.core.notifications

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.chaskifood.app.core.sync.SyncContributor
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/**
 * HU31 / HU24: FCM maintenance with WorkManager. No token, credential or UID travels in inputData or work names.
 * Unique names make re-enqueueing idempotent (KEEP): a running revocation or registration is never duplicated.
 */
internal object NotificationWork {
    const val REVOCATION = "fcm-token-revocation"
    const val REGISTRATION = "fcm-device-registration"
    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun enqueueRevocation(context: Context) = WorkManager.getInstance(context).enqueueUniqueWork(REVOCATION, ExistingWorkPolicy.KEEP,
        OneTimeWorkRequestBuilder<TokenRevocationWorker>().setConstraints(network)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build())

    fun enqueueRegistration(context: Context) = WorkManager.getInstance(context).enqueueUniqueWork(REGISTRATION, ExistingWorkPolicy.KEEP,
        OneTimeWorkRequestBuilder<DeviceRegistrationWorker>().setConstraints(network)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES).build())
}

/**
 * Completes the invalidation of the previous account's FCM token after an offline sign-out. It shares the registration
 * lock: if a new session registered first, that registration already revoked the old token and this worker finds nothing
 * pending, so it can never invalidate a token read by a newer session. Cancelling it is not relied upon for safety.
 */
@HiltWorker
internal class TokenRevocationWorker @AssistedInject constructor(
    @Assisted context: Context, @Assisted params: WorkerParameters, private val coordinator: NotificationCoordinator,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = when (coordinator.completePendingRevocation()) {
        null, true -> Result.success()
        false -> Result.retry()
    }
}

/** Retries the device binding of the CURRENT session after the in-process retries failed; obsolete work just ends. */
@HiltWorker
internal class DeviceRegistrationWorker @AssistedInject constructor(
    @Assisted context: Context, @Assisted params: WorkerParameters, private val coordinator: NotificationCoordinator,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = when (coordinator.registerCurrentSession()) {
        RegistrationOutcome.REGISTERED, RegistrationOutcome.NOT_ELIGIBLE, RegistrationOutcome.SESSION_CHANGED -> Result.success()
        RegistrationOutcome.FAILED -> if (runAttemptCount >= MAX_ATTEMPTS) Result.success() else Result.retry()
    }
    private companion object { const val MAX_ATTEMPTS = 12 } // then the next app start registers again (start())
}

/** Re-schedules a revocation left pending by a previous process (the flag is persisted). */
internal class NotificationSyncContributor @Inject constructor(private val coordinator: NotificationCoordinator) : SyncContributor {
    override fun onAppStart(context: Context) { if (coordinator.isRevocationPending()) NotificationWork.enqueueRevocation(context) }
    override suspend fun onSession(context: Context, uid: String?) = Unit
}
