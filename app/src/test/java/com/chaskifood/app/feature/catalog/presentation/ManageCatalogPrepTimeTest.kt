package com.chaskifood.app.feature.catalog.presentation

import androidx.lifecycle.ViewModelStore
import com.chaskifood.app.core.common.ApiResult
import com.chaskifood.app.feature.business.testing.BusinessTestAuth
import com.chaskifood.app.feature.business.testing.BusinessTestRepository
import com.chaskifood.app.feature.catalog.domain.CatalogRepository
import com.chaskifood.app.feature.catalog.domain.Product
import com.chaskifood.app.feature.catalog.domain.ProductCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** HU10: el tiempo de preparación se valida en el ViewModel (1..1440 minutos) antes de llegar al repositorio. */
@OptIn(ExperimentalCoroutinesApi::class)
class ManageCatalogPrepTimeTest {
    private val dispatcher = StandardTestDispatcher()
    private val store = ViewModelStore()
    private val catalog = RecordingCatalog()
    private val valid = Product(id = "p1", businessId = "owner", categoryId = "c1", categoryName = "Platos",
        name = "Ceviche", price = 18.5, prepTimeMinutes = 20)

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { store.clear(); Dispatchers.resetMain() }

    private fun model() = ManageCatalogViewModel(catalog, BusinessTestRepository(), BusinessTestAuth())
        .also { store.put("catalog", it) }

    private fun TestScope.save(vm: ManageCatalogViewModel, product: Product): Boolean {
        var succeeded = false
        vm.saveProduct(product) { succeeded = true }
        runCurrent()
        return succeeded
    }

    @Test fun `acepta los limites 1 y 1440`() = runTest(dispatcher) {
        val vm = model()
        assertTrue(save(vm, valid.copy(prepTimeMinutes = 1)))
        assertTrue(save(vm, valid.copy(prepTimeMinutes = 1440)))
        assertEquals(listOf(1, 1440), catalog.saved.map { it.prepTimeMinutes })
        assertNull(vm.saveError.value)
    }

    @Test fun `rechaza 0, 1441 y negativos sin escribir`() = runTest(dispatcher) {
        val vm = model()
        for (minutes in listOf(0, 1441, -5)) {
            assertTrue(!save(vm, valid.copy(prepTimeMinutes = minutes)))
            assertEquals("Indica una preparación de 1 a 1440 minutos.", vm.saveError.value)
        }
        assertTrue(catalog.saved.isEmpty())
    }

    @Test fun `texto no entero llega como 0 desde el formulario y se rechaza`() = runTest(dispatcher) {
        // ManageCatalogScreen convierte con toIntOrNull() ?: 0; "12.5" o "abc" no son enteros válidos.
        val vm = model()
        for (input in listOf("12.5", "abc", "")) {
            assertTrue(!save(vm, valid.copy(prepTimeMinutes = input.toIntOrNull() ?: 0)))
        }
        assertTrue(catalog.saved.isEmpty())
    }

    @Test fun `edicion conserva identidad y actualiza solo el tiempo valido`() = runTest(dispatcher) {
        val vm = model()
        assertTrue(!save(vm, valid.copy(prepTimeMinutes = 1441)))
        assertTrue(save(vm, valid.copy(prepTimeMinutes = 45)))
        val edited = catalog.saved.single()
        assertEquals("p1", edited.id)
        assertEquals(45, edited.prepTimeMinutes)
        assertEquals(valid.copy(prepTimeMinutes = 45), edited)
    }
}

private class RecordingCatalog : CatalogRepository {
    val saved = mutableListOf<Product>()
    override fun getCategories(businessId: String): Flow<ApiResult<List<ProductCategory>>> = flowOf(ApiResult.Success(emptyList()))
    override suspend fun saveCategory(category: ProductCategory): ApiResult<ProductCategory> = error("unused")
    override suspend fun toggleCategoryStatus(categoryId: String, isActive: Boolean): ApiResult<Unit> = error("unused")
    override fun getProducts(businessId: String): Flow<ApiResult<List<Product>>> = flowOf(ApiResult.Success(emptyList()))
    override suspend fun saveProduct(product: Product): ApiResult<Product> { saved += product; return ApiResult.Success(product) }
    override suspend fun toggleProductStatus(productId: String, isActive: Boolean): ApiResult<Unit> = error("unused")
}
