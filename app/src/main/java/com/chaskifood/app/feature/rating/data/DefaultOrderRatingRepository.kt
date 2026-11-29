@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.chaskifood.app.feature.rating.data

import com.chaskifood.app.core.session.AccountScopedStore
import com.chaskifood.app.feature.cart.data.CartSessionSource
import com.chaskifood.app.feature.rating.data.local.PendingRatingDao
import com.chaskifood.app.feature.rating.data.local.PendingRatingEntity
import com.chaskifood.app.feature.rating.domain.OrderRatingRepository
import com.chaskifood.app.feature.rating.domain.PendingRating
import com.chaskifood.app.feature.rating.domain.PendingRatingState
import com.chaskifood.app.feature.rating.domain.RatingDraft
import com.chaskifood.app.feature.rating.domain.RatingResult
import com.chaskifood.app.feature.rating.domain.RatingStatus
import com.chaskifood.app.feature.rating.domain.SubmitOutcome
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * HU27: write-ahead pending row BEFORE the POST (a process death during the request keeps the same operationId), deleted
 * only on an authoritative confirmation. Queuing requires an eligibility confirmed online by the server for this
 * account (D3: nothing private is read from cache to start a rating offline).
 */
@Singleton
internal class DefaultOrderRatingRepository @Inject constructor(
    private val remote: RatingRemote, private val dao: PendingRatingDao, private val synchronizer: RatingSynchronizer,
    private val scheduler: RatingSubmissionScheduler, private val sessions: CartSessionSource,
) : OrderRatingRepository, AccountScopedStore, com.chaskifood.app.feature.rating.domain.UnsentRatings {

    override suspend fun status(orderId: String): RatingResult<RatingStatus> = remote.status(sessions.current(), orderId)

    override suspend fun submit(orderId: String, operationId: String, draft: RatingDraft, eligible: RatingStatus.Eligible):
        RatingResult<SubmitOutcome> {
        val session = sessions.current()
        val uid = session.uid ?: return RatingResult.AuthenticationRequired
        if (!draft.isValid) return RatingResult.Ok(SubmitOutcome.Invalid)
        val now = synchronizer.clock()
        val existing = dao.find(uid, orderId)
        val row = if (existing != null && existing.operationId == operationId) existing.copy(state = PendingRatingState.PENDING.name)
            else PendingRatingEntity(uid, orderId, operationId, draft.storeScore, draft.deliveryScore,
                draft.comment?.trim()?.takeIf { it.isNotEmpty() }, eligible.deadlineEpochMillis,
                PendingRatingState.PENDING.name, 0, now, now)
        dao.save(row)
        val result = synchronizer.send(session, row)
        if (result == RatingResult.Unavailable && dao.find(uid, orderId)?.state == PendingRatingState.PENDING.name) scheduler.schedule()
        return result
    }

    override fun observePending(orderId: String): Flow<PendingRating?> = sessions.sessions.flatMapLatest { session ->
        val uid = session.uid ?: return@flatMapLatest flowOf(null)
        dao.observe(uid, orderId).map { it?.toDomain() }
    }

    override suspend fun retryPending(orderId: String) {
        val uid = sessions.current().uid ?: return
        val row = dao.find(uid, orderId) ?: return
        if (row.state != PendingRatingState.FAILED.name) return
        synchronizer.exclusive { dao.save(row.copy(state = PendingRatingState.PENDING.name, attempts = 0, updatedAtEpochMillis = synchronizer.clock())) }
        scheduler.schedule()
    }

    override suspend fun discardPending(orderId: String) {
        val uid = sessions.current().uid ?: return
        // Under the same lock as any send: never deletes a row while its POST is in flight (local only, never remote).
        synchronizer.exclusive { dao.delete(uid, orderId) }
    }

    /** D-D4: explicit sign-out removes this account's unsent ratings (the UI warns before signing out). */
    override suspend fun clearAccount(uid: String) = dao.deleteForOwner(uid)

    override suspend fun count(): Int = sessions.current().uid?.let { dao.pendingCount(it) } ?: 0
}

private fun PendingRatingEntity.toDomain() = PendingRating(orderId, operationId, RatingDraft(storeScore, deliveryScore, comment),
    deadlineEpochMillis, PendingRatingState.valueOf(state), attempts)
