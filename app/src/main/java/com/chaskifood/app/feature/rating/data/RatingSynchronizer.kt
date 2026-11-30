package com.chaskifood.app.feature.rating.data

import com.chaskifood.app.feature.cart.data.CartSession
import com.chaskifood.app.feature.rating.data.local.PendingRatingDao
import com.chaskifood.app.feature.rating.data.local.PendingRatingEntity
import com.chaskifood.app.feature.rating.domain.PendingRatingState
import com.chaskifood.app.feature.rating.domain.RatingDraft
import com.chaskifood.app.feature.rating.domain.RatingResult
import com.chaskifood.app.feature.rating.domain.SubmitOutcome
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

internal const val MAX_RATING_ATTEMPTS = 10

/**
 * HU27/HU31: sends pending ratings of the CURRENT account with their stable operationId. A row disappears only after
 * the server confirmed THIS content (Registered); every other terminal answer is kept with a visible state so the buyer
 * learns what happened. The mutex serializes the screen and the worker, so the same row is never sent twice at once.
 */
@Singleton
internal class RatingSynchronizer @Inject constructor(
    private val dao: PendingRatingDao, private val remote: RatingRemote,
) {
    private val lock = Mutex()
    var clock: () -> Long = System::currentTimeMillis

    enum class Pass { DONE, RETRY }

    suspend fun send(session: CartSession, row: PendingRatingEntity): RatingResult<SubmitOutcome> = lock.withLock { sendLocked(session, row) }

    suspend fun <T> exclusive(block: suspend () -> T): T = lock.withLock { block() }

    suspend fun processPending(session: CartSession): Pass = lock.withLock {
        val uid = session.uid ?: return@withLock Pass.DONE
        var retry = false
        for (row in dao.pendingFor(uid)) {
            when (sendLocked(session, row)) {
                RatingResult.StaleSession, RatingResult.AuthenticationRequired -> return@withLock Pass.RETRY // session-bound
                RatingResult.Unavailable -> if (dao.find(uid, row.orderId)?.state == PendingRatingState.PENDING.name) retry = true
                else -> Unit
            }
        }
        if (retry) Pass.RETRY else Pass.DONE
    }

    private suspend fun sendLocked(session: CartSession, row: PendingRatingEntity): RatingResult<SubmitOutcome> {
        val now = clock()
        val current = dao.find(row.ownerUid, row.orderId) ?: return RatingResult.NotFound
        if (current.operationId != row.operationId || current.state != PendingRatingState.PENDING.name) return RatingResult.NotFound
        if (now > current.deadlineEpochMillis) { mark(current, PendingRatingState.EXPIRED, now); return RatingResult.Ok(SubmitOutcome.WindowClosed) }
        if (current.attempts >= MAX_RATING_ATTEMPTS) { mark(current, PendingRatingState.FAILED, now); return RatingResult.Unavailable }
        val draft = RatingDraft(current.storeScore, current.deliveryScore, current.comment)
        val result = remote.submit(session, current.orderId, current.operationId, draft)
        when (result) {
            is RatingResult.Ok -> when (result.value) {
                is SubmitOutcome.Registered -> dao.deleteConfirmed(current.ownerUid, current.orderId, current.operationId)
                SubmitOutcome.AlreadyRatedDifferently -> mark(current, PendingRatingState.CONFLICT, now)
                SubmitOutcome.WindowClosed -> mark(current, PendingRatingState.EXPIRED, now)
                SubmitOutcome.NotRateable, SubmitOutcome.Invalid, SubmitOutcome.DeliveryScoreRequired ->
                    mark(current, PendingRatingState.REJECTED, now)
            }
            RatingResult.NotFound -> mark(current, PendingRatingState.REJECTED, now)
            RatingResult.Unavailable -> {
                val attempts = current.attempts + 1
                dao.save(current.copy(attempts = attempts, updatedAtEpochMillis = now,
                    state = if (attempts >= MAX_RATING_ATTEMPTS) PendingRatingState.FAILED.name else current.state))
            }
            RatingResult.StaleSession, RatingResult.AuthenticationRequired -> Unit
        }
        return result
    }

    private suspend fun mark(row: PendingRatingEntity, state: PendingRatingState, now: Long) =
        dao.save(row.copy(state = state.name, updatedAtEpochMillis = now))
}
