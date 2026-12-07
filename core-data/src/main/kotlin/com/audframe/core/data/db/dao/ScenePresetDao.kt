package com.audframe.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ScenePresetDao {
    @Query("SELECT * FROM scene_presets ORDER BY isBuiltIn DESC, name ASC")
    suspend fun getAll(): List<ScenePresetEntity>

    @Query("SELECT * FROM scene_presets ORDER BY isBuiltIn DESC, name ASC")
    fun observeAll(): Flow<List<ScenePresetEntity>>

    @Query("SELECT * FROM scene_presets WHERE id = :presetId")
    suspend fun getById(presetId: String): ScenePresetEntity?

    @Query("SELECT * FROM scene_presets WHERE id = :presetId")
    fun observeById(presetId: String): Flow<ScenePresetEntity?>

    /** Seed helper for the 4 built-in scenes; user edits always win on conflict. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOrIgnoreAll(entities: List<ScenePresetEntity>)

    @Upsert
    suspend fun upsert(entity: ScenePresetEntity)

    @Update(entity = ScenePresetEntity::class)
    suspend fun update(entity: ScenePresetEntity)

    @Query("DELETE FROM scene_presets WHERE id = :presetId")
    suspend fun deleteById(presetId: String): Int
}
