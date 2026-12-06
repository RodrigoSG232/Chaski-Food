package com.chaskifood.app.feature.dashboardassistant.presentation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material3.*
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
internal fun DashboardAnalysisMessage(text: String) {
    val sections = remember(text) { analysisSections(text) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        sections.forEach { section ->
            val advice = section.kind == AnalysisSectionKind.ADVICE
            Surface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp),
                color = if (advice) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                border = if (advice) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (section.title != null) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Surface(shape = CircleShape, color = if (advice) MaterialTheme.colorScheme.surface
                                else MaterialTheme.colorScheme.primaryContainer) {
                                Icon(when (section.kind) {
                                    AnalysisSectionKind.PRODUCTS -> Icons.Filled.Restaurant
                                    AnalysisSectionKind.OPERATIONS -> Icons.Filled.AccessTime
                                    AnalysisSectionKind.ADVICE -> Icons.Filled.Lightbulb
                                    else -> Icons.Filled.Insights
                                }, contentDescription = null, tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(8.dp).size(20.dp))
                            }
                            Text(section.title, style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).semantics { heading() })
                        }
                    } else Text("Análisis comercial", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                    section.paragraphs.forEach { paragraph ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (paragraph.bullet) Text("•", color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.bodyLarge)
                            AnalysisParagraphText(paragraph.text, Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AnalysisParagraphText(text: String, modifier: Modifier) {
    val emphasized = remember(text) {
        buildAnnotatedString {
            append(text)
            analysisFigureRanges(text).forEach { range ->
                addStyle(SpanStyle(fontWeight = FontWeight.Bold), range.first, range.last + 1)
            }
            // Short labels such as "Más vendido:" stay distinct from the explanation that follows.
            val colon = text.indexOf(':')
            if (colon in 1..55) addStyle(SpanStyle(fontWeight = FontWeight.SemiBold), 0, colon + 1)
        }
    }
    Text(emphasized, modifier = modifier, style = MaterialTheme.typography.bodyMedium)
}
