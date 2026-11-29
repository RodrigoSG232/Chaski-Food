package com.chaskifood.app.feature.rating.data

import com.chaskifood.app.feature.cart.data.CartSessionSource
import com.chaskifood.app.feature.checkout.data.BuyerTokenSource
import com.chaskifood.app.feature.rating.domain.StoreRating
import com.chaskifood.app.feature.rating.domain.StoreRatingsReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/** One request per 30 stores (never one per card). Any failure returns null and the cards simply show no rating. */
internal class HttpStoreRatingsReader @Inject constructor(
    private val api: OrderRatingApi, private val tokens: BuyerTokenSource, private val sessions: CartSessionSource,
) : StoreRatingsReader {
    override suspend fun ratings(storeIds: List<String>): Map<String, StoreRating>? {
        val ids = storeIds.distinct().filter { it.matches(Regex("[A-Za-z0-9_-]{1,128}")) }
        if (ids.isEmpty()) return emptyMap()
        val session = sessions.current(); val uid = session.uid ?: return null
        return try {
            withTimeoutOrNull(10_000) {
                val bearer = "Bearer ${tokens.token(uid, session.generation)}"
                ids.chunked(30).flatMap { chunk ->
                    val response = api.storeRatings(bearer, chunk.joinToString(","))
                    val body = response.body()?.takeIf { response.code() == 200 && it.contractVersion == 1 } ?: return@withTimeoutOrNull null
                    body.stores.map { StoreRating(it.storeId, it.count, it.average) }
                }.associateBy { it.storeId }
            }
        } catch (c: CancellationException) { throw c } catch (_: Exception) { null }
    }
}
