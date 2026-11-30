package com.chaskifood.app.feature.search.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chaskifood.app.feature.search.domain.StoreOfferProduct
import com.chaskifood.app.feature.search.domain.OfferFeed
import com.chaskifood.app.feature.search.domain.OfferFreshness
import com.chaskifood.app.feature.search.domain.StoreFeedState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface ProductDetailUiState {
    data object Loading : ProductDetailUiState
    data class Success(val product: StoreOfferProduct, val freshness: OfferFreshness = OfferFreshness.Live) : ProductDetailUiState
    data class Offline(val expired: Boolean) : ProductDetailUiState
    data class Unavailable(val message: String) : ProductDetailUiState
    data class Error(val message: String) : ProductDetailUiState
}

@HiltViewModel
class ProductDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val offerFeed: OfferFeed,
) : ViewModel() {
    private val storeId = savedStateHandle.get<String>("storeId").orEmpty()
    private val productId = savedStateHandle.get<String>("productId").orEmpty()

    private val _uiState = MutableStateFlow<ProductDetailUiState>(ProductDetailUiState.Loading)
    val uiState: StateFlow<ProductDetailUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            try {
                offerFeed.observeStore(storeId).collect { state ->
                    _uiState.value = when (state) {
                        StoreFeedState.Loading -> ProductDetailUiState.Loading
                        is StoreFeedState.Ready -> state.offer.products
                            .firstOrNull { it.id == productId }
                            ?.let { ProductDetailUiState.Success(it, state.freshness) }
                            ?: ProductDetailUiState.Unavailable(
                                if (state.freshness == OfferFreshness.Live) "Este producto ya no está disponible en el local."
                                else "Este producto no está en la información guardada. Conéctate para consultarlo.",
                            )
                        is StoreFeedState.Unavailable -> ProductDetailUiState.Unavailable(state.message)
                        is StoreFeedState.Offline -> ProductDetailUiState.Offline(state.expired)
                        is StoreFeedState.Error -> ProductDetailUiState.Error(state.message)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiState.value = ProductDetailUiState.Error("No se pudo consultar el producto.")
            }
        }
    }
}
