package com.audframe.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import androidx.room.Update
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@Dao
interface QaMessageDao {
    @Query("SELECT * FROM qa_messages WHERE id = :messageId")
    suspend fun getById(messageId: String): QaMessageEntity?

    /** Newest first. `sessionIds` is a JSON array, so the filter is `EXISTS(json_each(...))`. */
    @Query(
        "SELECT * FROM qa_messages WHERE EXISTS (" +
            "SELECT 1 FROM json_each(sessionIds) WHERE json_each.value = :sessionId) " +
            "ORDER BY createdAtEpochMs DESC, id ASC",
    )
    suspend fun getBySession(sessionId: String): List<QaMessageEntity>

    /**
     * Lightweight invalidation trigger that references only the real `qa_messages` table.
     * Room 2.7's InvalidationTracker rejects virtual table-valued functions like `json_each`
     * if they appear directly inside a `Flow`-returning `@Query`.
     */
    @Query("SELECT id FROM qa_messages LIMIT 1")
    fun observeTableInvalidations(): Flow<String?>

    fun observeBySession(sessionId: String): Flow<List<QaMessageEntity>> =
        observeTableInvalidations().map { getBySession(sessionId) }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOrIgnore(entity: QaMessageEntity): Long

    @Upsert
    suspend fun upsert(entity: QaMessageEntity)

    @Query(
        "DELETE FROM qa_messages WHERE EXISTS (" +
            "SELECT 1 FROM json_each(sessionIds) WHERE json_each.value = :sessionId)",
    )
    suspend fun deleteBySession(sessionId: String): Int

    @Query("DELETE FROM qa_messages WHERE id = :messageId")
    suspend fun deleteById(messageId: String): Int
}
