package com.audframe.app.feature.detail

import com.audframe.app.feature.capture.PhotoFileStore
import com.audframe.app.feature.detail.PhotoSink
import com.audframe.app.feature.detail.RawBytesPhotoSink
import com.audframe.app.pipeline.NoOpVisionImagePreparer
import com.audframe.app.pipeline.PipelineClients
import com.audframe.app.pipeline.SequentialTransactionRunner
import com.audframe.core.ai.config.AiMode
import com.audframe.core.ai.contract.LlmClient
import com.audframe.core.ai.contract.LlmCompletionResponse
import com.audframe.core.ai.contract.TokenUsage
import com.audframe.core.ai.contract.VisionClient
import com.audframe.core.ai.contract.VisionResponse
import com.audframe.core.ai.fake.FixtureAiClients
import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toDomain
import com.audframe.core.data.db.EntityMappers.toEntity
import com.audframe.core.data.search.SearchIndexSynchronizer
import com.audframe.core.data.search.SearchSourceType
import com.audframe.core.data.storage.SessionFileLayout
import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.AudioChunk
import com.audframe.core.domain.model.CostLedgerEntry
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.NoteDocument
import com.audframe.core.domain.model.PipelineStage
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.StepStatus
import com.audframe.core.domain.model.TranscriptSegment
import com.audframe.core.domain.model.VisionAnalysisResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class SessionDetailRepositoryTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var database: AudFrameDatabase
    private lateinit var layout: SessionFileLayout
    private lateinit var synchronizer: SearchIndexSynchronizer
    private lateinit var photoFileStore: PhotoFileStore
    private lateinit var repository: SessionDetailRepository
    private val visionCalls = AtomicInteger(0)
    private val llmCalls = AtomicInteger(0)

    @Before
    fun setUp() {
        database = AudFrameDatabase.createInMemory()
        layout = SessionFileLayout(temporaryFolder.newFolder("sessions"))
        synchronizer = SearchIndexSynchronizer(database)
        photoFileStore = PhotoFileStore(layout, shortIdFactory = { "a1b2" })
        repository = buildRepository(AiMode.OFFLINE_FIXTURE)
    }

    @After
    fun tearDown() {
        database.close()
    }

    // ------------------------------------------------------------------ fixtures

    private fun buildRepository(mode: AiMode): SessionDetailRepository {
        val fixtures = FixtureAiClients()
        val countingVision = object : VisionClient {
            override suspend fun analyzePhoto(imageFilePath: String, systemPrompt: String, contextHint: String?): Result<VisionResponse> {
                visionCalls.incrementAndGet()
                return fixtures.analyzePhoto(imageFilePath, systemPrompt, contextHint)
            }
        }
        val countingLlm = object : LlmClient {
            override suspend fun complete(systemPrompt: String, userPrompt: String, jsonMode: Boolean): Result<LlmCompletionResponse> {
                llmCalls.incrementAndGet()
                return fixtures.complete(systemPrompt, userPrompt, jsonMode)
            }
        }
        return SessionDetailRepository(
            database = database,
            searchIndexSynchronizer = synchronizer,
            recordingAnchorRepository = com.audframe.app.feature.capture.RecordingAnchorRepository(
                photoFileStore = photoFileStore,
                database = database,
                searchIndexSynchronizer = synchronizer,
            ),
            photoSink = RawBytesPhotoSink(temporaryFolder.newFolder("raw-photos")),
            originalPathResolver = { sessionId, relativePath -> File(temporaryFolder.root, "raw-photos/$sessionId/$relativePath").absolutePath },
            imagePreparer = NoOpVisionImagePreparer(),
            visionRuntimeProvider = { VisionRuntime(PipelineClients(countingVision, fixtures, countingLlm)) },
            modeProvider = { mode },
            fullPipelineEnqueuer = { sessionId, _ -> fullPipelineTargets += sessionId },
            clock = { 1_000L },
        )
    }

    private val fullPipelineTargets = mutableListOf<String>()

    private suspend fun seedSession(activeNoteId: String? = null) {
        database.sessionDao().upsert(
            RecordingSession(
                id = SESSION_ID, title = "微积分辅导", scenePresetId = "tutoring",
                createdAtEpochMs = 1L, totalDurationMs = 60_000L, activeNoteId = activeNoteId,
            ).toEntity(),
        )
        database.audioChunkDao().upsert(
            AudioChunk(
                id = "c0", sessionId = SESSION_ID, chunkIndex = 0, filePath = "chunks/chunk_0000.m4a",
                startSessionMs = 0L, actualDurationMs = 60_000L,
            ).toEntity(),
        )
    }

    // ------------------------------------------------------------------ transcript edit + FTS5

    @Test
    fun editingTranscriptUpdatesRoomAndKeepsFts5InSyncForShortAndLongChinese() = runBlocking {
        seedSession()
        database.transcriptSegmentDao().insertOrIgnore(
            TranscriptSegment(
                id = "seg-1", sessionId = SESSION_ID, chunkId = "c0",
                startSessionMs = 1_000L, endSessionMs = 5_000L, speakerLabel = "老师", text = "这里用到拉格朗日中值定理",
            ).toEntity(),
        )
        synchronizer.indexTranscriptSegments(SESSION_ID, database.transcriptSegmentDao().getBySession(SESSION_ID).map { it.toDomain() })

        val updated = repository.updateTranscriptSegmentText("seg-1", "  这里用到洛必达法则与泰勒展开  ")

        assertEquals("这里用到洛必达法则与泰勒展开", updated.text)
        assertEquals("这里用到洛必达法则与泰勒展开", database.transcriptSegmentDao().getById("seg-1")?.text)
        val twoChar = synchronizer.search("洛必")
        val long = synchronizer.search("泰勒展开")
        assertTrue(twoChar.any { it.sourceType == SearchSourceType.TRANSCRIPT && it.targetId == "seg-1" })
        assertTrue(long.any { it.sourceType == SearchSourceType.TRANSCRIPT && it.targetId == "seg-1" })
        assertTrue(synchronizer.search("拉格朗日").none { it.sourceType == SearchSourceType.TRANSCRIPT })
    }

    @Test
    fun blankTranscriptEditIsRejectedAndOriginalTextPreserved() = runBlocking {
        seedSession()
        database.transcriptSegmentDao().insertOrIgnore(
            TranscriptSegment(
                id = "seg-1", sessionId = SESSION_ID, chunkId = "c0",
                startSessionMs = 1_000L, endSessionMs = 5_000L, text = "原文不能丢",
            ).toEntity(),
        )
        synchronizer.indexTranscriptSegments(SESSION_ID, database.transcriptSegmentDao().getBySession(SESSION_ID).map { it.toDomain() })

        val result = runCatching { repository.updateTranscriptSegmentText("seg-1", "   ") }

        assertTrue(result.isFailure)
        assertEquals("原文不能丢", database.transcriptSegmentDao().getById("seg-1")?.text)
        assertTrue(synchronizer.search("原文不能丢").any { it.sourceType == SearchSourceType.TRANSCRIPT })
    }

    @Test
    fun missingSegmentEditFailsWithoutTouchingIndex() = runBlocking {
        seedSession()
        val result = runCatching { repository.updateTranscriptSegmentText("ghost", "新文本") }
        assertTrue(result.isFailure)
        assertTrue(synchronizer.search("新文本").isEmpty())
    }

    // ------------------------------------------------------------------ note switching

    @Test
    fun switchingActiveNoteKeepsEveryVersionAndPointsSessionAtNewNote() = runBlocking {
        val older = NoteDocument(
            id = "note-a", sessionId = SESSION_ID, presetId = "tutoring", modelUsed = "fixture-llm",
            createdAtEpochMs = 100L, suggestedTitle = "版本 A", markdownBody = "# A",
        )
        val newer = NoteDocument(
            id = "note-b", sessionId = SESSION_ID, presetId = "lecture", modelUsed = "fixture-llm",
            createdAtEpochMs = 200L, suggestedTitle = "版本 B", markdownBody = "# B",
        )
        seedSession(activeNoteId = older.id)
        database.noteDocumentDao().upsert(older.toEntity())
        database.noteDocumentDao().upsert(newer.toEntity())

        repository.switchActiveNote(SESSION_ID, newer.id)

        val session = database.sessionDao().getById(SESSION_ID)?.toDomain()
        assertEquals(newer.id, session?.activeNoteId)
        val notes = database.noteDocumentDao().getBySession(SESSION_ID)
        assertEquals(setOf("note-a", "note-b"), notes.map { it.id }.toSet())
        assertNotNull(database.sessionDao().getById(SESSION_ID))
    }

    // ------------------------------------------------------------------ photo insertion

    @Test
    fun insertedPhotoWritesOriginalAndThumbnailAndMediaAnchorWithBurstGroup() = runBlocking {
        seedSession()
        val jpeg = tinyJpeg()

        val first = repository.insertPhotoFromBytes(SESSION_ID, 10_000L, jpeg)
        val second = repository.insertPhotoFromBytes(SESSION_ID, 25_000L, jpeg)

        val anchors = database.mediaAnchorDao().getBySession(SESSION_ID)
        assertEquals(2, anchors.size)
        assertEquals(AnchorType.PHOTO, first.type)
        assertEquals(StepStatus.PENDING, first.visionStatus)
        val persistedFirst = anchors.first { it.id == first.id }
        val persistedSecond = anchors.first { it.id == second.id }
        assertNotNull(persistedSecond.burstGroupId)
        assertEquals("photos within 30s share a burst group", persistedSecond.burstGroupId, persistedFirst.burstGroupId)
        val original = File(temporaryFolder.root, "raw-photos/$SESSION_ID/${first.photoRelativePath}")
        assertTrue(original.isFile && original.length() > 0)
        assertTrue(synchronizer.search("补插").isEmpty())
    }

    @Test
    fun insertedPhotoAppearsInObserveDetailAndSetsActiveSessionDurationUnchanged() = runBlocking {
        seedSession()
        val detail = repository.observeDetail(SESSION_ID).first()
        assertNotNull(detail)
        assertTrue(detail?.photoAnchors.orEmpty().isEmpty())

        repository.insertPhotoFromBytes(SESSION_ID, 5_000L, tinyJpeg())

        val after = requireNotNull(repository.observeDetail(SESSION_ID).first())
        assertEquals(1, after.photoAnchors.size)
        assertEquals(5_000L, after.photoAnchors.single().offsetMs)
        assertEquals(60_000L, after.session.totalDurationMs)
    }

    // ------------------------------------------------------------------ single-photo analysis

    @Test
    fun analyzeSinglePhotoInFixtureModePersistsVisionResultLedgerAndFtsIndex() = runBlocking {
        seedSession()
        val anchor = repository.insertPhotoFromBytes(SESSION_ID, 12_000L, tinyJpeg())

        val analyzed = repository.analyzeSinglePhoto(SESSION_ID, anchor.id).getOrThrow()

        assertEquals(StepStatus.COMPLETED, analyzed.visionStatus)
        assertTrue(analyzed.visionResult?.summary.orEmpty().contains("错题"))
        val persisted = database.mediaAnchorDao().getById(anchor.id)?.toDomain()
        assertEquals(StepStatus.COMPLETED, persisted?.visionStatus)
        assertEquals(1, visionCalls.get())

        val ledger = database.costLedgerDao().getBySession(SESSION_ID)
        assertEquals(listOf(PipelineStage.VISION.name), ledger.map { it.stage })
        assertEquals("offline-fixture", ledger.single().providerName)

        val hits = synchronizer.search("泰勒展开")
        assertTrue(hits.any { it.sourceType == SearchSourceType.VISION && it.targetId == anchor.id })
        val terms = synchronizer.search("拉格朗日")
        assertTrue(terms.any { it.sourceType == SearchSourceType.VISION })
    }

    @Test
    fun analyzeSinglePhotoFailureMarksAnchorFailedAndReturnsSanitizedError() = runBlocking {
        seedSession()
        val anchor = repository.insertPhotoFromBytes(SESSION_ID, 12_000L, tinyJpeg())
        val failing = SessionDetailRepository(
            database = database,
            searchIndexSynchronizer = synchronizer,
            recordingAnchorRepository = com.audframe.app.feature.capture.RecordingAnchorRepository(database, synchronizer, photoFileStore),
            photoSink = RawBytesPhotoSink(temporaryFolder.newFolder("raw-photos-2")),
            originalPathResolver = { sessionId, relativePath -> File(temporaryFolder.root, "raw-photos-2/$sessionId/$relativePath").absolutePath },
            imagePreparer = NoOpVisionImagePreparer(),
            visionRuntimeProvider = { VisionRuntime(PipelineClients(FailingVisionClient(), FixtureAiClients(), FixtureAiClients())) },
            modeProvider = { AiMode.OFFLINE_FIXTURE },
            clock = { 1_000L },
        )

        val result = failing.analyzeSinglePhoto(SESSION_ID, anchor.id)

        assertTrue(result.isFailure)
        assertEquals(StepStatus.FAILED.name, database.mediaAnchorDao().getById(anchor.id)?.visionStatus)
        assertNull(database.mediaAnchorDao().getById(anchor.id)?.visionResult)
        assertEquals(0, database.costLedgerDao().getBySession(SESSION_ID).size)
    }

    @Test
    fun analyzeMissingAnchorFailsWithoutCallingVision() = runBlocking {
        seedSession()

        val result = repository.analyzeSinglePhoto(SESSION_ID, "ghost")

        assertTrue(result.isFailure)
        assertEquals(0, visionCalls.get())
    }

    @Test
    fun analyzeNonPhotoAnchorIsRejected() = runBlocking {
        seedSession()
        val bookmark = com.audframe.app.feature.capture.RecordingAnchorRepository(database, synchronizer, photoFileStore)
            .createBookmarkAnchor(SESSION_ID, 1_000L, tag = "考点")

        val result = repository.analyzeSinglePhoto(SESSION_ID, bookmark.id)

        assertTrue(result.isFailure)
        assertEquals(StepStatus.SKIPPED.name, database.mediaAnchorDao().getById(bookmark.id)?.visionStatus)
    }

    @Test
    fun runFullPipelineUpdatesSceneAndEnqueuesOnceWithoutTouchingChildren() = runBlocking {
        seedSession()
        database.noteDocumentDao().upsert(
            NoteDocument(
                id = "note-keep", sessionId = SESSION_ID, presetId = "tutoring", modelUsed = "m",
                createdAtEpochMs = 1L, suggestedTitle = "keep", markdownBody = "# keep",
            ).toEntity(),
        )

        repository.runFullPipeline(SESSION_ID, "lecture")

        assertEquals(listOf(SESSION_ID), fullPipelineTargets)
        assertEquals("lecture", database.sessionDao().getById(SESSION_ID)?.scenePresetId)
        assertNotNull("partial update must never cascade", database.sessionDao().getById(SESSION_ID))
        assertEquals(listOf("note-keep"), database.noteDocumentDao().getBySession(SESSION_ID).map { it.id })
    }

    @Test
    fun runFullPipelineDoesNothingForUnknownSession() = runBlocking {
        repository.runFullPipeline("ghost", "lecture")

        assertTrue(fullPipelineTargets.isEmpty())
    }

    private class FailingVisionClient : VisionClient {
        override suspend fun analyzePhoto(imageFilePath: String, systemPrompt: String, contextHint: String?): Result<VisionResponse> =
            Result.failure(IllegalStateException("boom"))
    }

    /** Arbitrary non-empty bytes: the RawBytesPhotoSink + NoOp preparer keep JVM tests Bitmap-free. */
    private fun tinyJpeg(): ByteArray = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x01)

    private companion object {
        const val SESSION_ID = "session-detail"
    }
}
