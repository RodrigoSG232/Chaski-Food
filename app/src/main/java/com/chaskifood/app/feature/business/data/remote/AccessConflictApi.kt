package com.chaskifood.app.feature.business.data.remote

import kotlinx.serialization.Serializable
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/** F6 (DEC-HU34-11): contrato JSON de la cola/detalle de conflictos y de RESOLVE_CONFLICT en foodApi. */
@Serializable data class ConflictOwnBusinessDto(val businessId: String, val businessName: String = "", val status: String? = null)
@Serializable data class ConflictListItemDto(val conflictId: String, val email: String, val uidMasked: String,
    val ownBusiness: ConflictOwnBusinessDto, val verifiedManagerAssignments: Int, val attention: String = "UNKNOWN")
@Serializable data class ConflictListDto(val contractVersion: Int, val items: List<ConflictListItemDto>, val nextCursor: String? = null)
@Serializable data class AffectedOrderDto(val orderId: String, val storeId: String, val status: String)
@Serializable data class ConflictAssignmentDto(val assignmentId: String, val businessId: String, val businessName: String = "",
    val businessStatus: String? = null, val storeIds: List<String>, val activeOrders: Int = 0,
    val activeOrdersWithoutOtherManager: Int, val affectedOrders: List<AffectedOrderDto> = emptyList())
@Serializable data class ConflictDetailDto(val contractVersion: Int, val conflictId: String, val email: String, val uidMasked: String,
    val revision: Long, val ownBusiness: ConflictOwnBusinessDto, val assignments: List<ConflictAssignmentDto>)
@Serializable data class ResolveConflictCommand(val action: String = "RESOLVE_CONFLICT", val operationId: String,
    val expectedRevision: Long, val businessId: String, val email: String, val reason: String,
    val acknowledgeOrdersNeedingAttention: Boolean? = null)
@Serializable data class ResolveConflictResultDto(val action: String, val revision: Long, val conflictRemaining: Boolean,
    val ordersNeedingAttention: Int = 0, val affectedOrders: List<AffectedOrderDto> = emptyList())
/** Cuerpo de error; en ORDERS_NEED_ATTENTION_CONFIRMATION trae la lista recalculada por el servidor. */
@Serializable data class AccessConflictErrorDto(val error: String, val affectedOrders: List<AffectedOrderDto> = emptyList())

interface AccessConflictApi {
    @GET("admin/access/conflicts") suspend fun list(@Header("Authorization") authorization: String,
        @Query("cursor") cursor: String?, @Query("limit") limit: Int): Response<ConflictListDto>
    @GET("admin/access/conflicts/{conflictId}") suspend fun detail(@Header("Authorization") authorization: String,
        @Path("conflictId") conflictId: String): Response<ConflictDetailDto>
    @POST("access/operations") suspend fun resolve(@Header("Authorization") authorization: String,
        @Body command: ResolveConflictCommand): Response<ResolveConflictResultDto>
}
