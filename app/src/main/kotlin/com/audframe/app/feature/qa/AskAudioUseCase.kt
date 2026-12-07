package com.audframe.app.feature.qa

import com.audframe.app.pipeline.PipelineTransactionRunner
import com.audframe.app.pipeline.SequentialTransactionRunner
import com.audframe.app.pipeline.RoomTransactionRunner
import com.audframe.core.ai.contract.LlmClient
import com.audframe.core.ai.http.AiClientException
import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toDomain
import com.audframe.core.data.db.EntityMappers.toEntity
import com.audframe.core.domain.model.CostLedgerEntry
import com.audframe.core.domain.model.PipelineStage
import com.audframe.core.domain.model.QaMessage
import com.audframe.core.domain.model.QaRole
import com.audframe.core.domain.pipeline.AnchorCitationValidator
import com.audframe.core.domain.pipeline.CostCalculator
import com.audframe.core.domain.qa.AskAudioPromptBuilder
import com.audframe.core.domain.qa.AskAudioSessionContext
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** Resolved only at invocation time; live keys never enter this value or its diagnostics. */
data class LlmRuntime(
    val client: LlmClient,
    val modelName: String,
    val providerName: String,
    val inputUsdPerMillion: Double = 0.0,
    val outputUsdPerMillion: Double = 0.0,
)

class AskAudioUseCase(
    private val database: AudFrameDatabase,
    private val llmRuntimeProvider: suspend () -> LlmRuntime,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
    /** Production uses [RoomTransactionRunner]; JVM tests keep the sequential default (no Looper). */
    private val transactionRunner: PipelineTransactionRunner = SequentialTransactionRunner(),
) {
    suspend fun ask(sessionIds: List<String>, question: String): Result<QaMessage> = withContext(ioDispatcher) {
        val ids = sessionIds.distinct()
        val query = question.trim()
        if (ids.isEmpty()) return@withContext Result.failure(IllegalArgumentException("At least one session is required"))
        if (query.isEmpty()) return@withContext Result.failure(IllegalArgumentException("Question cannot be blank"))
        try {
            val sessions = ids.map { database.sessionDao().getById(it)?.toDomain()
                ?: return@withContext Result.failure(IllegalArgumentException("Recording session not found")) }
            val history = ids.flatMap { database.qaMessageDao().getBySession(it) }.map { it.toDomain() }
                .distinctBy { it.id }.sortedWith(compareBy({ it.createdAtEpochMs }, { it.id })).takeLast(6)
            val user = QaMessage(idGenerator(), ids, QaRole.USER, query, createdAtEpochMs = clock())
            database.qaMessageDao().upsert(user.toEntity())
            val contexts = sessions.map { session ->
                val notes = database.noteDocumentDao().getBySession(session.id).map { it.toDomain() }
                val activeNote = notes.firstOrNull { it.id == session.activeNoteId } ?: notes.firstOrNull()
                AskAudioSessionContext(
                    sessionId = session.id, title = session.title, totalDurationMs = session.totalDurationMs,
                    segments = database.transcriptSegmentDao().getBySession(session.id).map { it.toDomain() },
                    anchors = database.mediaAnchorDao().getBySession(session.id).map { it.toDomain() },
                    activeNoteSummary = activeNote?.markdownBody?.take(2_000),
                )
            }
            val prompt = AskAudioPromptBuilder.build(contexts, query, history)
            val runtime = llmRuntimeProvider()
            val response = runtime.client.complete(prompt.systemPrompt, prompt.userPrompt, jsonMode = false).getOrElse { throw it }
            // Photos are globally unique by anchor id, so all sessions' anchors may validate at once.
            val validPhotos = contexts.flatMap { it.anchors }
            // Timestamps are session-relative: validate against the longest session so a citation that
            // belongs to a shorter session cannot be rescued by a longer one, but grossly out-of-range
            // values for every session are still dropped. Multi-session answers are an MVP extension.
            val maxDurationMs = sessions.maxOf { it.totalDurationMs }
            val validated = AnchorCitationValidator.validate(response.content, validPhotos, maxDurationMs)
            val answer = QaMessage(idGenerator(), ids, QaRole.ASSISTANT, validated.markdownBody,
                validated.citations, createdAtEpochMs = maxOf(clock(), user.createdAtEpochMs + 1))
            // Assistant + ledger commit atomically so process death cannot create a free unbilled answer.
            transactionRunner.inTransaction {
                database.qaMessageDao().upsert(answer.toEntity())
                // This MVP bills against the primary session while retaining all ids on both messages.
                database.costLedgerDao().insertOrThrow(CostLedgerEntry(
                    id = idGenerator(), sessionId = ids.first(), stage = PipelineStage.ASK_QA,
                    providerName = runtime.providerName, modelName = runtime.modelName,
                    promptTokens = response.usage.promptTokens, completionTokens = response.usage.completionTokens,
                    estimatedUsd = CostCalculator.estimateUsd(promptTokens = response.usage.promptTokens,
                        completionTokens = response.usage.completionTokens,
                        inputUsdPerMillionTokens = runtime.inputUsdPerMillion,
                        outputUsdPerMillionTokens = runtime.outputUsdPerMillion),
                    createdAtEpochMs = clock(),
                ).toEntity())
            }
            Result.success(answer)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val message = if (e is AiClientException) e.safeMessage else AiClientException.sanitize(e.message ?: "Ask the Audio failed")
            Result.failure(IllegalStateException(message.ifBlank { "Ask the Audio failed" }))
        }
    }

    fun observeHistory(sessionId: String): Flow<List<QaMessage>> = database.qaMessageDao().observeBySession(sessionId)
        .map { messages -> messages.map { it.toDomain() }.sortedWith(compareBy({ it.createdAtEpochMs }, { it.id })) }

    suspend fun clearHistory(sessionId: String) = withContext(ioDispatcher) { database.qaMessageDao().deleteBySession(sessionId) }
}
