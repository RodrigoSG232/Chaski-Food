package com.chaskifood.app.feature.business.data

import com.chaskifood.app.feature.business.data.remote.AdminStoreStatusRequest
import com.chaskifood.app.feature.business.data.remote.CommercialError
import com.chaskifood.app.feature.business.data.remote.CreateStoreRequest
import com.chaskifood.app.feature.business.data.remote.NewStoreDto
import com.chaskifood.app.feature.business.data.remote.StoreLifecycleApi
import com.chaskifood.app.feature.business.data.remote.StoreLifecycleResponse
import com.chaskifood.app.feature.business.data.remote.StoreStatusRequest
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

/** Error de foodApi traducido a un mensaje en español; [uncertain] = el servidor pudo haber aplicado el cambio. */
class StoreLifecycleFailure(val code: String, val uncertain: Boolean = false) : Exception(storeLifecycleMessage(code, uncertain))

internal fun storeLifecycleMessage(code: String, uncertain: Boolean): String = when (code) {
    "AUTHENTICATION_REQUIRED", "SESSION_CHANGED" -> "La sesión cambió. Vuelve a iniciar sesión e inténtalo de nuevo."
    "FORBIDDEN", "ACCESS_DENIED" -> "Tu negocio debe estar aprobado y sin permisos incompatibles para gestionar locales."
    "AUTHORIZATION_CONFLICT" -> "La cuenta tiene permisos comerciales incompatibles con esta operación."
    "PREPARATION_REQUIRED", "RECONCILIATION_REQUIRED", "INDEX_INCONSISTENT" -> "La cuenta requiere preparación o reconciliación autorizada."
    "STORE_SUSPENDED" -> "El local está suspendido por administración. Solo un administrador puede reactivarlo."
    "STORE_NOT_FOUND" -> "El local ya no existe o no pertenece a tu negocio."
    "STORE_ALREADY_EXISTS" -> "El local ya fue registrado. Actualiza la lista."
    "STORE_STATE_CHANGED" -> "El estado del local cambió. Actualiza la lista antes de continuar."
    "BUSINESS_NOT_APPROVED" -> "El negocio no está aprobado; reactiva primero el negocio."
    "OPERATION_ID_REUSED" -> "La operación anterior tenía otros datos. Actualiza y vuelve a intentarlo."
    "INVALID_REQUEST" -> "Revisa los datos del local."
    else -> if (uncertain) "No se pudo confirmar el resultado. Reintenta con los mismos datos." else "No se pudo completar la operación del local."
}

/**
 * F8: cliente de foodApi para crear locales y cambiar su estado. Un mismo operationId por petición idéntica hasta recibir
 * respuesta definitiva: reintentar tras un resultado incierto repite el recibo del servidor en vez de duplicar el cambio.
 * Los ids solo viven en memoria (como la suspensión de negocios).
 */
@Singleton
class StoreLifecycleOperations @Inject constructor(
    private val api: StoreLifecycleApi,
    private val sessions: CommercialSessionSource,
    private val json: Json,
) {
    private val mutex = Mutex()
    private val operations = mutableMapOf<Any, String>()

    suspend fun create(businessId: String, storeId: String, store: NewStoreDto): StoreLifecycleResponse =
        call(Triple("create", businessId to storeId, store)) { auth, id -> api.create(auth, CreateStoreRequest(id, businessId, storeId, store)) }

    suspend fun setStatus(storeId: String, status: String): StoreLifecycleResponse =
        call(Triple("status", storeId, status)) { auth, id -> api.setStatus(auth, storeId, StoreStatusRequest(id, status)) }

    suspend fun setAdminStatus(storeId: String, status: String, reason: String?): StoreLifecycleResponse =
        call(Triple("admin", storeId, status to reason)) { auth, id -> api.setAdminStatus(auth, storeId, AdminStoreStatusRequest(id, status, reason)) }

    private suspend fun call(key: Any, request: suspend (String, String) -> Response<StoreLifecycleResponse>): StoreLifecycleResponse =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val session = sessions.capture()
                val operationId = operations.getOrPut(key) { UUID.randomUUID().toString() }
                try {
                    val response = withTimeoutOrNull(12_000) { request("Bearer ${sessions.token(session)}", operationId) }
                        ?: throw StoreLifecycleFailure("RESULT_UNCERTAIN", true)
                    if (!sessions.isCurrent(session)) throw StoreLifecycleFailure("SESSION_CHANGED", true)
                    value(response).also { operations.remove(key) }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: StoreLifecycleFailure) { if (!failure.uncertain) operations.remove(key); throw failure }
                catch (_: Exception) { throw StoreLifecycleFailure("RESULT_UNCERTAIN", true) }
            }
        }

    private fun value(response: Response<StoreLifecycleResponse>): StoreLifecycleResponse {
        if (response.isSuccessful) return response.body() ?: throw StoreLifecycleFailure("INVALID_RESPONSE", true)
        val code = try { json.decodeFromString(CommercialError.serializer(), response.errorBody()?.string().orEmpty()).error } catch (_: Exception) { null }
        throw StoreLifecycleFailure(code ?: when (response.code()) { 401 -> "AUTHENTICATION_REQUIRED"; 403 -> "FORBIDDEN"; else -> "SERVICE_UNAVAILABLE" },
            response.code() >= 500 || response.code() !in setOf(400, 401, 403, 404, 409))
    }
}
