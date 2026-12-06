package com.chaskifood.app.feature.main.presentation

import com.chaskifood.app.ui.components.EmptyState

import com.chaskifood.app.core.navigation.ChaskiDestinations

import com.chaskifood.app.core.navigation.LocalNavigationAccess

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material3.FabPosition
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.chaskifood.app.core.access.domain.*
import com.chaskifood.app.feature.business.presentation.CommercialHomeScreen
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.chaskifood.app.core.navigation.ChaskiTab
import com.chaskifood.app.core.navigation.selectMainTab
import com.chaskifood.app.feature.home.presentation.HomeScreen
import com.chaskifood.app.feature.orders.presentation.OrdersScreen
import com.chaskifood.app.feature.profile.presentation.AccountScreen
import com.chaskifood.app.feature.search.presentation.OfferSearchScreen
import com.chaskifood.app.ui.components.ChaskiBottomNav
import com.chaskifood.app.feature.search.domain.PROMOTIONS_CATEGORY_ID
import com.chaskifood.app.feature.search.presentation.OfferSearchViewModel
import androidx.hilt.navigation.compose.hiltViewModel
import com.chaskifood.app.ui.theme.ChaskiSurface

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MainScreen(
    modifier: Modifier = Modifier,
    requestedTab: ChaskiTab? = null,
    onTabRequestHandled: () -> Unit = {},
    deliveryAddress: String? = null,
    deliveryAddressUnavailable: Boolean = false,
    deliveryNotice: String? = null,
    onDismissDeliveryNotice: () -> Unit = {},
    onSeeAllRestaurants: () -> Unit = {},
    onRecoverPurchase: () -> Unit = {},
    onOpenCart: () -> Unit = {},
    onOpenAssistant: () -> Unit = {},
    cartUnits: Long? = null,
    onRestaurantClick: (String) -> Unit = {},
    onProductClick: (String, String) -> Unit = { _, _ -> },
    onOpenOrder: (String) -> Unit = {},
    onOpenMyPurchases: () -> Unit = {},
    onOpenLocations: () -> Unit = {},
    onOpenProfileInfo: () -> Unit = {},
    onOpenSecurity: () -> Unit = {},
    onOpenBusiness: () -> Unit = {},
    onOpenStoreOperations: () -> Unit = {},
    onOpenManageCatalog: () -> Unit = {},
    onOpenStoreProductConfiguration: () -> Unit = {},
    onOpenAdminReview: () -> Unit = {},
    onOpenAdminSupervision: () -> Unit = {},
    onOpenAdminAuditLog: () -> Unit = {},
    onOpenAdminPickupIncidents: () -> Unit = {},
    onOpenAdminCollectionReviews: () -> Unit = {},
    onOpenAdminOrderIncidents: () -> Unit = {},
    onOpenAdminAccessConflicts: () -> Unit = {},
    onOpenManageStores: () -> Unit = {},
    onOpenStoreOrders: (String, String) -> Unit = { _, _ -> },
    onOpenDashboard: (String) -> Unit = {},
    onOpenSelectedHours: (String?, String?) -> Unit = { _, _ -> },
    onOpenSelectedOffers: (String?, String?) -> Unit = { _, _ -> },
    onSignOut: () -> Unit = {},
) {
    val navController = rememberNavController()
    val currentEntry by navController.currentBackStackEntryAsState()
    // HU12 D: Inicio and Buscar share ONE OfferSearchViewModel scoped to this screen, so the offer is loaded once and a
    // category chosen in Inicio is really applied in Buscar. It is only created when a client tab asks for it.
    val mainOwner = checkNotNull(androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner.current)
    val openTab: (ChaskiTab) -> Unit = { navController.selectMainTab(it) }
    val access = LocalNavigationAccess.current
    val observed = access?.states?.collectAsStateWithLifecycle()?.value
    val resolved = access?.current()?.takeIf { it.origin == observed?.origin }?.resolution as? AccessResolution.Resolved
    val experience = resolved?.experience ?: CommercialExperience.CLIENT
    val commercial = experience != CommercialExperience.CLIENT
    val showAssistant = currentEntry?.destination?.route == ChaskiTab.HOME.route &&
        access?.allows(ChaskiDestinations.ASSISTANT) == true && !WindowInsets.isImeVisible
    val assistantBottomPadding = if (showAssistant) 80.dp else 0.dp
    val localCount = resolved?.capabilities?.grants.orEmpty().filter { it.capability == AccessCapability.READ_STORE_ORDERS }
        .mapNotNull { it.scope as? AccessScope.Store }.distinct().size
    val homeLabel = if (experience == CommercialExperience.OWNER) "Mi negocio" else if (localCount > 1) "Mis locales" else "Mi local"
    LaunchedEffect(commercial) {
        if (commercial && navController.currentDestination?.route in listOf(ChaskiTab.SEARCH.route, ChaskiTab.ORDERS.route)) {
            navController.selectMainTab(ChaskiTab.HOME)
        }
    }

    LaunchedEffect(requestedTab, commercial) {
        if (requestedTab != null) {
            navController.selectMainTab(if (commercial && requestedTab != ChaskiTab.ACCOUNT) ChaskiTab.HOME else requestedTab)
            onTabRequestHandled()
        }
    }

    Scaffold(
        modifier = modifier,
        containerColor = ChaskiSurface,
        bottomBar = { if (commercial) CommercialBottomNav(navController, homeLabel) else ChaskiBottomNav(navController = navController) },
        floatingActionButtonPosition = FabPosition.End,
        floatingActionButton = {
            if (showAssistant) FloatingActionButton(
                onClick = onOpenAssistant,
                modifier = Modifier.size(56.dp),
                shape = CircleShape,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 4.dp, pressedElevation = 6.dp),
            ) {
                Icon(Icons.Filled.SmartToy, contentDescription = "Abrir Sumac", modifier = Modifier.size(26.dp))
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = ChaskiTab.HOME.route,
            modifier = Modifier.padding(innerPadding).consumeWindowInsets(innerPadding),
        ) {
            composable(ChaskiTab.HOME.route) {
                if (commercial) CommercialHomeScreen(onOpenManageStores, onOpenManageCatalog, onOpenSelectedHours, onOpenSelectedOffers,
                    onOrders = onOpenStoreOrders,onDashboard=onOpenDashboard, bottomContentPadding = assistantBottomPadding)
                else if (access == null || access.allows(ChaskiDestinations.CART)) {
                    val offerSearch: OfferSearchViewModel = hiltViewModel(mainOwner)
                    val offerSearchState by offerSearch.uiState.collectAsStateWithLifecycle()
                    HomeScreen(
                    discovery = offerSearchState,
                    onRefreshDiscovery = offerSearch::retry,
                    onOpenSearch = { openTab(ChaskiTab.SEARCH) },
                    onOpenCategory = { id -> offerSearch.openCategory(id); openTab(ChaskiTab.SEARCH) },
                    onOpenFeatured = { offerSearch.openCategory(PROMOTIONS_CATEGORY_ID); openTab(ChaskiTab.SEARCH) },
                    onProductClick = onProductClick,
                    deliveryAddress = deliveryAddress,
                    deliveryAddressUnavailable = deliveryAddressUnavailable,
                    deliveryNotice = deliveryNotice,
                    onDismissDeliveryNotice = onDismissDeliveryNotice,
                    onSeeAll = onSeeAllRestaurants,
                    onRestaurantClick = onRestaurantClick,
                    onOpenLocations = onOpenLocations,
                    onOpenCart = onOpenCart,
                    bottomContentPadding = assistantBottomPadding,
                    cartUnits = cartUnits,
                ) } else EmptyState("Utiliza Cuenta para acceder a tus funciones autorizadas.")
            }
            composable(ChaskiTab.SEARCH.route) {
                if (access == null || access.allows(ChaskiDestinations.CART)) OfferSearchScreen(
                    viewModel = hiltViewModel(mainOwner),
                    onStoreClick = onRestaurantClick,
                    onProductClick = onProductClick,
                    onSelectAddress = onOpenLocations,
                ) else EmptyState("Las compras nuevas no están habilitadas para esta cuenta.")
            }
            composable(ChaskiTab.ORDERS.route) {
                if (!commercial) OrdersScreen(onOpenOrder = onOpenOrder)
            }
            composable(ChaskiTab.ACCOUNT.route) {
                AccountScreen(
                    onRecoverPurchase = onRecoverPurchase,
                    onOpenMyPurchases = onOpenMyPurchases,
                    onOpenProfileInfo = onOpenProfileInfo,
                    onOpenSecurity = onOpenSecurity,
                    onOpenLocations = onOpenLocations,
                    onOpenBusiness = onOpenBusiness,
                    onOpenStoreOperations = onOpenStoreOperations,
                    onOpenManageCatalog = onOpenManageCatalog,
                    onOpenStoreProductConfiguration = onOpenStoreProductConfiguration,
                    onOpenAdminReview = onOpenAdminReview,
                    onOpenAdminSupervision = onOpenAdminSupervision,
                    onOpenAdminAuditLog = onOpenAdminAuditLog,
                    onOpenAdminPickupIncidents = onOpenAdminPickupIncidents,
                    onOpenAdminCollectionReviews = onOpenAdminCollectionReviews,
                    onOpenAdminOrderIncidents = onOpenAdminOrderIncidents,
                    onOpenAdminAccessConflicts = onOpenAdminAccessConflicts,
                    onSignOut = onSignOut,
                )
            }
        }
    }
}
