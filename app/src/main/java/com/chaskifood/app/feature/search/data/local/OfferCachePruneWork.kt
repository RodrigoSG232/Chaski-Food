package com.chaskifood.app.feature.search.data.local

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.chaskifood.app.core.sync.SyncContributor
import com.chaskifood.app.feature.search.domain.OfferCacheRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/**
 * HU30 (D-D1): local maintenance only (no network constraint). Expired or future-dated snapshots are also ignored and
 * removed when read, so the 24 h limit never depends on this worker running on time.
 */
@HiltWorker
internal class OfferCachePruneWorker @AssistedInject constructor(
    @Assisted context: Context, @Assisted params: WorkerParameters, private val cache: OfferCacheRepository,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result { cache.prune(System.currentTimeMillis()); return Result.success() }
}

class OfferCacheSyncContributor @Inject constructor() : SyncContributor {
    override fun onAppStart(context: Context) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<OfferCachePruneWorker>(12, TimeUnit.HOURS).build())
    }
    override suspend fun onSession(context: Context, uid: String?) = Unit
    private companion object { const val NAME = "offer-cache-prune" }
}
