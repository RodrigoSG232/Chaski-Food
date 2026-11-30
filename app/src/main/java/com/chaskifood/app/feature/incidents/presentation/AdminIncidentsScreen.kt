package com.chaskifood.app.feature.incidents.presentation

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.chaskifood.app.feature.incidents.domain.*
import com.chaskifood.app.ui.components.ChaskiAppBar
import com.chaskifood.app.ui.components.ChaskiButton
import com.chaskifood.app.ui.components.ChaskiButtonVariant
import com.chaskifood.app.ui.theme.ChaskiBackground
import com.chaskifood.app.ui.theme.ChaskiDimens
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

data class AdminIncidentsUiState(val filter: IncidentStatus? = null, val loading: Boolean = true, val incidents: List<Incident> = emptyList(),
    val truncated: Boolean = false, val message: String? = null, val photos: Map<String, ByteArray> = emptyMap(),
    val busyId: String? = null)

/** HU26: admin queue of general order incidents (pickup locks and collection reviews keep their own screens). */
@HiltViewModel
class AdminIncidentsViewModel @Inject constructor(private val repository: AdminIncidentRepository) : ViewModel() {
    private val _state = MutableStateFlow(AdminIncidentsUiState())
    val state = _state.asStateFlow()
    /** Stable operation per (incident, action): a retry after an unknown answer replays instead of acting twice. */
    private val operations = mutableMapOf<String, String>()

    init { load(null) }

    fun load(filter: IncidentStatus?) = viewModelScope.launch {
        _state.update { it.copy(filter = filter, loading = true, message = null) }
        _state.update { s -> when (val r = repository.list(filter)) {
            is AdminIncidentsResult.Loaded -> s.copy(loading = false, incidents = r.incidents, truncated = r.truncated)
            AdminIncidentsResult.AccessDenied -> s.copy(loading = false, incidents = emptyList(), message = "Acceso restringido a administradores.")
            AdminIncidentsResult.Unavailable -> s.copy(loading = false, message = "No pudimos cargar las incidencias.")
        } }
    }

    fun photo(incident: Incident, slot: String) = viewModelScope.launch {
        val key = "${incident.incidentId}/$slot"
        if (key in _state.value.photos) return@launch
        when (val r = repository.evidence(incident.orderId, incident.incidentId, slot)) {
            is IncidentResult.Ok -> _state.update { it.copy(photos = it.photos + (key to r.value)) }
            else -> _state.update { it.copy(message = "No pudimos cargar la foto.") }
        }
    }

    fun act(incident: Incident, action: IncidentAction, note: String) = viewModelScope.launch {
        val key = "${incident.incidentId}|$action|${note.trim()}"
        val op = operations.getOrPut(key) { UUID.randomUUID().toString() }
        _state.update { it.copy(busyId = incident.incidentId, message = null) }
        when (val r = repository.transition(incident.orderId, incident.incidentId, op, action, note)) {
            is IncidentResult.Ok -> { operations.remove(key); _state.update { it.copy(busyId = null) }; load(_state.value.filter) }
            is IncidentResult.Refused -> _state.update { it.copy(busyId = null, message = if (r.code == "INCIDENT_STATE_CHANGED")
                "La incidencia cambió de estado; se actualizó la lista." else "Revisa la nota (5 a 300 caracteres).") }.also { load(_state.value.filter) }
            else -> _state.update { it.copy(busyId = null, message = "No pudimos confirmar la operación. Reintentar no la duplica.") }
        }
    }
}

