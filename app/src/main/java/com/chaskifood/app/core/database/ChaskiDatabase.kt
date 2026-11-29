package com.chaskifood.app.core.database

import com.chaskifood.app.feature.checkout.data.local.CheckoutIntentDao
import com.chaskifood.app.feature.checkout.data.local.CheckoutIntentEntity
import androidx.room.Database
import androidx.room.RoomDatabase
import com.chaskifood.app.feature.cart.data.local.CartDao
import com.chaskifood.app.feature.cart.data.local.CartEntity
import com.chaskifood.app.feature.cart.data.local.CartItemEntity

@Database(
    entities = [AppConfigEntity::class, CartEntity::class, CartItemEntity::class, CheckoutIntentEntity::class,
        com.chaskifood.app.feature.search.data.local.OfferCacheEntity::class,
        com.chaskifood.app.feature.rating.data.local.PendingRatingEntity::class],
    version = 5,
    exportSchema = true,
)
abstract class ChaskiDatabase : RoomDatabase() {
    abstract fun appConfigDao(): AppConfigDao
    internal abstract fun checkoutIntentDao(): CheckoutIntentDao
    abstract fun cartDao(): CartDao
    abstract fun pendingRatingDao(): com.chaskifood.app.feature.rating.data.local.PendingRatingDao
    abstract fun offerCacheDao(): com.chaskifood.app.feature.search.data.local.OfferCacheDao
}
