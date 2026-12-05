package com.chaskifood.app.feature.business.presentation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.chaskifood.app.feature.auth.presentation.AuthAppBar
import com.chaskifood.app.feature.business.domain.*
import com.chaskifood.app.ui.theme.ChaskiBackground
import com.chaskifood.app.ui.theme.ChaskiDimens

/** F6 (DEC-HU34-11): conflictos de roles para administración Chaski. La UI solo presenta; decide el backend. */
@Composable
fun AdminAccessConflictsScreen(onBack: () -> Unit, viewModel: AdminAccessConflictsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsState()
    BackHandler(enabled = state.selectedConflictId != null) { viewModel.closeConflict() }
    Column(Modifier.fillMaxSize().background(ChaskiBackground).statusBarsPadding().navigationBarsPadding()) {
        AuthAppBar(onBackClick = { if (state.selectedConflictId != null) viewModel.closeConflict() else onBack() })
        if (state.selectedConflictId == null) ConflictList(state, viewModel) else ConflictDetail(state, viewModel)
    }
    if (state.dialogOpen) ResolveDialog(state, viewModel)
}

@Composable
private fun ConflictList(state: AccessConflictsUiState, vm: AdminAccessConflictsViewModel) {
    Column(Modifier.padding(horizontal = ChaskiDimens.ScreenPadding)) {
        Text("Conflictos de roles", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text("Propietarios que también son responsables verificados de locales de otro negocio.",
            style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(12.dp))
        when {
            state.listLoading -> Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) { CircularProgressIndicator() }
            state.listError != null && state.items.isEmpty() -> ErrorBlock(state.listError, vm::refreshList)
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.items.isEmpty()) item { Text("No hay conflictos en esta página.", Modifier.padding(vertical = 16.dp)) }
                items(state.items, key = { it.conflictId }) { item ->
                    Card(Modifier.fillMaxWidth().clickable { vm.openConflict(item.conflictId) }) {
                        Column(Modifier.padding(16.dp)) {
                            Text(item.email, fontWeight = FontWeight.SemiBold)
                            Text("Negocio propio: ${item.ownBusinessName} · ${businessStatus(item.ownBusinessStatus)}")
                            Text("Vinculaciones verificadas como responsable: ${item.verifiedManagerAssignments}")
                            when (item.attention) {
                                ConflictAttention.REQUIRED -> Text("Requiere atención: hay pedidos activos sin otro responsable",
                                    color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
                                ConflictAttention.UNKNOWN -> Text("Revisa el detalle para comprobar pedidos activos")
                                ConflictAttention.NONE -> Unit
                            }
                        }
                    }
                }
                state.listError?.let { item { ErrorBlock(it, vm::loadMore) } }
                if (state.nextCursor != null) item {
                    TextButton(onClick = vm::loadMore, enabled = !state.loadingMore, modifier = Modifier.fillMaxWidth()) {
                        Text(if (state.loadingMore) "Cargando…" else "Cargar más")
                    }
                }
            }
        }
    }
}

@Composable
private fun ConflictDetail(state: AccessConflictsUiState, vm: AdminAccessConflictsViewModel) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = ChaskiDimens.ScreenPadding),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Detalle del conflicto", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        state.result?.let { ResultCard(it) }
        val detail = state.detail
        when {
            state.detailLoading && detail == null -> CircularProgressIndicator()
            state.detailError != null -> ErrorBlock(state.detailError, vm::loadDetail)
            detail != null -> {
                Text("${detail.email} · ${detail.uidMasked}")
                Text("Negocio propio: ${detail.ownBusinessName} · ${businessStatus(detail.ownBusinessStatus)}")
                Text("La propiedad del negocio nunca cambia. Selecciona UNA vinculación de responsable para revocarla.",
                    style = MaterialTheme.typography.bodySmall)
                detail.assignments.forEach { a ->
                    val selected = a.assignmentId == state.selectedAssignmentId
                    Card(Modifier.fillMaxWidth().selectable(selected, enabled = !state.processing, role = Role.RadioButton) {
                        vm.selectAssignment(a.assignmentId) },
                        colors = if (selected) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                        else CardDefaults.cardColors()) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
                            RadioButton(selected = selected, onClick = null)
                            Column(Modifier.padding(start = 8.dp)) {
                                Text(a.businessName.ifBlank { a.businessId }, fontWeight = FontWeight.SemiBold)
                                Text("Verificado · ${a.storeIds.size} local(es)")
                                Text("Pedidos activos en sus locales: ${countLabel(a.activeOrders)}")
                                if (a.ordersWithoutOtherManager > 0) Text(
                                    "Quedarían sin otro responsable: ${countLabel(a.ordersWithoutOtherManager)}",
                                    color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
                                else Text("Ningún pedido queda sin responsable")
                            }
                        }
                    }
                }
                Button(onClick = vm::openDialog, enabled = state.selectedAssignment != null && !state.processing,
                    modifier = Modifier.fillMaxWidth()) { Text("Revocar vinculación seleccionada") }
            }
        }
    }
}

