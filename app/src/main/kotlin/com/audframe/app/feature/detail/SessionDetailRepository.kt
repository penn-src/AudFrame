package com.audframe.app.feature.detail

import com.audframe.core.ai.config.AiMode
import com.audframe.core.ai.contract.TokenUsage
import com.audframe.core.ai.http.AiClientException
import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toDomain
import com.audframe.core.data.db.EntityMappers.toEntity
import com.audframe.core.data.search.SearchIndexSynchronizer
import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.CostLedgerEntry
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.NoteDocument
import com.audframe.core.domain.model.PipelineStage
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.ScenePreset
import com.audframe.core.domain.model.StepStatus
import com.audframe.core.domain.model.TranscriptSegment
import com.audframe.core.domain.pipeline.CostCalculator
import com.audframe.app.feature.capture.PhotoFileStore
import com.audframe.app.feature.capture.RecordingAnchorRepository
import com.audframe.app.pipeline.PipelineClients
import com.audframe.app.pipeline.PipelineModelNames
import com.audframe.app.pipeline.PipelinePricing
import com.audframe.app.pipeline.VisionImagePreparer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** Persists an inserted photo (original + thumbnail) and returns the original's relative path. */
fun interface PhotoSink {
    /** @throws Exception when the bytes cannot be decoded or written. */
    suspend fun save(sessionId: String, offsetMs: Long, jpegBytes: ByteArray, rotationDegrees: Int): String
}

/** Production sink: real JPEG orientation/downsampling/thumbnail via [PhotoFileStore]. */
class PhotoFileStoreSink(private val store: PhotoFileStore) : PhotoSink {
    override suspend fun save(sessionId: String, offsetMs: Long, jpegBytes: ByteArray, rotationDegrees: Int): String =
        store.saveCapturedJpeg(sessionId, offsetMs, jpegBytes, rotationDegrees).photoRelativePath
}

/** Resolves a session-relative photo path to an absolute file path (production). */
fun defaultPhotoPathResolver(store: PhotoFileStore): (String, String) -> String = { sessionId, relativePath ->
    store.photoFileFor(sessionId, relativePath).absolutePath
}

/** Test sink: writes the raw bytes without touching android.graphics (no Bitmap in JVM unit tests). */
class RawBytesPhotoSink(private val root: File) : PhotoSink {
    override suspend fun save(sessionId: String, offsetMs: Long, jpegBytes: ByteArray, rotationDegrees: Int): String {
        val relativePath = "photos/photo_%06d_%s.jpg".format(offsetMs / 1_000L, java.util.UUID.randomUUID().toString().take(8))
        val target = File(root, "$sessionId/$relativePath")
        target.parentFile?.mkdirs()
        target.writeBytes(jpegBytes)
        return relativePath
    }
}

/** Everything a single-photo vision run needs, resolved for the current [AiMode]. */
data class VisionRuntime(
    val clients: PipelineClients,
    val pricing: PipelinePricing = PipelinePricing(),
    val modelNames: PipelineModelNames = PipelineModelNames(),
)

/** One immutable snapshot of everything the detail screen renders. */
data class SessionDetailSnapshot(
    val session: RecordingSession,
    val notes: List<NoteDocument>,
    val segments: List<TranscriptSegment>,
    val anchors: List<MediaAnchor>,
    val scenePresets: List<ScenePreset>,
) {
    val photoAnchors: List<MediaAnchor> get() = anchors.filter { it.type == AnchorType.PHOTO }
    val bookmarkAnchors: List<MediaAnchor> get() = anchors.filter { it.type == AnchorType.BOOKMARK }
    val activeNote: NoteDocument? get() = notes.firstOrNull { it.id == session.activeNoteId } ?: notes.firstOrNull()
}

/**
 * Session-detail data facade (M3.3). All writes stay inside Room + FTS5 and reuse the existing
 * capture / pipeline primitives; nothing here touches the network directly.
 */
