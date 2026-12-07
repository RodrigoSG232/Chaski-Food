package com.chaskifood.app.feature.orders.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.chaskifood.app.feature.cart.presentation.formatCartPrice
import com.chaskifood.app.feature.orders.domain.*
import com.chaskifood.app.ui.components.ChaskiAppBar
import com.chaskifood.app.ui.components.ChaskiButton
import com.chaskifood.app.ui.components.ChaskiButtonVariant
import com.chaskifood.app.ui.theme.*
import kotlinx.coroutines.delay

/**
 * HU23 (D-A1/D-A7): the only screen that polls the delivery tracking (10 s, backoff 20/30 s, only while RESUMED).
 * The order detail shows a summary and links here with the real orderId. No device location permission is requested.
 */
@Composable
fun BuyerTrackingScreen(onBack: () -> Unit, onOpenDetail: (String) -> Unit, orderId: String, onOpenChat: (String) -> Unit = {},
    viewModel: BuyerTrackingViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(viewModel) { viewModel.resume(); onPauseOrDispose { viewModel.pause() } }
    BuyerTrackingContent(state, onBack, onRetry = viewModel::refresh, onOpenDetail = { onOpenDetail(orderId) },
        onOpenChat = { onOpenChat(orderId) })
}

@Composable
internal fun BuyerTrackingContent(state: BuyerTrackingUiState, onBack: () -> Unit, onRetry: () -> Unit, onOpenDetail: () -> Unit,
    mapEnabled: Boolean = true, onOpenChat: () -> Unit = {}) {
    val tracking = state.tracking
    // Anchored to server time so changing the phone clock cannot make an old position look live.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var elapsed by remember(state.receivedAt) { mutableLongStateOf(state.receivedAt?.elapsedNow()?.inWholeMilliseconds ?: 0L) }
    LaunchedEffect(tracking, state.receivedAt, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (tracking != null && !tracking.terminal) { elapsed = state.receivedAt?.elapsedNow()?.inWholeMilliseconds ?: 0L; delay(10_000) }
        }
    }
    Scaffold(containerColor = ChaskiBackground, topBar = { ChaskiAppBar(title = "Seguimiento", onBackClick = onBack) }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())) {
            when {
                tracking == null && state.loading -> Box(Modifier.fillMaxWidth().padding(48.dp), Alignment.Center) { CircularProgressIndicator() }
                tracking == null -> TrackingUnavailable(state.message ?: "No pudimos cargar el seguimiento.", onRetry, onBack)
                else -> TrackingBody(tracking, tracking.serverTimeEpochMillis + elapsed, state.message, onRetry, onOpenDetail, mapEnabled, onOpenChat)
            }
        }
    }
}

@Composable
private fun TrackingBody(tracking: BuyerTracking, now: Long, connectionMessage: String?, onRetry: () -> Unit,
    onOpenDetail: () -> Unit, mapEnabled: Boolean, onOpenChat: () -> Unit = {}) {
    val sheet = trackingSheet(tracking, now, connectionMessage != null)
    var mapFailed by remember { mutableStateOf(false) }
    var recenter by remember { mutableIntStateOf(0) }
    if (sheet.showMap) {
        Box(Modifier.fillMaxWidth().height(320.dp)) {
            if (mapEnabled && !mapFailed) DeliveryTrackingMap(tracking.storeLocation, tracking.destinationLocation, tracking.position,
                sheet.riderStale, recenter, Modifier.fillMaxSize().semantics { contentDescription = "Mapa del seguimiento de la entrega" },
                onFailure = { mapFailed = it })
            else Box(Modifier.fillMaxSize().background(Color(0xFFE0E0E0)))
            if (!mapFailed) SmallFloatingActionButton(onClick = { recenter++ }, Modifier.align(Alignment.TopEnd).padding(12.dp),
                containerColor = Color.White) { Icon(Icons.Filled.MyLocation, contentDescription = "Centrar el mapa") }
        }
    }
    Column(Modifier.padding(ChaskiDimens.SpacingLg), verticalArrangement = Arrangement.spacedBy(ChaskiDimens.SpacingMd)) {
        if (sheet.showMap && !mapFailed) TrackingLegend(tracking.position != null, sheet.riderStale)
        BuyerOrderStatusChip(tracking.status, true, tracking.deliveryOutcome)
        Text(sheet.headline, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = ChaskiTextPrimary)
        sheet.lines.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = ChaskiTextSecondary) }
        if (mapFailed && sheet.showMap) TrackingNotice("No pudimos cargar el mapa. El estado y la llegada estimada siguen actualizándose.")
        sheet.warning?.let { TrackingNotice(it) }
        if (connectionMessage != null) { TrackingNotice(connectionMessage); TextButton(onClick = onRetry) { Text("Reintentar") } }
        trackingPaymentText(tracking)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
            color = ChaskiTextPrimary) }
        tracking.payment?.excess?.let { buyerExcessText(it) }?.let { Text(it, color = ChaskiTextPrimary) }
        // HU25: only while a rider holds the current assignment (before pickup or on the way); availability is server-decided.
        if (tracking.assigned && tracking.status in setOf("READY_FOR_PICKUP", "IN_DELIVERY"))
            ChaskiButton("Escribir al repartidor", onClick = onOpenChat)
        ChaskiButton("Ver detalle del pedido", onClick = onOpenDetail, variant = ChaskiButtonVariant.Outlined)
    }
}

