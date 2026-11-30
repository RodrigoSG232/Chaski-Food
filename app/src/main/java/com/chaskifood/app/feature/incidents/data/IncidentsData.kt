package com.chaskifood.app.feature.incidents.data

import com.chaskifood.app.BuildConfig
import com.chaskifood.app.core.firebase.FirebaseAccessControl
import com.chaskifood.app.feature.cart.data.CartSession
import com.chaskifood.app.feature.cart.data.CartSessionSource
import com.chaskifood.app.feature.checkout.data.BuyerAuthenticationRequired
import com.chaskifood.app.feature.checkout.data.BuyerSessionChanged
import com.chaskifood.app.feature.checkout.data.BuyerTokenSource
import com.chaskifood.app.feature.incidents.domain.*
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.*
import javax.inject.Inject

@Serializable internal data class IncidentDto(val incidentId: String, val orderId: String, val type: String, val status: String,
    val description: String, val reporterRole: String, val evidenceCount: Int = 0, val resolutionNote: String? = null,
    val createdAtEpochMillis: Long? = null, val storeId: String? = null, val evidence: List<EvidenceDto> = emptyList())
@Serializable internal data class EvidenceDto(val slot: String, val size: Long = 0)
@Serializable internal data class IncidentListResponse(val contractVersion: Int, val incidents: List<IncidentDto>, val truncated: Boolean = false,
    /** Absent (older backend) = disabled: never offer an attachment the server may refuse. */
    val evidenceEnabled: Boolean = false)
@Serializable internal data class IncidentEnvelope(val contractVersion: Int, val replayed: Boolean = false, val incident: IncidentDto)
@Serializable internal data class PermitRequest(val permitId: String)
@Serializable internal data class PermitResponse(val contractVersion: Int, val permitId: String, val status: String,
    val expiresAtEpochMillis: Long?)
@Serializable internal data class UploadResponse(val contractVersion: Int, val slot: String, val generation: String, val sha256: String,
    val size: Long, val replayed: Boolean = false)
@Serializable internal data class EvidenceRef(val permitId: String, val slots: List<String>)
@Serializable internal data class ReportRequest(val operationId: String, val type: String, val description: String, val evidence: EvidenceRef? = null)
@Serializable internal data class TransitionRequest(val operationId: String, val action: String, val note: String)
@Serializable internal data class ErrorDto(val error: String)

internal interface IncidentsApi {
    @GET("me/orders/{orderId}/incidents") suspend fun buyerList(@Header("Authorization") a: String, @Path("orderId") o: String): Response<IncidentListResponse>
    @POST("me/orders/{orderId}/incidents") suspend fun buyerReport(@Header("Authorization") a: String, @Path("orderId") o: String, @Body b: ReportRequest): Response<IncidentEnvelope>
    @POST("me/orders/{orderId}/incident-uploads") suspend fun buyerPermit(@Header("Authorization") a: String, @Path("orderId") o: String, @Body b: PermitRequest): Response<PermitResponse>
    @PUT("me/orders/{orderId}/incident-uploads/{permitId}/slots/{slot}") suspend fun buyerUpload(@Header("Authorization") a: String,
        @Path("orderId") o: String, @Path("permitId") p: String, @Path("slot") slot: String, @Body jpeg: RequestBody): Response<UploadResponse>
    @PUT("stores/{storeId}/orders/{orderId}/incident-uploads/{permitId}/slots/{slot}") suspend fun storeUpload(@Header("Authorization") a: String,
        @Path("storeId") s: String, @Path("orderId") o: String, @Path("permitId") p: String, @Path("slot") slot: String,
        @Body jpeg: RequestBody): Response<UploadResponse>
    @GET("stores/{storeId}/orders/{orderId}/incidents") suspend fun storeList(@Header("Authorization") a: String, @Path("storeId") s: String, @Path("orderId") o: String): Response<IncidentListResponse>
    @POST("stores/{storeId}/orders/{orderId}/incidents") suspend fun storeReport(@Header("Authorization") a: String, @Path("storeId") s: String, @Path("orderId") o: String, @Body b: ReportRequest): Response<IncidentEnvelope>
    @POST("stores/{storeId}/orders/{orderId}/incident-uploads") suspend fun storePermit(@Header("Authorization") a: String, @Path("storeId") s: String, @Path("orderId") o: String, @Body b: PermitRequest): Response<PermitResponse>
    @GET("admin/order-incidents") suspend fun adminList(@Header("Authorization") a: String, @Query("status") status: String?): Response<IncidentListResponse>
    @POST("admin/order-incidents/{orderId}/{incidentId}/transition") suspend fun adminTransition(@Header("Authorization") a: String,
        @Path("orderId") o: String, @Path("incidentId") i: String, @Body b: TransitionRequest): Response<IncidentEnvelope>
    @GET("admin/order-incidents/{orderId}/{incidentId}/evidence/{slot}") suspend fun adminEvidence(@Header("Authorization") a: String,
        @Path("orderId") o: String, @Path("incidentId") i: String, @Path("slot") slot: String): Response<ResponseBody>
}

