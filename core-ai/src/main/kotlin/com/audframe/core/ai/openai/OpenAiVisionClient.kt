package com.audframe.core.ai.openai

import com.audframe.core.ai.config.AiEndpointConfig
import com.audframe.core.ai.contract.VisionClient
import com.audframe.core.ai.contract.VisionResponse
import com.audframe.core.ai.http.AiClientException
import com.audframe.core.ai.http.AiErrorType
import com.audframe.core.ai.http.OpenAiHttp
import com.audframe.core.ai.http.RetryPolicy
import com.audframe.core.domain.model.VisionAnalysisResult
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import java.io.File
import java.util.Base64

/**
 * OpenAI-compatible vision client (`/chat/completions` with an `image_url` data URL).
 *
 * Requests `response_format = json_object`; when the provider answers 400 to that, retries once
 * without it and still accepts a ```json fenced payload. The API key never leaves this instance.
 */
class OpenAiVisionClient(
    config: AiEndpointConfig,
    apiKey: String,
    httpClient: OkHttpClient? = null,
    retryPolicy: RetryPolicy = RetryPolicy(),
) : BaseOpenAiClient(config, apiKey, httpClient, retryPolicy), VisionClient {

    override suspend fun analyzePhoto(imageFilePath: String, systemPrompt: String, contextHint: String?): Result<VisionResponse> =
        resultOf {
            requireApiKey()
            val file = File(imageFilePath)
            if (!file.isFile) throw AiClientException(AiErrorType.NON_RETRYABLE_BAD_REQUEST, null, "Image file not found")
            val dataUrl = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(file.readBytes())
            val userText = if (contextHint.isNullOrBlank()) "请分析这张照片。" else "[拍摄上下文] ${contextHint.trim()}"

            fun payload(withJsonMode: Boolean): String = Json.encodeToString(
                JsonObject.serializer(),
                buildJsonObject {
                    put("model", config.model)
                    putJsonArray("messages") {
                        add(buildJsonObject { put("role", "system"); put("content", systemPrompt) })
                        add(buildJsonObject {
                            put("role", "user")
                            putJsonArray("content") {
                                add(buildJsonObject { put("type", "text"); put("text", userText) })
                                add(buildJsonObject {
                                    put("type", "image_url")
                                    putJsonObject("image_url") { put("url", dataUrl) }
                                })
                            }
                        })
                    }
                    if (withJsonMode) putJsonObject("response_format") { put("type", "json_object") }
                },
            )

            val root = try {
                OpenAiJson.parseRoot(http.execute(request("/chat/completions").post(http.json(payload(true))).build()).body)
            } catch (e: AiClientException) {
                if (e.errorType == AiErrorType.NON_RETRYABLE_BAD_REQUEST && e.httpCode == 400) {
                    OpenAiJson.parseRoot(http.execute(request("/chat/completions").post(http.json(payload(false))).build()).body)
                } else {
                    throw e
                }
            }
            val content = OpenAiJson.firstContent(root)
                ?: throw AiClientException(AiErrorType.NON_RETRYABLE_PARSE, null, "Vision response is missing choices[0].message.content")
            VisionResponse(result = parseVisionJson(content), usage = OpenAiJson.parseUsage(root))
        }

    /** Accepts strict JSON or a ```json fenced block; the schema is [VisionAnalysisResult]. */
    internal fun parseVisionJson(content: String): VisionAnalysisResult {
        val cleaned = OpenAiJson.stripCodeFence(content)
        val element = OpenAiJson.parseElement(cleaned)
            ?: throw AiClientException(AiErrorType.NON_RETRYABLE_PARSE, null, "Vision payload is not valid JSON")
        return try {
            OpenAiJson.lenient.decodeFromJsonElement(VisionAnalysisResult.serializer(), element)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw AiClientException(AiErrorType.NON_RETRYABLE_PARSE, null, "Vision payload does not match the expected schema")
        }
    }
}
