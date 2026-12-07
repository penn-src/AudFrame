package com.audframe.core.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class SessionSourceType {
    NATIVE_RECORDING,
    IMPORTED_AUDIO,
}

@Serializable
enum class ChannelMode {
    MONO,
    STEREO_ENERGY_DIARIZATION,
    STEREO_SPLIT_DUAL_ASR,
}

@Serializable
enum class SessionStatus {
    RECORDING,
    PAUSED,
    RECOVERING,
    RECORDED,
    PROCESSING,
    COMPLETED,
    FAILED,
}

@Serializable
enum class StepStatus {
    PENDING,
    RUNNING,
    COMPLETED,
    SKIPPED_SILENCE,
    SKIPPED,
    FAILED,
}

@Serializable
enum class AnchorType {
    PHOTO,
    BOOKMARK,
}

@Serializable
enum class PipelineStage {
    VISION,
    ASR,
    SUMMARY_MAP,
    SUMMARY_REDUCE,
    ASK_QA,
}

@Serializable
enum class QaRole {
    USER,
    ASSISTANT,
}

@Serializable
data class RecordingSession(
    val id: String,
    val title: String,
    val scenePresetId: String,
    val sourceType: SessionSourceType = SessionSourceType.NATIVE_RECORDING,
    val channelMode: ChannelMode = ChannelMode.MONO,
    val status: SessionStatus = SessionStatus.RECORDING,
    val createdAtEpochMs: Long,
    val totalDurationMs: Long = 0L,
    val speechDurationMs: Long = 0L,
    val isAudioDeleted: Boolean = false,
    val activeNoteId: String? = null,
)

@Serializable
data class AudioChunk(
    val id: String,
    val sessionId: String,
    val chunkIndex: Int,
    val filePath: String,
    val startSessionMs: Long,
    val actualDurationMs: Long,
    val hasSpeech: Boolean = true,
    val channelEnergyProfilePath: String? = null,
    val asrStatus: StepStatus = StepStatus.PENDING,
    val asrError: String? = null,
) {
    val endSessionMs: Long
        get() = startSessionMs + actualDurationMs
}

@Serializable
data class VisionAnalysisResult(
    val summary: String,
    val extractedMarkdown: String,
    val extractedTerms: List<String> = emptyList(),
    val errorDiagnosis: String? = null,
)

@Serializable
data class MediaAnchor(
    val id: String,
    val sessionId: String,
    val type: AnchorType,
    val offsetMs: Long,
    val burstGroupId: String? = null,
    val tag: String? = null,
    val userNote: String? = null,
    val photoRelativePath: String? = null,
    val visionStatus: StepStatus = if (type == AnchorType.PHOTO) StepStatus.PENDING else StepStatus.SKIPPED,
    val visionResult: VisionAnalysisResult? = null,
)

@Serializable
data class TranscriptSegment(
    val id: String,
    val sessionId: String,
    val chunkId: String,
    val startSessionMs: Long,
    val endSessionMs: Long,
    val speakerLabel: String? = null,
    val text: String,
    val confidence: Float? = null,
)

@Serializable
data class NoteCitation(
    val offsetMs: Long,
    val anchorId: String? = null,
    val label: String,
)

@Serializable
data class NoteDocument(
    val id: String,
    val sessionId: String,
    val presetId: String,
    val modelUsed: String,
    val createdAtEpochMs: Long,
    val suggestedTitle: String,
    val markdownBody: String,
    val citations: List<NoteCitation> = emptyList(),
)

@Serializable
data class ScenePreset(
    val id: String,
    val name: String,
    val description: String,
    val recommendedChannelMode: ChannelMode,
    val visionSystemPrompt: String,
    val summarySystemPrompt: String,
    val quickTags: List<String>,
    val isBuiltIn: Boolean = true,
)

@Serializable
data class CostLedgerEntry(
    val id: String,
    val sessionId: String,
    val stage: PipelineStage,
    val providerName: String,
    val modelName: String,
    val audioSeconds: Double = 0.0,
    val promptTokens: Long = 0L,
    val completionTokens: Long = 0L,
    val estimatedUsd: Double = 0.0,
    val createdAtEpochMs: Long,
)

@Serializable
data class QaMessage(
    val id: String,
    val sessionIds: List<String>,
    val role: QaRole,
    val contentMarkdown: String,
    val citations: List<NoteCitation> = emptyList(),
    val createdAtEpochMs: Long,
)
