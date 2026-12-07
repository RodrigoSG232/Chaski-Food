package com.chaskifood.app.feature.incidents.presentation

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chaskifood.app.core.media.ImageEncoder
import com.chaskifood.app.feature.incidents.domain.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject

enum class PhotoState { READY, UPLOADING, UPLOADED, FAILED, EXCLUDED }
/** Progress is per photo and indeterminate while UPLOADING (one request per photo; no byte-level progress). */
data class PhotoItem(val slot: String, val bytes: ByteArray, val state: PhotoState) {
    override fun equals(other: Any?) = other is PhotoItem && other.slot == slot && other.state == state
    override fun hashCode() = slot.hashCode() * 31 + state.hashCode()
}

data class ReportIncidentUiState(
    val loading: Boolean = true,
    val buyer: Boolean = false,
    val listLoaded: Boolean = false,
    val incidents: List<Incident> = emptyList(),
    val offered: List<IncidentType> = emptyList(),
    val type: IncidentType? = null,
    val description: String = "",
    val photos: List<PhotoItem> = emptyList(),
    /** Backend switch (CHASKI_INCIDENT_EVIDENCE): while false the attachment is hidden and reports go without photos. */
    val evidenceEnabled: Boolean = false,
    val sending: Boolean = false,
    val confirmed: Incident? = null,
    /** Outcome unknown: the same operation can be retried safely; nothing claims it failed. */
    val uncertain: Boolean = false,
    val message: String? = null,
) {
    val uploading get() = photos.any { it.state == PhotoState.UPLOADING }
    val failedPhotos get() = photos.filter { it.state == PhotoState.FAILED }
    val buyerReports get() = incidents.filter { it.reporterRole == ReporterRole.BUYER }
    val canShowForm get() = !buyer || (listLoaded && !loading && buyerReports.isEmpty() && confirmed == null)
    val validDraft get() = type in offered && description.trim().length in MIN_INCIDENT_DESCRIPTION..MAX_INCIDENT_DESCRIPTION
    val canSend get() = canShowForm && validDraft && !sending && !uploading && failedPhotos.isEmpty()
}

/**
 * HU26: one report attempt = one stable operationId and one upload permit (SavedStateHandle), so a retry after an
 * unknown result never creates a second incident nor a second permit. Photos live only in memory (no durable queue).
 */
