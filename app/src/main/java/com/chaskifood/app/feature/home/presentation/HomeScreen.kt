@file:Suppress("DEPRECATION")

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.DeliveryDining
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import com.chaskifood.app.R
import androidx.hilt.navigation.compose.hiltViewModel
import com.chaskifood.app.feature.discover.presentation.AvailableStoresContent
import com.chaskifood.app.feature.discover.presentation.AvailableStoresViewModel
import com.chaskifood.app.feature.discover.presentation.AvailableStoresUiState
import com.chaskifood.app.feature.search.domain.browsableCategories
import com.chaskifood.app.feature.search.presentation.OfferSearchUiState
import com.chaskifood.app.feature.search.presentation.OfferFreshnessBanner
import com.chaskifood.app.feature.search.presentation.StoreResultCard
import com.chaskifood.app.feature.search.presentation.offlineMessage
import com.chaskifood.app.feature.search.domain.OfferFreshness
import com.chaskifood.app.feature.cart.presentation.CartAccessButton
import com.chaskifood.app.ui.components.collectChaskiState
import com.chaskifood.app.ui.components.HomeIcons
import com.chaskifood.app.ui.theme.ChaskiBackground
import com.chaskifood.app.ui.theme.ChaskiDimens
import com.chaskifood.app.ui.theme.ChaskiOnSecondary
import com.chaskifood.app.ui.theme.ChaskiSecondary
import com.chaskifood.app.ui.theme.ChaskiTextMuted
import com.chaskifood.app.ui.theme.ChaskiTextTertiary
import com.chaskifood.app.ui.theme.ChaskiTextSubtle
import com.chaskifood.app.ui.theme.ChaskiTextDisabled
import com.chaskifood.app.ui.theme.ChaskiTextPrimary
import com.chaskifood.app.ui.theme.ChaskiPrimary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    modifier: Modifier = Modifier,
    deliveryAddress: String? = null,
    deliveryAddressUnavailable: Boolean = false,
    deliveryNotice: String? = null,
    onDismissDeliveryNotice: () -> Unit = {},
    onSeeAll: () -> Unit = {},
    onRestaurantClick: (String) -> Unit = {},
    onOpenLocations: () -> Unit = {},
    onOpenCart: () -> Unit = {},
    bottomContentPadding: Dp = 0.dp,
    cartUnits: Long? = null,
    availableStoresViewModel: AvailableStoresViewModel = hiltViewModel(),
    /** HU12 D: the shared search state (same loaded offer as Buscar); null in previews/tests without discovery. */
    discovery: OfferSearchUiState? = null,
    onOpenSearch: () -> Unit = {},
    onOpenCategory: (String) -> Unit = {},
    onOpenFeatured: () -> Unit = {},
    onProductClick: (String, String) -> Unit = { _, _ -> },
    onRefreshDiscovery: () -> Unit = {},
) {
    val availableStoresState by collectChaskiState(availableStoresViewModel.uiState)
    val cachedFreshness = (discovery as? OfferSearchUiState.Content)?.freshness as? OfferFreshness.Cached
    val isRefreshing = availableStoresState is AvailableStoresUiState.Loading ||
        discovery is OfferSearchUiState.Loading || cachedFreshness?.reconnecting == true
    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = {
            if (!isRefreshing) {
                availableStoresViewModel.retry()
                onRefreshDiscovery()
            }
        },
        modifier = modifier
            .fillMaxSize()
            .background(ChaskiBackground),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = ChaskiDimens.SpacingXxl + bottomContentPadding),
        ) {
            item(key = "appbar") {
                HomeAppBar(
                    onLocationClick = onOpenLocations,
                    onCartClick = onOpenCart,
                    cartUnits = cartUnits,
                    deliveryAddress = deliveryAddress,
                    unavailable = deliveryAddressUnavailable,
                )
            }
            if (deliveryNotice != null) item(key = "delivery-notice") {
                Column(Modifier.fillMaxWidth().padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
                    Text(deliveryNotice, color = ChaskiTextPrimary)
                    TextButton(onClick = onDismissDeliveryNotice) { Text(stringResource(R.string.address_understood)) }
                }
            }

            // HU30 (IhJBP): one marker for the whole screen while categories, featured offers and stores come from a snapshot.
            val cachedDiscovery = (discovery as? OfferSearchUiState.Content)?.takeIf { it.freshness != OfferFreshness.Live }
            if (cachedDiscovery != null) item(key = "offer-freshness") {
                OfferFreshnessBanner(cachedDiscovery.freshness, Modifier.padding(top = ChaskiDimens.SpacingLg))
            }
            item(key = "search-entry") {
                SearchEntryCard(onOpenSearch, Modifier.padding(horizontal = ChaskiDimens.ScreenPadding)
                    .padding(top = ChaskiDimens.SpacingLg, bottom = ChaskiDimens.SpacingSm))
            }
            // HU12 D: sections only appear with valid content from the loaded offer; loading/error/coverage states stay in
            // the existing AvailableStoresContent below, so nothing is invented while the offer is not available.
            val content = discovery as? OfferSearchUiState.Content
            val categories = content?.let { browsableCategories(it.categories) }.orEmpty()
            if (categories.isNotEmpty()) {
                item(key = "categories-title") { HomeSectionTitle("Explora por categoría") }
                item(key = "categories") { CategoryRow(categories) { onOpenCategory(it.id) } }
            }
            if (!content?.featured.isNullOrEmpty()) {
                item(key = "featured-title") {
                    HomeSectionTitle("Destacados cerca de ti", if (content!!.featuredTotal > content.featured.size) "Ver todos (${content.featuredTotal})" else "Ver todos", onOpenFeatured)
                }
                item(key = "featured") { FeaturedRow(content!!.featured) { onProductClick(it.storeId, it.id) } }
            }

            if (cachedDiscovery != null) {
                // The live store list is unavailable offline: show the stores of the same snapshot, marked above.
                item(key = "cached-stores-title") { HomeSectionTitle("Locales (información guardada)") }
                items(cachedDiscovery.stores, key = { "cached-store-${it.id}" }) { store ->
                    StoreResultCard(store, onClick = { onRestaurantClick(store.id) },
                        modifier = Modifier.padding(horizontal = ChaskiDimens.ScreenPadding, vertical = ChaskiDimens.SpacingSm))
                }
            } else if (discovery is OfferSearchUiState.Offline) item(key = "offline") {
                Text(offlineMessage(discovery.expired), color = ChaskiTextPrimary,
                    modifier = Modifier.padding(ChaskiDimens.ScreenPadding).semantics { liveRegion = LiveRegionMode.Polite })
            } else item(key = "available-stores") {
                AvailableStoresContent(
                    state = availableStoresState,
                    onSelectAddress = onOpenLocations,
                    onRetry = availableStoresViewModel::retry,
                    onStoreClick = { onRestaurantClick(it.id) },
                    showDeliveryAddress = false,
                    modifier = Modifier.padding(
                        horizontal = ChaskiDimens.ScreenPadding,
                        vertical = ChaskiDimens.SpacingLg,
                    ),
                )
            }
            if (cachedDiscovery == null && availableStoresState is com.chaskifood.app.feature.discover.presentation.AvailableStoresUiState.Success) {
                item(key = "see-all") {
                    TextButton(
                        onClick = onSeeAll,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = ChaskiDimens.ScreenPadding),
                    ) { Text("VER TODOS LOS LOCALES") }
                }
            }
        }
    }
}

