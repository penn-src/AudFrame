package com.audframe.core.data.db

import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.AudioChunk
import com.audframe.core.domain.model.ChannelMode
import com.audframe.core.domain.model.CostLedgerEntry
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.NoteCitation
import com.audframe.core.domain.model.NoteDocument
import com.audframe.core.domain.model.PipelineStage
import com.audframe.core.domain.model.QaMessage
import com.audframe.core.domain.model.QaRole
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.ScenePreset
import com.audframe.core.domain.model.SessionSourceType
import com.audframe.core.domain.model.SessionStatus
import com.audframe.core.domain.model.StepStatus
import com.audframe.core.domain.model.TranscriptSegment
import com.audframe.core.domain.model.VisionAnalysisResult
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * Domain <-> Entity mapping. Enum and JSON columns are decoded leniently: an unknown enum value
 * or malformed JSON from an older/newer build falls back to a default instead of crashing the
 * whole list screen.
 */
object EntityMappers {

    val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private inline fun <reified T : Enum<T>> parseEnumOrDefault(raw: String, default: T): T =
        try {
            enumValueOf<T>(raw)
        } catch (_: IllegalArgumentException) {
            default
        }

    private inline fun <reified T> decodeJsonOrNull(raw: String?): T? {
        if (raw.isNullOrBlank()) return null
        return try {
            json.decodeFromString<T>(raw)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun <T> encodeList(serializer: KSerializer<List<T>>, value: List<T>): String =
        json.encodeToString(serializer, value)

    private fun <T> decodeListOrNull(serializer: KSerializer<List<T>>, raw: String?): List<T>? {
        if (raw.isNullOrBlank()) return null
        return try {
            json.decodeFromString(serializer, raw)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    // ---------------------------------------------------------------- Session

    fun RecordingSession.toEntity(): SessionEntity = SessionEntity(
        id = id,
        title = title,
        scenePresetId = scenePresetId,
        sourceType = sourceType.name,
        channelMode = channelMode.name,
        status = status.name,
        createdAtEpochMs = createdAtEpochMs,
        totalDurationMs = totalDurationMs,
        speechDurationMs = speechDurationMs,
        isAudioDeleted = isAudioDeleted,
        activeNoteId = activeNoteId,
    )

    fun SessionEntity.toDomain(): RecordingSession = RecordingSession(
        id = id,
        title = title,
        scenePresetId = scenePresetId,
        sourceType = parseEnumOrDefault(sourceType, SessionSourceType.NATIVE_RECORDING),
        channelMode = parseEnumOrDefault(channelMode, ChannelMode.MONO),
        status = parseEnumOrDefault(status, SessionStatus.RECORDED),
        createdAtEpochMs = createdAtEpochMs,
        totalDurationMs = totalDurationMs,
        speechDurationMs = speechDurationMs,
        isAudioDeleted = isAudioDeleted,
        activeNoteId = activeNoteId,
    )

    // -------------------------------------------------------------- AudioChunk

    fun AudioChunk.toEntity(): AudioChunkEntity = AudioChunkEntity(
        id = id,
        sessionId = sessionId,
        chunkIndex = chunkIndex,
        filePath = filePath,
        startSessionMs = startSessionMs,
        actualDurationMs = actualDurationMs,
        hasSpeech = hasSpeech,
        channelEnergyProfilePath = channelEnergyProfilePath,
        asrStatus = asrStatus.name,
        asrError = asrError,
    )

    fun AudioChunkEntity.toDomain(): AudioChunk = AudioChunk(
        id = id,
        sessionId = sessionId,
        chunkIndex = chunkIndex,
        filePath = filePath,
        startSessionMs = startSessionMs,
        actualDurationMs = actualDurationMs,
        hasSpeech = hasSpeech,
        channelEnergyProfilePath = channelEnergyProfilePath,
        asrStatus = parseEnumOrDefault(asrStatus, StepStatus.PENDING),
        asrError = asrError,
    )

    // ------------------------------------------------------------ MediaAnchor

    fun MediaAnchor.toEntity(): MediaAnchorEntity = MediaAnchorEntity(
        id = id,
        sessionId = sessionId,
        type = type.name,
        offsetMs = offsetMs,
        burstGroupId = burstGroupId,
        tag = tag,
        userNote = userNote,
        photoRelativePath = photoRelativePath,
        visionStatus = visionStatus.name,
        visionResult = visionResult?.let { json.encodeToString(VisionAnalysisResult.serializer(), it) },
    )

    fun MediaAnchorEntity.toDomain(): MediaAnchor = MediaAnchor(
        id = id,
        sessionId = sessionId,
        type = parseEnumOrDefault(type, AnchorType.PHOTO),
        offsetMs = offsetMs,
        burstGroupId = burstGroupId,
        tag = tag,
        userNote = userNote,
        photoRelativePath = photoRelativePath,
        visionStatus = parseEnumOrDefault(visionStatus, StepStatus.PENDING),
        visionResult = decodeJsonOrNull<VisionAnalysisResult>(visionResult),
    )

    // ------------------------------------------------------ TranscriptSegment

    fun TranscriptSegment.toEntity(): TranscriptSegmentEntity = TranscriptSegmentEntity(
        id = id,
        sessionId = sessionId,
        chunkId = chunkId,
        startSessionMs = startSessionMs,
        endSessionMs = endSessionMs,
        speakerLabel = speakerLabel,
        text = text,
        confidence = confidence,
    )

    fun TranscriptSegmentEntity.toDomain(): TranscriptSegment = TranscriptSegment(
        id = id,
        sessionId = sessionId,
        chunkId = chunkId,
        startSessionMs = startSessionMs,
        endSessionMs = endSessionMs,
        speakerLabel = speakerLabel,
        text = text,
        confidence = confidence,
    )

    // ---------------------------------------------------------- NoteDocument

    fun NoteDocument.toEntity(): NoteDocumentEntity = NoteDocumentEntity(
        id = id,
        sessionId = sessionId,
        presetId = presetId,
        modelUsed = modelUsed,
        createdAtEpochMs = createdAtEpochMs,
        suggestedTitle = suggestedTitle,
        markdownBody = markdownBody,
        citations = encodeList(ListSerializer(NoteCitation.serializer()), citations),
    )

    fun NoteDocumentEntity.toDomain(): NoteDocument = NoteDocument(
        id = id,
        sessionId = sessionId,
        presetId = presetId,
        modelUsed = modelUsed,
        createdAtEpochMs = createdAtEpochMs,
        suggestedTitle = suggestedTitle,
        markdownBody = markdownBody,
        citations = decodeListOrNull(ListSerializer(NoteCitation.serializer()), citations) ?: emptyList(),
    )

    // ----------------------------------------------------------- ScenePreset

    fun ScenePreset.toEntity(): ScenePresetEntity = ScenePresetEntity(
        id = id,
        name = name,
        description = description,
        recommendedChannelMode = recommendedChannelMode.name,
        visionSystemPrompt = visionSystemPrompt,
        summarySystemPrompt = summarySystemPrompt,
        quickTags = json.encodeToString(ListSerializer(String.serializer()), quickTags),
        isBuiltIn = isBuiltIn,
    )

    fun ScenePresetEntity.toDomain(): ScenePreset = ScenePreset(
        id = id,
        name = name,
        description = description,
        recommendedChannelMode = parseEnumOrDefault(recommendedChannelMode, ChannelMode.MONO),
        visionSystemPrompt = visionSystemPrompt,
        summarySystemPrompt = summarySystemPrompt,
        quickTags = decodeListOrNull(ListSerializer(String.serializer()), quickTags) ?: emptyList(),
        isBuiltIn = isBuiltIn,
    )

    // ------------------------------------------------------- CostLedgerEntry

    fun CostLedgerEntry.toEntity(): CostLedgerEntryEntity = CostLedgerEntryEntity(
        id = id,
        sessionId = sessionId,
        stage = stage.name,
        providerName = providerName,
        modelName = modelName,
        audioSeconds = audioSeconds,
        promptTokens = promptTokens,
        completionTokens = completionTokens,
        estimatedUsd = estimatedUsd,
        createdAtEpochMs = createdAtEpochMs,
    )

    fun CostLedgerEntryEntity.toDomain(): CostLedgerEntry = CostLedgerEntry(
        id = id,
        sessionId = sessionId,
        stage = parseEnumOrDefault(stage, PipelineStage.ASK_QA),
        providerName = providerName,
        modelName = modelName,
        audioSeconds = audioSeconds,
        promptTokens = promptTokens,
        completionTokens = completionTokens,
        estimatedUsd = estimatedUsd,
        createdAtEpochMs = createdAtEpochMs,
    )

    // ------------------------------------------------------------- QaMessage

    fun QaMessage.toEntity(): QaMessageEntity = QaMessageEntity(
        id = id,
        sessionIds = json.encodeToString(ListSerializer(String.serializer()), sessionIds),
        role = role.name,
        contentMarkdown = contentMarkdown,
        citations = json.encodeToString(ListSerializer(NoteCitation.serializer()), citations),
        createdAtEpochMs = createdAtEpochMs,
    )

    fun QaMessageEntity.toDomain(): QaMessage = QaMessage(
        id = id,
        sessionIds = decodeListOrNull(ListSerializer(String.serializer()), sessionIds) ?: emptyList(),
        role = parseEnumOrDefault(role, QaRole.USER),
        contentMarkdown = contentMarkdown,
        citations = decodeListOrNull(ListSerializer(NoteCitation.serializer()), citations) ?: emptyList(),
        createdAtEpochMs = createdAtEpochMs,
    )
}
