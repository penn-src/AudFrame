package com.audframe.core.ai.openai

import com.audframe.core.ai.asr.WhisperHallucinationFilter
import com.audframe.core.ai.config.AiEndpointConfig
import com.audframe.core.ai.contract.AsrClient
import com.audframe.core.ai.contract.AsrResponse
import com.audframe.core.ai.contract.AsrSegmentResult
import com.audframe.core.ai.http.AiClientException
import com.audframe.core.ai.http.AiErrorType
import com.audframe.core.ai.http.RetryPolicy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.util.Base64
import kotlin.math.roundToLong

/**
 * OpenAI-compatible ASR client with 3-tier `/audio/transcriptions` degradation and automatic
 * multimodal `/chat/completions` (`input_audio`) fallback.
 *
 * - Infers real audio MIME type and multipart filename from the file extension instead of
 *   `application/octet-stream`.
 * - Degrades `/audio/transcriptions` across 3 tiers on HTTP 400/422:
 *   1) `verbose_json` + `timestamp_granularities[]=segment` + optional `prompt`/`language`
 *   2) no `response_format`/`timestamp_granularities[]` + optional `prompt`/`language`
 *   3) minimal `file` + `model` only (for SiliconFlow SenseVoiceSmall and strict relays).
 * - Routes native multimodal audio models (`gemini-*`, `*-audio*`, `*-omni*`) directly to
 *   `/chat/completions` with `input_audio`, and automatically falls back there when
 *   `/audio/transcriptions` returns 404/400/422.
 * - All text passes [WhisperHallucinationFilter].
 */
