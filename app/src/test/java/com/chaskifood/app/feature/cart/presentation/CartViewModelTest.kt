package com.chaskifood.app.feature.cart.presentation

import androidx.lifecycle.ViewModelStore
import com.chaskifood.app.core.common.ApiResult
import com.chaskifood.app.feature.catalog.domain.CatalogRepository
import com.chaskifood.app.feature.catalog.domain.Product
import com.chaskifood.app.feature.catalog.domain.ProductCategory
import com.chaskifood.app.feature.cart.domain.AddToCartRejectionReason
import com.chaskifood.app.feature.cart.domain.Cart
import com.chaskifood.app.feature.cart.domain.CartChangeRejectionReason
import com.chaskifood.app.feature.cart.domain.CartOperationResult
import com.chaskifood.app.feature.cart.domain.CartProductSnapshot
import com.chaskifood.app.feature.cart.domain.CartRepository
import com.chaskifood.app.feature.cart.domain.CartState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CartViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val store = ViewModelStore()
    private val original = Cart("a", listOf(item()))
    private val repository = FakeCartRepository(CartState.Ready(original))
    private val catalog = FakeCartCatalog()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After fun tearDown() {
        store.clear()
        Dispatchers.resetMain()
    }

    @Test fun `inicia cargando y distingue carrito vacio de sesion cerrada`() = runTest {
        val model = model()
        assertEquals(CartState.Loading, model.uiState.value.source)
        assertFalse(model.uiState.value.isEmpty)
        runCurrent()
        repository.states.value = CartState.Ready(Cart("a"))
        runCurrent()
        assertTrue(model.uiState.value.isEmpty)
        assertEquals(0L, model.uiState.value.cart?.subtotalMinor)
        repository.states.value = CartState.SignedOut
        runCurrent()
        assertNull(model.uiState.value.cart)
        assertFalse(model.uiState.value.isEmpty)
        assertNull(model.uiState.value.totalUnits)
    }

    @Test fun `contador suma unidades del carrito de la sesion observada`() = runTest {
        val model = model()
        runCurrent()
        repository.states.value = CartState.Ready(Cart("a", listOf(item(quantity = 2),
            item(quantity = 4).copy(productId = "otro"))))
        runCurrent()
        assertEquals(6L, model.uiState.value.totalUnits)
        repository.states.value = CartState.SignedOut
        runCurrent()
        assertNull(model.uiState.value.totalUnits)
        repository.states.value = CartState.Ready(Cart("b"))
        runCurrent()
        assertEquals(0L, model.uiState.value.totalUnits)
    }

    @Test fun `observa productos y subtotal exacto sin crear otra fuente de datos`() = runTest {
        val model = model()
        runCurrent()
        assertEquals(original, model.uiState.value.cart)
        assertEquals(1050L, model.uiState.value.cart?.subtotalMinor)
        val updated = Cart("a", listOf(item(quantity = 3)))
        repository.states.value = CartState.Ready(updated)
        runCurrent()
        assertEquals(3150L, model.uiState.value.cart?.subtotalMinor)
        assertEquals(3, model.uiState.value.cart?.items?.single()?.quantity)
        assertEquals(3L, model.uiState.value.totalUnits)
        assertEquals(1, repository.activeCollectors)
    }

    @Test fun `delega incorporacion aumento reduccion y eliminacion sin reglas duplicadas`() = runTest {
        val model = model()
        runCurrent()
        model.addProduct("store", "product", 2)
        runCurrent()
        model.changeQuantity("product", 4)
        runCurrent()
        model.changeQuantity("product", 1)
        runCurrent()
        model.removeProduct("product")
        runCurrent()
        assertEquals(listOf("add:store:product:2", "quantity:product:4", "quantity:product:1", "remove:product"), repository.calls)
        // El resultado de escritura no sustituye la observación del carrito.
        assertEquals(original, model.uiState.value.cart)
        repository.states.value = CartState.Ready(Cart("a"))
        runCurrent()
        assertTrue(model.uiState.value.isEmpty)
    }

    @Test fun `solo una incorporacion confirmada muestra exito`() = runTest {
        val model = model()
        runCurrent()
        repository.answer = CartOperationResult.OfferNetworkError
        model.addProduct("store", "product", 2)
        runCurrent()
        assertEquals(CartUiMessageKind.Error, model.uiState.value.message?.kind)
        repository.answer = CartOperationResult.Updated(original)
        model.addProduct("store", "product", 2)
        runCurrent()
        assertEquals(CartUiMessageKind.Success, model.uiState.value.message?.kind)
        assertEquals(original, model.uiState.value.cart)
        model.changeQuantity("product", 3)
        runCurrent()
        assertNull(model.uiState.value.message)
    }

    @Test fun `reserva la operacion antes del launch y evita pulsaciones simultaneas`() = runTest {
        val gate = CompletableDeferred<CartOperationResult>()
        repository.operation = { gate.await() }
        val model = model()
        runCurrent()
        model.changeQuantity("product", 2)
        model.changeQuantity("product", 2)
        model.removeProduct("product")
        assertEquals(CartUiOperation.ChangeQuantity("product"), model.uiState.value.operation)
        runCurrent()
        assertEquals(listOf("quantity:product:2"), repository.calls)
        assertTrue(model.uiState.value.isBusy)
        gate.complete(CartOperationResult.Updated(original))
        runCurrent()
        assertFalse(model.uiState.value.isBusy)
    }

    @Test fun `no permite operaciones mientras carga o no hay sesion`() = runTest {
        val model = model()
        model.addProduct("store", "product")
        runCurrent()
        repository.states.value = CartState.SignedOut
        runCurrent()
        model.removeProduct("product")
        model.changeQuantity("product", 2)
        runCurrent()
        assertTrue(repository.calls.isEmpty())
    }

    @Test fun `confirmacion conserva carrito y solo acepta el token mostrado`() = runTest {
        val model = model()
        runCurrent()
        repository.answer = confirmation()
        model.addProduct("other-store", "product")
        runCurrent()
        assertEquals(confirmation(), model.uiState.value.confirmation)
        assertEquals(original, model.uiState.value.cart)
        model.confirmStoreChange("wrong")
        model.addProduct("store", "another")
        runCurrent()
        assertEquals(1, repository.calls.size)
        repository.answer = CartOperationResult.Updated(Cart("a", listOf(item(storeId = "other-store"))))
        model.confirmStoreChange("token-1")
        model.confirmStoreChange("token-1")
        runCurrent()
        assertEquals(listOf("add:other-store:product:1", "confirm:token-1"), repository.calls)
        assertNull(model.uiState.value.confirmation)
        assertEquals(original, model.uiState.value.cart)
    }

    @Test fun `cancelar consume la solicitud sin cambiar productos`() = runTest {
        val model = model()
        runCurrent()
        repository.answer = confirmation()
        model.addProduct("other-store", "product")
        runCurrent()
        model.cancelStoreChange("token-1")
        model.cancelStoreChange("token-1")
        runCurrent()
        assertEquals(listOf("token-1"), repository.cancelledTokens)
        assertNull(model.uiState.value.confirmation)
        assertEquals(original, model.uiState.value.cart)
    }

    @Test fun `una oferta cambiada exige una segunda aceptacion con el nuevo token`() = runTest {
        val model = model()
        runCurrent()
        repository.answer = confirmation()
        model.addProduct("other-store", "product")
        runCurrent()
        val renewed = confirmation().copy(token = "token-2", incomingItem = item(storeId = "other-store", price = 1200), offerChanged = true)
        repository.answer = renewed
        model.confirmStoreChange("token-1")
        runCurrent()
        assertEquals(renewed, model.uiState.value.confirmation)
        assertEquals(1200L, model.uiState.value.confirmation?.incomingItem?.unitPriceMinor)
        model.confirmStoreChange("token-1")
        runCurrent()
        assertEquals(2, repository.calls.size)
        repository.answer = CartOperationResult.Updated(original)
        model.confirmStoreChange("token-2")
        runCurrent()
        assertEquals("confirm:token-2", repository.calls.last())
        assertNull(model.uiState.value.confirmation)
    }

    @Test fun `error de red durante confirmacion mantiene el dialogo sin reintentar solo`() = runTest {
        val model = model()
        runCurrent()
        repository.answer = confirmation()
        model.addProduct("other-store", "product")
        runCurrent()
        repository.answer = CartOperationResult.OfferNetworkError
        model.confirmStoreChange("token-1")
        runCurrent()
        assertEquals(confirmation(), model.uiState.value.confirmation)
        assertTrue(model.uiState.value.message!!.text.contains("conexión"))
        assertEquals(2, repository.calls.size)
        assertFalse(model.uiState.value.isBusy)
    }

    @Test fun `red disponibilidad permisos y direccion producen avisos sin alterar carrito`() = runTest {
        val model = model()
        runCurrent()
        val results = listOf(
            CartOperationResult.OfferNetworkError, CartOperationResult.OfferUnavailable,
            CartOperationResult.OfferNotFound, CartOperationResult.OfferPermissionDenied,
            CartOperationResult.OfferUnverified, CartOperationResult.OfferInvalidData,
            CartOperationResult.AddressRequired, CartOperationResult.AddressUnavailable,
            CartOperationResult.AddressChanged, CartOperationResult.RemoteValidationRequired,
            CartOperationResult.StorageError, CartOperationResult.ConfirmationStale,
        ) + AddToCartRejectionReason.entries.map { CartOperationResult.OfferRejected(it) } +
            CartChangeRejectionReason.entries.map { CartOperationResult.RuleRejected(it) }
        for (result in results) {
            repository.answer = result
            model.addProduct("store", "product")
            runCurrent()
            assertTrue("Sin aviso para $result", model.uiState.value.message?.text?.isNotBlank() == true)
            assertEquals(original, model.uiState.value.cart)
            assertFalse(model.uiState.value.isBusy)
        }
        assertEquals(results.size, repository.calls.size)
    }

    @Test fun `descartar un aviso antiguo no borra otro mas reciente`() = runTest {
        val model = model()
        runCurrent()
        repository.answer = CartOperationResult.OfferNetworkError
        model.addProduct("store", "product")
        runCurrent()
        val first = model.uiState.value.message!!
        model.addProduct("store", "product")
        runCurrent()
        val second = model.uiState.value.message!!
        assertTrue(second.id > first.id)
        model.dismissMessage(first.id)
        assertEquals(second, model.uiState.value.message)
        model.dismissMessage(second.id)
        assertNull(model.uiState.value.message)
    }

    @Test fun `confirmacion obsoleta o direccion cambiada cierran el dialogo`() = runTest {
        val model = model()
        runCurrent()
        for (failure in listOf(CartOperationResult.ConfirmationStale, CartOperationResult.AddressChanged)) {
            repository.answer = confirmation()
            model.addProduct("other-store", "product")
            runCurrent()
            repository.answer = failure
            model.confirmStoreChange("token-1")
            runCurrent()
            assertNull(model.uiState.value.confirmation)
            assertTrue(model.uiState.value.message != null)
            assertEquals(original, model.uiState.value.cart)
        }
    }

    @Test fun `una actualizacion externa invalida la confirmacion visible`() = runTest {
        val model = model()
        runCurrent()
        repository.answer = confirmation()
        model.addProduct("other-store", "product")
        runCurrent()
        repository.states.value = CartState.Ready(Cart("a", listOf(item(quantity = 2))))
        runCurrent()
        assertNull(model.uiState.value.confirmation)
        model.confirmStoreChange("token-1")
        runCurrent()
        assertEquals(1, repository.calls.size)
    }

    @Test fun `una respuesta tardia no sustituye una observacion mas reciente`() = runTest {
        val gate = CompletableDeferred<CartOperationResult>()
        repository.operation = { gate.await() }
        val model = model()
        runCurrent()
        model.changeQuantity("product", 2)
        runCurrent()
        val newer = Cart("a", listOf(item(quantity = 4)))
        repository.states.value = CartState.Ready(newer)
        runCurrent()
        gate.complete(CartOperationResult.Updated(Cart("a", listOf(item(quantity = 2)))))
        runCurrent()
        assertEquals(newer, model.uiState.value.cart)
    }

    @Test fun `cambiar usuario descarta dialogos y mensajes de la cuenta anterior`() = runTest {
        val model = model()
        runCurrent()
        repository.answer = confirmation()
        model.addProduct("other-store", "product")
        runCurrent()
        repository.states.value = CartState.Ready(Cart("b"))
        runCurrent()
        assertEquals("b", model.uiState.value.cart?.ownerUid)
        assertNull(model.uiState.value.confirmation)
        assertNull(model.uiState.value.message)
    }

    @Test fun `logout y nueva sesion del mismo UID descartan una respuesta antigua`() = runTest {
        val gate = CompletableDeferred<CartOperationResult>()
        repository.operation = { withContext(NonCancellable) { gate.await() } }
        val model = model()
        runCurrent()
        model.addProduct("other-store", "product")
        runCurrent()
        repository.states.value = CartState.SignedOut
        runCurrent()
        assertNull(model.uiState.value.cart)
        repository.states.value = CartState.Loading
        runCurrent()
        repository.states.value = CartState.Ready(original)
        runCurrent()
        gate.complete(confirmation())
        runCurrent()
        assertNull(model.uiState.value.confirmation)
        assertNull(model.uiState.value.message)
        assertFalse(model.uiState.value.isBusy)
    }

    @Test fun `carga de una nueva sesion cancela la operacion anterior`() = runTest {
        val gate = CompletableDeferred<CartOperationResult>()
        var cancelled = false
        repository.operation = { try { gate.await() } finally { cancelled = true } }
        val model = model()
        runCurrent()
        model.addProduct("store", "product")
        runCurrent()
        repository.states.value = CartState.Loading
        runCurrent()
        assertTrue(cancelled)
        assertEquals(CartState.Loading, model.uiState.value.source)
        assertFalse(model.uiState.value.isBusy)
    }

    @Test fun `SessionChanged vuelve a observar y SignedOut borra el contenido`() = runTest {
        val model = model()
        runCurrent()
        repository.answer = CartOperationResult.SessionChanged
        model.addProduct("store", "product")
        runCurrent()
        assertEquals(2, repository.observations)
        assertEquals(1, repository.activeCollectors)
        assertFalse(model.uiState.value.isBusy)
        repository.answer = CartOperationResult.SignedOut
        model.addProduct("store", "product")
        runCurrent()
        assertEquals(CartState.SignedOut, model.uiState.value.source)
        assertNull(model.uiState.value.cart)
    }

    @Test fun `error de lectura permite reintento explicito sin colecciones duplicadas`() = runTest {
        repository.failReading = true
        val model = model()
        runCurrent()
        assertEquals(CartState.ReadError, model.uiState.value.source)
        repository.failReading = false
        model.retryLoading()
        model.retryLoading()
        runCurrent()
        assertEquals(original, model.uiState.value.cart)
        assertEquals(2, repository.observations)
        assertEquals(1, repository.activeCollectors)
    }

    @Test fun `excepcion inesperada muestra aviso pero cancelacion no se convierte en error`() = runTest {
        val model = model()
        runCurrent()
        repository.operation = { error("fallo simulado") }
        model.removeProduct("product")
        runCurrent()
        assertTrue(model.uiState.value.message != null)
        assertFalse(model.uiState.value.isBusy)
        repository.operation = { throw CancellationException("cancelado") }
        model.removeProduct("product")
        runCurrent()
        assertNull(model.uiState.value.message)
        assertFalse(model.uiState.value.isBusy)
    }

    @Test fun `liberar ViewModel cancela observacion y operacion activa`() = runTest {
        val gate = CompletableDeferred<CartOperationResult>()
        var cancelled = false
        repository.operation = { try { gate.await() } finally { cancelled = true } }
        val model = model()
        runCurrent()
        model.addProduct("store", "product")
        runCurrent()
        store.clear()
        runCurrent()
        assertEquals(0, repository.activeCollectors)
        assertTrue(cancelled)
    }

    @Test fun `carga fotos del carrito existente sin alterar precios ni cantidades`() = runTest {
        catalog.products.value = ApiResult.Success(listOf(Product(id = "product", businessId = "business",
            name = "Nombre remoto", price = 999.0, imageUrl = "https://example.test/photo.jpg")))
        val model = model(); runCurrent()
        assertEquals(0, catalog.observations)
        model.startImages(); model.startImages(); runCurrent()
        assertEquals(1, catalog.activeCollectors)
        assertEquals("https://example.test/photo.jpg", model.uiState.value.productImages["product"])
        assertEquals(original, model.uiState.value.cart)
        repository.states.value = CartState.Ready(original.withItems(listOf(item(quantity = 3))))
        runCurrent()
        assertEquals(1, catalog.observations)
        assertEquals("https://example.test/photo.jpg", model.uiState.value.productImages["product"])
        model.stopImages(); runCurrent(); assertEquals(0, catalog.activeCollectors)
    }

    @Test fun `fallo de fotos no bloquea carrito y borrar foto elimina miniatura`() = runTest {
        val model = model(); model.startImages(); runCurrent()
        catalog.products.value = ApiResult.Success(listOf(Product(id = "product", businessId = "business",
            imageUrl = "https://example.test/photo.jpg"))); runCurrent()
        assertTrue(model.uiState.value.productImages.isNotEmpty())
        catalog.products.value = ApiResult.Success(listOf(Product(id = "product", businessId = "business", imageUrl = null)))
        runCurrent(); assertTrue(model.uiState.value.productImages.isEmpty())
        catalog.products.value = ApiResult.Failure("Sin conexión"); runCurrent()
        assertEquals(original, model.uiState.value.cart)
        assertNull(model.uiState.value.message)
        assertTrue(model.uiState.value.productImages.isEmpty())
    }

    @Test fun `cambio de cuenta o negocio descarta fotos tardias y ajenas`() = runTest {
        val gate = CompletableDeferred<Unit>()
        catalog.customRead = { flow {
            withContext(NonCancellable) { gate.await() }
            emit(ApiResult.Success(listOf(Product(id = "product", businessId = "business",
                imageUrl = "https://example.test/old.jpg"))))
        } }
        val model = model(); model.startImages(); runCurrent()
        repository.states.value = CartState.SignedOut; runCurrent()
        assertTrue(model.uiState.value.productImages.isEmpty())
        catalog.customRead = null
        repository.states.value = CartState.Ready(Cart("b", listOf(item().copy(businessId = "other-business"))))
        runCurrent()
        gate.complete(Unit); runCurrent()
        catalog.products.value = ApiResult.Success(listOf(
            Product(id = "product", businessId = "business", imageUrl = "https://example.test/wrong.jpg"),
            Product(id = "other", businessId = "other-business", imageUrl = " "),
        )); runCurrent()
        assertTrue(model.uiState.value.productImages.isEmpty())
        assertEquals("b", model.uiState.value.cart?.ownerUid)
        model.stopImages(); runCurrent(); assertEquals(0, catalog.activeCollectors)
    }

    @Test fun `deshacer recupera la cantidad eliminada una sola vez con el precio validado`() = runTest {
        val previous = original.withItems(listOf(item(quantity = 3)))
        repository.states.value = CartState.Ready(previous)
        val empty = Cart("a")
        repository.operation = { repository.states.value = CartState.Ready(empty); CartOperationResult.Updated(empty) }
        val model = model(); runCurrent()
        model.removeProduct("product"); runCurrent()
        val undo = model.uiState.value.undoRemoval!!
        assertTrue(model.uiState.value.isEmpty)
        val gate = CompletableDeferred<CartOperationResult>()
        repository.operation = { gate.await() }
        model.undoRemoval(undo.id); model.undoRemoval(undo.id); runCurrent()
        assertEquals(listOf("remove:product", "add:store:product:3"), repository.calls)
        val restored = original.withItems(listOf(item(quantity = 3, price = 1200)))
        repository.states.value = CartState.Ready(restored)
        gate.complete(CartOperationResult.Updated(restored)); runCurrent()
        assertEquals(restored, model.uiState.value.cart)
        assertEquals(3600L, model.uiState.value.cart?.subtotalMinor)
        assertNull(model.uiState.value.undoRemoval)
        assertTrue(model.uiState.value.message!!.text.contains("recuperado"))
    }

    @Test fun `cambiar el carrito o la cuenta invalida deshacer sin nuevas escrituras`() = runTest {
        val model = model(); runCurrent()
        for (changed in listOf(CartState.Ready(Cart("a", listOf(item(storeId = "other-store")))),
                CartState.SignedOut, CartState.Ready(Cart("b")))) {
            repository.states.value = CartState.Ready(original); runCurrent()
            repository.operation = {
                repository.states.value = CartState.Ready(Cart("a"))
                CartOperationResult.Updated(Cart("a"))
            }
            model.removeProduct("product"); runCurrent()
            val id = model.uiState.value.undoRemoval!!.id
            val calls = repository.calls.size
            repository.states.value = changed; runCurrent()
            model.undoRemoval(id); runCurrent()
            assertNull(model.uiState.value.undoRemoval)
            assertEquals(calls, repository.calls.size)
        }
    }

    @Test fun `deshacer respeta el rechazo de disponibilidad y no restaura una oferta agotada`() = runTest {
        val model = model(); runCurrent()
        repository.operation = {
            repository.states.value = CartState.Ready(Cart("a"))
            CartOperationResult.Updated(Cart("a"))
        }
        model.removeProduct("product"); runCurrent()
        val id = model.uiState.value.undoRemoval!!.id
        repository.operation = { CartOperationResult.OfferRejected(AddToCartRejectionReason.OUT_OF_STOCK) }
        model.undoRemoval(id); runCurrent()
        assertTrue(model.uiState.value.isEmpty)
        assertNull(model.uiState.value.undoRemoval)
        assertTrue(model.uiState.value.message!!.text.contains("agotado"))
    }

    @Test fun `deshacer no reemplaza un local que cambio durante la validacion`() = runTest {
        val model = model(); runCurrent()
        repository.operation = {
            repository.states.value = CartState.Ready(Cart("a"))
            CartOperationResult.Updated(Cart("a"))
        }
        model.removeProduct("product"); runCurrent()
        val id = model.uiState.value.undoRemoval!!.id
        val other = Cart("a", listOf(item(storeId = "other-store")))
        repository.operation = {
            repository.states.value = CartState.Ready(other)
            CartOperationResult.ConfirmationRequired("undo-conflict", other, item())
        }
        model.undoRemoval(id); runCurrent()
        assertEquals(other, model.uiState.value.cart)
        assertNull(model.uiState.value.confirmation)
        assertEquals(listOf("undo-conflict"), repository.cancelledTokens)
        assertTrue(model.uiState.value.message!!.text.contains("carrito cambió"))
    }

    @Test fun `el aviso tardio de agregar pertenece solo al intento que lo inicio`() = runTest {
        val gate = CompletableDeferred<CartOperationResult>()
        repository.operation = { gate.await() }
        val model = model(); runCurrent()
        model.addProduct("store", "product", feedbackKey = "detalle-a"); runCurrent()
        gate.complete(CartOperationResult.Updated(original)); runCurrent()
        val state = model.uiState.value
        assertEquals(CartUiMessageKind.Success, state.feedbackFor("detalle-a")?.kind)
        assertNull(state.feedbackFor(null))
        assertNull(state.feedbackFor("detalle-b"))

        repository.operation = { CartOperationResult.OfferNetworkError }
        model.addProduct("store", "other-product", feedbackKey = "detalle-b"); runCurrent()
        assertEquals(CartUiMessageKind.Error, model.uiState.value.feedbackFor("detalle-b")?.kind)
        assertNull(model.uiState.value.feedbackFor("detalle-a"))
    }

    @Test fun `renovar y confirmar cambio de local conserva el origen del aviso`() = runTest {
        val model = model(); runCurrent()
        repository.answer = confirmation()
        model.addProduct("other-store", "product", feedbackKey = "detalle-a"); runCurrent()
        repository.answer = confirmation().copy(token = "token-2")
        model.confirmStoreChange("token-1"); runCurrent()
        assertEquals("token-2", model.uiState.value.confirmation?.token)
        repository.answer = CartOperationResult.Updated(Cart("a", listOf(item(storeId = "other-store"))))
        model.confirmStoreChange("token-2"); runCurrent()
        assertEquals(CartUiMessageKind.Success, model.uiState.value.feedbackFor("detalle-a")?.kind)
        assertNull(model.uiState.value.feedbackFor("detalle-b"))
    }

    private fun model() = CartViewModel(repository, catalog).also { store.put("cart", it) }

    private fun confirmation() = CartOperationResult.ConfirmationRequired(
        "token-1", original, item(storeId = "other-store"),
    )

    private fun item(quantity: Int = 1, storeId: String = "store", price: Long = 1050) =
        CartProductSnapshot("business", storeId, "product", "Producto", price, quantity)
}

