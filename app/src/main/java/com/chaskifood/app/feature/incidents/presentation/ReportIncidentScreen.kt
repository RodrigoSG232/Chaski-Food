package com.chaskifood.app.feature.incidents.presentation

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.chaskifood.app.feature.incidents.domain.*
import com.chaskifood.app.ui.components.ChaskiAppBar
import com.chaskifood.app.ui.components.ChaskiButton
import com.chaskifood.app.ui.components.ChaskiButtonVariant
import com.chaskifood.app.ui.theme.ChaskiBackground
import com.chaskifood.app.ui.theme.ChaskiDimens

@Composable
fun ReportIncidentScreen(onBack: () -> Unit, viewModel: ReportIncidentViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val visibleReports = if (state.buyer) state.buyerReports else state.incidents
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(viewModel::addPhoto) }
    Column(Modifier.fillMaxSize().background(ChaskiBackground)) {
        val title = when {
            state.buyer && visibleReports.isNotEmpty() -> "Problema reportado"
            state.buyer && !state.listLoaded -> "Reporte del pedido"
            else -> "Reportar un problema"
        }
        ChaskiAppBar(title = title, onBackClick = onBack)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(ChaskiDimens.ScreenPadding),
            verticalArrangement = Arrangement.spacedBy(ChaskiDimens.SpacingMd)) {
            state.confirmed?.let {
                Banner("Registramos tu reporte. El equipo de Chaski lo revisará. No se hacen cobros ni devoluciones automáticas.", ok = true)
            }
            state.message?.let { Banner(it, ok = false) }
            if (visibleReports.isNotEmpty()) {
                Text("Incidencias de este pedido", fontWeight = FontWeight.Bold)
                visibleReports.forEach { IncidentRow(it, showDescription = state.buyer) }
            } else if (state.listLoaded && !state.loading) Text("Este pedido no tiene incidencias registradas.", style = MaterialTheme.typography.bodySmall)
            if (state.buyer && !state.loading && !state.listLoaded) {
                TextButton(onClick = { viewModel.load() }) { Text("Reintentar consulta") }
            }
            if (!state.canShowForm) return@Column
            if (state.offered.isEmpty()) {
                Text("En el estado actual del pedido no se pueden reportar problemas.")
            } else {
                Text("¿Qué pasó?", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                state.offered.forEach { type ->
                    Row(Modifier.fillMaxWidth().clickable { viewModel.selectType(type) }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = state.type == type, onClick = { viewModel.selectType(type) }); Text(type.label)
                    }
                }
                OutlinedTextField(state.description, viewModel::describe, Modifier.fillMaxWidth(), minLines = 3,
                    label = { Text("Describe lo ocurrido ($MIN_INCIDENT_DESCRIPTION a $MAX_INCIDENT_DESCRIPTION caracteres)") })
                if (state.evidenceEnabled) {
                    Text("Fotos (opcional, hasta $MAX_INCIDENT_PHOTOS)", fontWeight = FontWeight.SemiBold)
                    state.photos.forEach { photo -> PhotoRow(photo, onExclude = { viewModel.exclude(photo.slot) }, onRemove = { viewModel.removeReady(photo.slot) }) }
                    if (state.photos.size < MAX_INCIDENT_PHOTOS && !state.sending)
                        ChaskiButton("Agregar foto", onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                            variant = ChaskiButtonVariant.Outlined)
                } else if (!state.loading) {
                    Text("Por ahora los reportes se envían sin fotos.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                ChaskiButton(when { state.sending -> "Enviando…"; state.uncertain -> "Reintentar envío"; else -> "Enviar reporte" },
                    onClick = viewModel::send, enabled = state.canSend || (state.validDraft && state.failedPhotos.isNotEmpty() && !state.sending && !state.uploading))
            }
        }
    }
}

@Composable
private fun PhotoRow(photo: PhotoItem, onExclude: () -> Unit, onRemove: () -> Unit) {
    Column(Modifier.fillMaxWidth().border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp)).padding(12.dp)) {
        Text("Foto ${photo.slot} · ${"%.1f".format(photo.bytes.size / 1_048_576f)} MB", fontWeight = FontWeight.SemiBold)
        when (photo.state) {
            PhotoState.READY -> TextButton(onClick = onRemove) { Text("Quitar") }
            // One request per photo: indeterminate progress while it is being sent.
            PhotoState.UPLOADING -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            PhotoState.UPLOADED -> Text("Subida", color = MaterialTheme.colorScheme.primary)
            PhotoState.FAILED -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text("No subida", color = MaterialTheme.colorScheme.error); Spacer(Modifier.weight(1f))
                TextButton(onClick = onExclude) { Text("Enviar sin esta foto") }
            }
            PhotoState.EXCLUDED -> Text("Excluida de este reporte", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun IncidentRow(incident: Incident, showDescription: Boolean = false) {
    Column(Modifier.fillMaxWidth().border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(incident.type.label, fontWeight = FontWeight.SemiBold)
        Text(incident.status.label + if (incident.reporterRole == ReporterRole.SYSTEM) " · registrada automáticamente" else "",
            style = MaterialTheme.typography.bodySmall)
        if (showDescription) Text(incident.description, style = MaterialTheme.typography.bodyMedium)
        incident.resolutionNote?.let { Text("Respuesta: $it", style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
internal fun Banner(text: String, ok: Boolean) {
    val colors = MaterialTheme.colorScheme
    Text(text, Modifier.fillMaxWidth().background(if (ok) colors.primaryContainer else colors.errorContainer, RoundedCornerShape(8.dp))
        .padding(12.dp), color = if (ok) colors.onPrimaryContainer else colors.onErrorContainer)
}
