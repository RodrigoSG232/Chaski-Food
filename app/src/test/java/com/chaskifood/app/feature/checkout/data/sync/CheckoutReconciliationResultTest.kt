package com.chaskifood.app.feature.checkout.data.sync

import androidx.work.ListenableWorker.Result
import com.chaskifood.app.feature.checkout.domain.CheckoutConfirmation
import com.chaskifood.app.feature.checkout.domain.OrderRejection
import com.chaskifood.app.feature.checkout.domain.OrderUncertainty
import org.junit.Assert.assertEquals
import org.junit.Test

/** HU16/HU31: only an authoritative result ends the recovery; ambiguity is retried a bounded number of times. */
class CheckoutReconciliationResultTest {
    @Test fun `uncertain, busy or storage errors retry until the limit and then leave manual recovery`() {
        for (outcome in listOf(CheckoutConfirmation.Pending("intent", OrderUncertainty.NOT_OBSERVED), CheckoutConfirmation.Busy,
                CheckoutConfirmation.StorageError)) {
            assertEquals(Result.retry(), reconciliationResult(outcome, 0))
            assertEquals(Result.success(), reconciliationResult(outcome, MAX_RECONCILIATION_ATTEMPTS))
        }
    }

    private class MemoryStore : AttemptStore {
        val map = mutableMapOf<String, Int>()
        override fun get(intentId: String) = map[intentId] ?: 0
        override fun put(intentId: String, attempts: Int) { map[intentId] = attempts }
        override fun remove(intentId: String) { map.remove(intentId) }
    }

    @Test fun `the automatic budget is per intent, persistent and stops after ten attempts`() = kotlinx.coroutines.test.runTest {
        val store = MemoryStore()
        var budget = ReconciliationBudget(store)
        repeat(4) { budget.recordAttempt("intent-a") }
        budget = ReconciliationBudget(store) // app restart / new schedule: the count is NOT reset
        repeat(6) { budget.recordAttempt("intent-a") }
        assertEquals(true, budget.isExhausted("intent-a"))
        assertEquals(com.chaskifood.app.feature.checkout.domain.AutoRecovery.EXHAUSTED, budget.status("intent-a"))
        assertEquals(Result.success(), reconciliationResult(CheckoutConfirmation.Pending("intent-a"), budget.attempts("intent-a")))
        assertEquals(com.chaskifood.app.feature.checkout.domain.AutoRecovery.SCHEDULED, budget.status("intent-b"))
        budget.clear("intent-a"); assertEquals(0, budget.attempts("intent-a"))
    }

    @Test fun `authoritative results, conflicts and session changes finish without retrying`() {
        for (outcome in listOf(CheckoutConfirmation.Rejected("intent", OrderRejection.values().first()), CheckoutConfirmation.None,
                CheckoutConfirmation.Conflict("intent"), CheckoutConfirmation.SessionChanged))
            assertEquals(Result.success(), reconciliationResult(outcome, 0))
    }
}
