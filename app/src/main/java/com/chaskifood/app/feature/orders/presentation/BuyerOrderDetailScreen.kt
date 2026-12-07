package com.chaskifood.app.feature.orders.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.chaskifood.app.feature.cart.presentation.formatCartPrice
import com.chaskifood.app.feature.orders.domain.BuyerCancellationOption
import com.chaskifood.app.feature.orders.domain.BuyerOrderDetail
import com.chaskifood.app.feature.orders.domain.buyerCancellationOption
import com.chaskifood.app.ui.components.ChaskiAppBar
import com.chaskifood.app.ui.components.ChaskiButtonVariant
import com.chaskifood.app.ui.components.ChaskiButton
import com.chaskifood.app.ui.theme.*

/** Detalle histórico de una compra propia (HU17). Se actualiza al abrir, al volver a la app y al deslizar hacia abajo. */
@Composable
fun BuyerOrderDetailScreen(onBack: () -> Unit, notificationRefresh: String? = null, onTrack: (String) -> Unit = {},
    onRate: (String) -> Unit = {},
    onReport: (String, String, String?) -> Unit = { _, _, _ -> },
    onAssistant: (String) -> Unit = {},
    viewModel: BuyerOrderDetailViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(notificationRefresh) { if (notificationRefresh != null) viewModel.refreshFromNotification() }
    // D-A7: no continuous tracking here; the detail refreshes when shown again (e.g. back from the tracking screen).
    LifecycleResumeEffect(viewModel) { viewModel.refresh(); onPauseOrDispose { } }
    BuyerOrderDetailContent(state, onBack, onRefresh = viewModel::refresh, onCancel = viewModel::cancel,
        onTrack = onTrack, onRate = onRate, onReport = onReport, onAssistant = onAssistant)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BuyerOrderDetailContent(state: BuyerOrderDetailUiState, onBack: () -> Unit, onRefresh: () -> Unit,
    onCancel: () -> Unit = {},
    onTrack: (String) -> Unit = {}, onRate: (String) -> Unit = {},
    onReport: (String, String, String?) -> Unit = { _, _, _ -> },
    onAssistant: (String) -> Unit = {}) {
    val detail = state.detail
    var confirmCancellation by remember { mutableStateOf(false) }
    if (confirmCancellation) AlertDialog(onDismissRequest = { confirmCancellation = false },
        title = { Text("Cancelar pedido") },
        text = { Text("¿Confirmas que deseas cancelar este pedido?") },
        confirmButton = { TextButton(onClick = { confirmCancellation = false; onCancel() }) { Text("Confirmar") } },
        dismissButton = { TextButton(onClick = { confirmCancellation = false }) { Text("Volver") } })
    Scaffold(containerColor = ChaskiBackground, topBar = {
        ChaskiAppBar(title = detail?.let { "Pedido #${shortOrderId(it.summary.orderId)}" } ?: "Detalle del pedido", onBackClick = onBack)
    }) { padding ->
        PullToRefreshBox(isRefreshing = state.loading && detail != null, onRefresh = onRefresh,
            modifier = Modifier.padding(padding).fillMaxSize()) {
            when {
                !state.signedIn -> OrdersMessage(Icons.Filled.Lock, "Inicia sesión para ver tus pedidos",
                    "Por seguridad, cerramos la vista al cambiar de cuenta o cerrar sesión.")
                state.notFound -> OrdersMessage(Icons.Filled.SearchOff, "No encontramos este pedido",
                    "Puede que no exista o que no pertenezca a esta cuenta.", "Volver a mis pedidos", ChaskiButtonVariant.Outlined, onBack)
                detail != null -> DetailBody(detail, state.message, state.notice, state.cancelling, onRefresh,
                    { confirmCancellation = true }, onTrack, onRate, onReport, onAssistant, state.cancellationOption, state.incidentAction)
                state.message != null -> OrdersMessage(Icons.Filled.WifiOff, "No pudimos cargar el pedido", state.message,
                    "Reintentar", ChaskiButtonVariant.Primary, onRefresh)
                else -> OrdersLoading("Cargando el pedido…")
            }
        }
    }
}

@Composable
private fun DetailBody(detail: BuyerOrderDetail, message: String?, notice: String?, cancelling: Boolean,
    onRetry: () -> Unit, onCancel: () -> Unit,
    onTrack: (String) -> Unit, onRate: (String) -> Unit = {},
    onReport: (String, String, String?) -> Unit = { _, _, _ -> },
    onAssistant: (String) -> Unit = {},
    cancellationOption: BuyerCancellationOption = buyerCancellationOption(detail.summary.status, detail.summary.deliveryOutcome),
    incidentAction: BuyerIncidentAction = BuyerIncidentAction.Checking) {
    val summary = detail.summary
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(ChaskiDimens.SpacingLg),
        verticalArrangement = Arrangement.spacedBy(ChaskiDimens.SpacingMd)) {
        if (message != null) item("refresh-error") {
            // La última copia válida se conserva; el aviso explica que no se pudo actualizar.
            DetailCard { Text(message, style = MaterialTheme.typography.bodyMedium, color = ChaskiTextSecondary)
                TextButton(onClick = onRetry) { Text("Reintentar") } }
        }
        item("status") {
            DetailCard {
                BuyerOrderStatusChip(summary.status, summary.statusKnown, summary.deliveryOutcome)
                Text("Realizado el ${formatOrderDateTime(summary.createdAtEpochMillis)}", style = MaterialTheme.typography.bodyMedium,
                    color = ChaskiTextSecondary)
                Text("Se actualiza al abrir esta pantalla, al volver a la app o al deslizar hacia abajo.",
                    style = MaterialTheme.typography.bodySmall, color = ChaskiTextTertiary)
                // HU20: solo mientras se prepara; en READY_FOR_PICKUP manda el estado, no la estimación.
                if (summary.status == "PREPARING") detail.estimatedReadyAtEpochMillis?.let { readyAt ->
                    val now by produceState(System.currentTimeMillis(), readyAt) {
                        while (true) { delay(60_000); value = System.currentTimeMillis() } } // reloj local, sin red
                    val estimate = buyerPreparationEstimateText(readyAt, detail.preparationExtendedMinutes, now)
                    Text(estimate.headline, fontWeight = FontWeight.Bold, color = ChaskiTextPrimary)
                    estimate.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = ChaskiTextSecondary) }
                }
            }
        }
        // D-A1/D-A7: summary only; live tracking (map, ETA, rider) lives in its own screen with the real orderId.
        if (summary.status in setOf("PENDING_CONFIRMATION", "PREPARING", "READY_FOR_PICKUP", "IN_DELIVERY"))
            item("track") { ChaskiButton("Seguir pedido", onClick = { onTrack(summary.orderId) }) }
        item("assistant") {
            OrderAssistantButton(onClick = { onAssistant(summary.orderId) })
        }
        // HU27: the rating screen asks the server for eligibility (window, already rated); here only COMPLETED opens it.
        // HU26: report or consult incidents; the server decides type/window, the screen only offers the valid ones.
        // HU18: fuera de PENDING_CONFIRMATION no hay cancelación; se explica y se ofrece HU26 si su matriz lo permite.
        if (cancellationOption == BuyerCancellationOption.ReportInstead) item("not-cancellable") {
            DetailCard {
                Text("Este pedido ya no se puede cancelar", style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold, color = ChaskiTextPrimary)
            }
        }
        if (incidentAction != BuyerIncidentAction.Hidden) item("report") {
            when (incidentAction) {
                BuyerIncidentAction.Checking -> Text("Consultando si hay un reporte…", style = MaterialTheme.typography.bodySmall)
                BuyerIncidentAction.Unavailable -> DetailCard {
                    Text("No pudimos consultar el reporte.")
                    TextButton(onClick = onRetry) { Text("Reintentar consulta") }
                }
                BuyerIncidentAction.Report, BuyerIncidentAction.ViewReport -> {
                    val label = if (incidentAction == BuyerIncidentAction.ViewReport) "Ver problema reportado" else "Reportar un problema"
                    ChaskiButton(label, onClick = { onReport(summary.orderId, summary.status, summary.deliveryOutcome) },
                        variant = ChaskiButtonVariant.Outlined)
                }
                BuyerIncidentAction.Hidden -> Unit
            }
        }
        if (summary.status == "COMPLETED")
            item("rate") { ChaskiButton("Valorar o ver valoración", onClick = { onRate(summary.orderId) },
                variant = ChaskiButtonVariant.Outlined) }
        if (notice != null) item("notice") { DetailCard { Text(notice, color = ChaskiTextPrimary) } }
        if (summary.status == "PENDING_CONFIRMATION")
            item("cancel-action") {
                ChaskiButton(if (cancelling) "Cancelando…" else "Cancelar pedido", onClick = onCancel, enabled = !cancelling,
                    variant = ChaskiButtonVariant.Outlined)
            }
        if (summary.status == "REJECTED")
            item("rejection") {
                Section("MOTIVO DEL RECHAZO")
                DetailCard {
                    Text("Pedido rechazado", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                        color = ChaskiTextPrimary)
                    Text(buyerRejectionReasonText(detail.rejection?.reason), style = MaterialTheme.typography.bodyMedium,
                        color = ChaskiTextSecondary)
                    // Texto libre del local: Text lo muestra literal (sin marcado) y respeta sus saltos de línea.
                    detail.rejection?.explanation?.let {
                        Text("Comentario del local:", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold,
                            color = ChaskiTextTertiary)
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = ChaskiTextPrimary)
                    }
                }
            }
        item("history") {
            Section("HISTORIAL DE ESTADOS")
            DetailCard(spacing = 0.dp) {
                // Solo eventos reales de status_history, en orden cronológico; el último es el estado actual.
                detail.statusHistory.forEachIndexed { index, entry ->
                    val last = index == detail.statusHistory.lastIndex
                    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(ChaskiDimens.SpacingMd)) {
                        Column(Modifier.width(12.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                            Spacer(Modifier.height(5.dp))
                            Box(Modifier.size(10.dp).clip(CircleShape).background(if (last) ChaskiPrimary else ChaskiTextDisabled))
                            if (!last) Box(Modifier.width(2.dp).weight(1f).background(ChaskiBorder))
                        }
                        Column(Modifier.padding(bottom = if (last) 0.dp else ChaskiDimens.SpacingLg)) {
                            val label = buyerOrderStatusUi(entry.status, entry.statusKnown,
                                if (entry.status == "COMPLETED") summary.deliveryOutcome else null).label
                            Text(if (last) "$label · actual" else label, style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (last) FontWeight.SemiBold else FontWeight.Normal, color = ChaskiTextPrimary)
                            Text(formatOrderShortDateTime(entry.occurredAtEpochMillis), style = MaterialTheme.typography.bodySmall,
                                color = ChaskiTextTertiary)
                        }
                    }
                }
            }
        }
        item("store") {
            Section("LOCAL")
            DetailCard {
                Text(summary.storeName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = ChaskiTextPrimary)
                Text(summary.businessName, style = MaterialTheme.typography.bodySmall, color = ChaskiTextTertiary)
                IconLine(Icons.Filled.LocationOn, detail.pickupAddressText)
                detail.storePhone?.let { IconLine(Icons.Filled.Phone, it) }
            }
        }
        item("delivery") {
            Section("ENTREGA")
            DetailCard {
                detail.delivery.label?.let { Text(it, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    color = ChaskiTextPrimary) }
                Text(detail.delivery.addressText, style = MaterialTheme.typography.bodyMedium, color = ChaskiTextSecondary)
                detail.delivery.reference?.let { Text("Referencia: $it", style = MaterialTheme.typography.bodySmall, color = ChaskiTextTertiary) }
                detail.delivery.instructions?.let { Text("Indicaciones: $it", style = MaterialTheme.typography.bodySmall, color = ChaskiTextTertiary) }
                Text("Dirección guardada al confirmar el pedido. Si luego la editas, aquí se conserva la original.",
                    style = MaterialTheme.typography.labelSmall, fontStyle = FontStyle.Italic, color = ChaskiTextTertiary)
            }
        }
        item("items") {
            Section("PRODUCTOS")
            DetailCard(spacing = 10.dp) {
                detail.items.forEach { line ->
                    Row(horizontalArrangement = Arrangement.spacedBy(ChaskiDimens.SpacingSm)) {
                        Text("${line.quantity}×", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = ChaskiTextPrimary)
                        Column(Modifier.weight(1f)) {
                            Text(line.name, style = MaterialTheme.typography.bodyMedium, color = ChaskiTextPrimary)
                            Text("${formatCartPrice(line.unitPriceMinor)} c/u", style = MaterialTheme.typography.bodySmall, color = ChaskiTextTertiary)
                        }
                        Text(formatCartPrice(line.lineTotalMinor), style = MaterialTheme.typography.bodyMedium, color = ChaskiTextPrimary)
                    }
                }
            }
        }
        item("amounts") {
            Section("RESUMEN")
            DetailCard {
                AmountRow("Subtotal", detail.amounts.subtotalMinor)
                AmountRow("Costo de reparto", detail.amounts.deliveryFeeMinor)
                AmountRow("Propina",detail.amounts.tipMinor)
                HorizontalDivider(color = ChaskiBorder)
                AmountRow("Total", detail.amounts.totalMinor, bold = true)
            }
        }
        item("payment") {
            Section("PAGO")
            DetailCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(ChaskiDimens.SpacingSm)) {
                    Icon(Icons.Filled.Payments, contentDescription = null, tint = ChaskiTextPrimary, modifier = Modifier.size(20.dp))
                    Text(buyerPaymentText(summary.status, detail.paymentStatus, detail.paymentSource, detail.paymentInReview,
                        summary.deliveryOutcome, detail.paymentIncomplete),
                        style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = ChaskiTextPrimary)
                }
                buyerExcessText(detail.paymentExcess)?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = ChaskiTextPrimary)
                }
            }
        }
    }
}

