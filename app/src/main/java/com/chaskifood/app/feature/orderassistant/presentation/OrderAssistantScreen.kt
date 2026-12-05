package com.chaskifood.app.feature.orderassistant.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.chaskifood.app.feature.orderassistant.domain.OrderAssistantMessage
import com.chaskifood.app.ui.components.ChaskiAppBar
import com.chaskifood.app.ui.theme.ChaskiBackground

@Composable
internal fun OrderAssistantScreen(
    onBack: () -> Unit,
    viewModel: OrderAssistantViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val list = rememberLazyListState()
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.messages.size, state.sending) {
        val last = state.messages.lastIndex + if (state.sending) 1 else 0
        if (last >= 0) list.animateScrollToItem(last)
    }
    Scaffold(
        modifier = Modifier.imePadding(),
        containerColor = ChaskiBackground,
        topBar = {
            ChaskiAppBar(
                title = "Asistente del pedido",
                onBackClick = onBack,
                actions = {
                    if (state.messages.isNotEmpty()) {
                        TextButton(
                            onClick = { confirmClear = true },
                            enabled = !state.sending && !state.loadingHistory && !state.clearingHistory,
                        ) { Text("Borrar") }
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            OrderAssistantNotice(state.orderStatus, state.orderId)
            LazyColumn(
                state = list,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (state.loadingHistory) item("loading-history") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Recuperando conversación…")
                    }
                } else if (state.messages.isEmpty()) item("welcome") {
                    AssistantBubble(OrderAssistantMessage(
                        id = "welcome",
                        text = "Puedo explicarte el estado, el tiempo estimado y la asignación del repartidor de este pedido.",
                        fromUser = false,
                    ))
                }
                items(state.messages, key = { it.id }) { AssistantBubble(it) }
                if (state.sending) item("sending") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Consultando el pedido…")
                    }
                }
            }
            state.error?.let { error ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(error)
                        if (state.canRetry) TextButton(onClick = viewModel::retry, enabled = !state.sending) {
                            Text("Reintentar")
                        }
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = state.input,
                    onValueChange = viewModel::input,
                    label = { Text("Pregunta sobre tu pedido") },
                    supportingText = { Text("Máximo 1000 caracteres") },
                    modifier = Modifier.weight(1f),
                    maxLines = 3,
                    enabled = !state.sending && !state.loadingHistory && !state.clearingHistory &&
                        state.orderId.isNotBlank(),
                )
                IconButton(
                    onClick = { viewModel.send() },
                    enabled = state.input.isNotBlank() && !state.sending && !state.loadingHistory &&
                        !state.clearingHistory && state.orderId.isNotBlank(),
                ) { Icon(Icons.AutoMirrored.Filled.Send, "Enviar consulta") }
            }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("¿Borrar conversación?") },
            text = { Text("Se eliminarán las preguntas y respuestas guardadas para este pedido.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    viewModel.clearHistory()
                }) { Text("Borrar") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("Cancelar") }
            },
        )
    }
}

@Composable
private fun OrderAssistantNotice(status: String?, orderId: String) {
    OutlinedCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Consulta informativa", fontWeight = FontWeight.SemiBold)
            Text(
                "El asistente no cancela, paga ni modifica pedidos. Los datos oficiales son los que aparecen en el detalle.",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "La conversación se conserva hasta 30 días y puedes borrarla cuando quieras.",
                style = MaterialTheme.typography.bodySmall,
            )
            if (status != null) Text("Estado consultado: $status", style = MaterialTheme.typography.labelMedium)
            if (orderId.isNotBlank()) Text("Pedido #${orderId.take(8)}", style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun AssistantBubble(message: OrderAssistantMessage) {
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = if (message.fromUser) Alignment.End else Alignment.Start,
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = if (message.fromUser) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(Modifier.padding(12.dp)) {
                if (!message.fromUser) Text("Asistente del pedido", style = MaterialTheme.typography.labelSmall)
                Text(message.text)
            }
        }
    }
}
