package com.chaskifood.app.feature.discover.domain

import kotlinx.coroutines.flow.Flow

data class SelectedDeliveryAddress(
    val id: String,
    val label: String,
    val addressText: String,
    /** HU30: server version (updatedAt) of the address; a cached offer of another version is never reused. */
    val version: Long = 0L,
)

sealed interface AvailableStoresState {
    data object Loading : AvailableStoresState
    data object SignedOut : AvailableStoresState
    data object AddressRequired : AvailableStoresState
    data class Ready(
        val selectedAddress: SelectedDeliveryAddress,
        val stores: List<DiscoverableStore>,
    ) : AvailableStoresState
    data class Error(val message: String) : AvailableStoresState
}

interface AvailableStoresRepository {
    /** Se recalcula al cambiar la sesión, las direcciones o la selección local. */
    fun observeAvailableStores(): Flow<AvailableStoresState>
}
