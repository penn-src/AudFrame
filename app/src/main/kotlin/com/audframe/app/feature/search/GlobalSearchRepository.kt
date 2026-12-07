package com.audframe.app.feature.search

import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toDomain
import com.audframe.core.data.search.SearchHit
import com.audframe.core.data.search.SearchIndexSynchronizer
import com.audframe.core.data.search.SearchSourceType
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

data class GlobalSearchHit(
    val sessionId: String,
    val sessionTitle: String,
    val scenePresetId: String,
    val totalDurationMs: Long,
    val isAudioDeleted: Boolean,
    val sourceType: SearchSourceType,
    val targetId: String,
    val offsetMs: Long,
    val snippet: String,
)

fun interface GlobalSearchEngine {
    suspend fun search(query: String, limit: Int): List<SearchHit>
}

/** Room FTS5/LIKE query plus session metadata; orphan hits are never presented as navigable. */
class GlobalSearchRepository(
    private val database: AudFrameDatabase,
    private val synchronizer: SearchIndexSynchronizer,
) {
    suspend fun search(query: String, limit: Int = 50): List<GlobalSearchHit> {
        if (query.isBlank()) return emptyList()
        return synchronizer.search(query, limit).mapNotNull { hit ->
            val session = database.sessionDao().getById(hit.sessionId)?.toDomain() ?: return@mapNotNull null
            GlobalSearchHit(session.id, session.title, session.scenePresetId, session.totalDurationMs,
                session.isAudioDeleted, hit.sourceType, hit.targetId, hit.offsetMs, hit.snippet)
        }
    }
}

fun interface GlobalSearchQueryRunner {
    suspend fun search(query: String): List<GlobalSearchHit>
}

/** Small abstraction makes the MVI pipeline deterministic without a real Room database. */
class RepositoryGlobalSearchQueryRunner(private val repository: GlobalSearchRepository) : GlobalSearchQueryRunner {
    override suspend fun search(query: String): List<GlobalSearchHit> = repository.search(query)
}
