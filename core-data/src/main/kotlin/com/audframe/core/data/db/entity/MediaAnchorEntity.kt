package com.audframe.core.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Photo / bookmark anchor on the authoritative `sessionOffsetMs` timeline. */
@Entity(
    tableName = "media_anchors",
    foreignKeys = [
        ForeignKey(
            entity = SessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["sessionId", "offsetMs"])],
)
data class MediaAnchorEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val type: String,
    val offsetMs: Long,
    val burstGroupId: String?,
    val tag: String?,
    val userNote: String?,
    val photoRelativePath: String?,
    val visionStatus: String,
    val visionResult: String?,
)
