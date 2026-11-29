package com.chaskifood.app.core.sync

import android.content.Context
import com.chaskifood.app.core.access.data.AccessCoroutineScope
import com.chaskifood.app.feature.cart.data.CartSessionSource
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.Multibinds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * HU31: each feature contributes its own background work (no generic request queue). Contributors are told when the
 * app starts and when the signed-in account changes, so work that must survive restarts or a re-login is scheduled again.
 */
interface SyncContributor {
    fun onAppStart(context: Context)
    suspend fun onSession(context: Context, uid: String?)
}

@Singleton
class SyncScheduler @Inject internal constructor(
    @ApplicationContext private val context: Context,
    private val sessions: CartSessionSource,
    private val contributors: Set<@JvmSuppressWildcards SyncContributor>,
    @AccessCoroutineScope private val scope: CoroutineScope,
) {
    private var started = false
    fun start() {
        if (started) return
        started = true
        contributors.forEach { runCatching { it.onAppStart(context) } }
        scope.launch {
            sessions.sessions.map { it.uid }.distinctUntilChanged().collectLatest { uid ->
                contributors.forEach { runCatching { it.onSession(context, uid) } }
            }
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class SyncModule {
    @Multibinds abstract fun contributors(): Set<SyncContributor>
}
