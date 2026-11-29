package com.chaskifood.app.feature.incidents.domain

/** HU26: every incident belongs to one order. Types mirror orderIncidentPolicy (the server decides what is allowed). */
enum class IncidentType(val label: String) {
    MISSING_ITEMS("Faltaron productos"), WRONG_ORDER("Pedido equivocado"), DAMAGED_ORDER("Pedido dañado"),
    DELIVERY_PROBLEM("Problema con la entrega"), PAYMENT_PROBLEM("Problema con el pago"), PICKUP_PROBLEM("Problema con el recojo"),
    DELIVERY_FAILED("Entrega no exitosa"), OTHER("Otro");
    companion object { fun of(value: String) = entries.firstOrNull { it.name == value } }
}

enum class IncidentStatus(val label: String) { OPEN("Abierta"), IN_REVIEW("En revisión"), RESOLVED("Resuelta"), DISMISSED("Desestimada") }
enum class ReporterRole { BUYER, STORE, SYSTEM }

data class Incident(val incidentId: String, val orderId: String, val type: IncidentType, val status: IncidentStatus,
    val description: String, val reporterRole: ReporterRole, val evidenceCount: Int, val resolutionNote: String?,
    val createdAtEpochMillis: Long?, val storeId: String? = null, val evidenceSlots: List<String> = emptyList())

/** Who reports: the buyer of the order, or an authorized manager of [storeId]. */
sealed interface IncidentReporter {
    data object Buyer : IncidentReporter
    data class Store(val storeId: String) : IncidentReporter
}

/** Matrix of the backend (orderIncidentPolicy.allowedIncidentTypes), used to OFFER options; the server re-checks. */
fun offeredTypes(status: String, deliveryOutcome: String?, reporter: IncidentReporter): List<IncidentType> = when (reporter) {
    IncidentReporter.Buyer -> when (status) {
        "PENDING_CONFIRMATION", "PREPARING", "READY_FOR_PICKUP" -> listOf(IncidentType.OTHER)
        "IN_DELIVERY" -> listOf(IncidentType.DELIVERY_PROBLEM, IncidentType.OTHER)
        "COMPLETED" -> if (deliveryOutcome == "SUCCESS") listOf(IncidentType.MISSING_ITEMS, IncidentType.WRONG_ORDER,
            IncidentType.DAMAGED_ORDER, IncidentType.DELIVERY_PROBLEM, IncidentType.PAYMENT_PROBLEM, IncidentType.OTHER)
            else listOf(IncidentType.DELIVERY_PROBLEM, IncidentType.PAYMENT_PROBLEM, IncidentType.OTHER)
        "CANCELLED", "REJECTED" -> listOf(IncidentType.PAYMENT_PROBLEM, IncidentType.OTHER)
        else -> emptyList()
    }
    is IncidentReporter.Store -> when (status) {
        "PREPARING", "READY_FOR_PICKUP" -> listOf(IncidentType.PICKUP_PROBLEM, IncidentType.OTHER)
        "IN_DELIVERY" -> listOf(IncidentType.PICKUP_PROBLEM, IncidentType.DELIVERY_PROBLEM, IncidentType.OTHER)
        "COMPLETED" -> listOf(IncidentType.DELIVERY_PROBLEM, IncidentType.PAYMENT_PROBLEM, IncidentType.OTHER)
        "CANCELLED", "REJECTED" -> listOf(IncidentType.OTHER)
        else -> emptyList()
    }
}

const val MIN_INCIDENT_DESCRIPTION = 10
const val MAX_INCIDENT_DESCRIPTION = 500
const val MAX_INCIDENT_PHOTOS = 3

data class UploadPermit(val permitId: String, val pathPrefix: String, val expiresAtEpochMillis: Long)

sealed interface IncidentResult<out T> {
    data class Ok<T>(val value: T) : IncidentResult<T>
    /** A server rule refused it (code from foodApi): shown as such, never as a connection problem. */
    data class Refused(val code: String) : IncidentResult<Nothing>
    data object NotFound : IncidentResult<Nothing>
    data object AccessDenied : IncidentResult<Nothing>
    data object StaleSession : IncidentResult<Nothing>
    /** No authoritative answer: the outcome is UNKNOWN (a retry with the same operationId is safe). */
    data object Unavailable : IncidentResult<Nothing>
}

data class IncidentReport(val operationId: String, val type: IncidentType, val description: String,
    val permitId: String?, val slots: List<String>)

interface IncidentRepository {
    suspend fun list(reporter: IncidentReporter, orderId: String): IncidentResult<List<Incident>>
    suspend fun permit(reporter: IncidentReporter, orderId: String, permitId: String): IncidentResult<UploadPermit>
    suspend fun report(reporter: IncidentReporter, orderId: String, report: IncidentReport): IncidentResult<Incident>
}

/** Photo upload into a permit slot (Firebase Storage SDK, create-only). */
interface EvidenceUploader {
    /** true when the slot holds the photo (uploaded now or already present from an earlier attempt). */
    suspend fun upload(permit: UploadPermit, slot: String, jpeg: ByteArray, onProgress: (Float) -> Unit): Boolean
}

sealed interface AdminIncidentsResult {
    data class Loaded(val incidents: List<Incident>, val truncated: Boolean) : AdminIncidentsResult
    data object AccessDenied : AdminIncidentsResult
    data object Unavailable : AdminIncidentsResult
}
enum class IncidentAction { START_REVIEW, RESOLVE, DISMISS }

interface AdminIncidentRepository {
    suspend fun list(status: IncidentStatus?): AdminIncidentsResult
    suspend fun transition(orderId: String, incidentId: String, operationId: String, action: IncidentAction, note: String): IncidentResult<Incident>
    suspend fun evidence(orderId: String, incidentId: String, slot: String): IncidentResult<ByteArray>
}
