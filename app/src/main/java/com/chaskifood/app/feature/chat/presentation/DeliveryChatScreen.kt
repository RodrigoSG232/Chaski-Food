package com.chaskifood.app.feature.chat.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.chaskifood.app.feature.chat.domain.ChatMessage
import com.chaskifood.app.feature.chat.domain.MAX_CHAT_MESSAGE
import com.chaskifood.app.ui.components.ChaskiAppBar
import com.chaskifood.app.ui.components.ChaskiButton
import com.chaskifood.app.ui.components.ChaskiButtonVariant
import com.chaskifood.app.ui.theme.ChaskiBackground
import com.chaskifood.app.ui.theme.ChaskiDimens

@Composable
fun DeliveryChatScreen(onBack: () -> Unit, viewModel: DeliveryChatViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(viewModel) { viewModel.refresh(); onPauseOrDispose { } }
    val screen = state.screen
    Column(Modifier.fillMaxSize().background(ChaskiBackground)) {
        ChaskiAppBar(title = (screen as? ChatScreenState.Open)?.riderName ?: "Conversación", onBackClick = onBack)
        when (screen) {
            ChatScreenState.Loading -> Info("Abriendo conversación…")
            ChatScreenState.Unavailable -> Info("La comunicación con el repartidor estará disponible próximamente. Mientras tanto, puedes seguir tu pedido en el mapa.")
            ChatScreenState.NotStarted -> Column(Modifier.padding(ChaskiDimens.ScreenPadding)) {
                Info("Todavía no hay un repartidor asignado. Cuando uno acepte tu pedido, podrás escribirle aquí.")
                ChaskiButton("Actualizar", onClick = viewModel::refresh, variant = ChaskiButtonVariant.Outlined)
            }
            is ChatScreenState.Closed -> Column(Modifier.padding(ChaskiDimens.ScreenPadding)) {
                Info(closedChatMessage(screen.reason))
                if (screen.reason == "RIDER_RELEASED") ChaskiButton("Actualizar", onClick = viewModel::refresh, variant = ChaskiButtonVariant.Outlined)
            }
            ChatScreenState.AccessLost -> Column(Modifier.padding(ChaskiDimens.ScreenPadding)) {
                Info("Ya no tienes acceso a esta conversación. Si se asignó otro repartidor, podrás escribirle en una conversación nueva.")
                ChaskiButton("Actualizar", onClick = viewModel::refresh, variant = ChaskiButtonVariant.Outlined)
            }
            is ChatScreenState.Error -> Column(Modifier.padding(ChaskiDimens.ScreenPadding)) {
                Info(screen.message); ChaskiButton("Reintentar", onClick = viewModel::refresh)
            }
            is ChatScreenState.Open -> {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(ChaskiDimens.ScreenPadding),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (screen.hasOlder) item("older") { TextButton(onClick = viewModel::loadOlder) { Text("Ver mensajes anteriores") } }
                    items(screen.messages, key = { it.messageId }) { Bubble(it.text, it.fromBuyer, if (it.fromBuyer) "Enviado" else null) }
                    items(state.outgoing, key = { it.clientMessageId }) { out ->
                        Column(horizontalAlignment = Alignment.End, modifier = Modifier.fillMaxWidth()) {
                            Bubble(out.text, true, when (out.state) {
                                SendState.SENDING -> "Enviando…"
                                SendState.UNCERTAIN -> "No pudimos confirmar el envío. Puede haber llegado."
                                SendState.REJECTED -> "No enviado: la conversación ya no lo admite."
                                SendState.OFFLINE -> "Sin conexión: no se envió."
                            })
                            if (out.state == SendState.UNCERTAIN || out.state == SendState.OFFLINE)
                                Row { TextButton(onClick = { viewModel.retry(out.clientMessageId) }) { Text("Reintentar") }
                                    TextButton(onClick = { viewModel.discard(out.clientMessageId) }) { Text("Quitar") } }
                        }
                    }
                }
                if (!state.online) Info("Sin conexión. Los mensajes no se envían solos más tarde: reintenta cuando vuelva la red.")
                if (state.limitReached) Info("Esta conversación alcanzó el máximo de mensajes. Si necesitas ayuda, reporta un problema del pedido.")
                Row(Modifier.fillMaxWidth().padding(ChaskiDimens.ScreenPadding), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(state.draft, viewModel::edit, Modifier.weight(1f), enabled = !state.limitReached,
                        label = { Text("Mensaje (máx. $MAX_CHAT_MESSAGE)") })
                    TextButton(onClick = viewModel::send, enabled = !state.limitReached && state.draft.isNotBlank()) { Text("Enviar") }
                }
            }
        }
    }
}

@Composable
private fun Bubble(text: String, mine: Boolean, meta: String?) {
    Box(Modifier.fillMaxWidth(), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        Column(Modifier.widthIn(max = 280.dp).background(if (mine) Color(0xFFC62828) else Color(0xFFF2F2F2), RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(text, color = if (mine) Color.White else Color(0xFF212121))
            meta?.let { Text(it, color = if (mine) Color(0xFFFFE0E0) else Color(0xFF757575)) }
        }
    }
}

@Composable
private fun Info(text: String) {
    Text(text, Modifier.fillMaxWidth().padding(ChaskiDimens.ScreenPadding).background(Color(0xFFF2F2F2), RoundedCornerShape(8.dp))
        .padding(12.dp).semantics { liveRegion = LiveRegionMode.Polite }, color = Color(0xFF424242))
}

/**
 * Texto para una conversación cerrada según el motivo que decide el backend (D-B7). FEATURE_DISABLED: el chat se
 * desactivó y se cerró por mantenimiento; no depende del reparto, así que no se ofrece "Actualizar".
 */
internal fun closedChatMessage(reason: String?): String = when (reason) {
    "RIDER_RELEASED" -> "El repartidor anterior ya no participa. Cuando otro repartidor acepte tu pedido, podrás escribirle en una conversación nueva."
    "FEATURE_DISABLED" -> "La conversación con el repartidor se desactivó temporalmente. Puedes seguir el estado de tu pedido en el seguimiento."
    else -> "La entrega terminó. Esta conversación ya no admite mensajes."
}
