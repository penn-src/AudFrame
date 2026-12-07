package com.audframe.app.feature.billing

import com.audframe.core.ai.config.AiMode
import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toEntity
import com.audframe.core.data.settings.StoredAiSettings
import com.audframe.core.data.settings.StoredEndpointSettings
import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.AudioChunk
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.StepStatus
import com.audframe.core.domain.model.TranscriptSegment
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PreFlightEstimateUseCaseTest {
    private lateinit var database: AudFrameDatabase
    private val sessionIds = mutableListOf<String>()

    @Before
    fun setUp() {
        database = AudFrameDatabase.createInMemory()
    }

    @After
    fun tearDown() {
        database.close()
    }

    // ------------------------------------------------------------------ fixtures

    private suspend fun seedSession(id: String, title: String = "微积分辅导") {
        sessionIds += id
        database.sessionDao().upsert(
            RecordingSession(id = id, title = title, scenePresetId = "tutoring", createdAtEpochMs = 1L, totalDurationMs = 1_800_000L).toEntity(),
        )
    }

    private suspend fun seedChunk(id: String, sessionId: String, index: Int, durationMs: Long, hasSpeech: Boolean = true, asrStatus: StepStatus = StepStatus.PENDING) {
        database.audioChunkDao().upsert(
            AudioChunk(
                id = id, sessionId = sessionId, chunkIndex = index, filePath = "chunks/$id.m4a",
                startSessionMs = index * 240_000L, actualDurationMs = durationMs,
                hasSpeech = hasSpeech, asrStatus = asrStatus,
            ).toEntity(),
        )
    }

    private suspend fun seedPhoto(id: String, sessionId: String, offsetMs: Long, status: StepStatus = StepStatus.PENDING) {
        database.mediaAnchorDao().upsert(
            MediaAnchor(
                id = id, sessionId = sessionId, type = AnchorType.PHOTO, offsetMs = offsetMs,
                photoRelativePath = "photos/$id.jpg", visionStatus = status,
            ).toEntity(),
        )
    }

    private suspend fun seedTranscript(sessionId: String, chunkId: String, text: String, startMs: Long = 0L) {
        database.transcriptSegmentDao().insertOrIgnore(
            TranscriptSegment(
                id = "$sessionId-$chunkId-$startMs", sessionId = sessionId, chunkId = chunkId,
                startSessionMs = startMs, endSessionMs = startMs + 5_000L, text = text,
            ).toEntity(),
        )
    }

    private val liveSettings = StoredAiSettings(
        aiModeName = "LIVE_BYOK",
        asrEngine = StoredAiSettings.ASR_ENGINE_CLOUD_BYOK,
        asr = StoredEndpointSettings(model = "whisper-1", audioUsdPerMinute = 0.006),
        vision = StoredEndpointSettings(model = "gpt-4.1-mini", inputUsdPerMillionTokens = 0.40, outputUsdPerMillionTokens = 1.60),
        llm = StoredEndpointSettings(model = "gpt-4.1-mini", maxContextTokens = 128_000, inputUsdPerMillionTokens = 0.40, outputUsdPerMillionTokens = 1.60),
    )

    private fun useCase(
        mode: AiMode,
        settings: StoredAiSettings = liveSettings,
        skipDefault: Boolean = false,
    ) = PreFlightEstimateUseCase(
        database = database,
        modeProvider = { mode },
        settingsProvider = { flowOf(settings.copy(skipPreFlightCostCheck = skipDefault)) },
    )

    // ------------------------------------------------------------------ tests

    @Test
    fun `half cached session counts pending vs cached photos and speech precisely`() = runTest {
        seedSession("s1")
        seedChunk("c0", "s1", 0, 240_000L, hasSpeech = true, asrStatus = StepStatus.COMPLETED)
        seedChunk("c1", "s1", 1, 240_000L, hasSpeech = true, asrStatus = StepStatus.PENDING)
        seedChunk("c2", "s1", 2, 240_000L, hasSpeech = false, asrStatus = StepStatus.PENDING)
        seedChunk("c3", "s1", 3, 120_000L, hasSpeech = true, asrStatus = StepStatus.FAILED)
        seedPhoto("p0", "s1", 10_000L, StepStatus.COMPLETED)
        seedPhoto("p1", "s1", 20_000L, StepStatus.PENDING)
        seedPhoto("p2", "s1", 30_000L, StepStatus.FAILED)
        // Bookmarks are not photos; seed a real bookmark so the type filter is exercised.
        database.mediaAnchorDao().upsert(
            MediaAnchor(id = "b1", sessionId = "s1", type = AnchorType.BOOKMARK, offsetMs = 50_000L, tag = "考点").toEntity(),
        )
        seedTranscript("s1", "c0", "已经转写出来的第一段话。")
        seedTranscript("s1", "c0", "已经转写出来的第二段话。", 5_000L)

        val presentation = useCase(AiMode.LIVE_BYOK).estimate("s1", summaryOnly = false)

        // p1 (PENDING) + p2 (FAILED) need vision; p0 is cached. Bookmark is never counted.
        assertEquals(2, presentation.estimate.pendingPhotos)
        assertEquals(1, presentation.estimate.cachedPhotos)
        // c1 (240s speech, PENDING) + c3 (120s speech, FAILED) = 360s pending. c0 is COMPLETED, c2 is silent.
        assertEquals(360.0, presentation.estimate.pendingSpeechSeconds, 1e-9)
        assertEquals(1, presentation.estimate.cachedChunks)
        // Existing transcript feeds the Stage 3 document, so the summary band must be non-zero.
        assertTrue(presentation.estimate.summaryRange.maxUsd > 0.0)
        assertEquals("gpt-4.1-mini", presentation.visionModel)
        assertEquals("whisper-1", presentation.asrModel)
        assertEquals("gpt-4.1-mini", presentation.llmModel)
        assertFalse(presentation.estimate.isOfflineFixture)
        assertTrue(presentation.estimate.totalMaxUsd > 0.0)
    }

    @Test
    fun `summaryOnly forces vision and asr to zero while reusing cached transcript`() = runTest {
        seedSession("s1")
        seedChunk("c0", "s1", 0, 240_000L, hasSpeech = true, asrStatus = StepStatus.PENDING)
        seedPhoto("p1", "s1", 20_000L, StepStatus.PENDING)
        seedTranscript("s1", "c0", "已经转写出来的第一段话。")

        val presentation = useCase(AiMode.LIVE_BYOK).estimate("s1", summaryOnly = true, presetIdOverride = "lecture")

        assertEquals(0, presentation.estimate.pendingPhotos)
        assertEquals(0.0, presentation.estimate.pendingSpeechSeconds, 0.0)
        assertEquals(0.0, presentation.estimate.visionRange.maxUsd, 0.0)
        assertEquals(0.0, presentation.estimate.asrRange.maxUsd, 0.0)
        assertTrue("summary itself is re-billed", presentation.estimate.summaryRange.maxUsd > 0.0)
        assertEquals("lecture", presentation.presetId)
        assertTrue(presentation.summaryOnly)
    }

    @Test
    fun `offline fixture reports zero everywhere`() = runTest {
        seedSession("s1")
        seedChunk("c0", "s1", 0, 600_000L)
        seedPhoto("p1", "s1", 20_000L)

        val presentation = useCase(AiMode.OFFLINE_FIXTURE).estimate("s1", summaryOnly = false)

        assertTrue(presentation.estimate.isOfflineFixture)
        assertEquals(0.0, presentation.estimate.totalMinUsd, 0.0)
        assertEquals(0.0, presentation.estimate.totalMaxUsd, 0.0)
        assertEquals(0.0, presentation.estimate.totalMinCny, 0.0)
        assertEquals(0.0, presentation.estimate.totalMaxCny, 0.0)
        assertEquals(0.0, presentation.estimate.visionRange.maxUsd, 0.0)
        assertEquals(0.0, presentation.estimate.asrRange.maxUsd, 0.0)
        assertEquals(0.0, presentation.estimate.summaryRange.maxUsd, 0.0)
        assertEquals("fixture-vision", presentation.visionModel)
        assertEquals("fixture-asr", presentation.asrModel)
        assertEquals("fixture-llm", presentation.llmModel)
        assertEquals(1, presentation.estimate.pendingPhotos)
        assertEquals(600.0, presentation.estimate.pendingSpeechSeconds, 0.0)
    }

    @Test
    fun `skip confirmation default is surfaced from settings`() = runTest {
        seedSession("s1")
        val skipped = useCase(AiMode.LIVE_BYOK, skipDefault = true).estimate("s1", summaryOnly = false)
        assertTrue(skipped.skipConfirmationDefault)
        val notSkipped = useCase(AiMode.LIVE_BYOK, skipDefault = false).estimate("s1", summaryOnly = false)
        assertFalse(notSkipped.skipConfirmationDefault)
    }

    @Test
    fun `missing session yields a not found result instead of crashing`() = runTest {
        val presentation = useCase(AiMode.LIVE_BYOK).estimate("ghost", summaryOnly = false)
        assertTrue(presentation.isSessionMissing)
        assertEquals(0.0, presentation.estimate.totalMaxUsd, 0.0)
    }

    @Test
    fun `pricing follows the user edited unit prices`() = runTest {
        seedSession("s1")
        seedChunk("c0", "s1", 0, 60_000L)
        val cheap = liveSettings.copy(
            asr = StoredEndpointSettings(model = "groq-asr", audioUsdPerMinute = 0.0005),
            vision = StoredEndpointSettings(model = "cheap-vision", inputUsdPerMillionTokens = 0.10, outputUsdPerMillionTokens = 0.40),
            llm = StoredEndpointSettings(model = "cheap-llm", inputUsdPerMillionTokens = 0.10, outputUsdPerMillionTokens = 0.40),
        )
        val cheapEstimate = useCase(AiMode.LIVE_BYOK, settings = cheap).estimate("s1", summaryOnly = false)
        val expensiveEstimate = useCase(AiMode.LIVE_BYOK, settings = liveSettings).estimate("s1", summaryOnly = false)
        // 1 minute of speech at $0.0005/min = $0.0005
        assertEquals(0.0005, cheapEstimate.estimate.asrRange.minUsd, 1e-12)
        assertEquals("groq-asr", cheapEstimate.asrModel)
        assertEquals("cheap-vision", cheapEstimate.visionModel)
        assertTrue(cheapEstimate.estimate.totalMaxUsd < expensiveEstimate.estimate.totalMaxUsd)
    }

    @Test
    fun `settings flow error falls back to safe defaults`() = runTest {
        seedSession("s1")
        seedChunk("c0", "s1", 0, 60_000L)
        val useCase = PreFlightEstimateUseCase(
            database = database,
            modeProvider = { AiMode.OFFLINE_FIXTURE },
            settingsProvider = { kotlinx.coroutines.flow.flow<StoredAiSettings> { throw IllegalStateException("corrupt") } },
        )
        val presentation = useCase.estimate("s1", summaryOnly = false)
        // Offline fixture wins regardless of settings; nothing crashes.
        assertTrue(presentation.estimate.isOfflineFixture)
        assertFalse(presentation.skipConfirmationDefault)
    }

    @Test
    fun `local sherpa asr in live mode prices asr at zero while billing cloud llm and vision`() = runTest {
        seedSession("s1")
        seedChunk("c0", "s1", 0, 600_000L, hasSpeech = true, asrStatus = StepStatus.PENDING)
        seedPhoto("p0", "s1", 10_000L, StepStatus.PENDING)

        val localAsrLiveSettings = liveSettings.copy(
            asrEngine = StoredAiSettings.ASR_ENGINE_LOCAL_SHERPA,
        )
        val presentation = useCase(AiMode.LIVE_BYOK, settings = localAsrLiveSettings).estimate("s1", summaryOnly = false)

        assertFalse(presentation.estimate.isOfflineFixture)
        assertEquals(600.0, presentation.estimate.pendingSpeechSeconds, 0.0)
        assertEquals(0.0, presentation.estimate.asrRange.minUsd, 0.0)
        assertEquals(0.0, presentation.estimate.asrRange.maxUsd, 0.0)
        assertEquals("sense-voice-int8 (本地免费)", presentation.asrModel)
        assertEquals("Sherpa-ONNX 本地离线", presentation.asrProvider)
        assertTrue("vision should still be billed", presentation.estimate.visionRange.maxUsd > 0.0)
        assertTrue("summary llm should still be billed", presentation.estimate.summaryRange.maxUsd > 0.0)
        assertEquals(
            presentation.estimate.visionRange.maxUsd + presentation.estimate.summaryRange.maxUsd,
            presentation.estimate.totalMaxUsd,
            1e-9,
        )
    }
}