private val ORDER_ID = Regex("[0-9a-f]{64}")
private val JPEG = "image/jpeg".toMediaType()
/** Upload budget per photo: 5 MB worst case on a slow uplink; OkHttp's own 30 s write/read timeouts still apply. */
private const val UPLOAD_TIMEOUT_MILLIS = 60_000L

internal fun sha256Hex(bytes: ByteArray): String =
    java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
private val json = Json { ignoreUnknownKeys = true }
private fun <T> Response<T>.errorCode(): String? = errorBody()?.string()?.let { runCatching { json.decodeFromString<ErrorDto>(it).error }.getOrNull() }

internal fun IncidentDto.toDomain() = Incident(incidentId, orderId, IncidentType.of(type) ?: IncidentType.OTHER,
    IncidentStatus.entries.firstOrNull { it.name == status } ?: IncidentStatus.OPEN, description,
    ReporterRole.entries.firstOrNull { it.name == reporterRole } ?: ReporterRole.SYSTEM, maxOf(evidenceCount, evidence.size),
    resolutionNote, createdAtEpochMillis, storeId, evidence.map { it.slot })

/**
 * Buyer and store reports (and their photos) with the session-bound token; an answer for another session is never
 * published. Photos go to foodApi as raw image/jpeg (no Firebase Storage SDK in this feature).
 */
internal class HttpIncidentRepository @Inject constructor(private val api: IncidentsApi, private val tokens: BuyerTokenSource,
    private val sessions: CartSessionSource) : IncidentRepository, EvidenceUploader {
    private fun current(s: CartSession) = sessions.isCurrent(s) && s.uid != null && tokens.isCurrent(s.uid, s.generation)

    private suspend fun <T> call(orderId: String, block: suspend (String) -> Response<*>, timeoutMillis: Long = 20_000,
        map: (Response<*>) -> IncidentResult<T>): IncidentResult<T> {
        if (!orderId.matches(ORDER_ID)) return IncidentResult.NotFound
        val session = sessions.current(); val uid = session.uid ?: return IncidentResult.AccessDenied
        return try {
            withTimeoutOrNull(timeoutMillis) {
                val response = block("Bearer ${tokens.token(uid, session.generation)}")
                if (!current(session)) IncidentResult.StaleSession else when (response.code()) {
                    200 -> map(response)
                    404 -> IncidentResult.NotFound
                    401 -> IncidentResult.AccessDenied
                    // The switch is a refusal of the feature, not a loss of access to the order.
                    403 -> response.errorCode().let { if (it == EVIDENCE_DISABLED) IncidentResult.Refused(it) else IncidentResult.AccessDenied }
                    400, 409, 413, 415, 422, 429 -> IncidentResult.Refused(response.errorCode() ?: "REFUSED")
                    else -> IncidentResult.Unavailable
                }
            } ?: IncidentResult.Unavailable
        } catch (c: CancellationException) { throw c }
        catch (_: BuyerSessionChanged) { IncidentResult.StaleSession }
        catch (_: BuyerAuthenticationRequired) { IncidentResult.AccessDenied }
        catch (_: Exception) { IncidentResult.Unavailable }
    }

    override suspend fun list(reporter: IncidentReporter, orderId: String) = call(orderId, { a ->
        when (reporter) { IncidentReporter.Buyer -> api.buyerList(a, orderId); is IncidentReporter.Store -> api.storeList(a, reporter.storeId, orderId) }
    }) { r -> val b = r.body() as IncidentListResponse; IncidentResult.Ok(IncidentList(b.incidents.map { it.toDomain() }, b.evidenceEnabled)) }

    override suspend fun permit(reporter: IncidentReporter, orderId: String, permitId: String) = call(orderId, { a ->
        when (reporter) { IncidentReporter.Buyer -> api.buyerPermit(a, orderId, PermitRequest(permitId))
            is IncidentReporter.Store -> api.storePermit(a, reporter.storeId, orderId, PermitRequest(permitId)) }
    }) { r -> val b = r.body() as PermitResponse
        if (b.permitId != permitId || b.status != "ACTIVE") IncidentResult.Refused("UPLOAD_PERMIT_EXPIRED")
        else IncidentResult.Ok(UploadPermit(b.permitId, b.expiresAtEpochMillis ?: 0)) }

    /**
     * One photo per request. The answer must name the same slot and the SHA-256 of exactly these bytes; otherwise the
     * outcome is treated as unknown (Unavailable) and re-sending the same bytes is safe (the server answers by hash).
     */
    override suspend fun upload(reporter: IncidentReporter, orderId: String, permitId: String, slot: String, jpeg: ByteArray) =
        call(orderId, { a ->
            val body = jpeg.toRequestBody(JPEG)
            when (reporter) { IncidentReporter.Buyer -> api.buyerUpload(a, orderId, permitId, slot, body)
                is IncidentReporter.Store -> api.storeUpload(a, reporter.storeId, orderId, permitId, slot, body) }
        }, UPLOAD_TIMEOUT_MILLIS) { r -> val b = r.body() as UploadResponse; val local = sha256Hex(jpeg)
            if (b.slot == slot && b.sha256 == local) IncidentResult.Ok(UploadedEvidence(slot, local)) else IncidentResult.Unavailable }

    override suspend fun report(reporter: IncidentReporter, orderId: String, report: IncidentReport) = call(orderId, { a ->
        val body = ReportRequest(report.operationId, report.type.name, report.description.trim(),
            report.permitId?.takeIf { report.slots.isNotEmpty() }?.let { EvidenceRef(it, report.slots) })
        when (reporter) { IncidentReporter.Buyer -> api.buyerReport(a, orderId, body)
            is IncidentReporter.Store -> api.storeReport(a, reporter.storeId, orderId, body) }
    }) { r -> IncidentResult.Ok((r.body() as IncidentEnvelope).incident.toDomain()) }
}

