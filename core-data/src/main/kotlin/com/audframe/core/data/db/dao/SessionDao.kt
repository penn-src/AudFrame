package com.audframe.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface SessionDao {
    @Query("SELECT * FROM sessions ORDER BY createdAtEpochMs DESC")
    fun observeAll(): Flow<List<SessionEntity>>

    @Query("SELECT * FROM sessions ORDER BY createdAtEpochMs DESC")
    suspend fun getAll(): List<SessionEntity>

    @Query("SELECT * FROM sessions WHERE id = :sessionId")
    suspend fun getById(sessionId: String): SessionEntity?

    @Query("SELECT * FROM sessions WHERE id = :sessionId")
    fun observeById(sessionId: String): Flow<SessionEntity?>

    @Query("SELECT * FROM sessions WHERE id = :sessionId")
    suspend fun requireById(sessionId: String): SessionEntity

    /**
     * Inserts a new session. Using plain (abort) conflict handling keeps an accidental re-insert
     * of an existing id loud instead of silently cascading away its child rows.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(entity: SessionEntity): Long

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: SessionEntity)

    /** Partial row update that never deletes the row, so ON DELETE CASCADE cannot fire. */
    @Update(entity = SessionEntity::class)
    suspend fun update(entity: SessionEntity)

    /** Inserts if absent and otherwise updates in place, preserving all ON DELETE CASCADE children. */
    @Transaction
    suspend fun upsert(entity: SessionEntity) {
        if (insertIfAbsent(entity) == -1L) update(entity)
    }

    @Query("UPDATE sessions SET title = :title WHERE id = :sessionId")
    suspend fun updateTitle(sessionId: String, title: String)

    @Query("UPDATE sessions SET status = :status WHERE id = :sessionId")
    suspend fun updateStatus(sessionId: String, status: String)

    @Query("UPDATE sessions SET activeNoteId = :activeNoteId WHERE id = :sessionId")
    suspend fun updateActiveNote(sessionId: String, activeNoteId: String?)

    @Query("UPDATE sessions SET scenePresetId = :scenePresetId WHERE id = :sessionId")
    suspend fun updateScenePreset(sessionId: String, scenePresetId: String)

    @Query("UPDATE sessions SET isAudioDeleted = 1 WHERE id = :sessionId")
    suspend fun markAudioDeleted(sessionId: String)

    @Query("DELETE FROM sessions WHERE id = :sessionId")
    suspend fun deleteById(sessionId: String)
}
