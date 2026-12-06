package com.chaskifood.app.feature.dashboardassistant.presentation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.chaskifood.app.ui.components.ChaskiAppBar
import com.chaskifood.app.ui.theme.ChaskiBackground

@Composable
internal fun DashboardAssistantScreen(onBack: () -> Unit, viewModel: DashboardAssistantViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val list = rememberLazyListState()
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.messages.size, state.sending) {
        val last = state.messages.lastIndex + if (state.sending) 1 else 0
        if (last >= 0) list.animateScrollToItem(last)
    }
    Scaffold(modifier = Modifier.imePadding(), containerColor = ChaskiBackground, topBar = {
        ChaskiAppBar(title = "Asistente comercial", onBackClick = onBack, actions = {
            if (state.messages.isNotEmpty()) TextButton(onClick = { confirmClear = true }, enabled = !state.sending) { Text("Nueva") }
        })
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${state.days} días · ${if (state.oneStore) "Local seleccionado" else "Locales autorizados"}",
                        style = MaterialTheme.typography.titleSmall)
                    Text("La IA interpreta los indicadores. Las cifras del dashboard siguen siendo la referencia.",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (state.messages.isEmpty()) item(key = "welcome") {
                    OutlinedCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(Icons.Filled.Insights, contentDescription = null, tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(32.dp))
                            Text("Entiende cómo va tu negocio", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text("Puedo explicar tus ventas, los productos destacados y el desempeño operativo del periodo seleccionado.")
                            Text("Si no hay suficientes datos para una conclusión, te lo indicaré.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                items(state.messages, key = { it.id }) { message ->
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (message.fromUser) Alignment.End else Alignment.Start) {
                        Surface(shape = RoundedCornerShape(16.dp), color = if (message.fromUser) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceContainer) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (!message.fromUser) Text("Análisis comercial", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                Text(message.text)
                            }
                        }
                    }
                }
                if (state.sending) item(key = "sending") {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("Analizando tus indicadores…", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            state.error?.let { message ->
                Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Text(message)
                        if (state.canRetry) TextButton(onClick = viewModel::retry, enabled = !state.sending) { Text("Reintentar") }
                    }
                }
            }
            val canSend = state.authorized && !state.sending
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val suggestions = listOf(
                    "Resumen" to "Resume mis indicadores del periodo seleccionado y señala qué debería revisar.",
                    "Productos" to "¿Qué productos destacan por unidades y por ventas en este periodo?",
                    "Operación" to "¿Qué muestran los indicadores sobre aceptación y preparación de pedidos?",
                )
                items(suggestions, key = { it.first }) { suggestion ->
                    SuggestionChip(onClick = { viewModel.send(suggestion.second) }, enabled = canSend, label = { Text(suggestion.first) })
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(value = state.input, onValueChange = viewModel::input, modifier = Modifier.weight(1f),
                    enabled = canSend, maxLines = 3, label = { Text("Pregunta por tus indicadores") })
                IconButton(onClick = { viewModel.send() }, enabled = canSend && state.input.isNotBlank()) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Enviar consulta")
                }
            }
        }
    }
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false },
        title = { Text("¿Iniciar otra conversación?") }, text = { Text("Se limpiarán los mensajes de esta conversación.") },
        confirmButton = { TextButton(onClick = { confirmClear = false; viewModel.newConversation() }) { Text("Nueva conversación") } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Continuar aquí") } })
}
