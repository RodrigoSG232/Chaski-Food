package com.chaskifood.app.feature.checkout.data.sync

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
import com.chaskifood.app.feature.checkout.data.CheckoutOrderOperations
import com.chaskifood.app.feature.checkout.domain.CheckoutConfirmation
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/** Schedules the read-only recovery of an uncertain purchase (no UID or intent id in inputData or the work name). */
internal interface CheckoutReconciliationScheduler { fun schedule() }

internal class WorkManagerCheckoutReconciliationScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
) : CheckoutReconciliationScheduler {
    override fun schedule() {
        WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<CheckoutReconciliationWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build())
    }
    companion object { const val NAME = "checkout-reconciliation" }
}

/**
 * HU16/HU31: recovers the result of an uncertain purchase of the CURRENT account with the existing read-only endpoint
 * (GET order-attempts/{intentId} through CheckoutOrderOperations.resolve(send = false)). It never creates orders,
 * quotes or payments and never re-sends the POST. The receipt is accepted only if it matches the stored intent exactly
 * (HttpOrderReader compares intentId, UID, prices and snapshots). It shares the per-account lock with the manual
 * recovery: a concurrent manual action makes it Busy and it simply retries later.
 */
@HiltWorker
internal class CheckoutReconciliationWorker @AssistedInject constructor(
    @Assisted context: Context, @Assisted params: WorkerParameters,
    private val operations: CheckoutOrderOperations, private val sessions: CartSessionSource,
    private val budget: ReconciliationBudget,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val session = sessions.current()
        if (session.uid == null) return Result.success() // signed out: re-scheduled when that account signs in again
        val found = operations.pending(session, null)
        if (found !is CheckoutConfirmation.Pending) return reconciliationResult(found, 0)
        // The budget is per intent and persistent: restarts, sign-ins or new schedules never reset it.
        if (budget.isExhausted(found.intentId)) return Result.success()
        val outcome = operations.resolve(session, found.intentId, send = false)
        // Busy = a manual recovery held the lock and did the GET itself: not counted against the automatic budget.
        val attempts = if (outcome == CheckoutConfirmation.Busy) budget.attempts(found.intentId) else budget.recordAttempt(found.intentId)
        if (outcome !is CheckoutConfirmation.Pending && outcome != CheckoutConfirmation.Busy &&
            outcome != CheckoutConfirmation.StorageError) budget.clear(found.intentId)
        return reconciliationResult(outcome, attempts)
    }
}

/**
 * HU31: persistent count of automatic recoveries per intent (SharedPreferences, excluded from backups like every
 * preference file). Only random intent ids and counters are stored: no UID, tokens, amounts or addresses.
 */
@javax.inject.Singleton
internal class ReconciliationBudget(private val store: AttemptStore) :
    com.chaskifood.app.feature.checkout.domain.CheckoutAutoRecovery {
    @Inject constructor(@ApplicationContext context: Context) : this(PrefsAttemptStore(context))

    @Synchronized fun recordAttempt(intentId: String): Int = (store.get(intentId) + 1).also { store.put(intentId, it) }
    fun attempts(intentId: String): Int = store.get(intentId)
    fun isExhausted(intentId: String): Boolean = attempts(intentId) >= MAX_RECONCILIATION_ATTEMPTS
    fun clear(intentId: String) = store.remove(intentId)
    override suspend fun status(intentId: String) =
        if (isExhausted(intentId)) com.chaskifood.app.feature.checkout.domain.AutoRecovery.EXHAUSTED
        else com.chaskifood.app.feature.checkout.domain.AutoRecovery.SCHEDULED
}

internal interface AttemptStore {
    fun get(intentId: String): Int
    fun put(intentId: String, attempts: Int)
    fun remove(intentId: String)
}

private class PrefsAttemptStore(context: Context) : AttemptStore {
    // commit(): the counter must survive a process kill right after the attempt, or restarts could reset the budget.
    private val prefs = context.getSharedPreferences("chaski_checkout_reconciliation", Context.MODE_PRIVATE)
    override fun get(intentId: String) = prefs.getInt(intentId, 0)
    override fun put(intentId: String, attempts: Int) { prefs.edit().putInt(intentId, attempts).commit() }
    override fun remove(intentId: String) { prefs.edit().remove(intentId).commit() }
}

/** Pure mapping (unit-tested). Only an authoritative Success/Rejected finishes the work; ambiguity never confirms. */
internal fun reconciliationResult(outcome: CheckoutConfirmation, attempts: Int): androidx.work.ListenableWorker.Result = when (outcome) {
    // Busy: a manual recovery holds the per-account lock; it is not counted as an exhausting network attempt here.
    is CheckoutConfirmation.Pending, CheckoutConfirmation.Busy, CheckoutConfirmation.StorageError ->
        // Still uncertain (ATTEMPT_NOT_OBSERVED, 5xx, 429, timeout, auth refresh…): bounded retries, then the manual
        // "Recuperar compra" remains available; the intent is never deleted nor confirmed by this worker.
        if (attempts >= MAX_RECONCILIATION_ATTEMPTS) androidx.work.ListenableWorker.Result.success() else androidx.work.ListenableWorker.Result.retry()
    else -> androidx.work.ListenableWorker.Result.success() // Success, Rejected, None, Conflict (manual), SessionChanged…
}

internal const val MAX_RECONCILIATION_ATTEMPTS = 10

/** Re-schedules the recovery when an account with an unresolved purchase signs in (also after a restart). */
internal class CheckoutSyncContributor @Inject constructor(
    private val operations: CheckoutOrderOperations, private val sessions: CartSessionSource,
    private val scheduler: CheckoutReconciliationScheduler, private val budget: ReconciliationBudget,
) : SyncContributor {
    override fun onAppStart(context: Context) = Unit
    override suspend fun onSession(context: Context, uid: String?) {
        if (uid == null) return
        val session = sessions.current()
        if (session.uid != uid) return
        val found = operations.pending(session, null)
        if (found is CheckoutConfirmation.Pending && !budget.isExhausted(found.intentId)) scheduler.schedule()
    }
}