@Composable
private fun ResolveDialog(state: AccessConflictsUiState, vm: AdminAccessConflictsViewModel) {
    val assignment = state.selectedAssignment
    AlertDialog(onDismissRequest = vm::dismissDialog,
        title = { Text("Revocar vinculación") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Se revocará solo la vinculación con ${assignment?.businessName?.ifBlank { assignment.businessId } ?: ""}. " +
                    "No cambia la propiedad, las cuentas ni el estado de los pedidos.")
                OutlinedTextField(value = state.reason, onValueChange = vm::updateReason, enabled = !state.processing,
                    label = { Text("Motivo (obligatorio)") }, isError = state.reason.isNotEmpty() && !state.reasonValid,
                    supportingText = { Text("${state.reason.trim().length}/${AccessConflictsUiState.REASON_MAX} · mínimo ${AccessConflictsUiState.REASON_MIN}") },
                    modifier = Modifier.fillMaxWidth())
                if (state.requiresAcknowledgement) {
                    Text("Pedidos que requieren atención (${countLabel(state.pendingOrders.size)}):", fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.error)
                    state.pendingOrders.take(10).forEach { Text("• ${it.orderId} · ${orderStatus(it.status)}", style = MaterialTheme.typography.bodySmall) }
                    if (state.pendingOrders.size > 10) Text("… y ${state.pendingOrders.size - 10} más", style = MaterialTheme.typography.bodySmall)
                    Text(CONTINUITY_INSTRUCTIONS, style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.toggleable(state.acknowledged, enabled = !state.processing, role = Role.Checkbox,
                        onValueChange = vm::setAcknowledged), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = state.acknowledged, onCheckedChange = null)
                        Text("Entiendo que estos pedidos quedarán sin responsable hasta que el propietario asigne uno nuevo.",
                            Modifier.padding(start = 8.dp))
                    }
                }
                state.resolveError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(onClick = vm::confirm, enabled = state.canConfirm) {
                if (state.processing) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Confirmar")
            }
        },
        dismissButton = { TextButton(onClick = vm::dismissDialog, enabled = !state.processing) { Text("Cancelar") } })
}

@Composable
private fun ResultCard(result: ConflictResolutionResult) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(if (result.conflictRemaining) "Vinculación revocada · el conflicto continúa"
                else "Conflicto resuelto", fontWeight = FontWeight.Bold)
            if (result.conflictRemaining) Text("La cuenta aún tiene otra vinculación verificada. Revisa la siguiente.")
            if (result.ordersNeedingAttention > 0) {
                Text("Pedidos que requieren atención: ${countLabel(result.ordersNeedingAttention)}",
                    color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
                Text(CONTINUITY_INSTRUCTIONS, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun ErrorBlock(message: String, onRetry: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
        Text(message, color = MaterialTheme.colorScheme.error)
        TextButton(onClick = onRetry) { Text("Reintentar") }
    }
}

internal const val CONTINUITY_INSTRUCTIONS = "Asignar un nuevo responsable lo hace el PROPIETARIO del negocio desde Mi negocio. " +
    "La administración no obtiene permisos sobre esos locales ni pedidos."
private fun countLabel(count: Int) = if (count >= 100) "100 o más" else count.toString()
private fun businessStatus(status: String?) = when (status) {
    "APPROVED" -> "Aprobado"; "SUSPENDED" -> "Suspendido"; "PENDING_REVIEW" -> "En revisión"
    "OBSERVED" -> "Observado"; "REJECTED" -> "Rechazado"; else -> "Desconocido"
}
private fun orderStatus(status: String) = when (status) {
    "PENDING_CONFIRMATION" -> "Por confirmar"; "PREPARING" -> "En preparación"; "READY_FOR_PICKUP" -> "Listo para recojo"; else -> status
}
