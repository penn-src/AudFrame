package com.audframe.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface NoteDocumentDao {
    @Query("SELECT * FROM note_documents WHERE sessionId = :sessionId ORDER BY createdAtEpochMs DESC, id ASC")
    suspend fun getBySession(sessionId: String): List<NoteDocumentEntity>

    @Query("SELECT * FROM note_documents WHERE sessionId = :sessionId ORDER BY createdAtEpochMs DESC, id ASC")
    fun observeBySession(sessionId: String): Flow<List<NoteDocumentEntity>>

    @Query("SELECT * FROM note_documents WHERE id = :noteId")
    suspend fun getById(noteId: String): NoteDocumentEntity?

    /** Notes are immutable versions, so the id is the only conflict surface. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: NoteDocumentEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<NoteDocumentEntity>)

    @Update(entity = NoteDocumentEntity::class)
    suspend fun update(entity: NoteDocumentEntity)

    @Query("DELETE FROM note_documents WHERE id = :noteId")
    suspend fun deleteById(noteId: String): Int
}
