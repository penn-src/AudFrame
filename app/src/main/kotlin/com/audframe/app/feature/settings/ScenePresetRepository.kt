package com.audframe.app.feature.settings

import com.audframe.core.data.db.EntityMappers.toDomain
import com.audframe.core.data.db.EntityMappers.toEntity
import com.audframe.core.data.db.ScenePresetDao
import com.audframe.core.domain.model.ScenePreset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.security.SecureRandom

class ScenePresetRepository(
    private val dao: ScenePresetDao,
    private val idFactory: () -> String = { SecureRandom().let { random -> ByteArray(4).also(random::nextBytes).joinToString("") { "%02x".format(it) } } },
) {
    fun observeAll(): Flow<List<ScenePreset>> = dao.observeAll().map { rows -> rows.map { it.toDomain() } }
    suspend fun getById(id: String): ScenePreset? = dao.getById(id)?.toDomain()
    suspend fun saveCustomOrEdit(preset: ScenePreset): ScenePreset {
        val existing = preset.id.takeIf { it.isNotBlank() }?.let { dao.getById(it) }
        val saved = preset.copy(
            id = existing?.id ?: "custom_${idFactory()}",
            isBuiltIn = existing?.isBuiltIn ?: false,
        )
        if (existing == null) dao.upsert(saved.toEntity()) else dao.update(saved.toEntity())
        return saved
    }
    suspend fun duplicateAsCustom(sourceId: String, copyNameSuffix: String): ScenePreset? {
        val source = dao.getById(sourceId)?.toDomain() ?: return null
        val copy = source.copy(id = "custom_${idFactory()}", name = source.name + copyNameSuffix, isBuiltIn = false)
        dao.upsert(copy.toEntity())
        return copy
    }
    suspend fun deleteCustom(presetId: String): Boolean {
        val existing = dao.getById(presetId) ?: return false
        if (existing.isBuiltIn) return false
        return dao.deleteById(presetId) == 1
    }
}
