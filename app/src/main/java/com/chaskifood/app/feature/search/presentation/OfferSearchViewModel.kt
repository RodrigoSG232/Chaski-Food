package com.chaskifood.app.feature.search.presentation

import com.chaskifood.app.feature.search.domain.OfferFilters
import com.chaskifood.app.feature.search.domain.filteredBy
import com.chaskifood.app.feature.search.domain.StoreOfferProduct
import com.chaskifood.app.feature.search.domain.featuredCount
import com.chaskifood.app.feature.search.domain.featuredOffers
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chaskifood.app.feature.search.domain.OfferCategory
import com.chaskifood.app.feature.search.domain.OfferSearchResults
import com.chaskifood.app.feature.search.domain.StoreOffer
import com.chaskifood.app.feature.search.domain.OfferFeed
import com.chaskifood.app.feature.search.domain.OfferFeedState
import com.chaskifood.app.feature.search.domain.OfferFreshness
import com.chaskifood.app.feature.search.domain.searchStoreOffers
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface OfferSearchUiState {
    data object Loading : OfferSearchUiState
    data object SignedOut : OfferSearchUiState
    data object AddressRequired : OfferSearchUiState
    data class Content(
        val query: String,
        val selectedCategoryId: String?,
        val categories: List<OfferCategory>,
        val results: OfferSearchResults,
        /** HU13: filters currently APPLIED to [results] (the sheet edits a separate draft). */
        val filters: OfferFilters = OfferFilters(),
        /** HU12 (Inicio D): featured offers of the same loaded data, and their total for "Ver todos". */
        val featured: List<StoreOfferProduct> = emptyList(),
        val featuredTotal: Int = 0,
        /** HU30: Live, or a marked public snapshot (purchase actions disabled until a new server read completes). */
        val freshness: OfferFreshness = OfferFreshness.Live,
        /** HU30: every store of the loaded offer (Inicio lists them from here while a snapshot is shown). */
        val stores: List<com.chaskifood.app.feature.discover.domain.DiscoverableStore> = emptyList(),
        /** HU27: only with a LIVE offer (a cached offer shows no rating instead of an old one). */
        val ratings: Map<String, com.chaskifood.app.feature.rating.domain.StoreRating> = emptyMap(),
    ) : OfferSearchUiState
    /** HU30: no connection and no usable snapshot ([expired]: older than 24 h, removed). */
    data class Offline(val expired: Boolean) : OfferSearchUiState
    data class Error(val message: String) : OfferSearchUiState
}

@HiltViewModel
class OfferSearchViewModel @Inject constructor(
    private val offerFeed: OfferFeed,
    private val ratingsReader: com.chaskifood.app.feature.rating.domain.StoreRatingsReader =
        com.chaskifood.app.feature.rating.domain.StoreRatingsReader { null },
) : ViewModel() {
    private var ratings: Map<String, com.chaskifood.app.feature.rating.domain.StoreRating> = emptyMap()
    private var ratingsFor: Set<String> = emptySet()

    private val _uiState = MutableStateFlow<OfferSearchUiState>(OfferSearchUiState.Loading)
    val uiState: StateFlow<OfferSearchUiState> = _uiState.asStateFlow()

    private var query = ""
    private var selectedCategoryId: String? = null
    private var filters = OfferFilters()
    private var offers: List<StoreOffer> = emptyList()
    private var hasOffersSnapshot = false
    private var freshness: OfferFreshness = OfferFreshness.Live
    private var observation: Job? = null

    init {
        load()
    }

    fun updateQuery(value: String) {
        query = value
        publishContent()
    }

    fun selectCategory(categoryId: String?) {
        selectedCategoryId = categoryId
        publishContent()
    }

    fun retry() = load()

    /** HU13: applies the draft edited in the filter sheet; an invalid range is never applied. */
    fun applyFilters(categoryId: String?, draft: OfferFilters) {
        if (!draft.isRangeValid) return
        selectedCategoryId = categoryId
        filters = draft
        publishContent()
    }

    /** HU12: a category chosen in Inicio is really applied; price range and sort chosen by the buyer are kept. */
    fun openCategory(categoryId: String) = applyFilters(categoryId, filters)

    fun resetFilters() {
        selectedCategoryId = null
        filters = OfferFilters()
        publishContent()
    }

    /** Number of products the draft would show, computed with the same domain rules (shown in "Ver N resultados"). */
    fun previewCount(categoryId: String?, draft: OfferFilters): Int =
        if (!hasOffersSnapshot || !draft.isRangeValid) 0
        else searchStoreOffers(offers, query, categoryId).filteredBy(draft).products.size

    private fun load() {
        observation?.cancel()
        offers = emptyList()
        hasOffersSnapshot = false
        _uiState.value = OfferSearchUiState.Loading
        observation = viewModelScope.launch {
            try {
                offerFeed.observeOffers().collect { state ->
                    when (state) {
                        OfferFeedState.Loading -> show(OfferSearchUiState.Loading)
                        OfferFeedState.SignedOut -> show(OfferSearchUiState.SignedOut)
                        OfferFeedState.AddressRequired -> show(OfferSearchUiState.AddressRequired)
                        is OfferFeedState.Offline -> show(OfferSearchUiState.Offline(state.expired))
                        is OfferFeedState.Error -> show(OfferSearchUiState.Error(state.message))
                        is OfferFeedState.Ready -> {
                            offers = state.offers
                            freshness = state.freshness
                            hasOffersSnapshot = true
                            if (selectedCategoryId != null && offers.none { offer ->
                                    offer.categories.any { it.id == selectedCategoryId }
                                }
                            ) selectedCategoryId = null
                            publishContent()
                            val ids = offers.map { it.store.id }.toSet()
                            if (freshness == OfferFreshness.Live && ids != ratingsFor)
                                ratingsReader.ratings(ids.toList())?.let { ratings = it; ratingsFor = ids; publishContent() }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiState.value = OfferSearchUiState.Error("No se pudo consultar la oferta disponible.")
            }
        }
    }

    /** A non-content state also drops the previous snapshot, so the filter preview never counts stale data. */
    private fun show(state: OfferSearchUiState) {
        hasOffersSnapshot = false
        offers = emptyList()
        _uiState.value = state
    }

    private fun publishContent() {
        if (!hasOffersSnapshot) return
        val categories = offers.flatMap { it.categories }
            .distinctBy { it.id }
            .sortedWith(compareBy(OfferCategory::displayOrder, OfferCategory::name))
        _uiState.value = OfferSearchUiState.Content(
            query = query,
            selectedCategoryId = selectedCategoryId,
            categories = categories,
            results = searchStoreOffers(offers, query, selectedCategoryId).filteredBy(filters),
            filters = filters,
            featured = featuredOffers(offers),
            featuredTotal = featuredCount(offers),
            freshness = freshness,
            stores = offers.map { it.store },
            ratings = if (freshness == OfferFreshness.Live) ratings else emptyMap(),
        )
    }
}
