package com.chaskifood.app.feature.business.domain

/** F6 (DEC-HU34-11): conflicto propietario + responsable verificado. Sin precedencia automática. */
enum class ConflictAttention { REQUIRED, NONE, UNKNOWN }
data class AccessConflictSummary(val conflictId: String, val email: String, val uidMasked: String,
    val ownBusinessName: String, val ownBusinessStatus: String?, val verifiedManagerAssignments: Int, val attention: ConflictAttention)
data class AccessConflictPage(val items: List<AccessConflictSummary>, val nextCursor: String?)
data class AffectedOrder(val orderId: String, val storeId: String, val status: String)
/** [activeOrders]: pedidos activos de sus locales; [ordersWithoutOtherManager]: los que quedarían sin otro responsable VERIFIED. */
data class ConflictAssignment(val assignmentId: String, val businessId: String, val businessName: String,
    val businessStatus: String?, val storeIds: List<String>, val activeOrders: Int,
    val ordersWithoutOtherManager: Int, val affectedOrders: List<AffectedOrder>)
data class AccessConflictDetail(val conflictId: String, val email: String, val uidMasked: String, val revision: Long,
    val ownBusinessName: String, val ownBusinessStatus: String?, val assignments: List<ConflictAssignment>)
data class ResolveConflictRequest(val conflictId: String, val email: String, val businessId: String,
    val expectedRevision: Long, val reason: String, val acknowledgeOrdersNeedingAttention: Boolean)
sealed interface ResolveConflictOutcome {
    data class Resolved(val conflictRemaining: Boolean, val affectedOrders: List<AffectedOrder>, val ordersNeedingAttention: Int) : ResolveConflictOutcome
    /** 409 ORDERS_NEED_ATTENTION_CONFIRMATION: no se revocó nada; lista actual según el servidor. */
    data class ConfirmationRequired(val affectedOrders: List<AffectedOrder>) : ResolveConflictOutcome
}
/** [uncertain]: respuesta perdida; el reintento reutiliza el mismo operationId. */
class AccessConflictFailure(val code: String, val uncertain: Boolean = false) : Exception(code)

interface AccessConflictRepository {
    suspend fun list(cursor: String?, limit: Int = PAGE_SIZE): AccessConflictPage
    suspend fun detail(conflictId: String): AccessConflictDetail
    suspend fun resolve(request: ResolveConflictRequest): ResolveConflictOutcome
    companion object { const val PAGE_SIZE = 20 }
}
