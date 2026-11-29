package com.chaskifood.app.feature.rating.data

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
import com.chaskifood.app.feature.cart.data.CartSessionSource
import com.chaskifood.app.feature.rating.data.local.PendingRatingDao
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject

internal interface RatingSubmissionScheduler { fun schedule() }

/**
 * APPEND_OR_REPLACE (not KEEP): a rating queued while a previous run is finishing gets its own run afterwards, so the
 * "worker about to end" race can never leave a pending row without work. No UID, order or content in inputData.
 */
internal class WorkManagerRatingScheduler @Inject constructor(@ApplicationContext private val context: Context) : RatingSubmissionScheduler {
    override fun schedule() {
        WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<RatingSubmissionWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build())
    }
    companion object { const val NAME = "rating-submission" }
}

@HiltWorker
internal class RatingSubmissionWorker @AssistedInject constructor(
    @Assisted context: Context, @Assisted params: WorkerParameters,
    private val synchronizer: RatingSynchronizer, private val sessions: CartSessionSource,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val session = sessions.current()
        if (session.uid == null) return Result.success() // re-scheduled when that account signs in again
        // The per-row attempts budget (Room) bounds the retries; WorkManager's count is only a safety net.
        return if (synchronizer.processPending(session) == RatingSynchronizer.Pass.RETRY && runAttemptCount < 20)
            Result.retry() else Result.success()
    }
}

internal class RatingSyncContributor @Inject constructor(
    private val dao: PendingRatingDao, private val scheduler: RatingSubmissionScheduler,
) : SyncContributor {
    override fun onAppStart(context: Context) = Unit
    override suspend fun onSession(context: Context, uid: String?) {
        if (uid != null && dao.pendingCount(uid) > 0) scheduler.schedule()
    }
}
