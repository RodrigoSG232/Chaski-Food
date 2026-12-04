package com.chaskifood.app.feature.business.data

import com.chaskifood.app.feature.business.data.remote.*
import com.chaskifood.app.feature.business.domain.BusinessStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import retrofit2.Response
import java.io.IOException

/** F8: cliente de foodApi para crear locales y cambiar su estado (idempotencia y mensajes en español). */
class StoreLifecycleOperationsTest {
    private val json = Json { ignoreUnknownKeys = true }
    private class Sessions : CommercialSessionSource {
        var current = CommercialSession("owner", "o@example.test", Any())
        override fun capture() = current
        override fun isCurrent(session: CommercialSession) = current == session
        override suspend fun token(session: CommercialSession) = "fixture-token"
    }
    private class Api : StoreLifecycleApi {
        val creates = mutableListOf<CreateStoreRequest>()
        val statuses = mutableListOf<StoreStatusRequest>()
        val admins = mutableListOf<AdminStoreStatusRequest>()
        var answer: suspend () -> Response<StoreLifecycleResponse> = { Response.success(StoreLifecycleResponse("s1", "ACTIVE", true)) }
        override suspend fun create(authorization: String, request: CreateStoreRequest): Response<StoreLifecycleResponse> {
            assertEquals("Bearer fixture-token", authorization); creates += request; return answer()
        }
        override suspend fun setStatus(authorization: String, storeId: String, request: StoreStatusRequest): Response<StoreLifecycleResponse> {
            statuses += request; return answer()
        }
        override suspend fun setAdminStatus(authorization: String, storeId: String, request: AdminStoreStatusRequest): Response<StoreLifecycleResponse> {
            admins += request; return answer()
        }
    }
    private fun error(code: Int, body: String) = Response.error<StoreLifecycleResponse>(code, body.toResponseBody("application/json".toMediaType()))
    private val dto = BusinessStore(businessId = "owner", name = "Local", address = "Av. 1").toNewStoreDto()

    @Test fun createSendsAllServerValidatedFields() = runBlocking {
        val api = Api()
        StoreLifecycleOperations(api, Sessions(), json).create("owner", "s1", dto)
        val sent = api.creates.single()
        assertEquals("s1", sent.storeId); assertEquals(7, sent.store.operatingHours.size); assertEquals("ACTIVE", sent.store.status)
    }

    @Test fun uncertainResultReusesOperationIdAndDefinitiveAnswerReleasesIt() = runBlocking {
        val api = Api(); val ops = StoreLifecycleOperations(api, Sessions(), json)
        api.answer = { throw IOException("red") }
        val failure = runCatching { ops.setStatus("s1", "ACTIVE") }.exceptionOrNull() as StoreLifecycleFailure
        assertTrue(failure.uncertain)
        api.answer = { Response.success(StoreLifecycleResponse("s1", "ACTIVE", true)) }
        ops.setStatus("s1", "ACTIVE")
        assertEquals(api.statuses[0].operationId, api.statuses[1].operationId)
        ops.setStatus("s1", "ACTIVE")
        assertNotEquals(api.statuses[1].operationId, api.statuses[2].operationId)
    }

    @Test fun backendCodesBecomeSpanishMessages() = runBlocking {
        val api = Api(); val ops = StoreLifecycleOperations(api, Sessions(), json)
        api.answer = { error(409, "{\"error\":\"STORE_SUSPENDED\"}") }
        val suspended = runCatching { ops.setStatus("s1", "ACTIVE") }.exceptionOrNull() as StoreLifecycleFailure
        assertFalse(suspended.uncertain)
        assertTrue(suspended.message!!.contains("suspendido"))
        api.answer = { error(403, "{\"error\":\"FORBIDDEN\"}") }
        val forbidden = runCatching { ops.create("owner", "s1", dto) }.exceptionOrNull() as StoreLifecycleFailure
        assertTrue(forbidden.message!!.contains("aprobado"))
        api.answer = { error(503, "{\"error\":\"STORE_LIFECYCLE_UNAVAILABLE\"}") }
        assertTrue((runCatching { ops.setAdminStatus("s1", "ACTIVE", null) }.exceptionOrNull() as StoreLifecycleFailure).uncertain)
    }
}
