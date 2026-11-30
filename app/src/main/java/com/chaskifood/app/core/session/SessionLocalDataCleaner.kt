package com.chaskifood.app.core.session

import android.content.Context
import com.chaskifood.app.core.firebase.FirestoreCachePolicy
import com.chaskifood.app.feature.address.data.local.AddressSelectionStore
import com.google.firebase.firestore.FirebaseFirestore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * D-D4 (HU30): local isolation on an EXPLICIT sign-out (not on process death, lost connectivity, expiry or revocation,
 * which keep local data hidden behind the access checks). It never deletes remote data or Auth accounts, and it keeps
 * what a recovery still needs: the UID-scoped cart, uncertain checkout intents, pending commercial attempts and the
 * pending FCM revocation (handled by the notification layer).
 */
@Singleton
class SessionLocalDataCleaner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val firestore: FirebaseFirestore,
    private val addressSelection: AddressSelectionStore,
    private val accountScopedStores: Set<@JvmSuppressWildcards AccountScopedStore>,
) {
    /**
     * Before signing out: bounded wait for pending Firestore writes. Only a confirmed "no pending writes" allows the
     * next cold start to clear the legacy on-disk cache (D-D2). Offline it never blocks the sign-out.
     */
    suspend fun beforeSignOut() {
        // Reset first: a cancelled or crashed check must never leave the "clean" mark of an EARLIER sign-out in place
        // (that would allow clearing the legacy cache while this session still has pending writes).
        FirestoreCachePolicy.recordSignOut(context, noPendingWrites = false)
        val confirmed = try {
            withTimeoutOrNull(PENDING_WRITES_TIMEOUT_MILLIS) { firestore.waitForPendingWrites().await(); true } ?: false
        } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { false }
        FirestoreCachePolicy.recordSignOut(context, confirmed)
    }

    /** After the SDK signed out: remove what belonged to the previous account and must not be reused. */
    suspend fun afterSignOut(uid: String) {
        runCatching { addressSelection.select(uid, null) }
        accountScopedStores.forEach { store -> runCatching { store.clearAccount(uid) } }
    }

    private companion object { const val PENDING_WRITES_TIMEOUT_MILLIS = 3_000L }
}

/** A local store holding data of one account that must be removed on explicit sign-out (e.g. the public offer cache). */
interface AccountScopedStore {
    suspend fun clearAccount(uid: String)
}