@Composable
private fun TrackingLegend(withRider: Boolean, riderStale: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        listOfNotNull(TrackingMarker.STORE to "Local", TrackingMarker.DESTINATION to "Destino",
            if (!withRider) null else if (riderStale) TrackingMarker.RIDER_STALE to "Última ubicación"
            else TrackingMarker.RIDER to "Repartidor").forEach { (kind, label) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(painterResource(kind.icon), contentDescription = null, modifier = Modifier.size(18.dp),
                    tint = Color(android.graphics.Color.parseColor(kind.color)))
                Text(label, style = MaterialTheme.typography.bodySmall, color = ChaskiTextSecondary)
            }
        }
    }
}

@Composable
private fun TrackingNotice(text: String) {
    Surface(color = Color(0xFFFFF8E1), shape = MaterialTheme.shapes.medium) {
        Text(text, Modifier.padding(12.dp).fillMaxWidth(), style = MaterialTheme.typography.bodySmall, color = Color(0xFF6D4C00))
    }
}

@Composable
private fun TrackingUnavailable(message: String, onRetry: () -> Unit, onBack: () -> Unit) {
    Column(Modifier.padding(ChaskiDimens.SpacingLg), verticalArrangement = Arrangement.spacedBy(ChaskiDimens.SpacingMd)) {
        Text("No encontramos este seguimiento", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text(message, color = ChaskiTextSecondary)
        ChaskiButton("Reintentar", onClick = onRetry)
        ChaskiButton("Volver", onClick = onBack, variant = ChaskiButtonVariant.Outlined)
    }
}

/** Pure presentation of the tracking sheet (unit-tested). Rider data appears only for the current assignment. */
internal data class TrackingSheet(val headline: String, val lines: List<String>, val warning: String?, val showMap: Boolean,
    val riderStale: Boolean)

internal fun trackingSheet(tracking: BuyerTracking, now: Long, connectionProblem: Boolean): TrackingSheet {
    val rider = tracking.riderName
    val stale = tracking.position != null && tracking.locationStale(now)
    val eta = if (connectionProblem) null else tracking.visibleEta(now)
    val lines = mutableListOf<String>()
    var warning: String? = null
    val headline = when (tracking.status) {
        "PENDING_CONFIRMATION" -> "El local revisará tu pedido"
        "PREPARING" -> "El local está preparando tu pedido".also { lines += "La hora estimada de preparación está en el detalle (no es la llegada)." }
        "READY_FOR_PICKUP" -> when (tracking.stage) {
            "SEARCHING_RIDER" -> "Tu pedido está listo".also { lines += "Chaski Rider está asignando un repartidor." }
            "AT_MERCHANT" -> "$rider llegó al local".also { lines += "Recogerá tu pedido en breve." }
            else -> "$rider va camino al local"
        }.also { lines += "El mapa aparecerá cuando el repartidor recoja tu pedido." }
        "IN_DELIVERY" -> {
            if (eta != null) lines += "Llegada estimada: ${formatOrderClockTime(eta)}"
            else lines += "Llegada estimada no disponible"
            when {
                tracking.position == null -> lines += "Esperando la primera ubicación del repartidor."
                stale -> warning = "Última ubicación hace ${(now - tracking.position.recordedAtEpochMillis) / 60_000} min"
                else -> lines += "Ubicación actualizada hace ${((now - tracking.position.recordedAtEpochMillis) / 1000).coerceAtLeast(0)} s"
            }
            if (tracking.stage == "AT_CUSTOMER") "Tu repartidor llegó" else "$rider lleva tu pedido"
        }
        "COMPLETED" -> if (tracking.deliveryOutcome == "SUCCESS") "Pedido entregado".also { lines += "Seguimiento finalizado." }
            else if (tracking.deliveryOutcome == "UNSUCCESSFUL") "No se pudo completar la entrega".also { lines += "Consulta el detalle del pedido." }
            else "Pedido finalizado".also { lines += "Consulta el detalle del pedido." }
        "REJECTED" -> "El local no pudo aceptar tu pedido".also { lines += "El motivo está en el detalle del pedido." }
        "CANCELLED" -> "Pedido cancelado"
        else -> "Estado en actualización"
    }
    return TrackingSheet(headline, lines, warning, showMap = tracking.status == "IN_DELIVERY", riderStale = stale)
}

/**
 * Reuses the detail payment rules (buyerPaymentText). While the rider still has to collect, the amount comes from the
 * order (never recomputed) and the text stays neutral about the medium (Rider may declare cash, Yape or Plin).
 */
internal fun trackingPaymentText(tracking: BuyerTracking): String? {
    val payment = tracking.payment ?: return null
    if (!tracking.terminal && payment.status == OrderPaymentStatus.PENDING && payment.method == OrderPaymentMethod.CASH_ON_DELIVERY)
        return "Pago contra entrega: " + formatCartPrice(payment.totalMinor)
    return buyerPaymentText(tracking.status, payment.status, payment.source, payment.inReview, tracking.deliveryOutcome, payment.incomplete)
}

private val previewNow = 1_800_000_000_000
private fun previewTracking(status: String, stage: String, assigned: Boolean = true, position: Boolean = true,
    outcome: String? = null, paid: Boolean = false) = BuyerTracking("a".repeat(64), status, stage, assigned,
    if (assigned) "Carlos M." else null, outcome,
    if (position && status == "IN_DELIVERY") BuyerTrackingPosition(-12.1, -77.03, 15.0, previewNow - 12_000, previewNow - 11_000) else null,
    if (position && status == "IN_DELIVERY") previewNow + 600_000 else null, previewNow,
    BuyerMapPoint(-12.09, -77.05), BuyerMapPoint(-12.11, -77.02),
    BuyerTrackingPayment(OrderPaymentMethod.CASH_ON_DELIVERY, if (paid) OrderPaymentStatus.PAID else OrderPaymentStatus.PENDING, 4680,
        if (paid) BuyerPaymentSource.RIDER else null, false, false, null))

@Preview(showBackground = true, name = "HU23 · En camino")
@Composable private fun TrackingActivePreview() = ChaskiTheme {
    BuyerTrackingContent(BuyerTrackingUiState(false, previewTracking("IN_DELIVERY", "ON_THE_WAY")), {}, {}, {}, mapEnabled = false)
}
@Preview(showBackground = true, name = "HU23 · Antes del recojo")
@Composable private fun TrackingBeforePickupPreview() = ChaskiTheme {
    BuyerTrackingContent(BuyerTrackingUiState(false, previewTracking("READY_FOR_PICKUP", "ACCEPTED")), {}, {}, {}, mapEnabled = false)
}
@Preview(showBackground = true, name = "HU23 · Entregado")
@Composable private fun TrackingDeliveredPreview() = ChaskiTheme {
    BuyerTrackingContent(BuyerTrackingUiState(false, previewTracking("COMPLETED", "COMPLETED", outcome = "SUCCESS", paid = true)), {}, {}, {},
        mapEnabled = false)
}
@Preview(showBackground = true, name = "HU23 · No disponible")
@Composable private fun TrackingUnavailablePreview() = ChaskiTheme {
    BuyerTrackingContent(BuyerTrackingUiState(false, message = "El seguimiento no está disponible para esta cuenta."), {}, {}, {})
}
