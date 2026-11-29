package com.chaskifood.app.core.database.migration

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** HU30 (D-D1): adds the public offer cache without touching app_config, carts, cart_items or checkout_intents. */
val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `offer_cache` (`ownerUid` TEXT NOT NULL, `addressId` TEXT NOT NULL, `addressVersion` INTEGER NOT NULL, " +
            "`payloadVersion` INTEGER NOT NULL, `fetchedAt` INTEGER NOT NULL, `payload` TEXT NOT NULL, PRIMARY KEY(`ownerUid`))")
    }
}
