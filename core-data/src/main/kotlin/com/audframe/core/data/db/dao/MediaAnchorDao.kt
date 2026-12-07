package com.audframe.core.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface MediaAnchorDao {
    @Query("SELECT * FROM media_anchors WHERE sessionId = :sessionId ORDER BY offsetMs ASC, id ASC")
    suspend fun getBySession(sessionId: String): List<MediaAnchorEntity>

    @Query("SELECT * FROM media_anchors WHERE sessionId = :sessionId ORDER BY offsetMs ASC, id ASC")
    fun observeBySession(sessionId: String): Flow<List<MediaAnchorEntity>>

    @Query("SELECT * FROM media_anchors WHERE id = :anchorId")
    suspend fun getById(anchorId: String): MediaAnchorEntity?

    @Query("SELECT * FROM media_anchors WHERE sessionId = :sessionId AND id = :anchorId")
    suspend fun getByIdForSession(sessionId: String, anchorId: String): MediaAnchorEntity?

    @Upsert
    suspend fun upsert(entity: MediaAnchorEntity)

    @Upsert
    suspend fun upsertAll(entities: List<MediaAnchorEntity>)

    /** Partial UPDATE; stale rows are ignored instead of being re-inserted. */
    @Update(entity = MediaAnchorEntity::class)
    suspend fun update(entity: MediaAnchorEntity)

    @Query("UPDATE media_anchors SET tag = :tag, userNote = :userNote WHERE id = :anchorId")
    suspend fun updateTagAndNote(anchorId: String, tag: String?, userNote: String?)

    @Query("DELETE FROM media_anchors WHERE id = :anchorId")
    suspend fun deleteById(anchorId: String)
}
