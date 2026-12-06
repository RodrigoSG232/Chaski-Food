package com.chaskifood.app.feature.catalog.presentation

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.chaskifood.app.feature.catalog.domain.Product
import com.chaskifood.app.feature.catalog.domain.StoreProductAvailability
import com.chaskifood.app.feature.catalog.domain.StoreProductConfiguration
import com.chaskifood.app.feature.business.domain.BusinessStore
import com.chaskifood.app.ui.theme.ChaskiTheme
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StoreProductConfigurationScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun salirConfirmaBorradoresDesdeFlechaYAtrasYEsperaElGuardado() {
        val store = BusinessStore(id = "store-1", businessId = "business-1", name = "Centro")
        val product = Product(id = "product-1", businessId = "business-1", categoryId = "category-1",
            categoryName = "Platos", name = "Ají de gallina", price = 10.0)
        val state = StoreProductConfigurationUiState.Success(listOf(store), store.id, listOf(StoreProductItem(product,
            StoreProductConfiguration("business-1", store.id, product.id, 10.0))))
        val drafts = mutableStateOf(mapOf(product.id to ProductConfigurationDraft("12.50", StoreProductAvailability.AVAILABLE)))
        val bulk = mutableStateOf(ProductConfigurationBulkState())
        var exits = 0
        compose.setContent {
            ChaskiTheme {
                StoreProductConfigurationContent(state, drafts.value, bulk.value, onBack = { exits++ },
                    onRetry = {}, onSelectStore = {}, onPriceChange = { _, _ -> }, onAvailabilityChange = { _, _ -> },
                    onPromotionChange = { _, _ -> }, onSaveAll = {}, onConfirmStoreSwitch = {}, onCancelStoreSwitch = {})
            }
        }
        compose.onNodeWithContentDescription("Regresar").performClick()
        compose.onNodeWithText("Salir sin guardar").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, exits) }
        compose.onNodeWithText("Seguir editando").performClick()
        compose.onNodeWithContentDescription("Expandir Ají de gallina").performClick()
        compose.onNodeWithText("12.50").assertIsDisplayed()

        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("Salir sin guardar").performClick()
        compose.runOnIdle { assertEquals(1, exits) }

        // Even after the last draft is saved, an unfinished batch must not be cancelled by navigation.
        compose.runOnIdle { drafts.value = emptyMap(); bulk.value = ProductConfigurationBulkState(saving = true) }
        compose.onNodeWithContentDescription("Regresar").performClick()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed(); assertEquals(1, exits) }
        compose.runOnIdle { bulk.value = ProductConfigurationBulkState() }
        compose.onNodeWithContentDescription("Regresar").performClick()
        compose.runOnIdle { assertEquals(2, exits) }
    }

    @Test
    fun productoContraidoConservaBorradorAlVolverAAbrir() {
        val item = StoreProductItem(Product(id = "product-1", businessId = "business-1",
            categoryId = "category-1", categoryName = "Platos", name = "Ají de gallina", price = 10.0), null)
        compose.setContent {
            var draft by remember { mutableStateOf(ProductConfigurationDraft("10.00", StoreProductAvailability.OUT_OF_STOCK)) }
            ChaskiTheme {
                ProductConfigurationCard("store-1", item, draft, dirty = true, invalid = false, saving = false,
                    onPriceChange = { draft = draft.copy(priceInput = it) },
                    onAvailabilityChange = { draft = draft.copy(availability = it) },
                    onPromotionChange = { draft = draft.copy(showInPromotions = it) })
            }
        }
        compose.onNodeWithContentDescription("Expandir Ají de gallina").performClick()
        compose.onNode(hasSetTextAction()).performTextClearance()
        compose.onNode(hasSetTextAction()).performTextInput("12,50")
        compose.onNodeWithContentDescription("Disponibilidad de Ají de gallina").performClick()
        compose.onNodeWithContentDescription("Contraer Ají de gallina").performClick()
        compose.onNodeWithContentDescription("Expandir Ají de gallina").performClick()
        compose.onNodeWithText("12,50").assertIsDisplayed()
        compose.onNodeWithText("Cambios sin guardar").assertIsDisplayed()
    }
}