@Composable
private fun HomeAppBar(
    modifier: Modifier = Modifier,
    onLocationClick: () -> Unit = {},
    onCartClick: () -> Unit = {},
    cartUnits: Long? = null,
    deliveryAddress: String? = null,
    unavailable: Boolean = false,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .background(Color.White)
            .heightIn(min = 72.dp)
            .padding(horizontal = ChaskiDimens.ScreenPadding, vertical = ChaskiDimens.SpacingMd),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).clickable(onClick = onLocationClick),
        ) {
            Icon(
                imageVector = HomeIcons.MapPin,
                contentDescription = null,
                tint = ChaskiTextPrimary,
                modifier = Modifier.size(24.dp),
            )
            Spacer(Modifier.width(ChaskiDimens.SpacingSm))
            Text(
                text = deliveryAddress ?: stringResource(
                    if (unavailable) R.string.address_delivery_unavailable
                    else R.string.address_choose_delivery),
                modifier = Modifier.weight(1f, fill = false),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.5.sp,
                color = ChaskiTextPrimary,
            )
            Spacer(Modifier.width(ChaskiDimens.SpacingSm))
            Icon(
                imageVector = HomeIcons.ChevronDown,
                contentDescription = null,
                tint = ChaskiTextPrimary.copy(alpha = 0.9f),
                modifier = Modifier.size(16.dp),
            )
        }

        Spacer(Modifier.width(16.dp))

        CartAccessButton(totalUnits = cartUnits, onClick = onCartClick, showLabel = true)
    }
}
