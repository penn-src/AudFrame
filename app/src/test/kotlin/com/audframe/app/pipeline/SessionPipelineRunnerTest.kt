package com.audframe.app.pipeline

import com.audframe.app.audio.ChannelEnergyProfileCodec
import com.audframe.core.ai.contract.AsrClient
import com.audframe.core.ai.contract.AsrResponse
import com.audframe.core.ai.contract.AsrSegmentResult
import com.audframe.core.ai.contract.LlmClient
import com.audframe.core.ai.contract.LlmCompletionResponse
import com.audframe.core.ai.contract.TokenUsage
import com.audframe.core.ai.contract.VisionClient
import com.audframe.core.ai.contract.VisionResponse
import com.audframe.core.ai.fake.FixtureAiClients
import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toDomain
import com.audframe.core.data.db.EntityMappers.toEntity
import com.audframe.core.data.search.SearchSourceType
import com.audframe.core.data.search.SearchIndexSynchronizer
import com.audframe.core.data.storage.SessionFileLayout
import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.AudioChunk
import com.audframe.core.domain.model.ChannelMode
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.PipelineStage
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.ScenePreset
import com.audframe.core.domain.model.SessionStatus
import com.audframe.core.domain.model.SessionSourceType
import com.audframe.core.domain.model.StepStatus
import com.audframe.core.domain.model.VisionAnalysisResult
import com.audframe.core.domain.pipeline.PipelineProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class SessionPipelineRunnerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var database: AudFrameDatabase
    private lateinit var synchronizer: SearchIndexSynchronizer
    private lateinit var clients: CountingFixtureClients
    private lateinit var runner: SessionPipelineRunner

    @Before
    fun setUp() {
        database = AudFrameDatabase.createInMemory()
        synchronizer = SearchIndexSynchronizer(database)
        clients = CountingFixtureClients()
        runner = SessionPipelineRunner(
            database = database,
            searchIndexSynchronizer = synchronizer,
            clients = PipelineClients(clients, clients, clients),
            clock = { fixedClock.incrementAndGet().toLong() },
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    // ------------------------------------------------------------------ fixtures

    private val fixedClock = AtomicInteger(1_000_000)

    private val preset = ScenePreset(
        id = "tutoring", name = "家教", description = "d", recommendedChannelMode = ChannelMode.STEREO_ENERGY_DIARIZATION,
        visionSystemPrompt = "vision", summarySystemPrompt = "summary", quickTags = listOf("错题"),
    )
    private val lecturePreset = preset.copy(id = "lecture", name = "上课", recommendedChannelMode = ChannelMode.MONO)

    private fun session(status: SessionStatus = SessionStatus.RECORDED, channelMode: ChannelMode = ChannelMode.STEREO_ENERGY_DIARIZATION) =
        RecordingSession(
            id = "s1", title = "t", scenePresetId = "tutoring", channelMode = channelMode, status = status,
            createdAtEpochMs = 1L, totalDurationMs = 2 * 240_000L, speechDurationMs = 400_000L,
        )

    /** c0 has speech + energy profile; c1 is silent; c2 has speech + energy profile. */
    private fun chunks(sessionId: String = "s1") = listOf(
        AudioChunk(id = "c0", sessionId = sessionId, chunkIndex = 0, filePath = "chunks/c0.m4a", startSessionMs = 0L, actualDurationMs = 240_000L, hasSpeech = true, channelEnergyProfilePath = energyFile("c0", leftDominant = true).absolutePath),
        AudioChunk(id = "c1", sessionId = sessionId, chunkIndex = 1, filePath = "chunks/c1.m4a", startSessionMs = 240_000L, actualDurationMs = 240_000L, hasSpeech = false, channelEnergyProfilePath = energyFile("c1", leftDominant = false).absolutePath),
        AudioChunk(id = "c2", sessionId = sessionId, chunkIndex = 2, filePath = "chunks/c2.m4a", startSessionMs = 480_000L, actualDurationMs = 240_000L, hasSpeech = true, channelEnergyProfilePath = energyFile("c2", leftDominant = false).absolutePath),
    )

    /** Two burst photos in the same group + one standalone + one bookmark. */
    private fun anchors(sessionId: String = "s1") = listOf(
        MediaAnchor(id = "p0", sessionId = sessionId, type = AnchorType.PHOTO, offsetMs = 30_000L, burstGroupId = "b1", tag = "错题", userNote = "第二行", photoRelativePath = "photos/p0.jpg"),
        MediaAnchor(id = "p1", sessionId = sessionId, type = AnchorType.PHOTO, offsetMs = 40_000L, burstGroupId = "b1", photoRelativePath = "photos/p1.jpg"),
        MediaAnchor(id = "p2", sessionId = sessionId, type = AnchorType.PHOTO, offsetMs = 600_000L, photoRelativePath = "photos/p2.jpg"),
        MediaAnchor(id = "bm", sessionId = sessionId, type = AnchorType.BOOKMARK, offsetMs = 100_000L, tag = "考点", userNote = "这里会考"),
    )

    private fun energyFile(name: String, leftDominant: Boolean): File {
        val energyDir = File(temporaryFolder.root, "energy").apply { mkdirs() }
        val file = File(energyDir, "$name.energy")
        // 240 s at 100 ms windows = 2400 frames; only the first few frames matter for FixtureAiClients' 17 s.
        val bytes = ByteArray(4 * 2_400)
        for (frame in 0 until 2_400) {
            val l = if (leftDominant) 4_000 else 300
            val r = if (leftDominant) 300 else 4_000
            ChannelEnergyProfileCodec.encodeSample(l, r, bytes, frame * 4)
        }
        file.writeBytes(bytes)
        return file
    }

    private suspend fun seedSession(status: SessionStatus = SessionStatus.RECORDED, channelMode: ChannelMode = ChannelMode.STEREO_ENERGY_DIARIZATION) {
        database.sessionDao().upsert(session(status, channelMode).toEntity())
        database.audioChunkDao().upsertAll(chunks().map { it.toEntity() })
        database.mediaAnchorDao().upsertAll(anchors().map { it.toEntity() })
        // Built-in presets are seeded by the DB callback; overwrite them with the short test prompts.
        database.scenePresetDao().update(preset.copy(isBuiltIn = true).toEntity())
        database.scenePresetDao().update(lecturePreset.copy(isBuiltIn = true).toEntity())
    }

    // ------------------------------------------------------------------ Stage 1 → 2 → 3


    @Test
    fun relativeSessionPathsResolveForVisionAsrAndDualChannelEnergy() = runBlocking {
        val layout = SessionFileLayout(temporaryFolder.newFolder("sessions"))
        val sessionDir = layout.sessionDir("s1")
        File(layout.photosDir("s1"), "p0.jpg").writeBytes(byteArrayOf(1))
        File(layout.chunksDir("s1"), "c0.m4a").writeBytes(byteArrayOf(1))
        val energy = File(sessionDir, "chunks/c0.energy")
        val energyBytes = ByteArray(4 * 2_400)
        for (frame in 0 until 2_400) {
            ChannelEnergyProfileCodec.encodeSample(4_000, 300, energyBytes, frame * 4)
        }
        energy.writeBytes(energyBytes)
        database.sessionDao().upsert(session().toEntity())
        database.audioChunkDao().upsert(
            AudioChunk(
                id = "c0", sessionId = "s1", chunkIndex = 0, filePath = "chunks/c0.m4a",
                startSessionMs = 0L, actualDurationMs = 240_000L, hasSpeech = true,
                channelEnergyProfilePath = "chunks/c0.energy",
            ).toEntity(),
        )
        database.mediaAnchorDao().upsert(anchors().first().toEntity())
        database.scenePresetDao().update(preset.copy(isBuiltIn = true).toEntity())
        runner = SessionPipelineRunner(
            database = database,
            searchIndexSynchronizer = synchronizer,
            clients = PipelineClients(clients, clients, clients),
            sessionFileLayout = layout,
        )

        val outcome = runner.runFullPipeline("s1")

        assertTrue("outcome=$outcome", outcome is PipelineOutcome.Completed)
        assertEquals(File(sessionDir, "photos/p0.jpg").absolutePath, clients.visionPaths.single())
        assertEquals(File(sessionDir, "chunks/c0.m4a").absolutePath, clients.asrPaths.single())
        assertTrue(clients.visionPaths.single().startsWith(sessionDir.absolutePath))
        assertTrue(clients.asrPaths.single().startsWith(sessionDir.absolutePath))
        assertEquals(listOf("老师", "老师"), database.transcriptSegmentDao().getByChunk("c0").map { it.speakerLabel })
    }

    @Test
    fun fullPipelineRunsAllStagesAndPersistsVisionTranscriptNoteLedgerAndSearchIndex() = runBlocking {
        seedSession()

        val outcome = runner.runFullPipeline("s1")

        assertTrue("outcome=$outcome", outcome is PipelineOutcome.Completed)
        // 3 photos analyzed (bookmark never goes to vision)
        assertEquals(3, clients.visionCalls.get())
        // c0 + c2 transcribed, c1 (silent) skipped with zero ASR calls
        assertEquals(2, clients.asrCalls.get())
        // Single pass → exactly 1 LLM call
        assertEquals(1, clients.llmCalls.get())
        // Fixture transcript has 2 segments per chunk
        assertEquals(4, database.transcriptSegmentDao().getBySession("s1").size)

        val updatedSession = database.sessionDao().getById("s1")!!.toDomain()
        assertEquals(SessionStatus.COMPLETED, updatedSession.status)
        assertNotNull(updatedSession.activeNoteId)

        val photoAnchors = database.mediaAnchorDao().getBySession("s1").filter { it.type == "PHOTO" }
        assertTrue(photoAnchors.all { it.visionStatus == StepStatus.COMPLETED.name })
        assertTrue(photoAnchors.all { it.visionResult != null })
        // Bookmark never has a vision result
        val bookmark = database.mediaAnchorDao().getById("bm")!!
        assertEquals(StepStatus.SKIPPED.name, bookmark.visionStatus)
        assertNull(bookmark.visionResult)

        val chunks = database.audioChunkDao().getBySession("s1")
        assertEquals(StepStatus.COMPLETED.name, chunks[0].asrStatus)
        assertEquals(StepStatus.SKIPPED_SILENCE.name, chunks[1].asrStatus)
        assertEquals(StepStatus.COMPLETED.name, chunks[2].asrStatus)
        assertNull(chunks[0].asrError)

        // Authoritative timeline: fixture segments are 0..8.5s and 8.5..17.2s local → chunk offset
        val segments = database.transcriptSegmentDao().getBySession("s1").map { it.toDomain() }
        assertEquals(0L, segments[0].startSessionMs)
        assertEquals(8_500L, segments[0].endSessionMs)
        assertEquals(480_000L, segments[2].startSessionMs)
        assertEquals(480_000L + 17_200L, segments[3].endSessionMs)

        // Dual-channel speaker labels: c0 is left-dominant (老师), c2 is right-dominant (学生)
        val byChunk = segments.groupBy { it.chunkId }
        assertEquals(listOf("老师", "老师"), byChunk.getValue("c0").map { it.speakerLabel })
        assertEquals(listOf("学生", "学生"), byChunk.getValue("c2").map { it.speakerLabel })

        // Ledger: 3 VISION + 2 ASR + 1 SUMMARY_REDUCE
        val ledger = database.costLedgerDao().getBySession("s1").map { it.toDomain() }
        assertEquals(3, ledger.count { it.stage == PipelineStage.VISION })
        assertEquals(2, ledger.count { it.stage == PipelineStage.ASR })
        assertEquals(1, ledger.count { it.stage == PipelineStage.SUMMARY_REDUCE })
        assertEquals(0, ledger.count { it.stage == PipelineStage.SUMMARY_MAP })
        assertTrue(ledger.all { it.estimatedUsd >= 0.0 })

        // FTS5: vision text, transcript and note are searchable
        val visionHits = synchronizer.search("拉格朗日中值定理")
        assertTrue(visionHits.any { it.sourceType == SearchSourceType.VISION && it.targetId == "p0" })
        val transcriptHits = synchronizer.search("泰勒展开")
        assertTrue(transcriptHits.any { it.sourceType == SearchSourceType.TRANSCRIPT })
        val noteHits = synchronizer.search("课堂概览")
        assertTrue(noteHits.any { it.sourceType == SearchSourceType.NOTE })

        // Burst context hint reached the vision client
        assertTrue(clients.visionContextHints.any { it != null && it.contains("连拍第 1/2 张") && it.contains("错题") })
        assertTrue(clients.visionContextHints.any { it != null && it.contains("连拍第 2/2 张") })
    }

    @Test
    fun timestamplessAsrResponseMapsWholeChunkToOneSegment() = runBlocking {
        seedSession()
        clients.asrResponse = AsrResponse(
            segments = listOf(AsrSegmentResult(0L, 0L, "整段文本")),
            audioSeconds = 240.0, hasWordOrSegmentTimestamps = false,
        )
        runner.runFullPipeline("s1")
        val s1Segments = database.transcriptSegmentDao().getBySession("s1").map { it.toDomain() }
        assertEquals(2, s1Segments.size)
        assertTrue(s1Segments.all { it.text == "整段文本" })
        assertEquals(0L, s1Segments.first { it.chunkId == "c0" }.startSessionMs)
        assertEquals(240_000L, s1Segments.first { it.chunkId == "c0" }.endSessionMs)
        assertEquals(480_000L, s1Segments.first { it.chunkId == "c2" }.startSessionMs)
        assertEquals(720_000L, s1Segments.first { it.chunkId == "c2" }.endSessionMs)
    }

    @Test
    fun resumeAfterCancellationSkipsCompletedNodesWithoutRepeatAiCalls() = runBlocking {
        seedSession()

        // Run 1: a real external cancellation while vision calls are in flight.
        clients.visionCallStarted = CompletableDeferred()
        val job = launch { runner.runFullPipeline("s1") }
        clients.visionCallStarted!!.await()
        job.cancelAndJoin()
        assertEquals(SessionStatus.RECORDED, database.sessionDao().getById("s1")!!.toDomain().status)
        val callsAfterCancel = clients.visionCalls.get()
        assertTrue("at least one vision call started", callsAfterCancel >= 1)
        assertEquals(0, clients.asrCalls.get())

        val afterCancel = database.mediaAnchorDao().getBySession("s1").filter { it.type == "PHOTO" }
        val completedAfterCancel = afterCancel.count { it.visionStatus == StepStatus.COMPLETED.name }
        // Every photo is either committed or rolled back to PENDING — never left in RUNNING/FAILED by a cancel.
        assertTrue(afterCancel.all { it.visionStatus == StepStatus.COMPLETED.name || it.visionStatus == StepStatus.PENDING.name })
        if (completedAfterCancel == 1) {
            val pending = afterCancel.single { it.visionStatus == StepStatus.PENDING.name }.toDomain()
            assertEquals("连拍第 2/2 张", runner.buildVisionContextHint(pending, mapOf("b1" to 2)))
        }

        // Run 2: resume → only the photos that were NOT completed are analyzed (zero repeat calls).
        val outcome = runner.runFullPipeline("s1")
        assertTrue("outcome=$outcome", outcome is PipelineOutcome.Completed)
        assertEquals(
            "vision calls = (calls before cancel) + (3 - completed before cancel)",
            callsAfterCancel + (3 - completedAfterCancel),
            clients.visionCalls.get(),
        )
        assertEquals(2, clients.asrCalls.get())
        assertEquals(1, clients.llmCalls.get())
        assertEquals(SessionStatus.COMPLETED, database.sessionDao().getById("s1")!!.toDomain().status)
        assertEquals(3, database.mediaAnchorDao().getBySession("s1").count { it.visionStatus == StepStatus.COMPLETED.name && it.visionResult != null })
    }

    @Test
    fun resumeAfterCancellationDuringAsrDoesNotRetranscribeCompletedChunks() = runBlocking {
        seedSession()
        clients.asrCallStarted = CompletableDeferred()
        val job = launch { runner.runFullPipeline("s1") }
        clients.asrCallStarted!!.await()
        job.cancelAndJoin()
        assertEquals(SessionStatus.RECORDED, database.sessionDao().getById("s1")!!.toDomain().status)
        // Stage 1 fully done; in-flight chunks were rolled back to PENDING (never RUNNING/FAILED).
        assertEquals(3, database.mediaAnchorDao().getBySession("s1").count { it.visionStatus == StepStatus.COMPLETED.name })
        val chunksAfterCancel = database.audioChunkDao().getBySession("s1")
        assertTrue(chunksAfterCancel.all { it.asrStatus != StepStatus.RUNNING.name && it.asrStatus != StepStatus.FAILED.name })
        val transcribedBefore = chunksAfterCancel.count { it.asrStatus == StepStatus.COMPLETED.name }
        val asrCallsBefore = clients.asrCalls.get()
        val segmentsBefore = database.transcriptSegmentDao().getBySession("s1").size

        val resumed = runner.runFullPipeline("s1")
        assertTrue("outcome=$resumed", resumed is PipelineOutcome.Completed)
        assertEquals(
            "asr calls = (before cancel) + (2 - completed before cancel)",
            asrCallsBefore + (2 - transcribedBefore),
            clients.asrCalls.get(),
        )
        assertEquals(4, database.transcriptSegmentDao().getBySession("s1").size)
        assertEquals(1, clients.llmCalls.get())
        if (transcribedBefore == 1) assertEquals("no duplicate segments for the committed chunk", 2, segmentsBefore)
    }
    @Test
    fun summaryOnlyRegenerationReusesCachedVisionAndTranscriptWithZeroRepeatedCharge() = runBlocking {
        seedSession()
        runner.runFullPipeline("s1")
        val firstNote = database.noteDocumentDao().getBySession("s1").single().toDomain()

        clients.reset()
        val outcome = runner.runSummaryOnly("s1", presetIdOverride = "lecture")
        assertTrue(outcome is PipelineOutcome.Completed)
        assertEquals(0, clients.visionCalls.get())
        assertEquals(0, clients.asrCalls.get())
        assertEquals(1, clients.llmCalls.get())

        val notes = database.noteDocumentDao().getBySession("s1").map { it.toDomain() }
        assertEquals(2, notes.size)
        assertTrue("first version is preserved", notes.any { it.id == firstNote.id })
        val second = notes.first { it.id != firstNote.id }
        assertEquals("lecture", second.presetId)
        val session = database.sessionDao().getById("s1")!!.toDomain()
        assertEquals(second.id, session.activeNoteId)
        // Only the reduce entry was added for the regeneration
        val ledger = database.costLedgerDao().getBySession("s1").map { it.toDomain() }
        assertEquals(2, ledger.count { it.stage == PipelineStage.SUMMARY_REDUCE })
        assertEquals(2, ledger.count { it.stage == PipelineStage.ASR })
    }

    @Test
    fun rollingMapReduceIsUsedWhenTheDocumentExceedsTheModelWindow() = runBlocking {
        seedSession()
        runner = SessionPipelineRunner(database, synchronizer, PipelineClients(clients, clients, clients), clock = { fixedClock.incrementAndGet().toLong() }, llmMaxContextTokens = 400)
        runner.runFullPipeline("s1")
        // Map calls + 1 reduce
        assertTrue(clients.llmCalls.get() >= 3)
        assertTrue(clients.llmJsonModeFlags.contains(true))
        val ledger = database.costLedgerDao().getBySession("s1").map { it.toDomain() }
        assertTrue(ledger.count { it.stage == PipelineStage.SUMMARY_MAP } >= 2)
        assertEquals(1, ledger.count { it.stage == PipelineStage.SUMMARY_REDUCE })
    }

    @Test
    fun nonRetryableFailureMarksSessionFailedAndKeepsCompletedNodes() = runBlocking {
        seedSession()
        clients.visionFailure = RuntimeException("non-retryable boom")
        val outcome = runner.runFullPipeline("s1")
        assertTrue(outcome is PipelineOutcome.Failed)
        assertEquals(SessionStatus.FAILED, database.sessionDao().getById("s1")!!.toDomain().status)
    }

    @Test
    fun retryableFailureReturnsRetryableOutcomeWithoutMarkingSessionFailed() = runBlocking {
        seedSession()
        clients.asrFailure = com.audframe.core.ai.http.AiClientException(
            com.audframe.core.ai.http.AiErrorType.RETRYABLE_SERVER,
            503,
            "HTTP 503: upstream down with Bearer sk-secret-12345678",
        )
        val outcome = runner.runFullPipeline("s1")
        assertTrue(outcome is PipelineOutcome.Retryable)
        val retryable = outcome as PipelineOutcome.Retryable
        assertTrue("reason should keep sanitized cause: ${retryable.reason}", retryable.reason.contains("503"))
        assertFalse("reason must redact secrets: ${retryable.reason}", retryable.reason.contains("sk-secret-12345678"))
        assertNotFailed(database.sessionDao().getById("s1")!!.toDomain().status)
    }

    @Test
    fun visionFailurePrioritizesNonRetryableOverRetryableTimeout() = runBlocking {
        seedSession()
        val retryablePhotoClient = object : VisionClient {
            override suspend fun analyzePhoto(
                imageFilePath: String,
                systemPrompt: String,
                contextHint: String?,
            ): Result<VisionResponse> {
                return when {
                    imageFilePath.contains("p0") -> Result.failure(
                        com.audframe.core.ai.http.AiClientException(
                            com.audframe.core.ai.http.AiErrorType.RETRYABLE_NETWORK,
                            null,
                            "Network failure: SocketTimeoutException",
                        ),
                    )
                    imageFilePath.contains("p1") -> Result.failure(
                        com.audframe.core.ai.http.AiClientException(
                            com.audframe.core.ai.http.AiErrorType.NON_RETRYABLE_BAD_REQUEST,
                            400,
                            "HTTP 400: invalid image payload",
                        ),
                    )
                    else -> clients.analyzePhoto(imageFilePath, systemPrompt, contextHint)
                }
            }
        }
        val localRunner = SessionPipelineRunner(
            database = database,
            searchIndexSynchronizer = synchronizer,
            clients = PipelineClients(retryablePhotoClient, clients, clients),
            clock = { fixedClock.incrementAndGet().toLong() },
        )

        val outcome = localRunner.runFullPipeline("s1")

        assertTrue("non-retryable 400 must win over timeout, got $outcome", outcome is PipelineOutcome.Failed)
        val failed = outcome as PipelineOutcome.Failed
        assertTrue(failed.reason.contains("400"))
        assertEquals(SessionStatus.FAILED, database.sessionDao().getById("s1")!!.toDomain().status)
    }

    @Test
    fun visionFailureOnOnePhotoDoesNotPolluteCompletedOnes() = runBlocking {
        seedSession()
        clients.failVisionForPhoto = "p1"
        val outcome = runner.runFullPipeline("s1")
        assertTrue(outcome is PipelineOutcome.Failed)
        val photos = database.mediaAnchorDao().getBySession("s1").filter { it.type == "PHOTO" }
        assertEquals(2, photos.count { it.visionStatus == StepStatus.COMPLETED.name })
        assertEquals(1, photos.count { it.visionStatus == StepStatus.FAILED.name })
        assertTrue(photos.first { it.id == "p0" }.visionResult != null)
    }

    @Test
    fun progressCallbackReportsMonotonicUnitsAcrossStages() = runBlocking {
        seedSession()
        val progress = mutableListOf<PipelineProgress>()
        runner.onProgress = { progress += it }
        runner.runFullPipeline("s1")
        assertTrue(progress.isNotEmpty())
        assertTrue(progress.first().completedUnits == 0)
        assertEquals(progress.last().completedUnits, progress.last().totalUnits)
        assertTrue(progress.zipWithNext().all { (a, b) -> b.completedUnits >= a.completedUnits })
        assertTrue(progress.any { it.stage == PipelineStage.VISION })
        assertTrue(progress.any { it.stage == PipelineStage.ASR })
        assertTrue(progress.any { it.stage == PipelineStage.SUMMARY_REDUCE })
    }

    @Test
    fun audioOnlyShortTranscriptOmitsPhotoPromptsAndTriggersConciseMode() = runBlocking {
        database.sessionDao().upsert(
            RecordingSession(
                id = "s-short",
                title = "12-07 14:23 录音",
                scenePresetId = "interview",
                channelMode = ChannelMode.MONO,
                status = SessionStatus.RECORDED,
                createdAtEpochMs = 1L,
                totalDurationMs = 30_000L,
                speechDurationMs = 20_000L,
            ).toEntity(),
        )
        database.audioChunkDao().upsert(
            AudioChunk(
                id = "c-short",
                sessionId = "s-short",
                chunkIndex = 0,
                filePath = "chunks/c0.m4a",
                startSessionMs = 0L,
                actualDurationMs = 30_000L,
                hasSpeech = true,
            ).toEntity(),
        )
        clients.asrResponse = AsrResponse(
            segments = listOf(AsrSegmentResult(0L, 12_000L, "今天快速对齐一下下周三发版前的测试安排。")),
            audioSeconds = 12.0,
            hasWordOrSegmentTimestamps = true,
        )
        clients.llmResponse = LlmCompletionResponse(
            content = "# 发版前测试安排确认\n\n本次沟通明确下周三发版前的回归测试分工 [00:00]。",
            usage = TokenUsage(50, 20),
        )

        val outcome = runner.runFullPipeline("s-short")

        assertTrue("outcome=$outcome", outcome is PipelineOutcome.Completed)
        val systemPrompt = clients.llmSystemPrompts.single()
        val userPrompt = clients.llmUserPrompts.single()
        assertFalse("systemPrompt must not mention PHOTO#: $systemPrompt", systemPrompt.contains("PHOTO#"))
        assertFalse("systemPrompt must not mention 照片: $systemPrompt", systemPrompt.contains("照片"))
        assertFalse("systemPrompt must not mention 板书: $systemPrompt", systemPrompt.contains("板书"))
        assertFalse("userPrompt must not mention PHOTO#: $userPrompt", userPrompt.contains("PHOTO#"))
        assertFalse("userPrompt must not mention 照片: $userPrompt", userPrompt.contains("照片"))
        assertTrue("short transcript should trigger concise summary guidance", systemPrompt.contains("当前录音内容较短"))
        assertTrue("short transcript should request 1~3 concise sentences", systemPrompt.contains("1~3 句"))
    }

    @Test
    fun autoGeneratedTitleUpdatesFromConcreteHeadingAndIndexesFtsWhileCustomTitleIsPreserved() = runBlocking {
        database.sessionDao().upsert(
            RecordingSession(
                id = "s-auto",
                title = "12-07 14:23 录音",
                scenePresetId = "meeting",
                channelMode = ChannelMode.MONO,
                status = SessionStatus.RECORDED,
                createdAtEpochMs = 1L,
                totalDurationMs = 60_000L,
                speechDurationMs = 50_000L,
            ).toEntity(),
        )
        database.sessionDao().upsert(
            RecordingSession(
                id = "s-custom",
                title = "我的自定义客户访谈",
                scenePresetId = "interview",
                channelMode = ChannelMode.MONO,
                status = SessionStatus.RECORDED,
                createdAtEpochMs = 2L,
                totalDurationMs = 60_000L,
                speechDurationMs = 50_000L,
            ).toEntity(),
        )
        listOf("s-auto", "s-custom").forEach { sid ->
            database.audioChunkDao().upsert(
                AudioChunk(
                    id = "c-$sid",
                    sessionId = sid,
                    chunkIndex = 0,
                    filePath = "chunks/c0.m4a",
                    startSessionMs = 0L,
                    actualDurationMs = 60_000L,
                    hasSpeech = true,
                ).toEntity(),
            )
        }
        clients.llmResponse = LlmCompletionResponse(
            content = "# 音频网关灰度方案评审\n\n## 会议结论\n- 本周先切 10% 流量验证稳定性 [00:05]。",
            usage = TokenUsage(80, 40),
        )

        assertTrue(runner.runFullPipeline("s-auto") is PipelineOutcome.Completed)
        assertTrue(runner.runFullPipeline("s-custom") is PipelineOutcome.Completed)

        assertEquals("音频网关灰度方案评审", database.sessionDao().getById("s-auto")?.title)
        assertEquals("我的自定义客户访谈", database.sessionDao().getById("s-custom")?.title)

        val titleHits = synchronizer.search("灰度方案评审")
        assertTrue(
            "auto-renamed session title must be searchable in FTS5",
            titleHits.any { it.sessionId == "s-auto" && it.sourceType == SearchSourceType.TITLE },
        )
    }

    private fun assertNotFailed(status: SessionStatus) {
        assertTrue("status should not be FAILED but was $status", status != SessionStatus.FAILED)
    }

    /** Fixture clients with per-call counting, cancellation hooks and per-photo failure injection. */
    class CountingFixtureClients : AsrClient, VisionClient, LlmClient {
        private val delegate = FixtureAiClients()
        val visionCalls = AtomicInteger()
        val asrCalls = AtomicInteger()
        val llmCalls = AtomicInteger()
        val visionContextHints = mutableListOf<String?>()
        val llmJsonModeFlags = mutableListOf<Boolean>()
        val llmSystemPrompts = mutableListOf<String>()
        val llmUserPrompts = mutableListOf<String>()
        val asrPrompts = mutableListOf<String>()
        val visionPaths = java.util.Collections.synchronizedList(mutableListOf<String>())
        val asrPaths = java.util.Collections.synchronizedList(mutableListOf<String>())

        /** Completes when the first vision call starts; used to time an external cancellation. */
        @Volatile var visionCallStarted: CompletableDeferred<Unit>? = null
        @Volatile var asrCallStarted: CompletableDeferred<Unit>? = null
        @Volatile var cancelOnVisionCall: Int? = null
        @Volatile var cancelOnAsrCall: Int? = null
        @Volatile var visionFailure: Throwable? = null
        @Volatile var asrFailure: Throwable? = null
        @Volatile var failVisionForPhoto: String? = null
        @Volatile var asrResponse: AsrResponse? = null
        @Volatile var llmResponse: LlmCompletionResponse? = null

        fun reset() {
            visionCalls.set(0); asrCalls.set(0); llmCalls.set(0)
            visionContextHints.clear(); llmJsonModeFlags.clear(); asrPrompts.clear()
            llmSystemPrompts.clear(); llmUserPrompts.clear()
            visionPaths.clear(); asrPaths.clear()
        }

        override suspend fun analyzePhoto(imageFilePath: String, systemPrompt: String, contextHint: String?): Result<VisionResponse> {
            val call = visionCalls.incrementAndGet()
            visionCallStarted?.complete(Unit)
            visionPaths += imageFilePath
            visionContextHints += contextHint
            visionFailure?.let { throw it }
            if (failVisionForPhoto != null && imageFilePath.contains(failVisionForPhoto!!)) {
                return Result.failure(RuntimeException("simulated vision failure for $imageFilePath"))
            }
            if (cancelOnVisionCall == call) throw CancellationException("cancel on vision call $call")
            return delegate.analyzePhoto(imageFilePath, systemPrompt, contextHint)
        }

        override suspend fun transcribe(audioFilePath: String, prompt: String, languageHint: String?): Result<AsrResponse> {
            val call = asrCalls.incrementAndGet()
            asrCallStarted?.complete(Unit)
            asrPaths += audioFilePath
            asrPrompts += prompt
            asrFailure?.let { throw it }
            if (cancelOnAsrCall == call) throw CancellationException("cancel on asr call $call")
            return asrResponse?.let { Result.success(it) } ?: delegate.transcribe(audioFilePath, prompt, languageHint)
        }

        override suspend fun complete(systemPrompt: String, userPrompt: String, jsonMode: Boolean): Result<LlmCompletionResponse> {
            llmCalls.incrementAndGet()
            llmJsonModeFlags += jsonMode
            llmSystemPrompts += systemPrompt
            llmUserPrompts += userPrompt
            return llmResponse?.let { Result.success(it) } ?: delegate.complete(systemPrompt, userPrompt, jsonMode)
        }
    }
}
