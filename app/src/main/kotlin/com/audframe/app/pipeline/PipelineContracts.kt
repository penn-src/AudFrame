package com.audframe.app.pipeline

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import com.audframe.core.ai.contract.AsrClient
import com.audframe.core.ai.contract.LlmClient
import com.audframe.core.ai.contract.VisionClient
import com.audframe.core.data.db.AudFrameDatabase

/** Result of a pipeline run; explicit so the Worker can decide `Result.retry()` vs failure. */
sealed interface PipelineOutcome {
    data object Completed : PipelineOutcome
    data class Retryable(val reason: String = "") : PipelineOutcome

    /** Non-retryable failure; the session is marked FAILED but completed nodes stay cached. */
    data class Failed(val reason: String) : PipelineOutcome
}

/** The three AI contracts the runner depends on (production: OpenAi* clients; tests: counting fakes). */
class PipelineClients(
    val vision: VisionClient,
    val asr: AsrClient,
    val llm: LlmClient,
)

/** Resizes the original photo off the main thread and cleans up the temporary upload copy. */
interface VisionImagePreparer {
    /** Returns a temporary JPEG (long edge <= 1600px, quality 82) that callers must delete via [cleanup]. */
    suspend fun prepare(originalPath: String): String
    fun cleanup(tempPath: String)
}

/** Default that uploads the original file untouched (Fixture mode / JVM tests have no Bitmap). */
class NoOpVisionImagePreparer : VisionImagePreparer {
    override suspend fun prepare(originalPath: String): String = originalPath
    override fun cleanup(tempPath: String) = Unit
}

/**
 * Runs a block inside one Room transaction.
 *
 * Room 2.7 with `BundledSQLiteDriver` does not configure a legacy `SupportSQLiteOpenHelper`, so
 * production MUST use [useWriterConnection] + [immediateTransaction] instead of legacy
 * `RoomDatabase.withTransaction`.
 */
interface PipelineTransactionRunner {
    suspend fun <T> inTransaction(block: suspend () -> T): T
}

/** Production default: a real Room 2.7 driver-native SQLite IMMEDIATE transaction. */
class RoomTransactionRunner(private val database: AudFrameDatabase) : PipelineTransactionRunner {
    override suspend fun <T> inTransaction(block: suspend () -> T): T =
        database.useWriterConnection { transactor ->
            transactor.immediateTransaction { block() }
        }
}

/** JVM-test default: executes the block directly (Room's Android transaction path needs a Looper). */
class SequentialTransactionRunner : PipelineTransactionRunner {
    override suspend fun <T> inTransaction(block: suspend () -> T): T = block()
}

/** Per-stage unit prices used for the cost ledger. */
data class PipelinePricing(
    val visionInputUsdPerMillion: Double = 0.0,
    val visionOutputUsdPerMillion: Double = 0.0,
    val llmInputUsdPerMillion: Double = 0.0,
    val llmOutputUsdPerMillion: Double = 0.0,
    val asrAudioUsdPerMinute: Double = 0.0,
)

/** Human-facing identifiers recorded into the cost ledger. */
data class PipelineModelNames(
    val vision: String = "fixture-vision",
    val asr: String = "fixture-asr",
    val llm: String = "fixture-llm",
    val visionProvider: String = "offline-fixture",
    val asrProvider: String = "offline-fixture",
    val llmProvider: String = "offline-fixture",
)

/** Stable message keys for [com.audframe.core.domain.pipeline.PipelineProgress]; resolved in `:app` strings. */
object PipelineMessageKeys {
    const val VISION = "pipeline_stage_vision"
    const val ASR = "pipeline_stage_asr"
    const val SUMMARY = "pipeline_stage_summary"
    const val SUMMARY_MAP = "pipeline_stage_summary_map"
}
