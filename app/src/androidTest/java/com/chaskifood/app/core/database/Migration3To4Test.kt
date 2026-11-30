package com.chaskifood.app.core.database

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import com.chaskifood.app.core.database.migration.MIGRATION_1_2
import com.chaskifood.app.core.database.migration.MIGRATION_2_3
import com.chaskifood.app.core.database.migration.MIGRATION_3_4
import com.chaskifood.app.core.database.migration.MIGRATION_4_5
import com.chaskifood.app.feature.search.data.local.OfferCacheEntity
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/** HU30 (D-D1): 3→4 only adds offer_cache; carts, lines, checkout intents and app_config are preserved. */
class Migration3To4Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "hu30-migration-${UUID.randomUUID()}.db"
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), ChaskiDatabase::class.java)
    @After fun clean() { context.deleteDatabase(name) }

    @Test fun threeToFourPreservesCartIntentsAndConfigAndValidatesSchema() = runBlocking<Unit> {
        helper.createDatabase(name, 3).apply {
            execSQL("INSERT INTO app_config (`key`,`value`) VALUES ('preserved','from-v3')")
            execSQL("INSERT INTO carts VALUES ('a','business','store','PEN',7)")
            execSQL("INSERT INTO cart_items VALUES ('a','p1','Plato',1000,2,0)")
            execSQL("INSERT INTO checkout_intents VALUES ('a','intent-1',1,'{}','hash','quote',7,'IN_FLIGHT',NULL,NULL,NULL,NULL,0,0)")
            close()
        }
        helper.runMigrationsAndValidate(name, 4, true, MIGRATION_3_4).close()
        Room.databaseBuilder(context, ChaskiDatabase::class.java, name).addMigrations(MIGRATION_3_4, MIGRATION_4_5).build().withClose4 { db ->
            assertEquals("from-v3", db.appConfigDao().getValue("preserved"))
            assertEquals(7L, db.cartDao().getCart("a")!!.cart.revision)
            assertEquals(listOf("p1"), db.cartDao().getCart("a")!!.items.map { it.productId })
            assertEquals("IN_FLIGHT", db.checkoutIntentDao().get("a", "intent-1")!!.state)
            assertNull(db.offerCacheDao().find("a"))
            db.offerCacheDao().save(OfferCacheEntity("a", "address-1", 5L, 1, 1_000, "[]"))
            assertEquals("address-1", db.offerCacheDao().find("a")!!.addressId)
        }
    }

    @Test fun fullChainOneToFourValidatesEveryExportedSchema() = runBlocking<Unit> {
        helper.createDatabase(name, 1).apply { execSQL("INSERT INTO app_config (`key`,`value`) VALUES ('chain','v1')"); close() }
        helper.runMigrationsAndValidate(name, 4, true, MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4).close()
        Room.databaseBuilder(context, ChaskiDatabase::class.java, name).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
            .build().withClose4 { db -> assertEquals("v1", db.appConfigDao().getValue("chain")); assertEquals(5, db.openHelper.readableDatabase.version) }
    }
}

private inline fun <T> ChaskiDatabase.withClose4(block: (ChaskiDatabase) -> T): T = try { block(this) } finally { close() }
