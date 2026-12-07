package com.audframe.app.feature.qa

import com.audframe.core.ai.contract.LlmClient
import com.audframe.core.ai.contract.LlmCompletionResponse
import com.audframe.core.ai.contract.TokenUsage
import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toDomain
import com.audframe.core.data.db.EntityMappers.toEntity
import com.audframe.core.domain.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AskAudioUseCaseTest {
    private lateinit var database: AudFrameDatabase
    private var clock = 1_000L
    private var ids = 0

    private class FakeLlm(private val answer: String = "负号错了 [00:08] [PHOTO#photo-1]，幻觉 [99:59] [PHOTO#fake]") : LlmClient {
        var calls = 0
        var lastUserPrompt = ""
        var fail = false
        override suspend fun complete(systemPrompt: String, userPrompt: String, jsonMode: Boolean): Result<LlmCompletionResponse> {
            calls++
            lastUserPrompt = userPrompt
            return if (fail) Result.failure(IllegalStateException("Bearer sk-secretvalue failed"))
            else Result.success(LlmCompletionResponse(answer, TokenUsage(100, 20)))
        }
    }

    private fun useCase(client: FakeLlm) = AskAudioUseCase(database, { LlmRuntime(client, "test-model", "test-provider", 1.0, 2.0) },
        ioDispatcher = UnconfinedTestDispatcher(), clock = { clock++ }, idGenerator = { "id-${ids++}" })

    @Before fun setUp() = runTest {
        database = AudFrameDatabase.createInMemory()
        seed("s1")
        database.mediaAnchorDao().upsert(MediaAnchor("photo-1", "s1", AnchorType.PHOTO, 8_000,
            visionStatus = StepStatus.COMPLETED, visionResult = VisionAnalysisResult("错题", "泰勒展开", listOf("泰勒"))).toEntity())
        database.transcriptSegmentDao().insertOrIgnore(TranscriptSegment("seg-1", "s1", "chunk-s1", 0, 10_000, text = "泰勒展开负号").toEntity())
    }

    private suspend fun seed(id: String) {
        database.sessionDao().insert(RecordingSession(id, "高数$id", "tutoring", createdAtEpochMs = 1, totalDurationMs = 60_000).toEntity())
        database.audioChunkDao().upsert(AudioChunk("chunk-$id", id, 0, "$id.m4a", 0, 60_000).toEntity())
    }

    @After fun tearDown() { database.close() }

    @Test fun `successful ask persists both messages validated citations and ASK_QA ledger`() = runTest {
        val client = FakeLlm()
        val result = useCase(client).ask(listOf("s1"), "负号为什么错？")
        val answer = result.getOrThrow()
        assertEquals(QaRole.ASSISTANT, answer.role)
        assertEquals(listOf(8_000L, 8_000L), answer.citations.map { it.offsetMs })
        assertFalse(answer.contentMarkdown.contains("PHOTO#fake"))
        val messages = database.qaMessageDao().getBySession("s1").map { it.toDomain() }
        assertEquals(listOf(QaRole.ASSISTANT, QaRole.USER), messages.map { it.role })
        val ledger = database.costLedgerDao().getBySession("s1").map { it.toDomain() }
        assertEquals(1, ledger.size)
        assertEquals(PipelineStage.ASK_QA, ledger.single().stage)
        assertEquals(100, ledger.single().promptTokens)
    }

    @Test fun `failure is sanitized and writes no assistant or bill`() = runTest {
        val client = FakeLlm().apply { fail = true }
        val error = useCase(client).ask(listOf("s1"), "问题").exceptionOrNull()!!
        assertFalse(error.message.orEmpty().contains("sk-secretvalue"))
        assertEquals(listOf(QaRole.USER), database.qaMessageDao().getBySession("s1").map { it.toDomain().role })
        assertTrue(database.costLedgerDao().getBySession("s1").isEmpty())
    }

    @Test fun `blank input or no sessions never invokes model`() = runTest {
        val client = FakeLlm()
        val useCase = useCase(client)
        assertTrue(useCase.ask(listOf("s1"), "  ").isFailure)
        assertTrue(useCase.ask(emptyList(), "问题").isFailure)
        assertEquals(0, client.calls)
        assertTrue(database.qaMessageDao().getBySession("s1").isEmpty())
    }

    @Test fun `multiple sessions are aggregated and returned answer belongs to both`() = runTest {
        seed("s2")
        database.transcriptSegmentDao().insertOrIgnore(TranscriptSegment("seg-2", "s2", "chunk-s2", 0, 10_000, text = "第二场待办").toEntity())
        val client = FakeLlm()
        val answer = useCase(client).ask(listOf("s1", "s2"), "待办").getOrThrow()
        assertEquals(listOf("s1", "s2"), answer.sessionIds)
        assertTrue(client.lastUserPrompt.contains("高数s1"))
        assertTrue(client.lastUserPrompt.contains("高数s2"))
    }

    @Test fun `cancellation is not converted to failure`() = runTest {
        val cancelling = object : LlmClient {
            override suspend fun complete(systemPrompt: String, userPrompt: String, jsonMode: Boolean): Result<LlmCompletionResponse> = throw CancellationException("stop")
        }
        val useCase = AskAudioUseCase(database, { LlmRuntime(cancelling, "m", "p", 0.0, 0.0) }, UnconfinedTestDispatcher())
        var cancelled = false
        try { useCase.ask(listOf("s1"), "问题") } catch (_: CancellationException) { cancelled = true }
        assertTrue(cancelled)
    }
}
