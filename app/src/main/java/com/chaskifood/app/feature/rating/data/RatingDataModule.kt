package com.chaskifood.app.feature.rating.data

import com.chaskifood.app.BuildConfig
import com.chaskifood.app.core.session.AccountScopedStore
import com.chaskifood.app.core.sync.SyncContributor
import com.chaskifood.app.feature.rating.domain.OrderRatingRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import retrofit2.Retrofit

@Module
@InstallIn(SingletonComponent::class)
internal abstract class RatingDataModule {
    @Binds abstract fun bindRepository(impl: DefaultOrderRatingRepository): OrderRatingRepository
    @Binds abstract fun bindUnsent(impl: DefaultOrderRatingRepository): com.chaskifood.app.feature.rating.domain.UnsentRatings
    @Binds abstract fun bindStoreRatings(impl: HttpStoreRatingsReader): com.chaskifood.app.feature.rating.domain.StoreRatingsReader
    @Binds abstract fun bindRemote(impl: HttpRatingRemote): RatingRemote
    @Binds abstract fun bindScheduler(impl: WorkManagerRatingScheduler): RatingSubmissionScheduler
    @Binds @IntoSet abstract fun bindAccountScoped(impl: DefaultOrderRatingRepository): AccountScopedStore
    @Binds @IntoSet abstract fun bindSync(impl: RatingSyncContributor): SyncContributor

    companion object {
        @Provides fun provideApi(retrofit: Retrofit): OrderRatingApi = retrofit.newBuilder()
            .baseUrl(BuildConfig.ELIGIBILITY_API_BASE_URL).build().create(OrderRatingApi::class.java)
    }
}
