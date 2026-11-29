package com.chaskifood.app.feature.discover.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chaskifood.app.feature.discover.domain.AvailableStoresRepository
import com.chaskifood.app.feature.discover.domain.AvailableStoresState
import com.chaskifood.app.feature.discover.domain.DiscoverableStore
import com.chaskifood.app.feature.discover.domain.SelectedDeliveryAddress
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface AvailableStoresUiState {
    data object Loading : AvailableStoresUiState
    data object SignedOut : AvailableStoresUiState
    data object AddressRequired : AvailableStoresUiState
    data class Empty(val selectedAddress: SelectedDeliveryAddress) : AvailableStoresUiState
    data class Success(
        val selectedAddress: SelectedDeliveryAddress,
        val stores: List<DiscoverableStore>,
        /** HU27: real public aggregates; absent when unknown (never invented). */
        val ratings: Map<String, com.chaskifood.app.feature.rating.domain.StoreRating> = emptyMap(),
    ) : AvailableStoresUiState
    data class Error(val message: String) : AvailableStoresUiState
}

@HiltViewModel
class AvailableStoresViewModel @Inject constructor(
    private val repository: AvailableStoresRepository,
    private val ratingsReader: com.chaskifood.app.feature.rating.domain.StoreRatingsReader =
        com.chaskifood.app.feature.rating.domain.StoreRatingsReader { null },
) : ViewModel() {
    private var ratings: Map<String, com.chaskifood.app.feature.rating.domain.StoreRating> = emptyMap()
    private var ratingsFor: Set<String> = emptySet()

    private val _uiState = MutableStateFlow<AvailableStoresUiState>(AvailableStoresUiState.Loading)
    val uiState: StateFlow<AvailableStoresUiState> = _uiState.asStateFlow()

    private var observation: Job? = null

    init {
        load()
    }

    fun retry() = load()

    private fun load() {
        observation?.cancel()
        _uiState.value = AvailableStoresUiState.Loading
        observation = viewModelScope.launch {
            try {
                repository.observeAvailableStores().collectLatest { state ->
                    val ui = state.toUiState()
                    _uiState.value = if (ui is AvailableStoresUiState.Success) ui.copy(ratings = ratings) else ui
                    if (ui is AvailableStoresUiState.Success) {
                        val ids = ui.stores.map { it.id }.toSet()
                        // One batched read per distinct store set (the minute ticker re-emits the same list).
                        if (ids != ratingsFor) ratingsReader.ratings(ids.toList())?.let { ratings = it; ratingsFor = ids }
                        (_uiState.value as? AvailableStoresUiState.Success)?.let { _uiState.value = it.copy(ratings = ratings) }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiState.value = AvailableStoresUiState.Error(
                    "No se pudieron consultar los locales disponibles.",
                )
            }
        }
    }
}

private fun AvailableStoresState.toUiState(): AvailableStoresUiState = when (this) {
    AvailableStoresState.Loading -> AvailableStoresUiState.Loading
    AvailableStoresState.SignedOut -> AvailableStoresUiState.SignedOut
    AvailableStoresState.AddressRequired -> AvailableStoresUiState.AddressRequired
    is AvailableStoresState.Error -> AvailableStoresUiState.Error(message)
    is AvailableStoresState.Ready -> if (stores.isEmpty()) {
        AvailableStoresUiState.Empty(selectedAddress)
    } else {
        AvailableStoresUiState.Success(selectedAddress, stores)
    }
}
