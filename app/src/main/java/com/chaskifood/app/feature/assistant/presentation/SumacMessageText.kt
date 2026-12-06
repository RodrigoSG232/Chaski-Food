package com.chaskifood.app.feature.assistant.presentation

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun SumacMessageText(text: String, names: List<String>, modifier: Modifier = Modifier) {
    val blocks = remember(text) { sumacTextBlocks(text) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Icons.Filled.SmartToy, contentDescription = null, modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.primary)
            Text("Sumac", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary)
        }
        blocks.forEach { block ->
            val content = remember(block.text, names) { sumacEmphasis(block.text, names) }
            if (block.kind == SumacTextKind.HEADING) {
                Text(content.text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
                    modifier = Modifier.fillMaxWidth().semantics { heading() })
            } else {
                val emphasized = remember(content) {
                    buildAnnotatedString {
                        append(content.text)
                        content.ranges.forEach { range -> addStyle(SpanStyle(fontWeight = FontWeight.Bold), range.first, range.last + 1) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (block.kind == SumacTextKind.BULLET) Text(block.marker, color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodyLarge)
                    Text(emphasized, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}
