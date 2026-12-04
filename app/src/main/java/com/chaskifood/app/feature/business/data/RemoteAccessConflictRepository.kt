package com.chaskifood.app.feature.business.data

import com.chaskifood.app.feature.business.data.remote.*
import com.chaskifood.app.feature.business.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import retrofit2.Response
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Accede a foodApi con el token de la sesión actual; la autorización (admin verificado) la decide el backend. */
@Singleton
class RemoteAccessConflictRepository @Inject constructor(
    private val api: AccessConflictApi,
    private val sessions: CommercialSessionSource,
    private val json: Json,
) : AccessConflictRepository {
    private val mutex = Mutex()
    /** Un operationId por solicitud idéntica hasta recibir respuesta definitiva (solo en memoria, como D-C9). */
    private val operations = mutableMapOf<ResolveConflictRequest, String>()

    override suspend fun list(cursor: String?, limit: Int): AccessConflictPage = withContext(Dispatchers.IO) {
        val page = value(api.list(bearer(), cursor, limit))
        AccessConflictPage(page.items.map { item ->
            AccessConflictSummary(item.conflictId, item.email, item.uidMasked, item.ownBusiness.businessName,
                item.ownBusiness.status, item.verifiedManagerAssignments,
                runCatching { ConflictAttention.valueOf(item.attention) }.getOrDefault(ConflictAttention.UNKNOWN))
        }, page.nextCursor)
    }

    override suspend fun detail(conflictId: String): AccessConflictDetail = withContext(Dispatchers.IO) {
        val d = value(api.detail(bearer(), conflictId))
        AccessConflictDetail(d.conflictId, d.email, d.uidMasked, d.revision, d.ownBusiness.businessName, d.ownBusiness.status,
            d.assignments.map { a -> ConflictAssignment(a.assignmentId, a.businessId, a.businessName, a.businessStatus,
                a.storeIds, a.activeOrders, a.activeOrdersWithoutOtherManager, a.affectedOrders.map(::order)) })
    }

    override suspend fun resolve(request: ResolveConflictRequest): ResolveConflictOutcome = withContext(Dispatchers.IO) {
        mutex.withLock {
            val operationId = operations.getOrPut(request) { UUID.randomUUID().toString() }
            try {
                val command = ResolveConflictCommand(operationId = operationId, expectedRevision = request.expectedRevision,
                    businessId = request.businessId, email = request.email, reason = request.reason.trim(),
                    acknowledgeOrdersNeedingAttention = if (request.acknowledgeOrdersNeedingAttention) true else null)
                val response = withTimeoutOrNull(12_000) { api.resolve(bearer(), command) }
                    ?: throw AccessConflictFailure("RESULT_UNCERTAIN", true)
                // El cuerpo de error solo puede leerse una vez: se decodifica aquí y se reutiliza.
                val error = if (response.isSuccessful) null else decodeError(response)
                if (response.code() == 409 && error?.error == "ORDERS_NEED_ATTENTION_CONFIRMATION") {
                    operations.remove(request)
                    return@withLock ResolveConflictOutcome.ConfirmationRequired(error.affectedOrders.map(::order))
                }
                val result = value(response, error)
                if (result.action != "RESOLVE_CONFLICT") throw AccessConflictFailure("INVALID_RESPONSE", true)
                operations.remove(request)
                ResolveConflictOutcome.Resolved(result.conflictRemaining, result.affectedOrders.map(::order), result.ordersNeedingAttention)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: AccessConflictFailure) { if (!failure.uncertain) operations.remove(request); throw failure }
            catch (_: Exception) { throw AccessConflictFailure("RESULT_UNCERTAIN", true) }
        }
    }

    private suspend fun bearer(): String = try { "Bearer ${sessions.token(sessions.capture())}" }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { throw AccessConflictFailure("AUTHENTICATION_REQUIRED") }
    private fun order(dto: AffectedOrderDto) = AffectedOrder(dto.orderId, dto.storeId, dto.status)
    private fun decodeError(response: Response<*>): AccessConflictErrorDto? =
        try { json.decodeFromString(AccessConflictErrorDto.serializer(), response.errorBody()?.string().orEmpty()) } catch (_: Exception) { null }
    private fun <T> value(response: Response<T>, decoded: AccessConflictErrorDto? = null): T {
        if (response.isSuccessful) return response.body() ?: throw AccessConflictFailure("INVALID_RESPONSE", true)
        val code = (decoded ?: decodeError(response))?.error
        throw AccessConflictFailure(code ?: when (response.code()) { 401 -> "AUTHENTICATION_REQUIRED"; 403 -> "FORBIDDEN"; 404 -> "CONFLICT_NOT_FOUND"; else -> "SERVICE_UNAVAILABLE" },
            response.code() >= 500)
    }
}
