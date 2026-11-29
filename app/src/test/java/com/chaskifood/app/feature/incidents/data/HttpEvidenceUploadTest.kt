package com.chaskifood.app.feature.incidents.data

import com.chaskifood.app.feature.cart.data.CartSession
import com.chaskifood.app.feature.cart.data.CartSessionSource
import com.chaskifood.app.feature.checkout.data.BuyerTokenSource
import com.chaskifood.app.feature.incidents.domain.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import retrofit2.Response

/** HU26 option B: photos go to foodApi as raw image/jpeg; the answer must match the slot and these bytes' SHA-256. */
class HttpEvidenceUploadTest {
    private val order = "a".repeat(64)
    private val photo = byteArrayOf(-1, -40, 1, 2, 3, -1, -39)

    private class Sessions : CartSessionSource {
        override val sessions = MutableStateFlow(CartSession("buyer", 1))
        override fun current() = sessions.value
    }
    private class Tokens : BuyerTokenSource {
        override suspend fun token(uid: String, generation: Long) = "t"
        override fun isCurrent(uid: String, generation: Long) = true
    }

    /** Only the upload endpoints are exercised; anything else fails the test. */
    private class Api(val answer: (ByteArray) -> Response<UploadResponse>) : IncidentsApi {
        val sent = mutableListOf<Triple<String, String, ByteArray>>(); var contentType: String? = null
        private fun record(p: String, slot: String, body: RequestBody): Response<UploadResponse> {
            val bytes = Buffer().also { body.writeTo(it) }.readByteArray()
            contentType = body.contentType()?.toString(); sent += Triple(p, slot, bytes); return answer(bytes)
        }
        override suspend fun buyerUpload(a: String, o: String, p: String, slot: String, jpeg: RequestBody) = record(p, slot, jpeg)
        override suspend fun storeUpload(a: String, s: String, o: String, p: String, slot: String, jpeg: RequestBody) = record(p, slot, jpeg)
        override suspend fun buyerList(a: String, o: String): Response<IncidentListResponse> = error("unused")
        override suspend fun buyerReport(a: String, o: String, b: ReportRequest): Response<IncidentEnvelope> = error("unused")
        override suspend fun buyerPermit(a: String, o: String, b: PermitRequest): Response<PermitResponse> = error("unused")
        override suspend fun storeList(a: String, s: String, o: String): Response<IncidentListResponse> = error("unused")
        override suspend fun storeReport(a: String, s: String, o: String, b: ReportRequest): Response<IncidentEnvelope> = error("unused")
        override suspend fun storePermit(a: String, s: String, o: String, b: PermitRequest): Response<PermitResponse> = error("unused")
        override suspend fun adminList(a: String, status: String?): Response<IncidentListResponse> = error("unused")
        override suspend fun adminTransition(a: String, o: String, i: String, b: TransitionRequest): Response<IncidentEnvelope> = error("unused")
        override suspend fun adminEvidence(a: String, o: String, i: String, slot: String): Response<ResponseBody> = error("unused")
    }

    private fun repo(api: Api) = HttpIncidentRepository(api, Tokens(), Sessions())
    private fun ok(sha: String, slot: String = "1") = Response.success(UploadResponse(1, slot, "101", sha, 7, false))
    private fun failure(code: Int, body: String) = Response.error<UploadResponse>(code, body.toResponseBody("application/json".toMediaType()))

    @Test fun sendsRawJpegBytesAndConfirmsOnlyAMatchingHash() = runTest {
        val api = Api { ok(sha256Hex(it)) }
        val result = repo(api).upload(IncidentReporter.Buyer, order, "p", "1", photo)
        assertEquals(IncidentResult.Ok(UploadedEvidence("1", sha256Hex(photo))), result)
        assertEquals("image/jpeg", api.contentType)
        assertArrayEquals(photo, api.sent.single().third)
    }

    @Test fun aMismatchingAnswerIsAnUnknownOutcomeNotASuccess() = runTest {
        assertEquals(IncidentResult.Unavailable, repo(Api { ok("0".repeat(64)) }).upload(IncidentReporter.Buyer, order, "p", "1", photo))
        assertEquals(IncidentResult.Unavailable, repo(Api { ok(sha256Hex(it), slot = "2") }).upload(IncidentReporter.Buyer, order, "p", "1", photo))
    }

    @Test fun refusalsKeepTheirCodeAndTheSwitchIsNotAnAccessLoss() = runTest {
        assertEquals(IncidentResult.Refused(EVIDENCE_DISABLED),
            repo(Api { failure(403, """{"error":"EVIDENCE_DISABLED"}""") }).upload(IncidentReporter.Buyer, order, "p", "1", photo))
        assertEquals(IncidentResult.AccessDenied,
            repo(Api { failure(403, """{"error":"ACCESS_DENIED"}""") }).upload(IncidentReporter.Store("s"), order, "p", "1", photo))
        assertEquals(IncidentResult.Refused("EVIDENCE_TOO_LARGE"),
            repo(Api { failure(413, """{"error":"EVIDENCE_TOO_LARGE"}""") }).upload(IncidentReporter.Buyer, order, "p", "1", photo))
        assertEquals(IncidentResult.Refused("EVIDENCE_SLOT_TAKEN"),
            repo(Api { failure(409, """{"error":"EVIDENCE_SLOT_TAKEN"}""") }).upload(IncidentReporter.Buyer, order, "p", "1", photo))
        assertEquals(IncidentResult.Unavailable, repo(Api { failure(503, "{}") }).upload(IncidentReporter.Buyer, order, "p", "1", photo))
    }
}
