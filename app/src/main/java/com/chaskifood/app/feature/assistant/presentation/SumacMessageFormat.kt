package com.chaskifood.app.feature.assistant.presentation

import java.text.Normalizer
import java.util.Locale

internal enum class SumacTextKind { HEADING, PARAGRAPH, BULLET }
internal data class SumacTextBlock(val text: String, val kind: SumacTextKind, val marker: String = "•")
internal data class SumacEmphasis(val text: String, val ranges: List<IntRange>)

private val listPrefix = Regex("^(?:[•*\\-]|\\d+[.)])\\s+")
private val strongText = Regex("(\\*\\*|__)(.+?)\\1")
private val headings = setOf("opciones para ti", "por que te las recomiendo", "puedes seguir buscando",
    "recomendaciones", "locales abiertos", "productos sugeridos", "locales recomendados")

/** Formats existing text only; product/store cards and their selections remain independent. */
internal fun sumacTextBlocks(text: String): List<SumacTextBlock> {
    val blocks = mutableListOf<SumacTextBlock>()
    var paragraph = StringBuilder()
    var marker: String? = null
    fun flush() {
        if (paragraph.isNotEmpty()) blocks += SumacTextBlock(paragraph.toString(),
            if (marker == null) SumacTextKind.PARAGRAPH else SumacTextKind.BULLET, marker ?: "•")
        paragraph = StringBuilder(); marker = null
    }
    for (raw in text.lines()) {
        val line = raw.trim()
        if (line.isEmpty()) { flush(); continue }
        val bullet = listPrefix.find(line)
        val plainHeading = line.removePrefix("### ").removePrefix("## ").removePrefix("# ")
            .removeSurrounding("**").removeSurrounding("__").trimEnd(':', ' ')
        val normalized = Normalizer.normalize(plainHeading.trimStart { !it.isLetterOrDigit() }, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT)
        val isHeading = bullet == null && line.length <= 85 && (normalized in headings ||
            Regex("^#{1,3}\\s+.+").matches(line) || strongText.matchEntire(line) != null || line.endsWith(":"))
        when {
            isHeading -> { flush(); blocks += SumacTextBlock(plainHeading, SumacTextKind.HEADING) }
            bullet != null -> {
                flush()
                marker = if (bullet.value.first().isDigit()) bullet.value.trim() else "•"
                paragraph.append(line.removeRange(bullet.range))
            }
            else -> { if (paragraph.isNotEmpty()) paragraph.append(' '); paragraph.append(line) }
        }
    }
    flush()
    return blocks
}

private val values = Regex("(?<![\\p{L}\\p{N}_])(?:S/\\s*\\d+(?:[.,]\\d+)*|" +
    "\\d+(?:[.,]\\d+)*\\s*(?:km|min(?:uto(?:s)?)?|unidad(?:es)?|producto(?:s)?|local(?:es)?))(?![\\p{L}\\p{N}_])",
    RegexOption.IGNORE_CASE)

internal fun sumacEmphasis(raw: String, names: List<String>): SumacEmphasis {
    val output = StringBuilder()
    val ranges = mutableListOf<IntRange>()
    var cursor = 0
    strongText.findAll(raw).forEach { match ->
        output.append(raw.substring(cursor, match.range.first))
        val start = output.length
        output.append(match.groupValues[2])
        ranges += start until output.length
        cursor = match.range.last + 1
    }
    output.append(raw.substring(cursor))
    val text = output.toString()
    ranges += values.findAll(text).map { it.range }.toList()
    names.filter { it.isNotBlank() }.distinct().forEach { name ->
        val pattern = Regex("(?<![\\p{L}\\p{N}])${Regex.escape(name)}(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
        ranges += pattern.findAll(text).map { it.range }.toList()
    }
    return SumacEmphasis(text, ranges.distinct())
}
