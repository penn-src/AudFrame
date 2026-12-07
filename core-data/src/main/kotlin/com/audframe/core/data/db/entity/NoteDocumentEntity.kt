package com.audframe.core.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** A saved AI summary version. `citations` is a JSON array of `NoteCitation`. */
@Entity(
    tableName = "note_documents",
    foreignKeys = [
        ForeignKey(
            entity = SessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["sessionId"])],
)
data class NoteDocumentEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val presetId: String,
    val modelUsed: String,
    val createdAtEpochMs: Long,
    val suggestedTitle: String,
    val markdownBody: String,
    val citations: String,
)
