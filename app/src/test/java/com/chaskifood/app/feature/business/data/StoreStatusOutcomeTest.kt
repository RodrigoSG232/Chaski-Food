package com.chaskifood.app.feature.business.data

import com.chaskifood.app.core.common.ApiResult
import com.chaskifood.app.feature.business.data.remote.*
import com.chaskifood.app.feature.business.domain.StoreStatus
import com.chaskifood.app.feature.business.domain.StoreStatusNotApplied
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import retrofit2.Response
import java.io.IOException

/** F8 (opción B): el paso de estado tras guardar datos devuelve un resultado parcial explícito y reintentable. */
class StoreStatusOutcomeTest {
    private val json = Json { ignoreUnknownKeys = true }
    private class Sessions : CommercialSessionSource {
        val current = CommercialSession("owner", "o@example.test", Any())
        override fun capture() = current
        override fun isCurrent(session: CommercialSession) = current == session
        override suspend fun token(session: CommercialSession) = "fixture-token"
    }
    private class Api : StoreLifecycleApi {
        val statuses = mutableListOf<StoreStatusRequest>()
        var answer: suspend () -> Response<StoreLifecycleResponse> = { Response.success(StoreLifecycleResponse("s1", "ACTIVE", true)) }
        override suspend fun create(authorization: String, request: CreateStoreRequest) = error("unused")
        override suspend fun setStatus(authorization: String, storeId: String, request: StoreStatusRequest): Response<StoreLifecycleResponse> {
            statuses += request; return answer()
        }
        override suspend fun setAdminStatus(authorization: String, storeId: String, request: AdminStoreStatusRequest) = error("unused")
    }
    private val api = Api()
    private val ops = StoreLifecycleOperations(api, Sessions(), json)
    private suspend fun status(target: StoreStatus = StoreStatus.ACTIVE) =
        storeStatusOutcome("s1", target) { ops.setStatus("s1", target.name) }
    private fun ApiResult<Unit>.notApplied() = (this as ApiResult.Failure).cause as StoreStatusNotApplied

    @Test fun exitoDevuelveSuccess() = runBlocking {
        assertEquals(ApiResult.Success(Unit), status())
        assertEquals("ACTIVE", api.statuses.single().status)
    }

    @Test fun rechazoDefinitivoEsParcialNoIncierto() = runBlocking {
        api.answer = { Response.error(409, "{\"error\":\"BUSINESS_NOT_APPROVED\"}".toResponseBody("application/json".toMediaType())) }
        val failure = status().notApplied()
        assertFalse(failure.uncertain)
        assertEquals(StoreStatus.ACTIVE, failure.requested)
        assertTrue(failure.reason.contains("no está aprobado"))
    }

    @Test fun inciertoYReintentoReutilizanOperationId() = runBlocking {
        api.answer = { throw IOException("red") }
        assertTrue(status().notApplied().uncertain)
        api.answer = { Response.success(StoreLifecycleResponse("s1", "ACTIVE", true)) }
        assertEquals(ApiResult.Success(Unit), status())
        assertEquals(api.statuses[0].operationId, api.statuses[1].operationId)
    }

    @Test fun errorInesperadoSeTrataComoIncierto() = runBlocking {
        val result = storeStatusOutcome("s1", StoreStatus.INACTIVE) { throw IllegalStateException("x") }
        assertTrue(result.notApplied().uncertain)
    }

    @Test fun suspendidoNuncaSePideDesdeElPropietario() = runBlocking {
        var called = false
        val result = storeStatusOutcome("s1", StoreStatus.SUSPENDED) { called = true }
        assertFalse(called)
        assertFalse(result.notApplied().uncertain)
    }
}