class SessionDetailRepository(
    private val database: AudFrameDatabase,
    private val searchIndexSynchronizer: SearchIndexSynchronizer,
    private val recordingAnchorRepository: RecordingAnchorRepository,
    private val photoSink: PhotoSink,
    private val originalPathResolver: (sessionId: String, relativePath: String) -> String,
    private val imagePreparer: VisionImagePreparer,
    private val visionRuntimeProvider: suspend () -> VisionRuntime,
    private val modeProvider: () -> AiMode = { AiMode.OFFLINE_FIXTURE },
    private val summaryEnqueuer: SummaryRegenerationEnqueuer = SummaryRegenerationEnqueuer { _, _, _ -> },
    private val fullPipelineEnqueuer: FullPipelineEnqueuer = FullPipelineEnqueuer { _, _ -> },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val sessionDao get() = database.sessionDao()
    private val segmentDao get() = database.transcriptSegmentDao()
    private val anchorDao get() = database.mediaAnchorDao()
    private val noteDao get() = database.noteDocumentDao()
    private val presetDao get() = database.scenePresetDao()
    private val ledgerDao get() = database.costLedgerDao()

    /** Reactive single-session snapshot; Room invalidation keeps notes / segments / anchors live. */
    fun observeDetail(sessionId: String): Flow<SessionDetailSnapshot?> = combine(
        sessionDao.observeById(sessionId),
        noteDao.observeBySession(sessionId),
        segmentDao.observeBySession(sessionId),
        anchorDao.observeBySession(sessionId),
        presetDao.observeAll(),
    ) { session, notes, segments, anchors, presets ->
        if (session == null) {
            null
        } else {
            SessionDetailSnapshot(
                session = session.toDomain(),
                notes = notes.map { it.toDomain() },
                segments = segments.map { it.toDomain() },
                anchors = anchors.map { it.toDomain() },
                scenePresets = presets.map { it.toDomain() },
            )
        }
    }

    // ------------------------------------------------------------------ notes

    /** Points the session at another immutable note version. Partial UPDATE never cascades. */
    suspend fun switchActiveNote(sessionId: String, noteId: String): RecordingSession? {
        val session = sessionDao.getById(sessionId)?.toDomain() ?: return null
        val target = noteDao.getById(noteId)?.toDomain()
        if (target == null || target.sessionId != sessionId) return null
        val updated = session.copy(activeNoteId = noteId)
        sessionDao.updateActiveNote(sessionId, noteId)
        return updated
    }

    /** Re-runs only Stage 3; vision + transcript stay cached and are never re-billed. */
    fun regenerateSummary(sessionId: String, presetId: String) {
        val requiresNetwork = modeProvider() == AiMode.LIVE_BYOK
        summaryEnqueuer.enqueueSummaryRegeneration(sessionId, presetId, requiresNetwork)
    }

    /**
     * First-time generation for a session that has no transcript yet. The chosen preset becomes the
     * session's scene (partial UPDATE, never a cascade), then the full pipeline is enqueued so the
     * user gets ASR + summary instead of a summary over empty text.
     */
    suspend fun runFullPipeline(sessionId: String, presetId: String) {
        val session = sessionDao.getById(sessionId)?.toDomain() ?: return
        if (presetDao.getById(presetId) != null && session.scenePresetId != presetId) {
            sessionDao.updateScenePreset(sessionId, presetId)
        }
        val requiresNetwork = modeProvider() == AiMode.LIVE_BYOK
        fullPipelineEnqueuer.enqueueFullPipeline(sessionId, requiresNetwork)
    }

    // ------------------------------------------------------------------ transcript editing

    /**
     * Fixes a typo in one sentence. Room and FTS5 are updated together; blank text is rejected so a
     * valid segment can never be blanked out by an accidental edit.
     */
    suspend fun updateTranscriptSegmentText(segmentId: String, newText: String): TranscriptSegment {
        val trimmed = newText.trim()
        require(trimmed.isNotEmpty()) { "Transcript text must not be blank" }
        val existing = segmentDao.getById(segmentId)?.toDomain() ?: error("Transcript segment not found: $segmentId")
        val updated = existing.copy(text = trimmed)
        segmentDao.update(updated.toEntity())
        searchIndexSynchronizer.upsertTranscriptSegment(updated)
        return updated
    }

    // ------------------------------------------------------------------ photo insertion

    /**
     * Adds a photo (from the gallery or a re-shoot) at [offsetMs]: original + thumbnail on disk,
     * Room row with 30s burst grouping, and an FTS5 row as soon as a tag/note or vision result exists.
     */
    suspend fun insertPhotoFromBytes(
        sessionId: String,
        offsetMs: Long,
        jpegBytes: ByteArray,
        rotationDegrees: Int = 0,
    ): MediaAnchor {
        val relativePath = photoSink.save(sessionId, offsetMs, jpegBytes, rotationDegrees)
        return recordingAnchorRepository.savePhotoAnchor(
            sessionId = sessionId,
            offsetMs = offsetMs,
            photoRelativePath = relativePath,
        )
    }

    // ------------------------------------------------------------------ single-photo vision

    /**
     * Runs vision analysis for exactly one anchor through the current [AiMode]: OFFLINE_FIXTURE uses
     * the zero-cost fixture client, LIVE_BYOK decrypts the key for this call only. On success the
     * anchor is COMPLETED, a VISION ledger row is written and the FTS5 index is refreshed. On failure
     * the anchor becomes FAILED and a sanitized message is returned; the key never reaches any error.
     */
    suspend fun analyzeSinglePhoto(sessionId: String, anchorId: String): Result<MediaAnchor> {
        val anchor = anchorDao.getByIdForSession(sessionId, anchorId)?.toDomain()
            ?: return Result.failure(IllegalArgumentException("Photo anchor not found"))
        if (anchor.type != AnchorType.PHOTO) return Result.failure(IllegalArgumentException("Anchor is not a photo"))
        val relativePath = anchor.photoRelativePath ?: return Result.failure(IllegalArgumentException("Photo file missing"))
        val originalPath = originalPathResolver(sessionId, relativePath)

        anchorDao.update(anchor.copy(visionStatus = StepStatus.RUNNING).toEntity())
        var tempPath: String? = null
        return try {
            val runtime = visionRuntimeProvider()
            tempPath = imagePreparer.prepare(originalPath)
            val preset = presetDao.getById(sessionDao.getById(sessionId)?.scenePresetId.orEmpty())?.toDomain()
            val response = runtime.clients.vision
                .analyzePhoto(tempPath, preset?.visionSystemPrompt.orEmpty(), visionContextHint(anchor))
                .getOrThrow()
            val completed = anchor.copy(visionStatus = StepStatus.COMPLETED, visionResult = response.result)
            anchorDao.update(completed.toEntity())
            recordVisionLedger(sessionId, response.usage, runtime)
            searchIndexSynchronizer.indexMediaAnchor(completed)
            Result.success(completed)
        } catch (e: CancellationException) {
            withContext(kotlinx.coroutines.NonCancellable) { anchorDao.update(anchor.copy(visionStatus = StepStatus.PENDING).toEntity()) }
            throw e
        } catch (e: Throwable) {
            anchorDao.update(anchor.copy(visionStatus = StepStatus.FAILED).toEntity())
            val safeMessage = when (e) {
                is AiClientException -> e.safeMessage
                else -> AiClientException.sanitize(e.message ?: "Photo analysis failed")
            }
            Result.failure(IllegalStateException(safeMessage))
        } finally {
            tempPath?.let { imagePreparer.cleanup(it) }
        }
    }

    private fun visionContextHint(anchor: MediaAnchor): String? {
        val parts = mutableListOf<String>()
        anchor.tag?.takeIf(String::isNotBlank)?.let { parts += "用户标签: $it" }
        anchor.userNote?.takeIf(String::isNotBlank)?.let { parts += "用户短注: $it" }
        return if (parts.isEmpty()) null else parts.joinToString("；")
    }

    private suspend fun recordVisionLedger(sessionId: String, usage: TokenUsage, runtime: VisionRuntime) {
        val usd = CostCalculator.estimateUsd(
            promptTokens = usage.promptTokens,
            completionTokens = usage.completionTokens,
            inputUsdPerMillionTokens = runtime.pricing.visionInputUsdPerMillion,
            outputUsdPerMillionTokens = runtime.pricing.visionOutputUsdPerMillion,
        )
        ledgerDao.insertOrThrow(
            CostLedgerEntry(
                id = UUID.randomUUID().toString(),
                sessionId = sessionId,
                stage = PipelineStage.VISION,
                providerName = runtime.modelNames.visionProvider,
                modelName = runtime.modelNames.vision,
                promptTokens = usage.promptTokens,
                completionTokens = usage.completionTokens,
                estimatedUsd = usd,
                createdAtEpochMs = clock(),
            ).toEntity(),
        )
    }

    // ------------------------------------------------------------------ pipeline bridge

    /** Injected by AppContainer; keeps this repository free of any WorkManager dependency. */
    fun interface SummaryRegenerationEnqueuer {
        fun enqueueSummaryRegeneration(sessionId: String, presetId: String, requiresNetwork: Boolean)
    }

    fun interface FullPipelineEnqueuer {
        fun enqueueFullPipeline(sessionId: String, requiresNetwork: Boolean)
    }
}
