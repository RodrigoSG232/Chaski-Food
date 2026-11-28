@file:Suppress("DEPRECATION")

package com.chaskifood.app.core.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.ui.graphics.vector.ImageVector

object ChaskiDestinations {
    const val SPLASH = "splash"
    const val ONBOARDING = "onboarding"
    const val SIGN_IN = "sign_in"
    const val SIGN_UP = "sign_up"
    const val SIGN_UP_PHONE = "sign_up_phone"
    const val VERIFY_PHONE = "verify_phone/{verificationId}"
    const val FORGOT_PASSWORD = "forgot_password"
    const val CHECK_EMAIL = "check_email/{email}"
    const val LOCATION = "location"
    const val LOCATION_SEARCH = "location_search"
    const val MAIN = "main"
    const val COMMERCIAL_DASHBOARD = "commercial_dashboard/{businessId}"

    const val RESTAURANTS = "restaurants"
    const val RESTAURANT_DETAIL = "restaurant/{storeId}"
    const val PRODUCT_DETAIL = "restaurant/{storeId}/product/{productId}"
    const val CART = "cart"
    const val MENU_TOPPING = "menu_topping"
    const val YOUR_ORDER = "your_order"
    const val CHECKOUT = "checkout"
    const val CHECKOUT_RECOVERY = "checkout_recovery"
    const val PAYMENT = "payment"
    const val ADD_CARD = "add_card"
    const val ORDER_PLACED = "order_placed"
    /** HU23 (D-A1): real delivery tracking of one own order; the full 64-char ID travels in the route. */
    const val ORDER_TRACKING = "order_tracking/{orderId}"
    const val ORDER_RATING = "order_rating"
    const val PROFILE_PAYMENTS = "profile_payments"
    const val REFER_FRIEND = "refer_friend"
    const val SOCIAL_ACCOUNTS = "social_accounts"
    const val ADD_LOCATION = "add_location"
    const val LOCATIONS = "locations"
    const val ADDRESS_BOOK = "address_book"
    const val PROFILE_INFO = "profile_info"
    const val REGISTER_BUSINESS = "register_business"
    const val BUSINESS_STATUS = "business_status"
    const val ADMIN_BUSINESS_REVIEW = "admin_business_review"
    const val ADMIN_BUSINESS_SUPERVISION = "admin_business_supervision"
    const val ADMIN_AUDIT_LOG = "admin_audit_log"
    /** HU21-B: incidencias de recojo bloqueado (solo claim admin; excepción acotada a HU34-28). */
    const val ADMIN_PICKUP_INCIDENTS = "admin_pickup_incidents"
    const val ADMIN_COLLECTION_REVIEWS = "admin_collection_reviews"
    const val MANAGE_STORES = "manage_stores"
    const val STORE_ORDERS = "store_orders"
    /** HU17: compras personales; «Mis compras» en Cuenta para experiencias comerciales. */
    const val MY_ORDERS = "my_orders"
    const val ORDER_DETAIL = "order_detail/{orderId}"
    const val STORE_OPERATIONS = "store_operations"
    const val MANAGE_CATALOG = "manage_catalog"
    const val STORE_PRODUCT_CONFIGURATION = "store_product_configuration"

    const val FOODS_PER_CATEGORY = "foods/{category}"
    const val FILTER = "filter"
    const val SEARCH_CATEGORIES = "search_categories"
}

enum class ChaskiTab(
    val route: String,
    val label: String,
    val icon: ImageVector,
) {
    HOME(route = "main/home", label = "Inicio", icon = Icons.Filled.Home),
    SEARCH(route = "main/search", label = "Buscar", icon = Icons.Filled.Search),
    ORDERS(route = "main/orders", label = "Pedidos", icon = Icons.Filled.ShoppingCart),
    ACCOUNT(route = "main/account", label = "Cuenta", icon = Icons.Filled.Person),
}
