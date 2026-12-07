package com.audframe.app.feature.billing

import com.audframe.core.ai.config.AiMode
import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toDomain
import com.audframe.core.data.settings.StoredAiSettings
import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.StepStatus
import com.audframe.core.domain.pipeline.CostEstimator
import com.audframe.core.domain.pipeline.PreFlightCostEstimate
import com.audframe.core.domain.pipeline.PreFlightEstimateRequest
import com.audframe.core.domain.pipeline.PreFlightPricing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

/**
 * Stage 0 pre-flight estimate (SPEC 4.2). Reads one session's Room rows, applies the current
 * [AiMode] + user pricing, and returns a complete [PreFlightPresentation] for the confirmation
 * sheet. Purely read-only: it never enqueues work and never touches the network.
 */
class PreFlightEstimateUseCase(
    private val database: AudFrameDatabase,
    private val modeProvider: () -> AiMode,
    /** Cold settings flow; errors fall back to safe defaults (offline fixture, nothing skipped). */
    private val settingsProvider: () -> Flow<StoredAiSettings>,
) {

    suspend fun estimate(
        sessionId: String,
        summaryOnly: Boolean,
        presetIdOverride: String? = null,
    ): PreFlightPresentation {
        val settings = try {
            settingsProvider().first()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            StoredAiSettings()
        }
        return build(sessionId, summaryOnly, presetIdOverride, settings)
    }

    private suspend fun build(
        sessionId: String,
        summaryOnly: Boolean,
        presetIdOverride: String?,
        settings: StoredAiSettings,
    ): PreFlightPresentation {
        val session = database.sessionDao().getById(sessionId)?.toDomain()
            ?: return PreFlightPresentation.missing(sessionId, summaryOnly, presetIdOverride)

        val mode = modeProvider()
        val offline = mode == AiMode.OFFLINE_FIXTURE
        val useLocalSherpaAsr = !offline && settings.safeAsrEngine == StoredAiSettings.ASR_ENGINE_LOCAL_SHERPA

        val chunks = database.audioChunkDao().getBySession(sessionId).map { it.toDomain() }
        val anchors = database.mediaAnchorDao().getBySession(sessionId).map { it.toDomain() }
        val photos = anchors.filter { it.type == AnchorType.PHOTO }
        val pendingPhotos = photos.count { it.visionStatus != StepStatus.COMPLETED }
        val cachedPhotos = photos.size - pendingPhotos

        val pendingSpeechChunks = chunks.filter { it.hasSpeech && it.asrStatus != StepStatus.COMPLETED && it.asrStatus != StepStatus.SKIPPED_SILENCE }
        val pendingSpeechSeconds = pendingSpeechChunks.sumOf { it.actualDurationMs / 1_000.0 }
        val cachedChunks = chunks.count { it.asrStatus == StepStatus.COMPLETED || it.asrStatus == StepStatus.SKIPPED_SILENCE }

        val transcriptChars = database.transcriptSegmentDao().getBySession(sessionId).sumOf { it.text.length }

        val estimate = CostEstimator.estimate(
            PreFlightEstimateRequest(
                pendingPhotos = pendingPhotos,
                cachedPhotos = cachedPhotos,
                pendingSpeechSeconds = pendingSpeechSeconds,
                cachedChunks = cachedChunks,
                existingTranscriptChars = transcriptChars,
                summaryOnly = summaryOnly,
                llmMaxContextTokens = if (offline) DEFAULT_LLM_MAX_CONTEXT_TOKENS else settings.llm.maxContextTokens,
                pricing = if (offline) {
                    PreFlightPricing(usdToCnyRate = settings.safeUsdToCnyRate)
                } else {
                    PreFlightPricing(
                        visionInputUsdPerMillion = settings.vision.inputUsdPerMillionTokens,
                        visionOutputUsdPerMillion = settings.vision.outputUsdPerMillionTokens,
                        asrUsdPerMinute = if (useLocalSherpaAsr) 0.0 else settings.asr.audioUsdPerMinute,
                        llmInputUsdPerMillion = settings.llm.inputUsdPerMillionTokens,
                        llmOutputUsdPerMillion = settings.llm.outputUsdPerMillionTokens,
                        usdToCnyRate = settings.safeUsdToCnyRate,
                    )
                },
                isOfflineFixture = offline,
            ),
        )

        return PreFlightPresentation(
            sessionId = sessionId,
            sessionTitle = session.title,
            summaryOnly = summaryOnly,
            presetId = presetIdOverride ?: session.scenePresetId,
            aiMode = mode,
            visionModel = if (offline) OFFLINE_VISION_MODEL else settings.vision.model.ifBlank { OFFLINE_VISION_MODEL },
            asrModel = when {
                offline -> OFFLINE_ASR_MODEL
                useLocalSherpaAsr -> LOCAL_SHERPA_ASR_MODEL
                else -> settings.asr.model.ifBlank { OFFLINE_ASR_MODEL }
            },
            llmModel = if (offline) OFFLINE_LLM_MODEL else settings.llm.model.ifBlank { OFFLINE_LLM_MODEL },
            visionProvider = if (offline) OFFLINE_PROVIDER else settings.vision.displayName,
            asrProvider = when {
                offline -> OFFLINE_PROVIDER
                useLocalSherpaAsr -> LOCAL_SHERPA_ASR_PROVIDER
                else -> settings.asr.displayName
            },
            llmProvider = if (offline) OFFLINE_PROVIDER else settings.llm.displayName,
            estimate = estimate,
            skipConfirmationDefault = settings.skipPreFlightCostCheck,
        )
    }

    private companion object {
        const val DEFAULT_LLM_MAX_CONTEXT_TOKENS = 128_000
        const val OFFLINE_VISION_MODEL = "fixture-vision"
        const val OFFLINE_ASR_MODEL = "fixture-asr"
        const val OFFLINE_LLM_MODEL = "fixture-llm"
        const val OFFLINE_PROVIDER = "offline-fixture"
        const val LOCAL_SHERPA_ASR_MODEL = "sense-voice-int8 (本地免费)"
        const val LOCAL_SHERPA_ASR_PROVIDER = "Sherpa-ONNX 本地离线"
    }
}

/** Everything the confirmation sheet renders; fully derived from Room + settings, never network. */
data class PreFlightPresentation(
    val sessionId: String,
    val sessionTitle: String,
    val summaryOnly: Boolean,
    val presetId: String,
    val aiMode: AiMode,
    val visionModel: String,
    val asrModel: String,
    val llmModel: String,
    val visionProvider: String,
    val asrProvider: String,
    val llmProvider: String,
    val estimate: PreFlightCostEstimate,
    val skipConfirmationDefault: Boolean,
    val isSessionMissing: Boolean = false,
) {
    companion object {
        fun missing(sessionId: String, summaryOnly: Boolean, presetIdOverride: String?) = PreFlightPresentation(
            sessionId = sessionId,
            sessionTitle = "",
            summaryOnly = summaryOnly,
            presetId = presetIdOverride.orEmpty(),
            aiMode = AiMode.OFFLINE_FIXTURE,
            visionModel = "",
            asrModel = "",
            llmModel = "",
            visionProvider = "",
            asrProvider = "",
            llmProvider = "",
            estimate = CostEstimator.estimate(PreFlightEstimateRequest(isOfflineFixture = true)),
            skipConfirmationDefault = false,
            isSessionMissing = true,
        )
    }
}