/** Admin queue with the admin-claim token (same as pickup incidents); photos are fetched as bytes, never public URLs. */
internal class HttpAdminIncidentRepository @Inject constructor(private val api: IncidentsApi, private val access: FirebaseAccessControl) :
    AdminIncidentRepository {
    private suspend fun bearer(fresh: Boolean) = runCatching { access.requireAdmin(fresh) }.getOrNull()
        ?.getIdToken(false)?.await()?.token?.let { "Bearer $it" }

    override suspend fun list(status: IncidentStatus?): AdminIncidentsResult = try {
        withTimeoutOrNull(15_000) {
            val token = bearer(false) ?: return@withTimeoutOrNull AdminIncidentsResult.AccessDenied
            val r = api.adminList(token, status?.name)
            when (r.code()) { 200 -> r.body()!!.let { AdminIncidentsResult.Loaded(it.incidents.map { d -> d.toDomain() }, it.truncated) }
                401, 403 -> AdminIncidentsResult.AccessDenied; else -> AdminIncidentsResult.Unavailable }
        } ?: AdminIncidentsResult.Unavailable
    } catch (c: CancellationException) { throw c } catch (_: Exception) { AdminIncidentsResult.Unavailable }

    override suspend fun transition(orderId: String, incidentId: String, operationId: String, action: IncidentAction, note: String) = try {
        withTimeoutOrNull(15_000) {
            val token = bearer(true) ?: return@withTimeoutOrNull IncidentResult.AccessDenied
            val r = api.adminTransition(token, orderId, incidentId, TransitionRequest(operationId, action.name, note.trim()))
            when (r.code()) { 200 -> IncidentResult.Ok(r.body()!!.incident.toDomain()); 404 -> IncidentResult.NotFound
                401, 403 -> IncidentResult.AccessDenied; 400, 409 -> IncidentResult.Refused(r.errorCode() ?: "REFUSED")
                else -> IncidentResult.Unavailable }
        } ?: IncidentResult.Unavailable
    } catch (c: CancellationException) { throw c } catch (_: Exception) { IncidentResult.Unavailable }

    override suspend fun evidence(orderId: String, incidentId: String, slot: String) = try {
        withTimeoutOrNull(20_000) {
            val token = bearer(false) ?: return@withTimeoutOrNull IncidentResult.AccessDenied
            val r = api.adminEvidence(token, orderId, incidentId, slot)
            when (r.code()) { 200 -> IncidentResult.Ok(r.body()!!.bytes()); 404 -> IncidentResult.NotFound
                401, 403 -> IncidentResult.AccessDenied; else -> IncidentResult.Unavailable }
        } ?: IncidentResult.Unavailable
    } catch (c: CancellationException) { throw c } catch (_: Exception) { IncidentResult.Unavailable }
}

@Module @InstallIn(SingletonComponent::class)
internal abstract class IncidentsDataModule {
    @Binds abstract fun bindRepository(impl: HttpIncidentRepository): IncidentRepository
    @Binds abstract fun bindAdmin(impl: HttpAdminIncidentRepository): AdminIncidentRepository
    @Binds abstract fun bindUploader(impl: HttpIncidentRepository): EvidenceUploader
    companion object {
        @Provides fun provideApi(retrofit: Retrofit): IncidentsApi = retrofit.newBuilder()
            .baseUrl(BuildConfig.ELIGIBILITY_API_BASE_URL).build().create(IncidentsApi::class.java)
    }
}
