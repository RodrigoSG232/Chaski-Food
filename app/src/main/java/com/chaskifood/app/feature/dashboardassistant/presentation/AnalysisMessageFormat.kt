package com.chaskifood.app.feature.dashboardassistant.presentation

import java.text.Normalizer
import java.util.Locale

internal enum class AnalysisSectionKind { SUMMARY, PRODUCTS, OPERATIONS, ADVICE, HIGHLIGHTS }
internal data class AnalysisParagraph(val text: String, val bullet: Boolean)
internal data class AnalysisSection(val kind: AnalysisSectionKind?, val title: String?, val paragraphs: List<AnalysisParagraph>)

private val sectionTitles = mapOf(
    "resumen de tu negocio" to AnalysisSectionKind.SUMMARY,
    "resumen" to AnalysisSectionKind.SUMMARY,
    "productos destacados" to AnalysisSectionKind.PRODUCTS,
    "como va la operacion" to AnalysisSectionKind.OPERATIONS,
    "operacion" to AnalysisSectionKind.OPERATIONS,
    "que puedes revisar" to AnalysisSectionKind.ADVICE,
    "sugerencias" to AnalysisSectionKind.ADVICE,
    "lo mas importante" to AnalysisSectionKind.HIGHLIGHTS,
)
private val bulletPrefix = Regex("^(?:[•*\\-]|\\d+[.)])\\s+")

/** Recognizes presentation headings only. It never derives or changes a business metric. */
internal fun analysisSections(text: String): List<AnalysisSection> {
    val sections = mutableListOf<AnalysisSection>()
    var kind: AnalysisSectionKind? = null
    var title: String? = null
    val paragraphs = mutableListOf<AnalysisParagraph>()
    var current = StringBuilder()
    var bullet = false
    fun paragraph() {
        if (current.isNotEmpty()) paragraphs += AnalysisParagraph(current.toString(), bullet)
        current = StringBuilder()
        bullet = false
    }
    fun section() {
        paragraph()
        if (paragraphs.isNotEmpty()) sections += AnalysisSection(kind, title, paragraphs.toList())
        paragraphs.clear()
    }
    for (raw in text.lines()) {
        val line = raw.trim()
        if (line.isBlank()) { paragraph(); continue }
        val prefix = bulletPrefix.find(line)
        val heading = line.trimStart { !it.isLetterOrDigit() }.trimEnd(':', '*', ' ')
        val normalized = Normalizer.normalize(heading, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT)
        val nextKind = if (prefix == null) sectionTitles[normalized] else null
        if (nextKind != null) {
            section(); kind = nextKind; title = heading
        } else if (prefix != null) {
            paragraph(); bullet = true; current.append(line.removeRange(prefix.range))
        } else {
            if (current.isNotEmpty()) current.append(' ')
            current.append(line)
        }
    }
    section()
    return sections.ifEmpty {
        if (text.isBlank()) emptyList() else listOf(AnalysisSection(null, null, listOf(AnalysisParagraph(text.trim(), false))))
    }
}

private val figures = Regex(
    "(?<![\\p{L}\\p{N}_])(?:S/\\s*\\d+(?:[.,]\\d+)*|\\d{2}/\\d{2}/\\d{4}|" +
        "\\d+(?:[.,]\\d+)*(?:\\s*(?:%|min(?:utos?)?|segundos?|s|unidades?|pedidos?|días?))?)(?![\\p{L}\\p{N}_])",
    RegexOption.IGNORE_CASE,
)
internal fun analysisFigureRanges(text: String): List<IntRange> = figures.findAll(text).map { it.range }.toList()
