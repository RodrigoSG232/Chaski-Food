package com.chaskifood.app.feature.rating.domain

import kotlinx.coroutines.flow.Flow

/** HU27: scores 1..5; the delivery score is optional only when the delivery was unsuccessful (server rule). */
data class RatingDraft(val storeScore: Int, val deliveryScore: Int?, val comment: String?) {
    val isValid: Boolean get() = storeScore in 1..5 && (deliveryScore == null || deliveryScore in 1..5) &&
        (comment?.trim()?.length ?: 0) <= MAX_RATING_COMMENT
}

const val MAX_RATING_COMMENT = 300

enum class DeliveryOutcome { SUCCESS, UNSUCCESSFUL }

data class SubmittedRating(val storeScore: Int, val deliveryScore: Int?, val comment: String?,
    val deliveryOutcome: DeliveryOutcome, val createdAtEpochMillis: Long?)

/** Authoritative status of one order's rating, as answered by the server. */
sealed interface RatingStatus {
    data class Eligible(val outcome: DeliveryOutcome, val deadlineEpochMillis: Long) : RatingStatus
    data class Rated(val rating: SubmittedRating) : RatingStatus
    data object NotRateable : RatingStatus
    data object WindowClosed : RatingStatus
}

sealed interface RatingResult<out T> {
    data class Ok<T>(val value: T) : RatingResult<T>
    data object NotFound : RatingResult<Nothing>
    data object AuthenticationRequired : RatingResult<Nothing>
    data object StaleSession : RatingResult<Nothing>
    /** No authoritative answer (network, timeout, 5xx): the outcome of a POST is UNKNOWN, never "failed". */
    data object Unavailable : RatingResult<Nothing>
}

/** Answer to a submission. Only [Registered] means the server stored THIS rating. */
sealed interface SubmitOutcome {
    data class Registered(val rating: SubmittedRating) : SubmitOutcome
    data object AlreadyRatedDifferently : SubmitOutcome
    data object NotRateable : SubmitOutcome
    data object WindowClosed : SubmitOutcome
    data object DeliveryScoreRequired : SubmitOutcome
    data object Invalid : SubmitOutcome
}

/** Local state of a rating waiting for confirmation (HU31: deferred, idempotent write). */
enum class PendingRatingState { PENDING, EXPIRED, CONFLICT, REJECTED, FAILED }

data class PendingRating(val orderId: String, val operationId: String, val draft: RatingDraft,
    val deadlineEpochMillis: Long, val state: PendingRatingState, val attempts: Int)

interface OrderRatingRepository {
    suspend fun status(orderId: String): RatingResult<RatingStatus>
    /**
     * Sends the rating once. A result without authoritative answer keeps it as pending (only if [eligible] was confirmed
     * by the server for this account) and schedules the background submission with the SAME operationId.
     */
    suspend fun submit(orderId: String, operationId: String, draft: RatingDraft, eligible: RatingStatus.Eligible): RatingResult<SubmitOutcome>
    fun observePending(orderId: String): Flow<PendingRating?>
    /** Manual retry of a failed pending rating (same operationId, attempts budget reset by the user's explicit action). */
    suspend fun retryPending(orderId: String)
    suspend fun discardPending(orderId: String)
}

/** HU27 (D-D4): unsent ratings of the current account, so the sign-out can warn before they are discarded. */
fun interface UnsentRatings { suspend fun count(): Int }
