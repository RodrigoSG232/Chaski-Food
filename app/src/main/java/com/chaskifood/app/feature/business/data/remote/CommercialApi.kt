package com.chaskifood.app.feature.business.data.remote

import kotlinx.serialization.Serializable
import retrofit2.Response
import retrofit2.http.*

@Serializable
data class CommercialBusiness(val businessName: String, val ruc: String, val legalAddress: String,
    val phone: String, val email: String, val category: String)
@Serializable
data class CommercialMutation(val action: String, val businessId: String? = null, val email: String? = null,
    val storeIds: List<String>? = null, val fullName: String? = null, val phone: String? = null,
    val business: CommercialBusiness? = null, val previousEmail: String? = null,
    /** D-C10: security revocation (REVOKE only) with its audited reason; skips only the continuity rule. */
    val urgent: Boolean? = null, val reason: String? = null)
@Serializable
data class CommercialCommand(val action: String, val operationId: String, val expectedRevision: Long,
    val businessId: String? = null, val email: String? = null, val storeIds: List<String>? = null,
    val fullName: String? = null, val phone: String? = null, val business: CommercialBusiness? = null,
    val previousEmail: String? = null, val previousRevision: Long? = null,
    val urgent: Boolean? = null, val reason: String? = null)
@Serializable data class CommercialRevisionRequest(val businessId: String, val email: String? = null)
@Serializable data class CommercialRevision(val revision: Long)
/** [ordersNeedingAttention] is only present after an urgent revocation (orders left waiting for the store). */
@Serializable data class CommercialResult(val action: String, val revision: Long, val urgent: Boolean? = null,
    val ordersNeedingAttention: Int? = null)
@Serializable data class CommercialFactsSummary(val uid: String)
@Serializable data class CommercialError(val error: String)
/** D-C9: administrative suspension with store cascade, executed atomically by foodApi. */
@Serializable data class BusinessSuspensionRequest(val operationId: String, val businessId: String, val reason: String)
@Serializable data class BusinessSuspensionResponse(val outcome: String, val inactivatedStores: Int)

interface CommercialApi {
    @GET("access/facts") suspend fun facts(@Header("Authorization") authorization: String): Response<CommercialFactsSummary>
    @POST("access/operations") suspend fun execute(@Header("Authorization") authorization: String, @Body command: CommercialCommand): Response<CommercialResult>
    @GET("access/revision") suspend fun ownRevision(@Header("Authorization") authorization: String): Response<CommercialRevision>
    @POST("admin/business-suspensions") suspend fun suspendBusiness(@Header("Authorization") authorization: String, @Body request: BusinessSuspensionRequest): Response<BusinessSuspensionResponse>
    @POST("access/assignment-revision") suspend fun revision(@Header("Authorization") authorization: String, @Body target: CommercialRevisionRequest): Response<CommercialRevision>
}
