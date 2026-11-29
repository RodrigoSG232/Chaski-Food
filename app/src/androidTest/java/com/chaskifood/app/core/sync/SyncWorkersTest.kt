package com.chaskifood.app.core.sync

import android.content.Context
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.chaskifood.app.feature.checkout.data.sync.WorkManagerCheckoutReconciliationScheduler
import com.chaskifood.app.feature.search.data.local.OfferCachePruneWorker
import com.chaskifood.app.feature.search.domain.CacheLookup
import com.chaskifood.app.feature.search.domain.OfferCacheRepository
import com.chaskifood.app.feature.search.domain.StoreOffer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** HU31: real WorkManager scheduling (test driver) and worker logic (TestListenableWorkerBuilder). */
class SyncWorkersTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private class Cache : OfferCacheRepository {
        var pruned = 0
        override suspend fun save(ownerUid: String, addressId: String, addressVersion: Long, offers: List<StoreOffer>, now: Long) = Unit
        override suspend fun load(ownerUid: String, addressId: String, now: Long) = CacheLookup.None
        override suspend fun invalidateIfStale(ownerUid: String, addressId: String, addressVersion: Long) = Unit
        override suspend fun prune(now: Long): Int { pruned++; return 0 }
        override suspend fun invalidate(ownerUid: String) = Unit
    }

    @Before fun init() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context,
            Configuration.Builder().setMinimumLoggingLevel(Log.DEBUG).setExecutor(SynchronousExecutor()).build())
    }

    @Test fun pruneWorkerRunsLocallyAndSucceeds() = runBlocking {
        val cache = Cache()
        val worker = TestListenableWorkerBuilder<OfferCachePruneWorker>(context).setWorkerFactory(object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, params: WorkerParameters): ListenableWorker =
                OfferCachePruneWorker(appContext, params, cache)
        }).build()
        assertEquals(ListenableWorker.Result.success(), worker.doWork())
        assertEquals(1, cache.pruned)
    }

    @Test fun reconciliationIsUniqueNetworkBoundAndCarriesNoPersonalData() {
        val scheduler = WorkManagerCheckoutReconciliationScheduler(context)
        scheduler.schedule(); scheduler.schedule() // KEEP: a second request never duplicates the running/enqueued one
        val infos = WorkManager.getInstance(context).getWorkInfosForUniqueWork(WorkManagerCheckoutReconciliationScheduler.NAME).get()
        assertEquals(1, infos.size)
        assertEquals(WorkInfo.State.ENQUEUED, infos.single().state) // waits for the network constraint
        assertEquals(NetworkType.CONNECTED, infos.single().constraints.requiredNetworkType)
        assertEquals(0, infos.single().outputData.keyValueMap.size)
    }
}
