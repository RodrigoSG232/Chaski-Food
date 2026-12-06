package com.chaskifood.app.feature.assistant.presentation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Search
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
    onStore: (String) -> Unit, onSelectAddress: () -> Unit,
    canBrowseProducts: Boolean = true,
    viewModel: AssistantViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val canSend = !state.sending && !state.loadingAddress && state.selectedAddress != null
    val suggestions = remember(state.messages) { assistantSuggestions(state.messages) }
    val suggestionList = rememberLazyListState()
    val list = rememberLazyListState()
    LaunchedEffect(suggestions) { suggestionList.scrollToItem(0) }
    LaunchedEffect(state.messages.size, state.sending) {
        if (state.messages.isNotEmpty()) list.animateScrollToItem(state.messages.lastIndex)
        else list.scrollToItem(0)
    }
    Scaffold(modifier = Modifier.imePadding(), topBar = {
        TopAppBar(title = { Text("Sumac") }, navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver") }
        }, actions = {
            TooltipBox(positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
                tooltip = { PlainTooltip { Text("Nueva conversación") } }, state = rememberTooltipState()) {
                IconButton(onClick = viewModel::newConversation,
                    enabled = state.messages.isNotEmpty() || state.input.isNotEmpty() || state.error != null || state.sending) {
                    Icon(Icons.Filled.AddComment, contentDescription = "Nueva conversación")
                }
            }
            if (canBrowseProducts) IconButton(onClick = onSearch) {
                Icon(Icons.Filled.Search, contentDescription = "Buscar")
            }
        })
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            if (state.loadingAddress || state.selectedAddress == null) {
                OutlinedCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        if (state.loadingAddress) Text("Buscando locales para ti…", style = MaterialTheme.typography.bodySmall)
                        else {
                            Text(state.addressError ?: "Selecciona una dirección guardada para encontrar locales con cobertura.",
                                style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = onSelectAddress) { Text("Seleccionar dirección") }
                        }
                    }
                }
            }
            Text("Las sugerencias consideran horarios y cobertura de reparto. Confirma disponibilidad y precio final al comprar.",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp))
            LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (state.messages.isEmpty()) item(key = "welcome") { AssistantWelcome() }
                items(state.messages, key = { it.id }) { message ->
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (message.fromUser) Alignment.End else Alignment.Start) {
                        Surface(shape = RoundedCornerShape(16.dp), color = if (message.fromUser)
                            MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer) {
                            if (message.fromUser) Text(message.text, Modifier.padding(12.dp))
                            else SumacMessageText(message.text,
                                names = message.offers.map { it.productName } + message.offers.map { it.storeName } + message.stores.map { it.name },
                                modifier = Modifier.padding(16.dp))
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
                        message.stores.forEach { store ->
                            OutlinedCard(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(store.name, fontWeight = FontWeight.SemiBold)
                                    Text("Abierto · con cobertura para tu dirección", style = MaterialTheme.typography.bodySmall)
                                    Text(String.format(Locale.forLanguageTag("es-PE"), "Aprox. %.1f km en línea recta", store.distanceKm),
                                        style = MaterialTheme.typography.bodySmall)
                                    if (canBrowseProducts) TextButton(onClick = { onStore(store.storeId) }) { Text("Ver catálogo") }
                                }
                            }
                        }
                        if (message.stores.isNotEmpty() && canBrowseProducts) {
                            TextButton(onClick = onSearch) { Text("Ver más locales en Buscar") }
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
            LazyRow(state = suggestionList, contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(suggestions, key = { it.label }) { suggestion ->
                    SuggestionChip(onClick = { viewModel.send(suggestion.message) }, label = { Text(suggestion.label) }, enabled = canSend)
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(state.input, viewModel::input, label = { Text("¿Qué se te antoja?") },
                    modifier = Modifier.weight(1f), maxLines = 3, enabled = canSend)
                IconButton(onClick = { viewModel.send() }, enabled = state.input.isNotBlank() && canSend) {
                    Icon(Icons.AutoMirrored.Filled.Send, "Enviar")
                }
            }
        }
    }
}

@Composable
private fun AssistantWelcome() {
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                    Icon(Icons.Filled.SmartToy, contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.padding(12.dp).size(24.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text("¡Hola! Soy Sumac", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("Tu asistente para elegir qué comer", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text("Puedo recomendarte platos según tu presupuesto y encontrar locales abiertos con cobertura para tu dirección.",
                style = MaterialTheme.typography.bodyMedium)
            Text("Cuéntame qué se te antoja o toca una pregunta rápida para empezar.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
