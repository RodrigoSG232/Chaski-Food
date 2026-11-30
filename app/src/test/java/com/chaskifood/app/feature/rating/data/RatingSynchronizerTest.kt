package com.chaskifood.app.feature.rating.data

import com.chaskifood.app.feature.cart.data.CartSession
import com.chaskifood.app.feature.rating.data.local.PendingRatingDao
import com.chaskifood.app.feature.rating.data.local.PendingRatingEntity
import com.chaskifood.app.feature.rating.domain.DeliveryOutcome
import com.chaskifood.app.feature.rating.domain.PendingRatingState
import com.chaskifood.app.feature.rating.domain.RatingDraft
import com.chaskifood.app.feature.rating.domain.RatingResult
import com.chaskifood.app.feature.rating.domain.RatingStatus
import com.chaskifood.app.feature.rating.domain.SubmitOutcome
import com.chaskifood.app.feature.rating.domain.SubmittedRating
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** HU27/HU31: only a confirmed answer removes a pending rating; budget, expiry, conflicts and sessions. */
class RatingSynchronizerTest {
    private class Dao : PendingRatingDao {
        val rows = MutableStateFlow<Map<Pair<String, String>, PendingRatingEntity>>(emptyMap())
        override suspend fun save(entity: PendingRatingEntity) { rows.value = rows.value + ((entity.ownerUid to entity.orderId) to entity) }
        override suspend fun find(ownerUid: String, orderId: String) = rows.value[ownerUid to orderId]
        override fun observe(ownerUid: String, orderId: String): Flow<PendingRatingEntity?> = rows.map { it[ownerUid to orderId] }
        override suspend fun pendingFor(ownerUid: String) = rows.value.values.filter { it.ownerUid == ownerUid && it.state == "PENDING" }
        override suspend fun pendingCount(ownerUid: String) = pendingFor(ownerUid).size
        override suspend fun deleteConfirmed(ownerUid: String, orderId: String, operationId: String) {
            if (rows.value[ownerUid to orderId]?.operationId == operationId) rows.value = rows.value - (ownerUid to orderId)
        }
        override suspend fun delete(ownerUid: String, orderId: String) { rows.value = rows.value - (ownerUid to orderId) }
        override suspend fun deleteForOwner(ownerUid: String) { rows.value = rows.value.filterKeys { it.first != ownerUid } }
    }
    private class Remote : RatingRemote {
        var next: RatingResult<SubmitOutcome> = RatingResult.Unavailable
        val sent = mutableListOf<String>()
        override suspend fun status(session: CartSession, orderId: String): RatingResult<RatingStatus> = RatingResult.Unavailable
        override suspend fun submit(session: CartSession, orderId: String, operationId: String, draft: RatingDraft): RatingResult<SubmitOutcome> {
            sent += operationId; return next
        }
    }
    private val dao = Dao(); private val remote = Remote()
    private val sync = RatingSynchronizer(dao, remote).also { it.clock = { 1_000L } }
    private val session = CartSession("uid-a", 1)
    private fun row(order: String = "o1", uid: String = "uid-a", deadline: Long = 10_000L, attempts: Int = 0) =
        PendingRatingEntity(uid, order, "op-$order", 4, 5, null, deadline, "PENDING", attempts, 0, 0)
    private val confirmed = SubmitOutcome.Registered(SubmittedRating(4, 5, null, DeliveryOutcome.SUCCESS, 1))

    @Test fun `uncertain answers keep the same operation and count persistently until the budget is spent`() = runTest {
        dao.save(row())
        repeat(MAX_RATING_ATTEMPTS - 1) { assertEquals(RatingSynchronizer.Pass.RETRY, sync.processPending(session)) }
        assertEquals(RatingSynchronizer.Pass.DONE, sync.processPending(session)) // 10th attempt spends the budget
        assertEquals(PendingRatingState.FAILED.name, dao.find("uid-a", "o1")!!.state)
        assertTrue(remote.sent.all { it == "op-o1" }); assertEquals(MAX_RATING_ATTEMPTS, remote.sent.size)
        assertEquals(RatingSynchronizer.Pass.DONE, sync.processPending(session)); assertEquals(MAX_RATING_ATTEMPTS, remote.sent.size)
    }

    @Test fun `only a confirmed registration removes the row, conflicts and closures stay visible`() = runTest {
        dao.save(row("o1")); remote.next = RatingResult.Ok(confirmed); sync.processPending(session)
        assertNull(dao.find("uid-a", "o1"))
        dao.save(row("o2")); remote.next = RatingResult.Ok(SubmitOutcome.AlreadyRatedDifferently); sync.processPending(session)
        assertEquals("CONFLICT", dao.find("uid-a", "o2")!!.state)
        dao.save(row("o3")); remote.next = RatingResult.Ok(SubmitOutcome.WindowClosed); sync.processPending(session)
        assertEquals("EXPIRED", dao.find("uid-a", "o3")!!.state)
        dao.save(row("o4")); remote.next = RatingResult.Ok(SubmitOutcome.NotRateable); sync.processPending(session)
        assertEquals("REJECTED", dao.find("uid-a", "o4")!!.state)
    }

    @Test fun `an expired rating is never sent and another account's rows are never touched`() = runTest {
        dao.save(row("old", deadline = 500L)); dao.save(row("b", uid = "uid-b"))
        remote.next = RatingResult.Ok(confirmed); sync.processPending(session)
        assertEquals("EXPIRED", dao.find("uid-a", "old")!!.state); assertFalse(remote.sent.contains("op-old"))
        assertEquals("PENDING", dao.find("uid-b", "b")!!.state); assertFalse(remote.sent.contains("op-b"))
    }

    @Test fun `a changed session stops the pass without spending attempts`() = runTest {
        dao.save(row()); remote.next = RatingResult.StaleSession
        assertEquals(RatingSynchronizer.Pass.RETRY, sync.processPending(session))
        assertEquals(0, dao.find("uid-a", "o1")!!.attempts)
        dao.deleteForOwner("uid-a"); assertNull(dao.find("uid-a", "o1"))
    }
}
