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
data class PhotoItem(val slot: String, val bytes: ByteArray, val state: PhotoState, val progress: Float = 0f) {
    override fun equals(other: Any?) = other is PhotoItem && other.slot == slot && other.state == state && other.progress == progress
    override fun hashCode() = slot.hashCode() * 31 + state.hashCode()
}

data class ReportIncidentUiState(
    val loading: Boolean = true,
    val incidents: List<Incident> = emptyList(),
    val offered: List<IncidentType> = emptyList(),
    val type: IncidentType? = null,
    val description: String = "",
    val photos: List<PhotoItem> = emptyList(),
    val sending: Boolean = false,
    val confirmed: Incident? = null,
    /** Outcome unknown: the same operation can be retried safely; nothing claims it failed. */
    val uncertain: Boolean = false,
    val message: String? = null,
) {
    val uploading get() = photos.any { it.state == PhotoState.UPLOADING }
    val failedPhotos get() = photos.filter { it.state == PhotoState.FAILED }
    val canSend get() = type != null && description.trim().length in MIN_INCIDENT_DESCRIPTION..MAX_INCIDENT_DESCRIPTION &&
        !sending && !uploading && failedPhotos.isEmpty()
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
    private val _state = MutableStateFlow(ReportIncidentUiState(offered = offeredTypes(saved.get<String>("status").orEmpty(),
        saved.get<String>("outcome")?.takeIf { it.isNotBlank() }, reporter)))
    val state = _state.asStateFlow()
    private var permit: UploadPermit? = null

    private fun stable(key: String) = saved.get<String>(key) ?: UUID.randomUUID().toString().also { saved[key] = it }

    init { load() }

    fun load() = viewModelScope.launch {
        _state.update { it.copy(loading = true) }
        val result = repository.list(reporter, orderId)
        _state.update { s -> when (result) {
            is IncidentResult.Ok -> s.copy(loading = false, incidents = result.value)
            IncidentResult.AccessDenied, IncidentResult.NotFound -> s.copy(loading = false, message = "No tienes acceso a las incidencias de este pedido.")
            else -> s.copy(loading = false, message = "No pudimos cargar las incidencias. Revisa tu conexión.")
        } }
    }

    fun selectType(type: IncidentType) = _state.update { it.copy(type = type, message = null) }
    fun describe(text: String) { if (text.length <= MAX_INCIDENT_DESCRIPTION) _state.update { it.copy(description = text) } }

    fun addPhoto(uri: Uri) = viewModelScope.launch {
        val bytes = withContext(Dispatchers.Default) { encoder.encode(uri) }
        if (bytes == null) { _state.update { it.copy(message = "No pudimos leer esa imagen.") }; return@launch }
        addEncodedPhoto(bytes)
    }

    /** A re-encoded JPEG takes the first free slot (1..3); a fourth photo has no slot. */
    internal fun addEncodedPhoto(bytes: ByteArray) {
        val free = listOf("1", "2", "3").firstOrNull { slot -> _state.value.photos.none { it.slot == slot } } ?: return
        _state.update { it.copy(photos = it.photos + PhotoItem(free, bytes, PhotoState.READY)) }
    }

    /** Explicit decision of the user: a failed photo is left out of THIS report (it is never sent silently). */
    fun exclude(slot: String) = _state.update { s -> s.copy(photos = s.photos.map { if (it.slot == slot) it.copy(state = PhotoState.EXCLUDED) else it }) }
    fun removeReady(slot: String) = _state.update { s -> s.copy(photos = s.photos.filterNot { it.slot == slot && it.state == PhotoState.READY }) }

    fun send() = viewModelScope.launch {
        val s = _state.value
        val type = s.type ?: return@launch
        if (s.sending) return@launch
        _state.update { it.copy(sending = true, message = null) }
        val toUpload = s.photos.filter { it.state == PhotoState.READY || it.state == PhotoState.FAILED }
        val needsPermit = s.photos.any { it.state != PhotoState.EXCLUDED }
        if (needsPermit && permit == null) {
            when (val p = repository.permit(reporter, orderId, stable(PERMIT))) {
                is IncidentResult.Ok -> permit = p.value
                is IncidentResult.Refused -> { stop(refusal(p.code)); return@launch }
                else -> { stop("No pudimos preparar la subida de fotos. Revisa tu conexión y vuelve a intentarlo."); return@launch }
            }
        }
        for (photo in toUpload) {
            setPhoto(photo.slot, PhotoState.UPLOADING, 0f)
            val ok = uploader.upload(permit!!, photo.slot, photo.bytes) { progress -> setPhoto(photo.slot, PhotoState.UPLOADING, progress) }
            setPhoto(photo.slot, if (ok) PhotoState.UPLOADED else PhotoState.FAILED, if (ok) 1f else 0f)
        }
        if (_state.value.failedPhotos.isNotEmpty()) {
            stop("Algunas fotos no se subieron. Reintenta o exclúyelas expresamente para enviar sin ellas."); return@launch
        }
        val slots = _state.value.photos.filter { it.state == PhotoState.UPLOADED }.map { it.slot }
        val result = repository.report(reporter, orderId, IncidentReport(stable(OPERATION), type, _state.value.description,
            permit?.permitId?.takeIf { slots.isNotEmpty() }, slots))
        when (result) {
            is IncidentResult.Ok -> {
                saved.remove<String>(OPERATION); saved.remove<String>(PERMIT); permit = null
                _state.update { it.copy(sending = false, uncertain = false, confirmed = result.value, type = null, description = "", photos = emptyList()) }
                load()
            }
            is IncidentResult.Refused -> stop(refusal(result.code))
            IncidentResult.Unavailable -> _state.update { it.copy(sending = false, uncertain = true,
                message = "No pudimos confirmar si el reporte se registró. Reintentar no crea un duplicado.") }
            IncidentResult.StaleSession, IncidentResult.AccessDenied -> stop("Tu acceso cambió. Vuelve a entrar para reportar.")
            IncidentResult.NotFound -> stop("Este pedido ya no está disponible.")
        }
    }

    fun dismissConfirmation() = _state.update { it.copy(confirmed = null) }

    private fun setPhoto(slot: String, state: PhotoState, progress: Float) =
        _state.update { s -> s.copy(photos = s.photos.map { if (it.slot == slot) it.copy(state = state, progress = progress) else it }) }
    private fun stop(message: String) = _state.update { it.copy(sending = false, message = message) }

    private companion object {
        const val OPERATION = "incident_operation_id"; const val PERMIT = "incident_permit_id"
        fun refusal(code: String) = when (code) {
            "INCIDENT_ALREADY_OPEN" -> "Ya hay un reporte abierto de este tipo; espera su respuesta antes de enviar otro."
            "INCIDENT_TYPE_NOT_ALLOWED" -> "Ese tipo de problema no aplica al estado actual del pedido."
            "INCIDENT_WINDOW_CLOSED" -> "El plazo para reportar este pedido terminó."
            "UPLOAD_PERMIT_LIMIT" -> "Alcanzaste el límite de intentos de subida para este pedido."
            "UPLOAD_PERMIT_EXPIRED" -> "La autorización para subir fotos venció. Vuelve a adjuntarlas."
            "EVIDENCE_INVALID", "EVIDENCE_ALREADY_USED" -> "Una foto no es válida o ya se usó en otro reporte."
            else -> "No se pudo registrar el reporte."
        }
    }
}
