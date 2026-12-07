package com.audframe.core.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Ask-the-Audio message. `sessionIds` and `citations` are JSON arrays; the repository answers
 * "history of a session" with `json_each(sessionIds)`.
 */
@Entity(tableName = "qa_messages", indices = [Index(value = ["createdAtEpochMs"])])
data class QaMessageEntity(
    @PrimaryKey val id: String,
    val sessionIds: String,
    val role: String,
    val contentMarkdown: String,
    val citations: String,
    val createdAtEpochMs: Long,
)
