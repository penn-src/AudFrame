package com.audframe.core.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** Scene preset row. `quickTags` is a JSON array of strings. */
@Entity(tableName = "scene_presets")
data class ScenePresetEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String,
    val recommendedChannelMode: String,
    val visionSystemPrompt: String,
    val summarySystemPrompt: String,
    val quickTags: String,
    val isBuiltIn: Boolean,
)