@HiltViewModel
class ReportIncidentViewModel @Inject constructor(
    private val repository: IncidentRepository, private val uploader: EvidenceUploader, private val encoder: ImageEncoder,
    private val saved: SavedStateHandle,
) : ViewModel() {
    private val orderId = saved.get<String>("orderId").orEmpty()
    private val reporter: IncidentReporter = saved.get<String>("storeId")?.takeIf { it.isNotBlank() }
        ?.let { IncidentReporter.Store(it) } ?: IncidentReporter.Buyer
    private val _state = MutableStateFlow(ReportIncidentUiState(buyer = reporter == IncidentReporter.Buyer, offered = offeredTypes(saved.get<String>("status").orEmpty(),
        saved.get<String>("outcome")?.takeIf { it.isNotBlank() }, reporter), description = saved.get<String>(DESCRIPTION).orEmpty()))
    val state = _state.asStateFlow()
    private var permit: UploadPermit? = null

    private fun stable(key: String) = saved.get<String>(key) ?: UUID.randomUUID().toString().also { saved[key] = it }

    init { load() }

    fun load() = viewModelScope.launch {
        _state.update { it.copy(loading = true) }
        val result = repository.list(reporter, orderId)
        _state.update { s -> when (result) {
            is IncidentResult.Ok -> s.copy(loading = false, listLoaded = true, incidents = result.value.incidents, evidenceEnabled = result.value.evidenceEnabled)
            IncidentResult.AccessDenied, IncidentResult.NotFound -> s.copy(loading = false, listLoaded = false, message = "No tienes acceso a las incidencias de este pedido.")
            else -> s.copy(loading = false, listLoaded = false, message = "No pudimos cargar las incidencias. Revisa tu conexión.")
        } }
    }

    fun selectType(type: IncidentType) = _state.update { it.copy(type = type, message = null) }
    /** Kept in SavedStateHandle too, so the text survives process death (rotation already keeps the ViewModel). */
    fun describe(text: String) {
        saved[DESCRIPTION] = text
        _state.update { it.copy(description = text) }
    }

    fun addPhoto(uri: Uri) = viewModelScope.launch {
        val bytes = withContext(Dispatchers.Default) { encoder.encode(uri) }
        if (bytes == null) { _state.update { it.copy(message = "No pudimos leer esa imagen.") }; return@launch }
        addEncodedPhoto(bytes)
    }

    /** A re-encoded JPEG takes the first free slot (1..3); a fourth photo has no slot. */
    internal fun addEncodedPhoto(bytes: ByteArray) {
        if (!_state.value.evidenceEnabled) return
        val free = listOf("1", "2", "3").firstOrNull { slot -> _state.value.photos.none { it.slot == slot } } ?: return
        _state.update { it.copy(photos = it.photos + PhotoItem(free, bytes, PhotoState.READY)) }
    }

    /** Explicit decision of the user: a failed photo is left out of THIS report (it is never sent silently). */
    fun exclude(slot: String) = _state.update { s -> s.copy(photos = s.photos.map { if (it.slot == slot) it.copy(state = PhotoState.EXCLUDED) else it }) }
    fun removeReady(slot: String) = _state.update { s -> s.copy(photos = s.photos.filterNot { it.slot == slot && it.state == PhotoState.READY }) }

    fun send() = viewModelScope.launch {
        val s = _state.value
        val type = s.type ?: return@launch
        if (!s.canShowForm || !s.validDraft || s.sending || s.uploading) return@launch
        _state.update { it.copy(sending = true, message = null) }
        val toUpload = s.photos.filter { it.state == PhotoState.READY || it.state == PhotoState.FAILED }
        val needsPermit = s.photos.any { it.state != PhotoState.EXCLUDED }
        if (needsPermit && permit == null) {
            when (val p = repository.permit(reporter, orderId, stable(PERMIT))) {
                is IncidentResult.Ok -> permit = p.value
                is IncidentResult.Refused -> { if (p.code == EVIDENCE_DISABLED) evidenceSwitchedOff() else stop(refusal(p.code)); return@launch }
                else -> { stop("No pudimos preparar la subida de fotos. Revisa tu conexión y vuelve a intentarlo."); return@launch }
            }
        }
        for (photo in toUpload) {
            setPhoto(photo.slot, PhotoState.UPLOADING)
            var result = uploader.upload(reporter, orderId, permit!!.permitId, photo.slot, photo.bytes)
            // Lost response: re-sending the SAME bytes is safe (the server answers the stored result by SHA-256).
            if (result == IncidentResult.Unavailable) result = uploader.upload(reporter, orderId, permit!!.permitId, photo.slot, photo.bytes)
            when (result) {
                is IncidentResult.Ok -> setPhoto(photo.slot, PhotoState.UPLOADED)
                is IncidentResult.Refused -> when (result.code) {
                    EVIDENCE_DISABLED -> { evidenceSwitchedOff(); return@launch }
                    "UPLOAD_PERMIT_EXPIRED" -> { // the permit is gone: a new attempt gets a new permit
                        saved.remove<String>(PERMIT); permit = null
                        _state.update { st -> st.copy(photos = st.photos.map { if (it.state == PhotoState.UPLOADED || it.slot == photo.slot)
                            it.copy(state = PhotoState.READY) else it }) }
                        stop(refusal(result.code)); return@launch
                    }
                    else -> { setPhoto(photo.slot, PhotoState.FAILED); _state.update { it.copy(message = refusal(result.code)) } }
                }
                IncidentResult.AccessDenied, IncidentResult.StaleSession -> { setPhoto(photo.slot, PhotoState.FAILED)
                    stop("Tu acceso cambió. Vuelve a entrar para reportar."); return@launch }
                else -> setPhoto(photo.slot, PhotoState.FAILED)
            }
        }
        if (_state.value.failedPhotos.isNotEmpty()) {
            stop("Algunas fotos no se subieron. Reintenta o exclúyelas expresamente para enviar sin ellas."); return@launch
        }
        val slots = _state.value.photos.filter { it.state == PhotoState.UPLOADED }.map { it.slot }
        val result = repository.report(reporter, orderId, IncidentReport(stable(OPERATION), type, _state.value.description,
            permit?.permitId?.takeIf { slots.isNotEmpty() }, slots))
        when (result) {
            is IncidentResult.Ok -> {
                saved.remove<String>(OPERATION); saved.remove<String>(PERMIT); saved.remove<String>(DESCRIPTION); permit = null
                _state.update { it.copy(sending = false, uncertain = false, confirmed = result.value, type = null, description = "", photos = emptyList(),
                    incidents = if (it.buyer) listOf(result.value) else it.incidents) }
                load()
            }
            is IncidentResult.Refused -> if (result.code == EVIDENCE_DISABLED) evidenceSwitchedOff() else stop(refusal(result.code))
            IncidentResult.Unavailable -> _state.update { it.copy(sending = false, uncertain = true,
                message = "No pudimos confirmar si el reporte se registró. Reintentar no crea un duplicado.") }
            IncidentResult.StaleSession, IncidentResult.AccessDenied -> stop("Tu acceso cambió. Vuelve a entrar para reportar.")
            IncidentResult.NotFound -> stop("Este pedido ya no está disponible.")
        }
    }

    fun dismissConfirmation() = _state.update { it.copy(confirmed = null) }

    private fun setPhoto(slot: String, state: PhotoState) =
        _state.update { s -> s.copy(photos = s.photos.map { if (it.slot == slot) it.copy(state = state) else it }) }

    /** The backend switched photos off: nothing is sent silently; the user sends again, now without photos. */
    private fun evidenceSwitchedOff() {
        saved.remove<String>(PERMIT); permit = null
        _state.update { it.copy(sending = false, evidenceEnabled = false, photos = emptyList(),
            message = "Las fotos no están disponibles por ahora. Puedes enviar el reporte sin ellas.") }
    }
    private fun stop(message: String) = _state.update { it.copy(sending = false, message = message) }

    private companion object {
        const val OPERATION = "incident_operation_id"; const val PERMIT = "incident_permit_id"; const val DESCRIPTION = "incident_description"
        fun refusal(code: String) = when (code) {
            "INCIDENT_ALREADY_OPEN" -> "Ya hay un reporte abierto de este tipo; espera su respuesta antes de enviar otro."
            "INCIDENT_TYPE_NOT_ALLOWED" -> "Ese tipo de problema no aplica al estado actual del pedido."
            "INCIDENT_WINDOW_CLOSED" -> "El plazo para reportar este pedido terminó."
            "UPLOAD_PERMIT_LIMIT" -> "Alcanzaste el límite de intentos de subida para este pedido."
            "UPLOAD_PERMIT_EXPIRED" -> "La autorización para subir fotos venció. Vuelve a adjuntarlas."
            "EVIDENCE_INVALID", "EVIDENCE_ALREADY_USED" -> "Una foto no es válida o ya se usó en otro reporte."
            "EVIDENCE_TOO_LARGE" -> "Una foto supera los 5 MB."
            "EVIDENCE_SLOT_TAKEN" -> "Ese espacio ya tiene otra foto en este intento. Exclúyela o vuelve a empezar el reporte."
            else -> "No se pudo registrar el reporte."
        }
    }
}
