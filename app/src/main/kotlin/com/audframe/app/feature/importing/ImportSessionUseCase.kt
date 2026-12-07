package com.audframe.app.feature.importing

import com.audframe.app.feature.capture.BurstGroupAssigner
import com.audframe.app.feature.detail.PhotoSink
import com.audframe.app.pipeline.PipelineTransactionRunner
import com.audframe.app.pipeline.RoomTransactionRunner
import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toEntity
import com.audframe.core.data.search.SearchIndexSynchronizer
import com.audframe.core.data.storage.SessionFileLayout
import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.ChannelMode
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.SessionSourceType
import com.audframe.core.domain.model.SessionStatus
import com.audframe.core.domain.model.StepStatus
import com.audframe.core.domain.timeline.AudioTimeWindow
import com.audframe.core.domain.timeline.ExifTimelineAligner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.time.ZoneId
import java.util.UUID

/**
 * Coordinates external audio + photo staging, EXIF timeline alignment, and atomic Room + disk
 * commit for Milestone 4.4.
 */
class ImportSessionUseCase(
    private val database: AudFrameDatabase,
    private val searchIndexSynchronizer: SearchIndexSynchronizer,
    private val sessionFileLayout: SessionFileLayout,
    private val audioImporter: ExternalAudioImporter,
    private val contentSource: ImportContentSource,
    private val photoSink: PhotoSink,
    private val transactionRunner: PipelineTransactionRunner = RoomTransactionRunner(database),
    private val burstGroupAssigner: BurstGroupAssigner = BurstGroupAssigner(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val zoneIdProvider: () -> ZoneId = ZoneId::systemDefault,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    suspend fun stageAudio(
        uriString: String,
        onProgress: (ImportAudioProgress) -> Unit = {},
    ): AudioImportResult = audioImporter.importFromUri(uriString, onProgress)

    suspend fun stagePhotos(
        stagedAudio: StagedAudioImport,
        photoUris: List<String>,
        audioEndEpochMsOverride: Long? = null,
    ): List<StagedImportPhoto> = withContext(ioDispatcher) {
        if (photoUris.isEmpty()) return@withContext emptyList()
        val window = resolveAudioWindow(stagedAudio, audioEndEpochMsOverride)
        val zone = zoneIdProvider()
        val photosCacheDir = File(stagedAudio.stagingImportDir, "photos").apply { mkdirs() }
        val thumbsCacheDir = File(stagedAudio.stagingImportDir, "thumbs").apply { mkdirs() }

        photoUris.map { uri ->
            val photoId = idGenerator()
            val stagedFile = File(photosCacheDir, "$photoId.img")
            val thumbFile = File(thumbsCacheDir, "${photoId}_thumb.jpg")
            val inspected = contentSource.copyPhotoAndReadExif(uri, stagedFile, thumbFile)
            val alignment = ExifTimelineAligner.align(
                metadata = inspected.exifMetadata,
                window = window,
                fallbackZone = zone,
            )
            StagedImportPhoto(
                id = photoId,
                displayName = inspected.displayName,
                stagedSourceFile = inspected.stagedSourceFile,
                previewThumbFile = inspected.previewThumbFile,
                exifMetadata = inspected.exifMetadata,
                photoEpochMs = alignment.photoEpochMs,
                offsetMs = alignment.offsetMs,
                matchedByExif = alignment.matchedByExif,
                manuallyAdjusted = false,
            )
        }
    }

    fun realignPhotosWithWindow(
        stagedAudio: StagedAudioImport,
        photos: List<StagedImportPhoto>,
        audioEndEpochMsOverride: Long?,
    ): List<StagedImportPhoto> {
        val window = resolveAudioWindow(stagedAudio, audioEndEpochMsOverride)
        val zone = zoneIdProvider()
        return photos.map { photo ->
            if (photo.manuallyAdjusted) {
                photo
            } else {
                val alignment = ExifTimelineAligner.align(
                    metadata = photo.exifMetadata,
                    window = window,
                    fallbackZone = zone,
                )
                photo.copy(
                    photoEpochMs = alignment.photoEpochMs,
                    offsetMs = alignment.offsetMs,
                    matchedByExif = alignment.matchedByExif,
                )
            }
        }
    }

    suspend fun commitImport(
        stagedAudio: StagedAudioImport,
        title: String,
        scenePresetId: String,
        photos: List<StagedImportPhoto>,
    ): Result<CommittedImportSession> = withContext(ioDispatcher) {
        val sessionId = stagedAudio.sessionId
        val resolvedTitle = title.trim().ifBlank {
            stagedAudio.sourceMetadata.defaultTitle("导入音频")
        }
        val createdEpoch = stagedAudio.sourceMetadata.lastModifiedEpochMs ?: clock()
        val session = RecordingSession(
            id = sessionId,
            title = resolvedTitle,
            scenePresetId = scenePresetId,
            sourceType = SessionSourceType.IMPORTED_AUDIO,
            channelMode = ChannelMode.MONO,
            status = SessionStatus.RECORDED,
            createdAtEpochMs = createdEpoch,
            totalDurationMs = stagedAudio.totalDurationMs,
            speechDurationMs = stagedAudio.speechDurationMs.coerceAtMost(stagedAudio.totalDurationMs),
            isAudioDeleted = false,
            activeNoteId = null,
        )

        val savedAnchors = mutableListOf<MediaAnchor>()
        val writtenPhotoPaths = mutableListOf<String>()
        var committedDb = false

        try {
            val orderedPhotos = photos.sortedBy { it.offsetMs }
            for (photo in orderedPhotos) {
                val clampedOffset = ExifTimelineAligner.clampManualOffset(photo.offsetMs, stagedAudio.totalDurationMs)
                val bytes = photo.stagedSourceFile.readBytes()
                val relativePath = photoSink.save(
                    sessionId = sessionId,
                    offsetMs = clampedOffset,
                    jpegBytes = bytes,
                    rotationDegrees = 0,
                )
                writtenPhotoPaths += relativePath
                val anchorId = idGenerator()
                val decision = burstGroupAssigner.assign(
                    newAnchorId = anchorId,
                    sessionId = sessionId,
                    offsetMs = clampedOffset,
                    existingAnchors = savedAnchors,
                )
                val prevId = decision.previousAnchorIdToUpdate
                if (prevId != null && decision.burstGroupId != null) {
                    val prevIndex = savedAnchors.indexOfFirst { it.id == prevId }
                    if (prevIndex >= 0) {
                        savedAnchors[prevIndex] = savedAnchors[prevIndex].copy(burstGroupId = decision.burstGroupId)
                    }
                }
                savedAnchors += MediaAnchor(
                    id = anchorId,
                    sessionId = sessionId,
                    type = AnchorType.PHOTO,
                    offsetMs = clampedOffset,
                    burstGroupId = decision.burstGroupId,
                    photoRelativePath = relativePath,
                    visionStatus = StepStatus.PENDING,
                )
            }

            transactionRunner.inTransaction {
                database.sessionDao().insert(session.toEntity())
                database.audioChunkDao().upsertAll(stagedAudio.chunks.map { it.toEntity() })
                if (savedAnchors.isNotEmpty()) {
                    database.mediaAnchorDao().upsertAll(savedAnchors.map { it.toEntity() })
                }
            }
            committedDb = true

            searchIndexSynchronizer.indexSessionTitle(session.id, session.title)
            savedAnchors.forEach { searchIndexSynchronizer.indexMediaAnchor(it) }

            runCatching { stagedAudio.stagingImportDir.deleteRecursively() }
            Result.success(CommittedImportSession(session = session, chunks = stagedAudio.chunks, anchors = savedAnchors))
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                rollbackImport(sessionId, stagedAudio.stagingImportDir, committedDb)
            }
            throw e
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                rollbackImport(sessionId, stagedAudio.stagingImportDir, committedDb)
            }
            Result.failure(t)
        }
    }

    suspend fun discardStagedImport(stagedAudio: StagedAudioImport?) {
        if (stagedAudio == null) return
        withContext(NonCancellable + ioDispatcher) {
            runCatching { sessionFileLayout.sessionDir(stagedAudio.sessionId).deleteRecursively() }
            runCatching { stagedAudio.stagingImportDir.deleteRecursively() }
        }
    }

    suspend fun removeStagedPhotoFiles(photo: StagedImportPhoto) {
        withContext(NonCancellable + ioDispatcher) {
            runCatching { photo.stagedSourceFile.delete() }
            runCatching { photo.previewThumbFile?.delete() }
        }
    }

    private suspend fun rollbackImport(
        sessionId: String,
        stagingDir: File,
        committedDb: Boolean,
    ) {
        if (committedDb) {
            runCatching { database.sessionDao().deleteById(sessionId) }
            runCatching { searchIndexSynchronizer.deleteSessionIndex(sessionId) }
        }
        runCatching { sessionFileLayout.sessionDir(sessionId).deleteRecursively() }
        runCatching { stagingDir.deleteRecursively() }
    }

    private fun resolveAudioWindow(
        stagedAudio: StagedAudioImport,
        audioEndEpochMsOverride: Long?,
    ): AudioTimeWindow? {
        val endEpoch = audioEndEpochMsOverride
            ?: stagedAudio.sourceMetadata.lastModifiedEpochMs?.takeIf { stagedAudio.sourceMetadata.referenceTimeKnown }
            ?: return null
        return AudioTimeWindow.fromEndEpochMs(
            endEpochMs = endEpoch,
            totalDurationMs = stagedAudio.totalDurationMs,
        )
    }
}
