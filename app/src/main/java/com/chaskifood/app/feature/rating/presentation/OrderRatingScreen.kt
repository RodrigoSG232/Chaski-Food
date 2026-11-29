package com.chaskifood.app.feature.rating.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.chaskifood.app.feature.rating.domain.DeliveryOutcome
import com.chaskifood.app.feature.rating.domain.MAX_RATING_COMMENT
import com.chaskifood.app.feature.rating.domain.PendingRatingState
import com.chaskifood.app.feature.rating.domain.RatingDraft
import com.chaskifood.app.feature.rating.domain.SubmittedRating
import com.chaskifood.app.ui.components.ChaskiAppBar
import com.chaskifood.app.ui.components.ChaskiButton
import com.chaskifood.app.ui.components.ChaskiButtonVariant
import com.chaskifood.app.ui.theme.ChaskiBackground
import com.chaskifood.app.ui.theme.ChaskiDimens
import java.text.DateFormat
import java.util.Date

@Composable
fun OrderRatingScreen(onBack: () -> Unit, viewModel: OrderRatingViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    OrderRatingContent(state, onBack, viewModel::edit, viewModel::review, viewModel::submit, viewModel::load,
        { viewModel.retryPending() }, { viewModel.discardPending() })
}

@Composable
internal fun OrderRatingContent(state: RatingUiState, onBack: () -> Unit, onEdit: (RatingDraft) -> Unit,
    onReview: (Boolean) -> Unit, onSubmit: () -> Unit, onReload: () -> Unit, onRetryPending: () -> Unit, onDiscard: () -> Unit) {
    Column(Modifier.fillMaxSize().background(ChaskiBackground)) {
        ChaskiAppBar(title = if (state is RatingUiState.Registered) "Valoración" else "Valorar pedido", onBackClick = onBack)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(ChaskiDimens.ScreenPadding),
            verticalArrangement = Arrangement.spacedBy(ChaskiDimens.SpacingMd)) {
            when (state) {
                RatingUiState.Loading -> CircularProgressIndicator()
                is RatingUiState.Form -> if (state.confirming) Confirmation(state, onSubmit, onReview) else RatingForm(state, onEdit, onReview)
                is RatingUiState.Pending -> {
                    Notice(pendingMessage(state.pending, state.online), warning = state.pending.state != PendingRatingState.PENDING)
                    if (state.pending.state == PendingRatingState.FAILED) ChaskiButton("Reintentar envío", onClick = onRetryPending)
                    Text("Descartar solo borra la copia de este teléfono: si el envío ya llegó al servidor, la valoración quedará registrada.",
                        style = MaterialTheme.typography.bodySmall)
                    ChaskiButton(if (state.pending.state == PendingRatingState.PENDING) "Descartar valoración" else "Entendido",
                        onClick = onDiscard, variant = ChaskiButtonVariant.Outlined)
                }
                is RatingUiState.Registered -> {
                    Notice(if (state.elsewhere) "Este pedido ya tiene una valoración registrada." else "Valoración registrada. ¡Gracias!", warning = false)
                    RegisteredRating(state.rating)
                }
                RatingUiState.WindowClosed -> Notice("El plazo para valorar este pedido terminó (7 días después de la entrega).", warning = false)
                RatingUiState.NotRateable -> Notice("Solo puedes valorar pedidos entregados o finalizados.", warning = false)
                is RatingUiState.Unavailable -> { Notice(state.message, warning = true); ChaskiButton("Reintentar", onClick = onReload) }
            }
        }
    }
}

@Composable
private fun RatingForm(state: RatingUiState.Form, onEdit: (RatingDraft) -> Unit, onReview: (Boolean) -> Unit) {
    val d = state.draft
    if (state.outcome == DeliveryOutcome.UNSUCCESSFUL)
        Notice("La entrega no se completó. Puedes valorar el establecimiento; la valoración del reparto es opcional.", warning = true)
    Text("¿Cómo fue tu experiencia?", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    Stars("Establecimiento", d.storeScore) { onEdit(d.copy(storeScore = it)) }
    Stars(if (state.outcome == DeliveryOutcome.SUCCESS) "Servicio de entrega" else "Servicio de entrega (opcional)", d.deliveryScore ?: 0) {
        onEdit(d.copy(deliveryScore = it))
    }
    OutlinedTextField(value = d.comment.orEmpty(), onValueChange = { if (it.length <= MAX_RATING_COMMENT) onEdit(d.copy(comment = it)) },
        label = { Text("Comentario opcional (máx. $MAX_RATING_COMMENT)") }, modifier = Modifier.fillMaxWidth(), minLines = 3)
    Text("Puedes valorar hasta el ${DateFormat.getDateInstance(DateFormat.LONG).format(Date(state.deadlineEpochMillis))}. " +
        "Una sola valoración por pedido; no podrás editarla.", style = MaterialTheme.typography.bodySmall)
    state.message?.let { Notice(it, warning = true) }
    ChaskiButton("Revisar y enviar", onClick = { onReview(true) }, enabled = state.canReview)
}

@Composable
private fun Confirmation(state: RatingUiState.Form, onSubmit: () -> Unit, onReview: (Boolean) -> Unit) {
    val d = state.draft
    Text("Confirma tu valoración", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    Text("Establecimiento: ${d.storeScore} de 5")
    Text("Servicio de entrega: " + (d.deliveryScore?.let { "$it de 5" } ?: "sin puntuar"))
    d.comment?.trim()?.takeIf { it.isNotEmpty() }?.let { Text("Comentario: «$it»") }
    Notice("Después de enviarla no podrás modificarla.", warning = false)
    ChaskiButton(if (state.submitting) "Enviando…" else "Enviar valoración", onClick = onSubmit, enabled = !state.submitting)
    ChaskiButton("Volver a editar", onClick = { onReview(false) }, enabled = !state.submitting, variant = ChaskiButtonVariant.Outlined)
}

@Composable
private fun RegisteredRating(rating: SubmittedRating) {
    Stars("Establecimiento", rating.storeScore, null)
    rating.deliveryScore?.let { Stars("Servicio de entrega", it, null) }
    if (rating.deliveryOutcome == DeliveryOutcome.UNSUCCESSFUL) Text("Entrega no exitosa", style = MaterialTheme.typography.bodySmall)
    rating.comment?.let { Text("«$it»") }
    Text("No admite edición.", style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun Stars(label: String, value: Int, onChange: ((Int) -> Unit)?) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            (1..5).forEach { i ->
                // Accesibilidad: área táctil de 48 dp y rol de opción seleccionable (la valoración no se puede editar).
                Box(contentAlignment = androidx.compose.ui.Alignment.Center, modifier = Modifier.size(48.dp)
                    .semantics { contentDescription = "$label: $i de 5" }
                    .let { m -> if (onChange != null) m.selectable(selected = i == value,
                        role = androidx.compose.ui.semantics.Role.RadioButton) { onChange(i) } else m }) {
                    Icon(if (i <= value) Icons.Filled.Star else Icons.Filled.StarBorder, contentDescription = null,
                        tint = Color(0xFFF5A623), modifier = Modifier.size(36.dp))
                }
            }
        }
    }
}

@Composable
private fun Notice(text: String, warning: Boolean) {
    Text(text, modifier = Modifier.fillMaxWidth().background(if (warning) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(8.dp))
        .padding(12.dp), color = if (warning) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer)
}