private class FakeCartCatalog : CatalogRepository {
    val products = MutableStateFlow<ApiResult<List<Product>>>(ApiResult.Success(emptyList()))
    var observations = 0
    var activeCollectors = 0
    var customRead: (() -> Flow<ApiResult<List<Product>>>)? = null
    override fun getProducts(businessId: String): Flow<ApiResult<List<Product>>> = flow {
        observations++; activeCollectors++
        try { emitAll(customRead?.invoke() ?: products) } finally { activeCollectors-- }
    }
    override fun getCategories(businessId: String): Flow<ApiResult<List<ProductCategory>>> = error("unused")
    override suspend fun saveCategory(category: ProductCategory): ApiResult<ProductCategory> = error("unused")
    override suspend fun toggleCategoryStatus(categoryId: String, isActive: Boolean): ApiResult<Unit> = error("unused")
    override suspend fun saveProduct(product: Product): ApiResult<Product> = error("unused")
    override suspend fun toggleProductStatus(productId: String, isActive: Boolean): ApiResult<Unit> = error("unused")
}

private class FakeCartRepository(initial: CartState) : CartRepository {
    val states = MutableStateFlow(initial)
    val calls = mutableListOf<String>()
    val cancelledTokens = mutableListOf<String>()
    var answer: CartOperationResult = CartOperationResult.Updated(Cart("a"))
    var operation: suspend () -> CartOperationResult = { answer }
    var failReading = false
    var observations = 0
    var activeCollectors = 0

    override fun observeCart(): Flow<CartState> = flow {
        observations++
        activeCollectors++
        try {
            if (failReading) error("lectura simulada")
            emitAll(states)
        } finally {
            activeCollectors--
        }
    }

    override suspend fun addProduct(storeId: String, productId: String, quantity: Int): CartOperationResult {
        calls += "add:$storeId:$productId:$quantity"
        return operation()
    }

    override suspend fun changeQuantity(productId: String, quantity: Int): CartOperationResult {
        calls += "quantity:$productId:$quantity"
        return operation()
    }

    override suspend fun removeProduct(productId: String): CartOperationResult {
        calls += "remove:$productId"
        return operation()
    }

    override suspend fun confirmStoreChange(token: String): CartOperationResult {
        calls += "confirm:$token"
        return operation()
    }

    override suspend fun cancelStoreChange(token: String): Boolean {
        cancelledTokens += token
        return true
    }
}
