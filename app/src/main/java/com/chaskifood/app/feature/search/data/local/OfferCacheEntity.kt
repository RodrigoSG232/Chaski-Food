package com.chaskifood.app.feature.search.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert

/**
 * HU30 (D-D1): last complete PUBLIC offer seen by one account for one delivery address. A single row per UID: saving a
 * new context replaces the previous one. [addressId] is the same opaque id already kept by the address selection; no
 * address text, coordinates, hashes of them, orders or other private data are stored. [payloadVersion] guards format changes.
 */
@Entity(tableName = "offer_cache")
data class OfferCacheEntity(
    @PrimaryKey val ownerUid: String,
    val addressId: String,
    /** Server updatedAt of that address (not private content): an edit on this device changes it and drops the row. */
    val addressVersion: Long,
    val payloadVersion: Int,
    val fetchedAt: Long,
    val payload: String,
)

@Dao
interface OfferCacheDao {
    @Upsert suspend fun save(entity: OfferCacheEntity)
    @Query("SELECT * FROM offer_cache WHERE ownerUid = :ownerUid") suspend fun find(ownerUid: String): OfferCacheEntity?
    @Query("DELETE FROM offer_cache WHERE ownerUid = :ownerUid") suspend fun deleteForOwner(ownerUid: String)
    /** Purge by age; a fetchedAt in the future (clock moved back) is also treated as invalid. */
    @Query("DELETE FROM offer_cache WHERE fetchedAt < :oldest OR fetchedAt > :newest") suspend fun purge(oldest: Long, newest: Long): Int
}