@Composable
fun AdminIncidentsScreen(onBack: () -> Unit, viewModel: AdminIncidentsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Saveable (rotation / process death): the dialog target is kept as ids, the incident is looked up in the current list.
    var pendingId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingAction by rememberSaveable { mutableStateOf<String?>(null) }
    var note by rememberSaveable { mutableStateOf("") }
    val pending = pendingId?.let { id -> state.incidents.firstOrNull { it.incidentId == id } }
        ?.let { incident -> IncidentAction.entries.firstOrNull { it.name == pendingAction }?.let { incident to it } }
    fun ask(incident: Incident, action: IncidentAction) { pendingId = incident.incidentId; pendingAction = action.name; note = "" }
    fun close() { pendingId = null; pendingAction = null }
    Column(Modifier.fillMaxSize().background(ChaskiBackground)) {
        ChaskiAppBar(title = "Incidencias de pedidos", onBackClick = onBack)
        Row(Modifier.padding(horizontal = ChaskiDimens.ScreenPadding), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(state.filter == null, { viewModel.load(null) }, { Text("Abiertas y en revisión") })
            FilterChip(state.filter == IncidentStatus.RESOLVED, { viewModel.load(IncidentStatus.RESOLVED) }, { Text("Resueltas") })
            FilterChip(state.filter == IncidentStatus.DISMISSED, { viewModel.load(IncidentStatus.DISMISSED) }, { Text("Desestimadas") })
        }
        state.message?.let { Box(Modifier.padding(ChaskiDimens.ScreenPadding)) { Banner(it, ok = false) } }
        if (!state.loading && state.incidents.isEmpty() && state.message == null)
            Text("No hay incidencias en esta vista.", Modifier.padding(ChaskiDimens.ScreenPadding))
        LazyColumn(contentPadding = PaddingValues(ChaskiDimens.ScreenPadding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(state.incidents, key = { it.incidentId }) { incident ->
                Column(Modifier.fillMaxWidth().border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp)).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${incident.type.label} · ${incident.reporterRole.name.lowercase()}", fontWeight = FontWeight.SemiBold)
                    Text("Pedido ${incident.orderId.take(8).uppercase()} · ${incident.status.label}")
                    Text("«${incident.description}»")
                    incident.evidenceSlots.forEach { slot ->
                        val bytes = state.photos["${incident.incidentId}/$slot"]
                        if (bytes == null) TextButton(onClick = { viewModel.photo(incident, slot) }) { Text("Ver foto $slot") }
                        else BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let {
                            Image(it.asImageBitmap(), contentDescription = "Foto $slot de la incidencia", Modifier.fillMaxWidth().heightIn(max = 240.dp))
                        }
                    }
                    incident.resolutionNote?.let { Text("Nota: $it") }
                    if (incident.status == IncidentStatus.OPEN || incident.status == IncidentStatus.IN_REVIEW) {
                        val busy = state.busyId == incident.incidentId
                        if (incident.status == IncidentStatus.OPEN)
                            ChaskiButton("Marcar en revisión", onClick = { ask(incident, IncidentAction.START_REVIEW) }, enabled = !busy,
                                variant = ChaskiButtonVariant.Outlined)
                        ChaskiButton("Resolver", onClick = { ask(incident, IncidentAction.RESOLVE) }, enabled = !busy)
                        ChaskiButton("Desestimar", onClick = { ask(incident, IncidentAction.DISMISS) }, enabled = !busy,
                            variant = ChaskiButtonVariant.Outlined)
                    }
                }
            }
        }
    }
    pending?.let { (incident, action) ->
        AlertDialog(onDismissRequest = { close() },
            title = { Text(when (action) { IncidentAction.START_REVIEW -> "Marcar en revisión"; IncidentAction.RESOLVE -> "Resolver incidencia"
                IncidentAction.DISMISS -> "Desestimar incidencia" }) },
            text = { Column { Text("La nota queda en el historial con tu usuario y la fecha. No genera cobros ni devoluciones.")
                OutlinedTextField(note, { if (it.length <= 300) note = it }, label = { Text("Nota (5 a 300 caracteres)") }) } },
            confirmButton = { TextButton(enabled = note.trim().length in 5..300, onClick = {
                viewModel.act(incident, action, note); close() }) { Text("Confirmar") } },
            dismissButton = { TextButton(onClick = { close() }) { Text("Cancelar") } })
    }
}
