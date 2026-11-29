package com.chaskifood.app.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import javax.inject.Inject
import javax.inject.Singleton

/**
 * HU30: local signal "the device has a validated network". It only decides whether a FAILED authoritative read may fall
 * back to the public offer cache (transient loss) or must be shown as an error (server/auth problem while online).
 * Being online never means the data is fresh: freshness comes only from a completed server read.
 */
interface NetworkStatus {
    val online: Flow<Boolean>
}

@Singleton
class ConnectivityNetworkStatus @Inject constructor(@ApplicationContext context: Context) : NetworkStatus {
    private val manager = context.getSystemService(ConnectivityManager::class.java)

    override val online: Flow<Boolean> = callbackFlow {
        fun current(): Boolean = manager?.getNetworkCapabilities(manager.activeNetwork)?.let {
            it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } ?: false
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { trySend(current()) }
            override fun onLost(network: Network) { trySend(current()) }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { trySend(current()) }
        }
        trySend(current())
        if (manager == null) { awaitClose { }; return@callbackFlow }
        manager.registerDefaultNetworkCallback(callback)
        awaitClose { manager.unregisterNetworkCallback(callback) }
    }.distinctUntilChanged()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class NetworkStatusModule {
    @Binds @Singleton abstract fun bindNetworkStatus(impl: ConnectivityNetworkStatus): NetworkStatus
}
