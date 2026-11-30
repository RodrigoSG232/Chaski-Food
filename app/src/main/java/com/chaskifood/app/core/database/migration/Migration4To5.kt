package com.chaskifood.app.core.database.migration

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** HU27: adds pending_ratings without touching carts, checkout_intents, offer_cache or app_config. */
val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `pending_ratings` (`ownerUid` TEXT NOT NULL, `orderId` TEXT NOT NULL, " +
            "`operationId` TEXT NOT NULL, `storeScore` INTEGER NOT NULL, `deliveryScore` INTEGER, `comment` TEXT, " +
            "`deadlineEpochMillis` INTEGER NOT NULL, `state` TEXT NOT NULL, `attempts` INTEGER NOT NULL, " +
            "`createdAtEpochMillis` INTEGER NOT NULL, `updatedAtEpochMillis` INTEGER NOT NULL, PRIMARY KEY(`ownerUid`, `orderId`))")
    }
}
