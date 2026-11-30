package com.chaskifood.app.feature.rating.data

import kotlinx.serialization.Serializable
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

@Serializable internal data class RatingStatusResponse(val contractVersion: Int, val status: String, val deliveryOutcome: String?,
    val deadlineEpochMillis: Long?, val rating: RatingResponse?)
@Serializable internal data class RatingResponse(val storeScore: Int, val deliveryScore: Int?, val comment: String?,
    val deliveryOutcome: String, val createdAtEpochMillis: Long?)
@Serializable internal data class RatingSubmitRequest(val operationId: String, val storeScore: Int, val deliveryScore: Int?,
    val comment: String?)
@Serializable internal data class RatingSubmitResponse(val contractVersion: Int, val outcome: String, val replayed: Boolean,
    val rating: RatingResponse)
@Serializable internal data class RatingErrorResponse(val error: String)
@Serializable internal data class StoreRatingsResponse(val contractVersion: Int, val stores: List<StoreRatingResponse>)
@Serializable internal data class StoreRatingResponse(val storeId: String, val count: Int, val average: Double?)

internal interface OrderRatingApi {
    @GET("me/orders/{orderId}/rating")
    suspend fun status(@Header("Authorization") authorization: String, @Path("orderId") orderId: String): Response<RatingStatusResponse>
    @POST("me/orders/{orderId}/rating")
    suspend fun submit(@Header("Authorization") authorization: String, @Path("orderId") orderId: String,
        @Body body: RatingSubmitRequest): Response<RatingSubmitResponse>
    @GET("store-ratings")
    suspend fun storeRatings(@Header("Authorization") authorization: String, @Query("storeIds") storeIds: String): Response<StoreRatingsResponse>
}
