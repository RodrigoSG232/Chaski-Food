package com.chaskifood.app.feature.rating.data

import com.chaskifood.app.feature.cart.data.CartSession
import com.chaskifood.app.feature.cart.data.CartSessionSource
import com.chaskifood.app.feature.checkout.data.BuyerAuthenticationRequired
import com.chaskifood.app.feature.checkout.data.BuyerSessionChanged
import com.chaskifood.app.feature.checkout.data.BuyerTokenSource
import com.chaskifood.app.feature.rating.domain.DeliveryOutcome
import com.chaskifood.app.feature.rating.domain.RatingDraft
import com.chaskifood.app.feature.rating.domain.RatingResult
import com.chaskifood.app.feature.rating.domain.RatingStatus
import com.chaskifood.app.feature.rating.domain.SubmitOutcome
import com.chaskifood.app.feature.rating.domain.SubmittedRating
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import javax.inject.Inject

private val ORDER_ID = Regex("[0-9a-f]{64}")

/** Transport of HU27, shared by the screen and the background worker. Never publishes an answer of another session. */
internal interface RatingRemote {
    suspend fun status(session: CartSession, orderId: String): RatingResult<RatingStatus>
    suspend fun submit(session: CartSession, orderId: String, operationId: String, draft: RatingDraft): RatingResult<SubmitOutcome>
}

internal class HttpRatingRemote @Inject constructor(
    private val api: OrderRatingApi, private val tokens: BuyerTokenSource, private val sessions: CartSessionSource,
) : RatingRemote {
    private val json = Json { ignoreUnknownKeys = true }
    private fun current(session: CartSession) =
        sessions.isCurrent(session) && session.uid != null && tokens.isCurrent(session.uid, session.generation)

    override suspend fun status(session: CartSession, orderId: String): RatingResult<RatingStatus> = guarded(session) { bearer ->
        if (!orderId.matches(ORDER_ID)) return@guarded RatingResult.NotFound
        val response = api.status(bearer, orderId)
        if (!current(session)) return@guarded RatingResult.StaleSession
        when (response.code()) {
            200 -> RatingResult.Ok(requireNotNull(response.body()).toDomain())
            404 -> RatingResult.NotFound
            401, 403 -> RatingResult.AuthenticationRequired
            else -> RatingResult.Unavailable
        }
    }

    override suspend fun submit(session: CartSession, orderId: String, operationId: String, draft: RatingDraft):
        RatingResult<SubmitOutcome> = guarded(session) { bearer ->
        if (!orderId.matches(ORDER_ID) || !draft.isValid) return@guarded RatingResult.Ok(SubmitOutcome.Invalid)
        val response = api.submit(bearer, orderId, RatingSubmitRequest(operationId, draft.storeScore, draft.deliveryScore,
            draft.comment?.trim()?.takeIf { it.isNotEmpty() }))
        if (!current(session)) return@guarded RatingResult.StaleSession
        val error = response.errorBody()?.string()?.let { runCatching { json.decodeFromString<RatingErrorResponse>(it).error }.getOrNull() }
        when (response.code()) {
            200 -> {
                val body = requireNotNull(response.body())
                require(body.contractVersion == 1 && body.outcome == "RATED")
                RatingResult.Ok(SubmitOutcome.Registered(body.rating.toDomain()))
            }
            // ALREADY_RATED is NOT a confirmation: the stored rating is read back and compared with what we sent.
            409 -> when (error) {
                "ALREADY_RATED" -> confirmExisting(session, orderId, draft)
                "IDEMPOTENCY_CONFLICT" -> RatingResult.Ok(SubmitOutcome.AlreadyRatedDifferently)
                "RATING_WINDOW_CLOSED" -> RatingResult.Ok(SubmitOutcome.WindowClosed)
                "ORDER_NOT_RATEABLE" -> RatingResult.Ok(SubmitOutcome.NotRateable)
                else -> RatingResult.Unavailable
            }
            422 -> RatingResult.Ok(if (error == "DELIVERY_SCORE_REQUIRED") SubmitOutcome.DeliveryScoreRequired else SubmitOutcome.Invalid)
            400 -> RatingResult.Ok(SubmitOutcome.Invalid)
            404 -> RatingResult.NotFound
            401, 403 -> RatingResult.AuthenticationRequired
            else -> RatingResult.Unavailable
        }
    }

    private suspend fun confirmExisting(session: CartSession, orderId: String, draft: RatingDraft): RatingResult<SubmitOutcome> =
        when (val status = status(session, orderId)) {
            is RatingResult.Ok -> {
                val rated = (status.value as? RatingStatus.Rated)?.rating
                RatingResult.Ok(if (rated != null && rated.matches(draft)) SubmitOutcome.Registered(rated) else SubmitOutcome.AlreadyRatedDifferently)
            }
            RatingResult.NotFound -> RatingResult.NotFound
            RatingResult.AuthenticationRequired -> RatingResult.AuthenticationRequired
            RatingResult.StaleSession -> RatingResult.StaleSession
            RatingResult.Unavailable -> RatingResult.Unavailable
        }

    private suspend fun <T> guarded(session: CartSession, call: suspend (String) -> RatingResult<T>): RatingResult<T> {
        val uid = session.uid ?: return RatingResult.AuthenticationRequired
        if (!current(session)) return RatingResult.StaleSession
        return try {
            withTimeoutOrNull(15_000) {
                val token = tokens.token(uid, session.generation)
                if (!current(session)) RatingResult.StaleSession else call("Bearer $token")
            } ?: RatingResult.Unavailable
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: BuyerSessionChanged) { RatingResult.StaleSession }
        catch (_: BuyerAuthenticationRequired) { RatingResult.AuthenticationRequired }
        catch (_: Exception) { RatingResult.Unavailable }
    }
}

/** The server trims and empties the comment the same way, so a replay compares equal. */
internal fun SubmittedRating.matches(draft: RatingDraft): Boolean = storeScore == draft.storeScore &&
    deliveryScore == draft.deliveryScore && (comment ?: "") == (draft.comment?.trim() ?: "")

private fun RatingResponse.toDomain() = SubmittedRating(storeScore, deliveryScore, comment,
    DeliveryOutcome.valueOf(deliveryOutcome), createdAtEpochMillis)

private fun RatingStatusResponse.toDomain(): RatingStatus {
    require(contractVersion == 1)
    return when (status) {
        "RATED" -> RatingStatus.Rated(requireNotNull(rating).toDomain())
        "ELIGIBLE" -> RatingStatus.Eligible(DeliveryOutcome.valueOf(requireNotNull(deliveryOutcome)), requireNotNull(deadlineEpochMillis))
        "WINDOW_CLOSED" -> RatingStatus.WindowClosed
        else -> RatingStatus.NotRateable
    }
}
