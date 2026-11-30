package com.chaskifood.app.feature.search.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.chaskifood.app.feature.search.domain.OfferCategory
import com.chaskifood.app.feature.search.domain.OfferFilters
import com.chaskifood.app.feature.search.domain.OfferSort
import com.chaskifood.app.feature.search.domain.PriceInput
import com.chaskifood.app.feature.search.domain.parsePriceInput
import com.chaskifood.app.ui.components.ChaskiAppBar
import com.chaskifood.app.ui.components.ChaskiButton
import com.chaskifood.app.ui.components.ChaskiButtonVariant
import com.chaskifood.app.ui.components.ChaskiTextField
import com.chaskifood.app.ui.theme.ChaskiBackground
import com.chaskifood.app.ui.theme.ChaskiDimens
import com.chaskifood.app.ui.theme.ChaskiTheme
import java.math.BigDecimal

internal val OfferSort.label: String get() = when (this) {
    OfferSort.DEFAULT -> "Predeterminado"
    OfferSort.PRICE_ASC -> "Menor precio"
    OfferSort.PRICE_DESC -> "Mayor precio"
    OfferSort.NEAREST_STORE -> "Local más cercano"
    OfferSort.FASTEST_PREPARATION -> "Menor tiempo de preparación"
}

internal fun centsText(cents: Long?): String = cents?.let { BigDecimal.valueOf(it, 2).toPlainString() }.orEmpty()

/** Draft being edited; parsed with the same domain rules the ViewModel applies. */
internal data class FilterDraft(val categoryId: String?, val min: String, val max: String, val sort: OfferSort) {
    private val minInput get() = parsePriceInput(min)
    private val maxInput get() = parsePriceInput(max)
    val minError: String? get() = if (minInput is PriceInput.Invalid) "Ingresa un monto válido (hasta 2 decimales)." else null
    val maxError: String? get() = when {
        maxInput is PriceInput.Invalid -> "Ingresa un monto válido (hasta 2 decimales)."
        filters?.isRangeValid == false -> "Debe ser mayor o igual al mínimo."
        else -> null
    }
    /** null when a field is not a valid amount: the draft cannot be applied. */
    val filters: OfferFilters? get() {
        val a = minInput; val b = maxInput
        if (a is PriceInput.Invalid || b is PriceInput.Invalid) return null
        return OfferFilters((a as? PriceInput.Valid)?.cents, (b as? PriceInput.Valid)?.cents, sort)
    }
    val applicable: Boolean get() = filters?.isRangeValid == true
}

/**
 * HU13 (C2, Pencil prvhb/Oisxg): real filters over the loaded offer. Shown as a full-screen dialog of the search screen
 * so it shares OfferSearchViewModel; the draft survives rotation and only "Ver N resultados" applies it.
 */
@Composable
internal fun OfferFilterDialog(
    categories: List<OfferCategory>,
    appliedCategoryId: String?,
    applied: OfferFilters,
    previewCount: (String?, OfferFilters) -> Int,
    onApply: (String?, OfferFilters) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        var categoryId by rememberSaveable { mutableStateOf(appliedCategoryId) }
        var min by rememberSaveable { mutableStateOf(centsText(applied.minPriceCents)) }
        var max by rememberSaveable { mutableStateOf(centsText(applied.maxPriceCents)) }
        var sortName by rememberSaveable { mutableStateOf(applied.sort.name) }
        val draft = FilterDraft(categoryId, min, max, OfferSort.valueOf(sortName))
        OfferFilterContent(
            categories = categories,
            draft = draft,
            resultCount = draft.filters?.takeIf { it.isRangeValid }?.let { previewCount(draft.categoryId, it) },
            onCategory = { categoryId = it },
            onMin = { min = it },
            onMax = { max = it },
            onSort = { sortName = it.name },
            onReset = { categoryId = null; min = ""; max = ""; sortName = OfferSort.DEFAULT.name },
            onApply = { draft.filters?.let { onApply(draft.categoryId, it) } },
            onBack = onDismiss,
        )
    }
}

