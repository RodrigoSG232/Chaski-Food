package com.chaskifood.app.feature.rating.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * HU27/HU31: a rating whose submission has not been confirmed by the server. Composite key: the same order can never be
 * pending for two accounts on this device and one account never sees another's row. Minimal data only: no token, no
 * order content, no store or rider identity (the server derives them from the order).
 */
@Entity(tableName = "pending_ratings", primaryKeys = ["ownerUid", "orderId"])
data class PendingRatingEntity(
    val ownerUid: String,
    val orderId: String,
    val operationId: String,
    val storeScore: Int,
    val deliveryScore: Int?,
    val comment: String?,
    /** Server deadline (completedAt + 7 days) known when the server confirmed eligibility. */
    val deadlineEpochMillis: Long,
    val state: String,
    /** Persistent automatic attempts: restarts and new schedules never reset it. */
    val attempts: Int,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
)

@Dao
interface PendingRatingDao {
    @Upsert suspend fun save(entity: PendingRatingEntity)
    @Query("SELECT * FROM pending_ratings WHERE ownerUid = :ownerUid AND orderId = :orderId")
    suspend fun find(ownerUid: String, orderId: String): PendingRatingEntity?
    @Query("SELECT * FROM pending_ratings WHERE ownerUid = :ownerUid AND orderId = :orderId")
    fun observe(ownerUid: String, orderId: String): Flow<PendingRatingEntity?>
    @Query("SELECT * FROM pending_ratings WHERE ownerUid = :ownerUid AND state = 'PENDING' ORDER BY createdAtEpochMillis")
    suspend fun pendingFor(ownerUid: String): List<PendingRatingEntity>
    @Query("SELECT COUNT(*) FROM pending_ratings WHERE ownerUid = :ownerUid AND state = 'PENDING'")
    suspend fun pendingCount(ownerUid: String): Int
    @Query("DELETE FROM pending_ratings WHERE ownerUid = :ownerUid AND orderId = :orderId AND operationId = :operationId")
    suspend fun deleteConfirmed(ownerUid: String, orderId: String, operationId: String)
    @Query("DELETE FROM pending_ratings WHERE ownerUid = :ownerUid AND orderId = :orderId")
    suspend fun delete(ownerUid: String, orderId: String)
    @Query("DELETE FROM pending_ratings WHERE ownerUid = :ownerUid")
    suspend fun deleteForOwner(ownerUid: String)
}
