package com.chaskifood.app.feature.rating.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.chaskifood.app.core.network.NetworkStatus
import com.chaskifood.app.feature.rating.domain.DeliveryOutcome
import com.chaskifood.app.feature.rating.domain.OrderRatingRepository
import com.chaskifood.app.feature.rating.domain.PendingRating
import com.chaskifood.app.feature.rating.domain.PendingRatingState
import com.chaskifood.app.feature.rating.domain.RatingDraft
import com.chaskifood.app.feature.rating.domain.RatingResult
import com.chaskifood.app.feature.rating.domain.RatingStatus
import com.chaskifood.app.feature.rating.domain.SubmitOutcome
import com.chaskifood.app.feature.rating.domain.SubmittedRating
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
class OrderRatingViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val store = ViewModelStore()
    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() { store.clear(); Dispatchers.resetMain() }

    private class Repo : OrderRatingRepository {
        var status: RatingResult<RatingStatus> = RatingResult.Ok(RatingStatus.Eligible(DeliveryOutcome.SUCCESS, 9_999))
        var submitResult: RatingResult<SubmitOutcome> = RatingResult.Unavailable
        val pending = MutableStateFlow<PendingRating?>(null)
        val operations = mutableListOf<String>()
        override suspend fun status(orderId: String) = status
        override suspend fun submit(orderId: String, operationId: String, draft: RatingDraft, eligible: RatingStatus.Eligible): RatingResult<SubmitOutcome> {
            operations += operationId
            if (submitResult == RatingResult.Unavailable) pending.value = PendingRating(orderId, operationId, draft, 9_999, PendingRatingState.PENDING, 1)
            return submitResult
        }
        override fun observePending(orderId: String) = pending
        override suspend fun retryPending(orderId: String) = Unit
        override suspend fun discardPending(orderId: String) { pending.value = null }
    }
    private val online = MutableStateFlow(true)
    private fun model(repo: Repo, handle: SavedStateHandle = SavedStateHandle(mapOf("orderId" to "o1"))) =
        OrderRatingViewModel(repo, handle, object : NetworkStatus { override val online = this@OrderRatingViewModelTest.online })
            .also { store.put("vm${store.keys().size}", it) }

    @Test fun `a successful delivery needs both scores before review`() = runTest {
        val vm = model(Repo()); runCurrent()
        vm.edit(RatingDraft(4, null, null))
        assertFalse((vm.state.value as RatingUiState.Form).canReview)
        vm.edit(RatingDraft(4, 5, null)); vm.review(true)
        assertTrue((vm.state.value as RatingUiState.Form).confirming)
    }

    @Test fun `an unknown result becomes pending, never not registered, and waiting offline is not syncing`() = runTest {
        val repo = Repo(); val handle = SavedStateHandle(mapOf("orderId" to "o1"))
        val vm = model(repo, handle); runCurrent()
        vm.edit(RatingDraft(4, 5, null)); vm.review(true); vm.submit(); runCurrent()
        val pending = vm.state.value as RatingUiState.Pending
        assertTrue(pending.online)
        online.value = false; runCurrent()
        assertFalse((vm.state.value as RatingUiState.Pending).online)
        assertTrue(pendingMessage(pending.pending, false).startsWith("Sin conexión"))
        // A recreated screen (same SavedStateHandle) keeps the SAME operation id.
        assertEquals(repo.operations.single(), handle.get<String>("rating_operation_id"))
    }

    @Test fun `a rating stored from another device is shown as already registered`() = runTest {
        val repo = Repo().apply { status = RatingResult.Ok(RatingStatus.Rated(SubmittedRating(5, 4, null, DeliveryOutcome.SUCCESS, 1))) }
        val vm = model(repo); runCurrent()
        assertTrue((vm.state.value as RatingUiState.Registered).elsewhere)
    }

    @Test fun `offline without a server answer the form never starts (D3)`() = runTest {
        val vm = model(Repo().apply { status = RatingResult.Unavailable }); runCurrent()
        assertTrue(vm.state.value is RatingUiState.Unavailable)
    }
}
