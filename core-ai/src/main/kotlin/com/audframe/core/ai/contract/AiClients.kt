package com.audframe.core.ai.contract

import com.audframe.core.domain.model.VisionAnalysisResult

data class TokenUsage(
    val promptTokens: Long = 0L,
    val completionTokens: Long = 0L,
)

data class AsrSegmentResult(
    val startLocalMs: Long,
    val endLocalMs: Long,
    val text: String,
    val confidence: Float? = null,
)

data class AsrResponse(
    val segments: List<AsrSegmentResult>,
    val audioSeconds: Double,
    val hasWordOrSegmentTimestamps: Boolean,
)

data class VisionResponse(
    val result: VisionAnalysisResult,
    val usage: TokenUsage,
)

data class LlmCompletionResponse(
    val content: String,
    val usage: TokenUsage,
)

interface AsrClient {
    suspend fun transcribe(
        audioFilePath: String,
        prompt: String,
        languageHint: String? = "zh",
    ): Result<AsrResponse>
}

interface VisionClient {
    suspend fun analyzePhoto(
        imageFilePath: String,
        systemPrompt: String,
        contextHint: String? = null,
    ): Result<VisionResponse>
}

interface LlmClient {
    suspend fun complete(
        systemPrompt: String,
        userPrompt: String,
        jsonMode: Boolean = false,
    ): Result<LlmCompletionResponse>
}
