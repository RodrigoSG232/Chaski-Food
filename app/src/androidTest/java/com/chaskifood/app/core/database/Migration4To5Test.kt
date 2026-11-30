package com.chaskifood.app.core.database

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import com.chaskifood.app.core.database.migration.MIGRATION_1_2
import com.chaskifood.app.core.database.migration.MIGRATION_2_3
import com.chaskifood.app.core.database.migration.MIGRATION_3_4
import com.chaskifood.app.core.database.migration.MIGRATION_4_5
import com.chaskifood.app.feature.rating.data.local.PendingRatingEntity
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/** HU27: 4->5 only adds pending_ratings; carts, checkout intents, offer_cache and app_config are preserved. */
class Migration4To5Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "hu27-migration-${UUID.randomUUID()}.db"
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), ChaskiDatabase::class.java)
    @After fun clean() { context.deleteDatabase(name) }

    @Test fun fourToFivePreservesEverythingAndKeysByAccountAndOrder() = runBlocking<Unit> {
        helper.createDatabase(name, 4).apply {
            execSQL("INSERT INTO app_config (`key`,`value`) VALUES ('preserved','from-v4')")
            execSQL("INSERT INTO carts VALUES ('a','business','store','PEN',7)")
            execSQL("INSERT INTO checkout_intents VALUES ('a','intent-1',1,'{}','hash','quote',7,'UNKNOWN',NULL,NULL,NULL,NULL,0,0)")
            execSQL("INSERT INTO offer_cache VALUES ('a','address-1',3,1,1000,'[]')")
            close()
        }
        helper.runMigrationsAndValidate(name, 5, true, MIGRATION_4_5).close()
        Room.databaseBuilder(context, ChaskiDatabase::class.java, name).addMigrations(MIGRATION_4_5).build().run {
            try {
                assertEquals("from-v4", appConfigDao().getValue("preserved"))
                assertEquals(7L, cartDao().getCart("a")!!.cart.revision)
                assertEquals("UNKNOWN", checkoutIntentDao().get("a", "intent-1")!!.state)
                assertEquals("address-1", offerCacheDao().find("a")!!.addressId)
                val row = PendingRatingEntity("a", "o1", "op", 4, null, null, 10, "PENDING", 0, 1, 1)
                pendingRatingDao().save(row); pendingRatingDao().save(row.copy(ownerUid = "b"))
                assertEquals(1, pendingRatingDao().pendingCount("a")) // composite key: same order, two accounts
                assertNull(pendingRatingDao().find("a", "o2"))
            } finally { close() }
        }
    }

    @Test fun fullChainOneToFiveValidatesEveryExportedSchema() = runBlocking<Unit> {
        helper.createDatabase(name, 1).apply { execSQL("INSERT INTO app_config (`key`,`value`) VALUES ('chain','v1')"); close() }
        helper.runMigrationsAndValidate(name, 5, true, MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5).close()
    }
}
