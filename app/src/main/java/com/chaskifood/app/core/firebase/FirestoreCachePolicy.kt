package com.chaskifood.app.core.firebase

import android.content.Context
import android.content.pm.PackageManager
import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.memoryCacheSettings
import com.google.firebase.firestore.firestoreSettings

/**
 * D-D2 (HU30): Firestore keeps no private data on disk. It must run before the first Firestore use (Hilt providers are
 * lazy and FirebaseRuntime.configure() runs first in Application.onCreate).
 *
 * The SDK only allows clearPersistence() on an instance that has not started, and it also DISCARDS pending writes, so
 * the legacy on-disk cache is cleared only when no pending write can be lost:
 *  - a fresh install of this version (there is no legacy cache), or
 *  - a cold start without a signed-in user whose last explicit sign-out confirmed waitForPendingWrites().
 * Otherwise this session keeps the legacy persistent cache (pending writes still synchronize) and the transition is
 * retried at the next clean cold start. The "cleared" mark is stored only after clearPersistence() really succeeded.
 * clearPersistence() deletes the SDK's files; it is not a secure wipe of the storage medium.
 */
internal object FirestoreCachePolicy {
    private const val PREFS = "firestore_cache_policy"
    private const val LEGACY_CLEARED = "legacy_cleared"
    private const val CLEAN_SIGN_OUT = "clean_sign_out"

    enum class Mode { MEMORY, MEMORY_AFTER_LEGACY_CLEAR, LEGACY_PERSISTENT }

    /** Pure decision, unit-tested. */
    fun decide(legacyCleared: Boolean, freshInstall: Boolean, cleanSignOut: Boolean, signedIn: Boolean): Mode = when {
        legacyCleared -> Mode.MEMORY
        freshInstall && !signedIn -> Mode.MEMORY_AFTER_LEGACY_CLEAR
        cleanSignOut && !signedIn -> Mode.MEMORY_AFTER_LEGACY_CLEAR
        else -> Mode.LEGACY_PERSISTENT
    }

    fun apply(app: FirebaseApp, firestore: FirebaseFirestore, signedIn: Boolean) {
        val context = app.applicationContext
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        when (decide(prefs.getBoolean(LEGACY_CLEARED, false), isFreshInstall(context), prefs.getBoolean(CLEAN_SIGN_OUT, false), signedIn)) {
            Mode.MEMORY -> firestore.firestoreSettings = firestoreSettings { setLocalCacheSettings(memoryCacheSettings {}) }
            Mode.MEMORY_AFTER_LEGACY_CLEAR -> {
                firestore.firestoreSettings = firestoreSettings { setLocalCacheSettings(memoryCacheSettings {}) }
                firestore.clearPersistence().addOnSuccessListener {
                    prefs.edit().putBoolean(LEGACY_CLEARED, true).remove(CLEAN_SIGN_OUT).commit()
                }
            }
            Mode.LEGACY_PERSISTENT -> Unit // keep the SDK default for this session; pending writes are not lost
        }
    }

    /** Called by the explicit sign-out with the result of waitForPendingWrites() (bounded by a timeout). */
    fun recordSignOut(context: Context, noPendingWrites: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(CLEAN_SIGN_OUT, noPendingWrites).commit()
    }

    private fun isFreshInstall(context: Context): Boolean = try {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        info.firstInstallTime == info.lastUpdateTime
    } catch (_: PackageManager.NameNotFoundException) { false }
}
