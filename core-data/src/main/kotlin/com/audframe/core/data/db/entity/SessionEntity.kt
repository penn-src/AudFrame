package com.audframe.core.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "sessions")
data class SessionEntity(
    @PrimaryKey val id: String,
    val title: String,
    val scenePresetId: String,
    val sourceType: String,
    val channelMode: String,
    val status: String,
    val createdAtEpochMs: Long,
    val totalDurationMs: Long,
    val speechDurationMs: Long,
    val isAudioDeleted: Boolean,
    val activeNoteId: String?,
)
