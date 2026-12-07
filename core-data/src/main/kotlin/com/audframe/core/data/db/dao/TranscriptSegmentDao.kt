package com.audframe.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface TranscriptSegmentDao {
    @Query(
        "SELECT * FROM transcript_segments WHERE sessionId = :sessionId " +
            "ORDER BY startSessionMs ASC, endSessionMs ASC, id ASC",
    )
    suspend fun getBySession(sessionId: String): List<TranscriptSegmentEntity>

    @Query(
        "SELECT * FROM transcript_segments WHERE sessionId = :sessionId " +
            "ORDER BY startSessionMs ASC, endSessionMs ASC, id ASC",
    )
    fun observeBySession(sessionId: String): Flow<List<TranscriptSegmentEntity>>

    @Query("SELECT * FROM transcript_segments WHERE chunkId = :chunkId ORDER BY startSessionMs ASC")
    suspend fun getByChunk(chunkId: String): List<TranscriptSegmentEntity>

    @Query("SELECT * FROM transcript_segments WHERE id = :segmentId")
    suspend fun getById(segmentId: String): TranscriptSegmentEntity?

    /** Replaces every segment of a chunk in one transaction (safe to re-run ASR for a chunk). */
    @Query("DELETE FROM transcript_segments WHERE chunkId = :chunkId")
    suspend fun deleteByChunk(chunkId: String)

    /** Idempotent per-id write; duplicate timestamps are valid for split-channel ASR. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOrIgnoreAll(entities: List<TranscriptSegmentEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOrIgnore(entity: TranscriptSegmentEntity): Long

    /** Updates text/speaker/confidence of one segment; used when the user fixes a typo (M3.3). */
    @Update(entity = TranscriptSegmentEntity::class)
    suspend fun update(entity: TranscriptSegmentEntity)

    @Query("DELETE FROM transcript_segments WHERE id = :segmentId")
    suspend fun deleteById(segmentId: String)
}