@Composable
internal fun OfferFilterContent(
    categories: List<OfferCategory>,
    draft: FilterDraft,
    resultCount: Int?,
    onCategory: (String?) -> Unit,
    onMin: (String) -> Unit,
    onMax: (String) -> Unit,
    onSort: (OfferSort) -> Unit,
    onReset: () -> Unit,
    onApply: () -> Unit,
    onBack: () -> Unit,
) {
    Column(Modifier.fillMaxSize().background(ChaskiBackground).systemBarsPadding()) {
        ChaskiAppBar(title = "Filtros", onBackClick = onBack)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = ChaskiDimens.ScreenPadding),
            verticalArrangement = Arrangement.spacedBy(ChaskiDimens.SpacingMd),
        ) {
            if (categories.isNotEmpty()) {
                SectionTitle("Categoría")
                LazyRow(horizontalArrangement = Arrangement.spacedBy(ChaskiDimens.SpacingSm)) {
                    item(key = "all") { FilterChip(selected = draft.categoryId == null, onClick = { onCategory(null) }, label = { Text("Todas") }) }
                    items(categories, key = { it.id }) { category ->
                        FilterChip(selected = draft.categoryId == category.id, onClick = { onCategory(category.id) }, label = { Text(category.name) })
                    }
                }
            }
            SectionTitle("Precio del producto")
            Row(horizontalArrangement = Arrangement.spacedBy(ChaskiDimens.SpacingMd)) {
                val numbers = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                ChaskiTextField(draft.min, onMin, Modifier.weight(1f), label = "Mínimo (S/)", placeholder = "Sin mínimo",
                    isError = draft.minError != null, supportingText = draft.minError, keyboardOptions = numbers)
                ChaskiTextField(draft.max, onMax, Modifier.weight(1f), label = "Máximo (S/)", placeholder = "Sin máximo",
                    isError = draft.maxError != null, supportingText = draft.maxError, keyboardOptions = numbers)
            }
            SectionTitle("Ordenar por")
            Column(Modifier.selectableGroup()) {
                OfferSort.entries.forEach { sort ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = draft.sort == sort, onClick = { onSort(sort) }, role = Role.RadioButton)
                            .padding(vertical = ChaskiDimens.SpacingXs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = draft.sort == sort, onClick = null)
                        Text(sort.label, Modifier.padding(start = ChaskiDimens.SpacingSm))
                    }
                }
            }
            Text("Solo se muestran productos disponibles en los locales que llegan a tu dirección.",
                style = MaterialTheme.typography.bodySmall)
        }
        Row(Modifier.padding(ChaskiDimens.ScreenPadding), horizontalArrangement = Arrangement.spacedBy(ChaskiDimens.SpacingMd)) {
            ChaskiButton("Restablecer", onReset, Modifier.weight(1f), variant = ChaskiButtonVariant.Outlined)
            ChaskiButton(if (resultCount == null) "Ver resultados" else "Ver $resultCount resultados", onApply, Modifier.weight(1f),
                enabled = draft.applicable)
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
}

@Preview(showBackground = true, widthDp = 360, heightDp = 800)
@Composable
private fun OfferFilterContentPreview() {
    ChaskiTheme {
        OfferFilterContent(
            categories = listOf(OfferCategory("burgers", "Hamburguesas", 1), OfferCategory("drinks", "Bebidas", 2)),
            draft = FilterDraft("burgers", "10", "30", OfferSort.PRICE_ASC), resultCount = 12,
            onCategory = {}, onMin = {}, onMax = {}, onSort = {}, onReset = {}, onApply = {}, onBack = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 800)
@Composable
private fun OfferFilterInvalidRangePreview() {
    ChaskiTheme {
        OfferFilterContent(emptyList(), FilterDraft(null, "40", "30", OfferSort.DEFAULT), null, {}, {}, {}, {}, {}, {}, {})
    }
}
