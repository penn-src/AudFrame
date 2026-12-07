package com.audframe.app.feature.capture

import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toDomain
import com.audframe.core.data.db.EntityMappers.toEntity
import com.audframe.core.data.search.SearchIndexSynchronizer
import com.audframe.core.data.search.SearchSourceType
import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.StepStatus
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class RecordingAnchorRepository(
    private val database: AudFrameDatabase,
    private val searchIndexSynchronizer: SearchIndexSynchronizer,
    private val photoFileStore: PhotoFileStore,
    private val burstGroupAssigner: BurstGroupAssigner = BurstGroupAssigner(),
) {
    private val sessionLocks = ConcurrentHashMap<String, Mutex>()

    fun observeAnchors(sessionId: String): Flow<List<MediaAnchor>> =
        database.mediaAnchorDao().observeBySession(sessionId).map { rows -> rows.map { it.toDomain() } }

    suspend fun savePhotoAnchor(
        sessionId: String,
        offsetMs: Long,
        photoRelativePath: String,
        tag: String? = null,
        userNote: String? = null,
    ): MediaAnchor {
        val dao = database.mediaAnchorDao()
        val anchorId = UUID.randomUUID().toString()
        var previousAnchorToIndex: MediaAnchor? = null
        val anchor = sessionLocks.getOrPut(sessionId) { Mutex() }.withLock {
            val existing = dao.getBySession(sessionId).map { it.toDomain() }
            val decision = burstGroupAssigner.assign(anchorId, sessionId, offsetMs, existing)
            val previousId = decision.previousAnchorIdToUpdate
            if (previousId != null) {
                val previous = dao.getById(previousId)
                if (previous != null) {
                    previousAnchorToIndex = previous.toDomain().copy(burstGroupId = decision.burstGroupId)
                    dao.update(previous.copy(burstGroupId = decision.burstGroupId))
                }
            }
            MediaAnchor(
                id = anchorId,
                sessionId = sessionId,
                type = AnchorType.PHOTO,
                offsetMs = offsetMs,
                burstGroupId = decision.burstGroupId,
                tag = tag,
                userNote = userNote,
                photoRelativePath = photoRelativePath,
                visionStatus = StepStatus.PENDING,
            ).also { dao.upsert(it.toEntity()) }
        }
        previousAnchorToIndex?.let { searchIndexSynchronizer.indexMediaAnchor(it) }
        searchIndexSynchronizer.indexMediaAnchor(anchor)
        return anchor
    }

    suspend fun createBookmarkAnchor(
        sessionId: String,
        offsetMs: Long,
        tag: String? = null,
        userNote: String? = null,
    ): MediaAnchor {
        val anchor = MediaAnchor(
            id = UUID.randomUUID().toString(),
            sessionId = sessionId,
            type = AnchorType.BOOKMARK,
            offsetMs = offsetMs,
            tag = tag,
            userNote = userNote,
            visionStatus = StepStatus.SKIPPED,
        )
        database.mediaAnchorDao().upsert(anchor.toEntity())
        searchIndexSynchronizer.indexMediaAnchor(anchor)
        return anchor
    }

    suspend fun updateAnchorAnnotation(anchorId: String, tag: String?, userNote: String?): MediaAnchor? {
        val dao = database.mediaAnchorDao()
        val existing = dao.getById(anchorId)?.toDomain() ?: return null
        dao.updateTagAndNote(anchorId, tag, userNote)
        val updated = existing.copy(tag = tag, userNote = userNote)
        searchIndexSynchronizer.indexMediaAnchor(updated)
        return updated
    }

    suspend fun undoAnchor(anchorId: String): Boolean {
        val dao = database.mediaAnchorDao()
        val anchor = dao.getById(anchorId)?.toDomain() ?: return false
        dao.deleteById(anchorId)
        searchIndexSynchronizer.deleteTargetIndex(anchor.sessionId, SearchSourceType.VISION, anchor.id)
        searchIndexSynchronizer.deleteTargetIndex(anchor.sessionId, SearchSourceType.ANCHOR_NOTE, anchor.id)
        val photoPath = anchor.photoRelativePath
        if (anchor.type != AnchorType.PHOTO || photoPath == null) return true
        return withContext(Dispatchers.IO) {
            photoFileStore.deletePhotoFiles(anchor.sessionId, photoPath)
        }
    }
}
