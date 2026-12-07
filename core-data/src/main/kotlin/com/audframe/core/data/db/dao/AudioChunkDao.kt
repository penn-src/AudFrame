package com.audframe.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface AudioChunkDao {
    @Query("SELECT * FROM audio_chunks WHERE session_id = :sessionId ORDER BY chunk_index ASC")
    suspend fun getBySession(sessionId: String): List<AudioChunkEntity>

    @Query("SELECT * FROM audio_chunks WHERE session_id = :sessionId ORDER BY chunk_index ASC")
    fun observeBySession(sessionId: String): Flow<List<AudioChunkEntity>>

    @Query("SELECT * FROM audio_chunks WHERE id = :chunkId")
    suspend fun getById(chunkId: String): AudioChunkEntity?

    @Query("SELECT * FROM audio_chunks WHERE session_id = :sessionId AND chunk_index = :chunkIndex")
    suspend fun getByIndex(sessionId: String, chunkIndex: Int): AudioChunkEntity?

    /** Unique `(session_id, chunk_index)` conflict or a stale primary id updates in place. */
    @Upsert
    suspend fun upsert(entity: AudioChunkEntity)

    @Upsert
    suspend fun upsertAll(entities: List<AudioChunkEntity>)

    /** A plain insert; violates the unique `(session_id, chunk_index)` index on duplicates. */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertOrThrow(entity: AudioChunkEntity)

    @Update(entity = AudioChunkEntity::class)
    suspend fun update(entity: AudioChunkEntity)

    @Query("DELETE FROM audio_chunks WHERE session_id = :sessionId")
    suspend fun deleteBySession(sessionId: String)

    @Query("DELETE FROM audio_chunks WHERE session_id = :sessionId AND chunk_index = :chunkIndex AND id != :keepId")
    suspend fun deleteConflictingIndex(sessionId: String, chunkIndex: Int, keepId: String)

    @Transaction
    suspend fun upsertAtSessionIndex(entity: AudioChunkEntity) {
        deleteConflictingIndex(entity.sessionId, entity.chunkIndex, entity.id)
        upsert(entity)
    }

    @Transaction
    suspend fun replaceSession(sessionId: String, entities: List<AudioChunkEntity>) {
        deleteBySession(sessionId)
        upsertAll(entities)
    }

    @Query("DELETE FROM audio_chunks WHERE id = :chunkId")
    suspend fun deleteById(chunkId: String)

    @Query(
        "SELECT COALESCE(SUM(actualDurationMs), 0) FROM audio_chunks " +
            "WHERE session_id = :sessionId",
    )
    suspend fun totalDurationMs(sessionId: String): Long
}
