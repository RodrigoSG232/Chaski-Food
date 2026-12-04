package com.chaskifood.app.feature.business.data

import com.chaskifood.app.feature.business.data.remote.*
import com.chaskifood.app.feature.business.domain.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import retrofit2.Response
import java.io.IOException

private fun <T> errorResponse(status: Int, body: String): Response<T> = Response.error(status,
    (if (body.startsWith("{")) body else "{\"error\":\"$body\"}").toResponseBody("application/json".toMediaType()))

class RemoteAccessConflictRepositoryTest {
    private val json = Json { ignoreUnknownKeys = true }
    private class Sessions : CommercialSessionSource {
        val session = CommercialSession("admin", "admin@example.test", Any(), true)
        override fun capture() = session
        override fun isCurrent(session: CommercialSession) = true
        override suspend fun token(session: CommercialSession) = "fixture-token"
    }
    private class Api : AccessConflictApi {
        val commands = mutableListOf<ResolveConflictCommand>()
        var write: (ResolveConflictCommand) -> Response<ResolveConflictResultDto> = {
            Response.success(ResolveConflictResultDto("RESOLVE_CONFLICT", 8, false)) }
        var listResponse: Response<ConflictListDto> = Response.success(ConflictListDto(1, listOf(ConflictListItemDto("email_x", "d@example.test", "***",
            ConflictOwnBusinessDto("u", "Propio", "APPROVED"), 1, "REQUIRED")), "next"))
        override suspend fun list(authorization: String, cursor: String?, limit: Int) = listResponse
        override suspend fun detail(authorization: String, conflictId: String): Response<ConflictDetailDto> = errorResponse(404, "CONFLICT_NOT_FOUND")
        override suspend fun resolve(authorization: String, command: ResolveConflictCommand): Response<ResolveConflictResultDto> {
            assertEquals("Bearer fixture-token", authorization); commands += command; return write(command)
        }
    }
    private val api = Api()
    private val repo = RemoteAccessConflictRepository(api, Sessions(), json)
    private val request = ResolveConflictRequest("email_x", "d@example.test", "b1", 7, " Motivo suficientemente largo ", false)
    private suspend fun failure(block: suspend () -> Unit): AccessConflictFailure {
        try { block(); fail("Se esperaba error") } catch (e: AccessConflictFailure) { return e }
        throw AssertionError()
    }

    @Test fun `listado traduce atencion y cursor`() = runBlocking {
        val page = repo.list(null)
        assertEquals(ConflictAttention.REQUIRED, page.items.single().attention); assertEquals("next", page.nextCursor)
    }
    @Test fun `detalle inexistente se traduce`() = runBlocking {
        assertEquals("CONFLICT_NOT_FOUND", failure { repo.detail("email_x") }.code)
    }
    @Test fun `respuesta perdida reintenta con el mismo operationId y exito lo renueva`() = runBlocking {
        api.write = { throw IOException("perdida") }
        assertTrue(failure { repo.resolve(request) }.uncertain)
        api.write = { Response.success(ResolveConflictResultDto("RESOLVE_CONFLICT", 8, false)) }
        assertTrue(repo.resolve(request) is ResolveConflictOutcome.Resolved)
        assertEquals(api.commands[0].operationId, api.commands[1].operationId)
        assertEquals("Motivo suficientemente largo", api.commands[1].reason); assertNull(api.commands[1].acknowledgeOrdersNeedingAttention)
        repo.resolve(request); assertNotEquals(api.commands[1].operationId, api.commands[2].operationId)
    }
    @Test fun `409 de confirmacion devuelve la lista y la confirmacion se envia explicita`() = runBlocking {
        api.write = { errorResponse(409, """{"error":"ORDERS_NEED_ATTENTION_CONFIRMATION","ordersNeedingAttention":1,"affectedOrders":[{"orderId":"o1","storeId":"s1","status":"PREPARING"}],"revision":7}""") }
        val outcome = repo.resolve(request) as ResolveConflictOutcome.ConfirmationRequired
        assertEquals(listOf(AffectedOrder("o1", "s1", "PREPARING")), outcome.affectedOrders)
        api.write = { Response.success(ResolveConflictResultDto("RESOLVE_CONFLICT", 8, true, 1, listOf(AffectedOrderDto("o1", "s1", "PREPARING")))) }
        val done = repo.resolve(request.copy(acknowledgeOrdersNeedingAttention = true)) as ResolveConflictOutcome.Resolved
        assertTrue(api.commands.last().acknowledgeOrdersNeedingAttention == true); assertTrue(done.conflictRemaining)
        assertEquals(1, done.ordersNeedingAttention)
    }
    @Test fun `rechazo definitivo no es incierto`() = runBlocking {
        api.write = { errorResponse(409, "STALE_REVISION") }
        val e = failure { repo.resolve(request) }; assertEquals("STALE_REVISION", e.code); assertFalse(e.uncertain)
    }
}