class OpenAiAsrClient(
    config: AiEndpointConfig,
    apiKey: String,
    httpClient: OkHttpClient? = null,
    retryPolicy: RetryPolicy = RetryPolicy(),
) : BaseOpenAiClient(config, apiKey, httpClient, retryPolicy), AsrClient {

    override suspend fun transcribe(audioFilePath: String, prompt: String, languageHint: String?): Result<AsrResponse> =
        resultOf {
            requireApiKey()
            val file = File(audioFilePath)
            if (!file.isFile) throw AiClientException(AiErrorType.NON_RETRYABLE_BAD_REQUEST, null, "Audio file not found")
            val format = resolveAudioFormat(audioFilePath)

            if (isNativeAudioChatModel(config.model)) {
                return@resultOf transcribeViaChatCompletions(
                    file = file,
                    format = format,
                    prompt = prompt,
                    languageHint = languageHint,
                    transcriptionFailure = null,
                )
            }

            val audioBody = file.asRequestBody(format.mediaType)
            val hasHints = prompt.isNotBlank() || !languageHint.isNullOrBlank()
            val tiers = buildList {
                if (config.supportsVerboseTimestamps) {
                    add(MultipartTier(verbose = true, includeHints = hasHints))
                }
                if (hasHints) {
                    add(MultipartTier(verbose = false, includeHints = true))
                }
                add(MultipartTier(verbose = false, includeHints = false))
            }.distinct()

            var lastUnsupportedError: AiClientException? = null
            for (tier in tiers) {
                try {
                    val body = http.execute(
                        request("/audio/transcriptions")
                            .post(multipart(audioBody, format.fileName, prompt, languageHint, tier))
                            .build(),
                    ).body
                    return@resultOf parse(body)
                } catch (e: AiClientException) {
                    if (e.errorType == AiErrorType.NON_RETRYABLE_BAD_REQUEST && e.httpCode == 404) {
                        lastUnsupportedError = e
                        break
                    }
                    if (e.errorType == AiErrorType.NON_RETRYABLE_BAD_REQUEST && (e.httpCode == 400 || e.httpCode == 422)) {
                        lastUnsupportedError = e
                        continue
                    }
                    throw e
                }
            }

            transcribeViaChatCompletions(
                file = file,
                format = format,
                prompt = prompt,
                languageHint = languageHint,
                transcriptionFailure = lastUnsupportedError,
            )
        }

    private suspend fun transcribeViaChatCompletions(
        file: File,
        format: AudioFormatSpec,
        prompt: String,
        languageHint: String?,
        transcriptionFailure: AiClientException?,
    ): AsrResponse {
        val audioBase64 = Base64.getEncoder().encodeToString(file.readBytes())
        val userInstruction = buildString {
            append("请仅逐字转写这段录音中的真实人声内容，保留原语言与自然标点；严禁总结、改写或编造，听不清或无声时请返回空字符串。")
            if (!languageHint.isNullOrBlank()) {
                append("\n语言提示：").append(languageHint.trim())
            }
            if (prompt.isNotBlank()) {
                append("\n上下文术语参考（仅用于校准同音词，不要复述）：\n").append(prompt.trim())
            }
        }
        val payload = Json.encodeToString(
            JsonObject.serializer(),
            buildJsonObject {
                put("model", config.model)
                putJsonArray("messages") {
                    add(buildJsonObject {
                        put("role", "system")
                        put("content", CHAT_ASR_SYSTEM_PROMPT)
                    })
                    add(buildJsonObject {
                        put("role", "user")
                        putJsonArray("content") {
                            add(buildJsonObject {
                                put("type", "text")
                                put("text", userInstruction)
                            })
                            add(buildJsonObject {
                                put("type", "input_audio")
                                putJsonObject("input_audio") {
                                    put("data", audioBase64)
                                    put("format", format.inputAudioFormat)
                                }
                            })
                        }
                    })
                }
            },
        )

        val response = try {
            http.execute(request("/chat/completions").post(http.json(payload)).build())
        } catch (e: AiClientException) {
            if (e.errorType == AiErrorType.NON_RETRYABLE_BAD_REQUEST && e.httpCode in UNSUPPORTED_HTTP_CODES) {
                val gatewayMessage = e.safeMessage.ifBlank { transcriptionFailure?.safeMessage.orEmpty() }
                val safeMessage = buildString {
                    if (gatewayMessage.isNotBlank()) {
                        append(gatewayMessage).append(" — ")
                    }
                    append(UNSUPPORTED_ASR_GUIDANCE)
                }
                throw AiClientException(
                    errorType = AiErrorType.NON_RETRYABLE_BAD_REQUEST,
                    httpCode = e.httpCode ?: transcriptionFailure?.httpCode,
                    safeMessage = safeMessage,
                )
            }
            throw e
        }

        val root = OpenAiJson.parseRoot(response.body)
        val content = extractChatContent(root)
            ?: throw AiClientException(AiErrorType.NON_RETRYABLE_PARSE, null, "Audio transcription response is missing choices[0].message.content")
        val cleaned = WhisperHallucinationFilter.clean(content)
        val segments = if (cleaned.isEmpty()) {
            emptyList()
        } else {
            listOf(AsrSegmentResult(startLocalMs = 0L, endLocalMs = 0L, text = cleaned))
        }
        return AsrResponse(
            segments = segments,
            audioSeconds = 0.0,
            hasWordOrSegmentTimestamps = false,
        )
    }

    private fun extractChatContent(root: JsonObject): String? {
        OpenAiJson.firstContent(root)?.let { return it }
        val contentArray = root["choices"]
            ?.let { it as? JsonArray }
            ?.firstOrNull()
            ?.let { it as? JsonObject }
            ?.get("message")
            ?.let { it as? JsonObject }
            ?.get("content") as? JsonArray
            ?: return null
        val parts = contentArray.mapNotNull { item ->
            (item as? JsonObject)?.get("text")?.let { OpenAiJson.asStringOrNull(it) }
        }
        return if (parts.isEmpty()) null else parts.joinToString("")
    }

    private fun multipart(
        audio: RequestBody,
        fileName: String,
        prompt: String,
        languageHint: String?,
        tier: MultipartTier,
    ): MultipartBody =
        MultipartBody.Builder().setType(MultipartBody.FORM).apply {
            addFormDataPart("file", fileName, audio)
            addFormDataPart("model", config.model)
            if (tier.includeHints) {
                if (prompt.isNotBlank()) addFormDataPart("prompt", prompt)
                if (!languageHint.isNullOrBlank()) addFormDataPart("language", languageHint)
            }
            if (tier.verbose) {
                addFormDataPart("response_format", "verbose_json")
                addFormDataPart("timestamp_granularities[]", "segment")
            }
        }.build()

    /** Pure-function body parser so the degrade path is unit-testable in isolation. */
    internal fun parse(body: String): AsrResponse {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) throw AiClientException(AiErrorType.NON_RETRYABLE_PARSE, null, "Empty transcription response")
        val root = OpenAiJson.parseElement(trimmed) as? JsonObject ?: return wholeChunkText(trimmed)

        val segmentsArray = root["segments"] as? JsonArray
        val cleanedSegments = segmentsArray
            ?.mapNotNull { it as? JsonObject }
            ?.map { segment ->
                val start = segment.numberField("start") ?: 0.0
                val end = segment.numberField("end") ?: start
                val text = segment.stringField("text").orEmpty()
                AsrSegmentResult(
                    startLocalMs = (start * 1_000.0).roundToLong(),
                    endLocalMs = (end * 1_000.0).roundToLong(),
                    text = WhisperHallucinationFilter.clean(text),
                )
            }
            ?.filter { it.text.isNotEmpty() }
            .orEmpty()

        if (cleanedSegments.isEmpty()) return wholeChunkText(root.stringField("text") ?: trimmed)

        return AsrResponse(
            segments = cleanedSegments,
            audioSeconds = root.numberField("duration") ?: (cleanedSegments.last().endLocalMs / 1_000.0),
            hasWordOrSegmentTimestamps = true,
        )
    }

    /** Whole-chunk fallback: the pipeline maps `[0, 0]` to the chunk's authoritative range. */
    private fun wholeChunkText(text: String): AsrResponse {
        val cleaned = WhisperHallucinationFilter.clean(text)
        if (cleaned.isEmpty()) throw AiClientException(AiErrorType.NON_RETRYABLE_PARSE, null, "Transcription returned no usable text")
        return AsrResponse(
            segments = listOf(AsrSegmentResult(startLocalMs = 0L, endLocalMs = 0L, text = cleaned)),
            audioSeconds = 0.0,
            hasWordOrSegmentTimestamps = false,
        )
    }

    private fun JsonObject.numberField(name: String): Double? = this[name]?.let { OpenAiJson.asDoubleOrNull(it) }
    private fun JsonObject.stringField(name: String): String? = this[name]?.let { OpenAiJson.asStringOrNull(it) }

    private data class MultipartTier(val verbose: Boolean, val includeHints: Boolean)

    internal data class AudioFormatSpec(
        val mediaType: MediaType,
        val fileName: String,
        val inputAudioFormat: String,
    )

    internal companion object {
        private val UNSUPPORTED_HTTP_CODES = setOf(400, 404, 422)
        private const val CHAT_ASR_SYSTEM_PROMPT =
            "你是高精度语音转写引擎。仅逐字转写录音中的真实人声内容，保留原语言与自然标点；严禁总结、扩写或编造，无有效人声或听不清时返回空字符串。"
        private const val UNSUPPORTED_ASR_GUIDANCE =
            "当前模型不支持语音转文字（ASR），请切换支持音频的模型或改用「分端独立」单独配置语音转写模型（如 Whisper / SenseVoice / Groq）。"

        internal fun resolveAudioFormat(audioFilePath: String): AudioFormatSpec =
            when (File(audioFilePath).extension.lowercase()) {
                "m4a" -> AudioFormatSpec("audio/mp4".toMediaType(), "audio.m4a", "m4a")
                "aac" -> AudioFormatSpec("audio/aac".toMediaType(), "audio.aac", "aac")
                "mp3" -> AudioFormatSpec("audio/mpeg".toMediaType(), "audio.mp3", "mp3")
                "wav" -> AudioFormatSpec("audio/wav".toMediaType(), "audio.wav", "wav")
                "ogg" -> AudioFormatSpec("audio/ogg".toMediaType(), "audio.ogg", "ogg")
                "flac" -> AudioFormatSpec("audio/flac".toMediaType(), "audio.flac", "flac")
                else -> AudioFormatSpec("audio/mp4".toMediaType(), "audio.m4a", "m4a")
            }

        internal fun isNativeAudioChatModel(model: String): Boolean {
            val shortName = model.trim().lowercase().substringAfterLast('/')
            if (shortName.isEmpty()) return false
            return shortName.startsWith("gemini-") ||
                shortName.startsWith("gemini.") ||
                shortName.contains("-audio") ||
                shortName.contains("audio-") ||
                shortName.contains("-omni") ||
                shortName.contains("omni-")
        }
    }
}

internal val JsonElement.jsonObjectOrNull: JsonObject? get() = this as? JsonObject
