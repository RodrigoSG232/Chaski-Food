package com.chaskifood.app.feature.search.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chaskifood.app.feature.search.domain.StoreOffer
import com.chaskifood.app.feature.search.domain.OfferFeed
import com.chaskifood.app.feature.search.domain.OfferFreshness
import com.chaskifood.app.feature.search.domain.StoreFeedState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface StoreOfferUiState {
    data object Loading : StoreOfferUiState
    data class Success(val offer: StoreOffer, val freshness: OfferFreshness = OfferFreshness.Live,
        val rating: com.chaskifood.app.feature.rating.domain.StoreRating? = null) : StoreOfferUiState
    data class Offline(val expired: Boolean) : StoreOfferUiState
    data class Unavailable(val message: String) : StoreOfferUiState
    data class Error(val message: String) : StoreOfferUiState
}

@HiltViewModel
class StoreOfferViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val offerFeed: OfferFeed,
    private val ratingsReader: com.chaskifood.app.feature.rating.domain.StoreRatingsReader =
        com.chaskifood.app.feature.rating.domain.StoreRatingsReader { null },
) : ViewModel() {
    private var rating: com.chaskifood.app.feature.rating.domain.StoreRating? = null
    val storeId: String = savedStateHandle.get<String>("storeId").orEmpty()

    private val _uiState = MutableStateFlow<StoreOfferUiState>(StoreOfferUiState.Loading)
    val uiState: StateFlow<StoreOfferUiState> = _uiState.asStateFlow()
    private var observation: Job? = null

    init {
        load()
    }

    fun retry() {
        load()
    }

    private fun load() {
        observation?.cancel()
        _uiState.value = StoreOfferUiState.Loading
        observation = viewModelScope.launch {
            try {
                offerFeed.observeStore(storeId).collect { state ->
                    _uiState.value = when (state) {
                        StoreFeedState.Loading -> StoreOfferUiState.Loading
                        is StoreFeedState.Ready -> {
                            if (state.freshness == OfferFreshness.Live && rating == null)
                                rating = ratingsReader.ratings(listOf(storeId))?.get(storeId)
                            StoreOfferUiState.Success(state.offer, state.freshness,
                                rating.takeIf { state.freshness == OfferFreshness.Live })
                        }
                        is StoreFeedState.Unavailable -> StoreOfferUiState.Unavailable(state.message)
                        is StoreFeedState.Offline -> StoreOfferUiState.Offline(state.expired)
                        is StoreFeedState.Error -> StoreOfferUiState.Error(state.message)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiState.value = StoreOfferUiState.Error("No se pudo consultar la oferta del local.")
            }
        }
    }
}
