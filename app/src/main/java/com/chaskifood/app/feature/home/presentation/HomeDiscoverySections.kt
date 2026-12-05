package com.chaskifood.app.feature.home.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.chaskifood.app.feature.search.domain.OfferCategory
import com.chaskifood.app.feature.search.domain.StoreOfferProduct
import com.chaskifood.app.ui.theme.ChaskiDimens
import com.chaskifood.app.ui.theme.ChaskiPrice
import com.chaskifood.app.ui.theme.ChaskiTextPrimary
import com.chaskifood.app.ui.theme.ChaskiTheme
import java.util.Locale

/** HU12 D: entry to Buscar (same card as the approved Inicio, lakue). */
@Composable
internal fun SearchEntryCard(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(modifier.fillMaxWidth().clickable(onClick = onClick), shape = RoundedCornerShape(12.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Filled.Search, contentDescription = null)
            Column(Modifier.weight(1f)) {
                Text("Buscar locales y productos", fontWeight = FontWeight.Bold, color = ChaskiTextPrimary)
                Text("Explora la oferta disponible", style = MaterialTheme.typography.bodySmall)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
        }
    }
}

@Composable
internal fun HomeSectionTitle(title: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = ChaskiDimens.ScreenPadding)
        .padding(top = ChaskiDimens.SpacingSm, bottom = ChaskiDimens.SpacingXs), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = ChaskiTextPrimary,
            modifier = Modifier.weight(1f).semantics { heading() })
        if (action != null) TextButton(onClick = onAction) { Text(action) }
    }
}

/** Real categories of the loaded offer; a tap opens Buscar with that category applied. */
@Composable
internal fun CategoryRow(categories: List<OfferCategory>, onCategory: (OfferCategory) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = ChaskiDimens.ScreenPadding), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(categories, key = { it.id }) { category ->
            AssistChip(onClick = { onCategory(category) }, label = { Text(category.name, maxLines = 1, overflow = TextOverflow.Ellipsis) })
        }
    }
}

/** Featured offers (store-chosen highlight, never a discount). Key = store + product: same product in two stores is two offers. */
@Composable
internal fun FeaturedRow(products: List<StoreOfferProduct>, onProduct: (StoreOfferProduct) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = ChaskiDimens.ScreenPadding), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(products, key = { "${it.storeId}-${it.id}" }) { product -> FeaturedOfferCard(product) { onProduct(product) } }
    }
}

@Composable
internal fun FeaturedOfferCard(product: StoreOfferProduct, onClick: () -> Unit) {
    Column(Modifier.width(150.dp).clickable(onClick = onClick), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.size(150.dp, 100.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.AddPhotoAlternate, contentDescription = null) // legitimate placeholder when there is no image
            if (!product.imageUrl.isNullOrBlank()) AsyncImage(model = product.imageUrl, contentDescription = "Imagen de ${product.name}",
                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        Text(product.name, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis, color = ChaskiTextPrimary)
        Text(product.storeName, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("S/ %.2f".format(Locale.ROOT, product.price), color = ChaskiPrice, fontWeight = FontWeight.Bold)
    }
}

/**
 * Reusable promotional slot kept for future real promotions and HU29 (not rendered today): the former "40% OFF"
 * banner showed an invented discount, so it was removed from Inicio and its content is now always provided by callers.
 */
@Composable
internal fun PromotionBanner(title: String, message: String, actionLabel: String, onAction: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0xFF212121)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(message, color = Color.White, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(4.dp))
        TextButton(onClick = onAction) { Text(actionLabel, color = Color.White) }
    }
}

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun HomeDiscoveryPreview() {
    ChaskiTheme {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SearchEntryCard({}, Modifier.padding(16.dp))
            HomeSectionTitle("Explora por categoría")
            CategoryRow(listOf(OfferCategory("a", "Hamburguesas", 1), OfferCategory("b", "Bebidas", 2))) {}
            HomeSectionTitle("Destacados cerca de ti", "Ver todos")
            FeaturedRow(listOf(
                StoreOfferProduct("p1", "b", "s1", "Local de ejemplo · Centro", "a", "Hamburguesas", "Hamburguesa clásica", "", 12.0, null, 15, true),
                StoreOfferProduct("p1", "b", "s2", "Local de ejemplo · Norte", "a", "Hamburguesas", "Hamburguesa clásica", "", 13.5, null, 15, true),
            )) {}
        }
    }
}
