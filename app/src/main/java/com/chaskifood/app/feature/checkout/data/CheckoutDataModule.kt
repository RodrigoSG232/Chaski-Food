package com.chaskifood.app.feature.checkout.data

import com.chaskifood.app.feature.checkout.domain.CheckoutRepository
import com.chaskifood.app.feature.checkout.domain.StorePurchaseEligibilityReader
import com.chaskifood.app.feature.checkout.domain.DeliveryQuoteReader
import com.chaskifood.app.feature.checkout.domain.CheckoutClock
import com.chaskifood.app.feature.checkout.data.remote.OrderApi
import com.chaskifood.app.feature.checkout.data.remote.DeliveryQuoteApi
import com.chaskifood.app.feature.checkout.data.remote.StoreEligibilityApi
import com.chaskifood.app.BuildConfig
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import retrofit2.Retrofit

@Module
@InstallIn(SingletonComponent::class)
internal abstract class CheckoutDataModule {
    @Binds
    abstract fun bindPurchaseGuard(impl: SharedCheckoutPurchaseGuard): CheckoutPurchaseGuard

    @Binds
    abstract fun bindPreparationGuard(impl: CheckoutContextSource): CheckoutPreparationGuard

    @Binds
    abstract fun bindEligibility(impl: HttpStorePurchaseEligibilityReader): StorePurchaseEligibilityReader

    @Binds
    abstract fun bindDeliveryQuoteReader(impl: HttpDeliveryQuoteReader): DeliveryQuoteReader

    @Binds
    abstract fun bindCheckoutClock(impl: SystemCheckoutClock): CheckoutClock

    @Binds
    abstract fun bindBuyerTokenSource(impl: FirebaseBuyerTokenSource): BuyerTokenSource

    companion object {
        @Provides
        fun provideOrderApi(retrofit: Retrofit): OrderApi = retrofit.newBuilder()
            .baseUrl(BuildConfig.ELIGIBILITY_API_BASE_URL).build().create(OrderApi::class.java)

        @Provides
        fun provideEligibilityApi(retrofit: Retrofit): StoreEligibilityApi = retrofit.newBuilder()
            .baseUrl(BuildConfig.ELIGIBILITY_API_BASE_URL).build().create(StoreEligibilityApi::class.java)

        @Provides
        fun provideDeliveryQuoteApi(retrofit: Retrofit): DeliveryQuoteApi = retrofit.newBuilder()
            .baseUrl(BuildConfig.ELIGIBILITY_API_BASE_URL).build().create(DeliveryQuoteApi::class.java)
    }

    // HU31: read-only background recovery of uncertain purchases.
    @Binds
    abstract fun bindReconciliationScheduler(impl: com.chaskifood.app.feature.checkout.data.sync.WorkManagerCheckoutReconciliationScheduler):
        com.chaskifood.app.feature.checkout.data.sync.CheckoutReconciliationScheduler

    @Binds
    abstract fun bindAutoRecovery(impl: com.chaskifood.app.feature.checkout.data.sync.ReconciliationBudget):
        com.chaskifood.app.feature.checkout.domain.CheckoutAutoRecovery

    @Binds
    @dagger.multibindings.IntoSet
    abstract fun bindCheckoutSync(impl: com.chaskifood.app.feature.checkout.data.sync.CheckoutSyncContributor):
        com.chaskifood.app.core.sync.SyncContributor

    @Binds
    abstract fun bindCheckoutRepository(impl: FirebaseCheckoutRepository): CheckoutRepository

    @Binds
    abstract fun bindCheckoutLocalSnapshotReader(impl: StoredCheckoutLocalSnapshotReader): CheckoutLocalSnapshotReader
}
