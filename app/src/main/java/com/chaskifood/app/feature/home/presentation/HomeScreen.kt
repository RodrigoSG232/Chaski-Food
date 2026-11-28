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
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.sp
import com.chaskifood.app.R
import androidx.hilt.navigation.compose.hiltViewModel
import com.chaskifood.app.feature.discover.presentation.AvailableStoresContent
import com.chaskifood.app.feature.discover.presentation.AvailableStoresViewModel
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

private val HomeOfferBg = Color(0xFF212121)
private val HomeOfferFg = Color(0xFFFBFBFB)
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
    cartUnits: Long? = null,
    availableStoresViewModel: AvailableStoresViewModel = hiltViewModel(),
) {
    val availableStoresState by collectChaskiState(availableStoresViewModel.uiState)
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(ChaskiBackground),
        contentPadding = PaddingValues(bottom = ChaskiDimens.SpacingXxl),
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

        item(key = "offer") {
            OfferCard(
                modifier = Modifier
                    .padding(horizontal = ChaskiDimens.ScreenPadding)
                    .padding(top = ChaskiDimens.SpacingLg),
            )
        }

        item(key = "available-stores") {
            AvailableStoresContent(
                state = availableStoresState,
                onSelectAddress = onOpenLocations,
                onRetry = availableStoresViewModel::retry,
                onStoreClick = { onRestaurantClick(it.id) },
                modifier = Modifier.padding(
                    horizontal = ChaskiDimens.ScreenPadding,
                    vertical = ChaskiDimens.SpacingLg,
                ),
            )
        }
        if (availableStoresState is com.chaskifood.app.feature.discover.presentation.AvailableStoresUiState.Success) {
            item(key = "see-all") {
                TextButton(
                    onClick = onSeeAll,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = ChaskiDimens.ScreenPadding),
                ) { Text("VER TODOS LOS LOCALES") }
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
            .height(72.dp)
            .padding(horizontal = ChaskiDimens.ScreenPadding),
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

@Composable
private fun OfferCard(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(192.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(HomeOfferBg)
            .padding(start = 8.dp, top = 24.dp, end = 16.dp, bottom = 16.dp),
    ) {
        Text(
            text = "40% OFF",
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = HomeOfferFg,
        )
        Spacer(Modifier.height(ChaskiDimens.SpacingMd))
        Text(
            text = "Por pedir más de 4 veces el último mes",
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.28.sp,
            color = Color.White,
            lineHeight = 21.sp,
            modifier = Modifier.width(202.dp),
        )
        Spacer(Modifier.weight(1f))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(HomeOfferFg)
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(
                text = "Reclamar",
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = HomeOfferBg,
            )
        }
        Spacer(Modifier.height(ChaskiDimens.SpacingXl))
    }
}

