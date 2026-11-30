package com.chaskifood.app.feature.search.data

import com.chaskifood.app.feature.search.domain.StoreOfferRepository
import com.chaskifood.app.feature.search.domain.ProductOfferReader
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class SearchDataModule {
    @Binds
    @Singleton
    abstract fun bindProductOfferReader(impl: FirebaseProductOfferReader): ProductOfferReader

    @Binds
    @Singleton
    abstract fun bindStoreOfferRepository(
        impl: FirebaseStoreOfferRepository,
    ): StoreOfferRepository

    @Binds @Singleton
    abstract fun bindOfferFeed(impl: CachingOfferFeed): com.chaskifood.app.feature.search.domain.OfferFeed

    @Binds
    abstract fun bindOfferCacheContext(impl: FirebaseOfferCacheContext): com.chaskifood.app.feature.search.domain.OfferCacheContext

    // HU30 (D-D1): public offer cache; also cleared per account on explicit sign-out (D-D4).
    @Binds
    @Singleton
    abstract fun bindOfferCache(impl: com.chaskifood.app.feature.search.data.local.RoomOfferCacheRepository):
        com.chaskifood.app.feature.search.domain.OfferCacheRepository

    @Binds
    @dagger.multibindings.IntoSet
    abstract fun bindOfferCacheAsAccountScoped(impl: com.chaskifood.app.feature.search.data.local.RoomOfferCacheRepository):
        com.chaskifood.app.core.session.AccountScopedStore

    @Binds
    @dagger.multibindings.IntoSet
    abstract fun bindOfferCacheSync(impl: com.chaskifood.app.feature.search.data.local.OfferCacheSyncContributor):
        com.chaskifood.app.core.sync.SyncContributor
}
