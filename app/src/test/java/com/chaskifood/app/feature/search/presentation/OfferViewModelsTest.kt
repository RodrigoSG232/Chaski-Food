package com.chaskifood.app.feature.search.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.chaskifood.app.feature.discover.domain.AvailableStoresRepository
import com.chaskifood.app.feature.discover.domain.AvailableStoresState
import com.chaskifood.app.feature.discover.domain.DiscoverableStore
import com.chaskifood.app.feature.discover.domain.SelectedDeliveryAddress
import com.chaskifood.app.feature.search.domain.OfferCategory
import com.chaskifood.app.feature.search.domain.StoreOffer
import com.chaskifood.app.feature.search.domain.StoreOfferProduct
import com.chaskifood.app.feature.search.domain.StoreOfferRepository
import com.chaskifood.app.feature.search.domain.StoreOfferState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OfferViewModelsTest {
    private val dispatcher = StandardTestDispatcher()
    private val viewModels = ViewModelStore()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() {
        viewModels.clear()
        Dispatchers.resetMain()
    }

    @Test
    fun `busqueda combina ofertas disponibles y filtra texto`() = runTest {
        val first = store("store-1", "Miraflores")
        val second = store("store-2", "Centro")
        val available = FakeAvailableStores(ready(first, second))
        val offers = FakeStoreOffers().apply {
            state("store-1").value = StoreOfferState.Ready(offer(first, "Ceviche", "category-1"))
            state("store-2").value = StoreOfferState.Ready(offer(second, "Suspiro", "category-2"))
        }
        val model = OfferSearchViewModel(feedOf(available, offers)).also { viewModels.put("search", it) }
        runCurrent()

        model.updateQuery("suspiro")
        runCurrent()

        val content = model.uiState.value as OfferSearchUiState.Content
        assertEquals(listOf("Suspiro"), content.results.products.map { it.name })
        assertEquals(listOf("store-2"), content.results.stores.map { it.id })
    }

    @Test
    fun `filtros aplicados sobreviven a cambios de texto y de oferta y el borrador invalido nunca se aplica`() = runTest {
        val first = store("store-1", "Miraflores")
        val second = store("store-2", "Centro")
        val available = FakeAvailableStores(ready(first, second))
        val offers = FakeStoreOffers().apply {
            state("store-1").value = StoreOfferState.Ready(offer(first, "Ceviche", "category-1"))
            state("store-2").value = StoreOfferState.Ready(offer(second, "Suspiro", "category-2"))
        }
        val model = OfferSearchViewModel(feedOf(available, offers)).also { viewModels.put("search", it) }
        runCurrent()
        val cheap = com.chaskifood.app.feature.search.domain.OfferFilters(maxPriceCents = 1000)
        assertEquals(0, model.previewCount(null, cheap)) // both products cost S/ 15.00
        model.applyFilters("category-1", com.chaskifood.app.feature.search.domain.OfferFilters(minPriceCents = 2000, maxPriceCents = 1000))
        runCurrent()
        assertEquals(2, (model.uiState.value as OfferSearchUiState.Content).results.products.size) // invalid draft ignored

        val sorted = com.chaskifood.app.feature.search.domain.OfferFilters(sort = com.chaskifood.app.feature.search.domain.OfferSort.PRICE_DESC)
        model.applyFilters("category-1", sorted); model.updateQuery("cev"); runCurrent()
        var content = model.uiState.value as OfferSearchUiState.Content
        assertEquals(sorted, content.filters); assertEquals(listOf("Ceviche"), content.results.products.map { it.name })

        offers.state("store-1").value = StoreOfferState.Ready(offer(first, "Ceviche mixto", "category-9")) // category disappears
        runCurrent()
        content = model.uiState.value as OfferSearchUiState.Content
        assertEquals(null, content.selectedCategoryId); assertEquals(sorted, content.filters)

        model.resetFilters(); runCurrent()
        content = model.uiState.value as OfferSearchUiState.Content
        assertEquals(com.chaskifood.app.feature.search.domain.OfferFilters(), content.filters)
    }

    @Test
    fun `categoria abierta desde Inicio se aplica y conserva precio y orden elegidos`() = runTest {
        val first = store("store-1", "Miraflores")
        val offers = FakeStoreOffers().apply { state("store-1").value = StoreOfferState.Ready(offer(first, "Ceviche", "category-1")) }
        val model = OfferSearchViewModel(feedOf(FakeAvailableStores(ready(first)), offers)).also { viewModels.put("search", it) }
        runCurrent()
        val chosen = com.chaskifood.app.feature.search.domain.OfferFilters(maxPriceCents = 5000,
            sort = com.chaskifood.app.feature.search.domain.OfferSort.PRICE_ASC)
        model.applyFilters(null, chosen); model.openCategory("category-1"); runCurrent()
        val content = model.uiState.value as OfferSearchUiState.Content
        assertEquals("category-1", content.selectedCategoryId); assertEquals(chosen, content.filters)
        assertEquals(listOf("Ceviche"), content.results.products.map { it.name })
        assertEquals(emptyList<Any>(), content.featured) // no product was highlighted by its store
    }

    @Test
    fun `busqueda reacciona si el local deja de estar disponible`() = runTest {
        val store = store("store-1", "Miraflores")
        val available = FakeAvailableStores(ready(store))
        val offers = FakeStoreOffers().apply {
            state(store.id).value = StoreOfferState.Ready(offer(store, "Ceviche", "category-1"))
        }
        val model = OfferSearchViewModel(feedOf(available, offers)).also { viewModels.put("search", it) }
        runCurrent()
        assertEquals(1, (model.uiState.value as OfferSearchUiState.Content).results.stores.size)

        available.states.value = ready()
        runCurrent()

        val content = model.uiState.value as OfferSearchUiState.Content
        assertTrue(content.results.stores.isEmpty())
        assertTrue(content.results.products.isEmpty())
    }

    @Test
    fun `HU27 las puntuaciones se leen en un lote, solo con oferta vigente, y un fallo no bloquea la oferta`() = runTest {
        val first = store("store-1", "Miraflores"); val second = store("store-2", "Centro")
        val offers = FakeStoreOffers().apply {
            state("store-1").value = StoreOfferState.Ready(offer(first, "Ceviche", "category-1"))
            state("store-2").value = StoreOfferState.Ready(offer(second, "Suspiro", "category-2"))
        }
        val calls = mutableListOf<List<String>>()
        val reader = com.chaskifood.app.feature.rating.domain.StoreRatingsReader { ids -> calls += ids
            mapOf("store-1" to com.chaskifood.app.feature.rating.domain.StoreRating("store-1", 3, 4.3),
                "store-2" to com.chaskifood.app.feature.rating.domain.StoreRating("store-2", 0, null)) }
        val model = OfferSearchViewModel(feedOf(FakeAvailableStores(ready(first, second)), offers), reader).also { viewModels.put("rated", it) }
        runCurrent()
        model.updateQuery("c"); runCurrent()
        val content = model.uiState.value as OfferSearchUiState.Content
        assertEquals(1, calls.size); assertEquals(setOf("store-1", "store-2"), calls.single().toSet())
        assertEquals(4.3, content.ratings["store-1"]!!.average!!, 0.0); assertEquals(0, content.ratings["store-2"]!!.count)
        val failing = OfferSearchViewModel(feedOf(FakeAvailableStores(ready(first)), offers),
            com.chaskifood.app.feature.rating.domain.StoreRatingsReader { null }).also { viewModels.put("failing", it) }
        runCurrent()
        val shown = failing.uiState.value as OfferSearchUiState.Content
        assertTrue(shown.ratings.isEmpty()); assertEquals(1, shown.results.stores.size) // offer still shown
    }

    @Test
    fun `busqueda distingue direccion requerida y error`() = runTest {
        val available = FakeAvailableStores(AvailableStoresState.AddressRequired)
        val model = OfferSearchViewModel(feedOf(available, FakeStoreOffers())).also { viewModels.put("search", it) }
        runCurrent()
        assertTrue(model.uiState.value is OfferSearchUiState.AddressRequired)

        available.states.value = AvailableStoresState.Error("Sin conexión")
        runCurrent()
        assertEquals("Sin conexión", (model.uiState.value as OfferSearchUiState.Error).message)
    }

    @Test
    fun `oferta del local usa storeId de navegacion y conserva actualizaciones`() = runTest {
        val repository = FakeStoreOffers()
        val model = StoreOfferViewModel(
            SavedStateHandle(mapOf("storeId" to "store-1")),
            feedOf(FakeAvailableStores(AvailableStoresState.Loading), repository),
        ).also { viewModels.put("store", it) }
        runCurrent()
        assertEquals("store-1", repository.lastObservedId)

        val store = store("store-1", "Miraflores")
        repository.state("store-1").value = StoreOfferState.Ready(offer(store, "Ceviche", "category-1"))
        runCurrent()
        assertEquals("Ceviche", (model.uiState.value as StoreOfferUiState.Success).offer.products.single().name)

        repository.state("store-1").value = StoreOfferState.StoreUnavailable("Local cerrado")
        runCurrent()
        assertEquals("Local cerrado", (model.uiState.value as StoreOfferUiState.Unavailable).message)
    }

    @Test
    fun `detalle encuentra el producto solicitado dentro de la oferta vigente`() = runTest {
        val repository = FakeStoreOffers()
        val store = store("store-1", "Miraflores")
        repository.state(store.id).value = StoreOfferState.Ready(offer(store, "Ceviche", "category-1"))
        val model = ProductDetailViewModel(
            SavedStateHandle(
                mapOf("storeId" to store.id, "productId" to "product-Ceviche"),
            ),
            feedOf(FakeAvailableStores(AvailableStoresState.Loading), repository),
        ).also { viewModels.put("detail", it) }
        runCurrent()

        assertEquals("Ceviche", (model.uiState.value as ProductDetailUiState.Success).product.name)
        assertEquals("store-1", repository.lastObservedId)
    }

    @Test
    fun `detalle deja de exponer un producto que ya no esta disponible`() = runTest {
        val repository = FakeStoreOffers()
        val store = store("store-1", "Miraflores")
        repository.state(store.id).value = StoreOfferState.Ready(offer(store, "Ceviche", "category-1"))
        val model = ProductDetailViewModel(
            SavedStateHandle(mapOf("storeId" to store.id, "productId" to "product-Ceviche")),
            feedOf(FakeAvailableStores(AvailableStoresState.Loading), repository),
        ).also { viewModels.put("detail-unavailable", it) }
        runCurrent()

        repository.state(store.id).value = StoreOfferState.Ready(
            StoreOffer(store, emptyList(), emptyList()),
        )
        runCurrent()

        assertTrue(model.uiState.value is ProductDetailUiState.Unavailable)
    }

    private fun ready(vararg stores: DiscoverableStore) = AvailableStoresState.Ready(
        SelectedDeliveryAddress("address-1", "Casa", "Av. Principal"),
        stores.toList(),
    )

    private fun store(id: String, name: String) = DiscoverableStore(
        id = id,
        businessId = "business-$id",
        businessName = "Negocio $name",
        businessCategory = "Restaurante",
        name = name,
        address = "Av. $name",
        phone = "999888777",
        distanceKm = 1.0,
    )

    private fun offer(store: DiscoverableStore, productName: String, categoryId: String) = StoreOffer(
        store = store,
        categories = listOf(OfferCategory(categoryId, "Categoría $categoryId", 0)),
        products = listOf(StoreOfferProduct(
            id = "product-$productName",
            businessId = store.businessId,
            storeId = store.id,
            storeName = store.name,
            categoryId = categoryId,
            categoryName = "Categoría $categoryId",
            name = productName,
            description = "Descripción",
            price = 15.0,
            imageUrl = null,
            prepTimeMinutes = 20,
        )),
    )
}

