package com.chaskifood.app.feature.assistant.presentation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AssistantScreen(onBack: () -> Unit, onSearch: () -> Unit, onProduct: (String, String) -> Unit,
    canBrowseProducts: Boolean = true,
    viewModel: AssistantViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val list = rememberLazyListState()
    LaunchedEffect(state.messages.size, state.sending) {
        if (state.messages.isNotEmpty()) list.animateScrollToItem(state.messages.lastIndex)
    }
    Scaffold(modifier = Modifier.imePadding(), topBar = {
        TopAppBar(title = { Text("Asistente Chaski") }, navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver") }
        }, actions = { if (canBrowseProducts) TextButton(onClick = onSearch) { Text("Buscar") } })
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            Text("Descubre comida del catálogo de Chaski Food.", style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            Text("Las sugerencias usan una muestra del catálogo. Confirma cobertura, disponibilidad y precio final al comprar.",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp))
            LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(state.messages, key = { it.id }) { message ->
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (message.fromUser) Alignment.End else Alignment.Start) {
                        Surface(shape = RoundedCornerShape(16.dp), color = if (message.fromUser)
                            MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer) {
                            Column(Modifier.padding(12.dp)) {
                                if (!message.fromUser) Text(if (message.fromGemini) "Gemini" else "Catálogo Chaski",
                                    style = MaterialTheme.typography.labelSmall)
                                Text(message.text)
                            }
                        }
                        message.offers.forEach { offer ->
                            OutlinedCard(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(offer.productName, fontWeight = FontWeight.SemiBold)
                                    Text(offer.storeName, style = MaterialTheme.typography.bodySmall)
                                    Text(String.format(Locale.forLanguageTag("es-PE"), "S/ %.2f", offer.priceMinor / 100.0))
                                    if (canBrowseProducts) TextButton(onClick = { onProduct(offer.storeId, offer.productId) }) { Text("Ver producto") }
                                }
                            }
                        }
                    }
                }
                if (state.sending) item { Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text("Buscando sugerencias…")
                } }
            }
            state.error?.let { error ->
                Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Text(error)
                        Row {
                            if (state.canRetry) TextButton(onClick = viewModel::retry, enabled = !state.sending) { Text("Reintentar") }
                            if (canBrowseProducts) TextButton(onClick = onSearch) { Text("Ir a Buscar") }
                        }
                    }
                }
            }
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(listOf("Almuerzo por menos de S/ 25", "¿Qué locales están abiertos?")) { prompt ->
                    SuggestionChip(onClick = { viewModel.send(prompt) }, label = { Text(prompt) }, enabled = !state.sending)
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(state.input, viewModel::input, label = { Text("¿Qué se te antoja?") },
                    modifier = Modifier.weight(1f), maxLines = 3, enabled = !state.sending)
                IconButton(onClick = { viewModel.send() }, enabled = state.input.isNotBlank() && !state.sending) {
                    Icon(Icons.AutoMirrored.Filled.Send, "Enviar")
                }
            }
        }
    }
}
