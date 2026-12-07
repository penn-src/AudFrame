package com.audframe.core.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** `sessions/{id}/chunks/chunk_0001.m4a` style metadata; owned by a [SessionEntity]. */
@Entity(
    tableName = "audio_chunks",
    foreignKeys = [
        ForeignKey(
            entity = SessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["session_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["session_id", "chunk_index"], unique = true)],
)
data class AudioChunkEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "session_id") val sessionId: String,
    @ColumnInfo(name = "chunk_index") val chunkIndex: Int,
    val filePath: String,
    val startSessionMs: Long,
    val actualDurationMs: Long,
    val hasSpeech: Boolean,
    val channelEnergyProfilePath: String?,
    val asrStatus: String,
    val asrError: String?,
)