private class FakeAvailableStores(initial: AvailableStoresState) : AvailableStoresRepository {
    val states = MutableStateFlow(initial)
    override fun observeAvailableStores(): Flow<AvailableStoresState> = states
}

private class FakeStoreOffers : StoreOfferRepository {
    private val states = mutableMapOf<String, MutableStateFlow<StoreOfferState>>()
    var lastObservedId: String? = null
    fun state(storeId: String) = states.getOrPut(storeId) {
        MutableStateFlow<StoreOfferState>(StoreOfferState.Loading)
    }
    override fun observeStoreOffer(storeId: String): Flow<StoreOfferState> {
        lastObservedId = storeId
        return state(storeId)
    }
}

/** Real feed wiring with an always-online network and no cache (offline behaviour is covered by CachingOfferFeedTest). */
private fun feedOf(available: AvailableStoresRepository, offers: StoreOfferRepository) =
    com.chaskifood.app.feature.search.data.CachingOfferFeed(available, offers, NoCache, AlwaysOnline, NoContext)

private object AlwaysOnline : com.chaskifood.app.core.network.NetworkStatus {
    override val online: Flow<Boolean> = MutableStateFlow(true)
}
private object NoContext : com.chaskifood.app.feature.search.domain.OfferCacheContext {
    override suspend fun current(): Pair<String, String>? = null
}
private object NoCache : com.chaskifood.app.feature.search.domain.OfferCacheRepository {
    override suspend fun save(ownerUid: String, addressId: String, addressVersion: Long, offers: List<StoreOffer>, now: Long) = Unit
    override suspend fun load(ownerUid: String, addressId: String, now: Long) = com.chaskifood.app.feature.search.domain.CacheLookup.None
    override suspend fun invalidateIfStale(ownerUid: String, addressId: String, addressVersion: Long) = Unit
    override suspend fun prune(now: Long) = 0
    override suspend fun invalidate(ownerUid: String) = Unit
}