@Composable
private fun OrderAssistantButton(onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    val gradient = Brush.horizontalGradient(listOf(Color(0xFF5B21B6), Color(0xFF8B1D8D), ChaskiPrimary))
    Button(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .shadow(6.dp, shape)
            .background(gradient, shape)
            .border(1.dp, Color.White.copy(alpha = 0.42f), shape),
        shape = shape,
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.Transparent,
            contentColor = Color.White,
        ),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 13.dp),
    ) {
        Icon(Icons.Filled.SmartToy, contentDescription = null, modifier = Modifier.size(21.dp))
        Spacer(Modifier.width(10.dp))
        Text("Consultar al asistente", fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = ChaskiTextTertiary,
        modifier = Modifier.padding(top = ChaskiDimens.SpacingSm, bottom = ChaskiDimens.SpacingSm))
}

@Composable
private fun DetailCard(spacing: androidx.compose.ui.unit.Dp = 6.dp, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(ChaskiSurface)
        .border(1.dp, ChaskiBorder, RoundedCornerShape(12.dp)).padding(ChaskiDimens.SpacingLg),
        verticalArrangement = Arrangement.spacedBy(spacing), content = content)
}

@Composable
private fun IconLine(icon: ImageVector, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(ChaskiDimens.SpacingSm)) {
        Icon(icon, contentDescription = null, tint = ChaskiTextTertiary, modifier = Modifier.size(16.dp).padding(top = 2.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = ChaskiTextSecondary)
    }
}

@Composable
private fun AmountRow(label: String, minor: Long, bold: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        val weight = if (bold) FontWeight.Bold else FontWeight.Normal
        Text(label, fontWeight = weight, color = if (bold) ChaskiTextPrimary else ChaskiTextSecondary)
        Text(formatCartPrice(minor), fontWeight = weight, color = if (bold) ChaskiTextPrimary else ChaskiTextSecondary)
    }
}

@Preview(name = "Detalle · historial de estados", showBackground = true, widthDp = 360, heightDp = 1500)
@Composable
private fun BuyerOrderDetailPreview() = ChaskiTheme {
    BuyerOrderDetailContent(BuyerOrderDetailUiState(loading = false, detail = BuyerOrderPreviewData.detail), {}, {})
}

@Preview(name = "Detalle · en preparación (ampliado)", showBackground = true, widthDp = 360, heightDp = 1500)
@Composable
private fun BuyerOrderPreparingDetailPreview() = ChaskiTheme {
    BuyerOrderDetailContent(BuyerOrderDetailUiState(loading = false, detail = BuyerOrderPreviewData.preparingDetail), {}, {})
}

@Preview(name = "Detalle · rechazado (Otro)", showBackground = true, widthDp = 360, heightDp = 1500)
@Composable
private fun BuyerOrderRejectedDetailPreview() = ChaskiTheme {
    BuyerOrderDetailContent(BuyerOrderDetailUiState(loading = false, detail = BuyerOrderPreviewData.rejectedDetail), {}, {})
}

@Preview(name = "Detalle · no encontrado", showBackground = true, widthDp = 360, heightDp = 640)
@Composable
private fun BuyerOrderDetailNotFoundPreview() = ChaskiTheme {
    BuyerOrderDetailContent(BuyerOrderDetailUiState(loading = false, notFound = true), {}, {})
}
