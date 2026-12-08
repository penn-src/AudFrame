package com.audframe.core.ai.openai

import com.audframe.core.ai.config.AiEndpointConfig
import com.audframe.core.ai.contract.LlmClient
import com.audframe.core.ai.contract.LlmCompletionResponse
import com.audframe.core.ai.http.AiClientException
import com.audframe.core.ai.http.AiErrorType
import com.audframe.core.ai.http.OpenAiHttp
import com.audframe.core.ai.http.RetryPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** Common plumbing shared by the three OpenAI-compatible clients. */
abstract class BaseOpenAiClient internal constructor(
    val config: AiEndpointConfig,
    private val apiKey: String,
    httpClient: OkHttpClient?,
    retryPolicy: RetryPolicy,
) {
    val http = OpenAiHttp(httpClient ?: defaultAiHttpClient(), retryPolicy)
    val baseUrl: String get() = config.baseUrl.trim().trimEnd('/')

    protected fun requireApiKey() {
        if (apiKey.isBlank()) throw AiClientException(AiErrorType.NON_RETRYABLE_AUTH, null, "API key is empty")
    }

    protected fun request(path: String): Request.Builder = Request.Builder()
        .url("$baseUrl$path")
        .header("Authorization", "Bearer $apiKey")
        .header("Accept", "application/json")

    /** API key never appears in diagnostics. */
    override fun toString(): String = "${javaClass.simpleName}(model=${config.model}, baseUrl=$baseUrl)"

    /** `runCatching` would swallow [CancellationException]; this keeps it intact. */
    protected inline fun <T> resultOf(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: AiClientException) {
        Result.failure(e)
    } catch (e: Exception) {
        Result.failure(AiClientException(AiErrorType.NON_RETRYABLE_PARSE, null, e.message?.let(AiClientException::sanitize) ?: "Unexpected failure"))
    }

    internal companion object {
        internal fun defaultAiHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .callTimeout(180, TimeUnit.SECONDS)
            .build()
    }
}

/**
 * OpenAI-compatible `/chat/completions` client (summary Map/Reduce, Ask-the-Audio). Supports
 * `response_format = json_object` for structured Map output.
 */
class OpenAiLlmClient(
    config: AiEndpointConfig,
    apiKey: String,
    httpClient: OkHttpClient? = null,
    retryPolicy: RetryPolicy = RetryPolicy(),
) : BaseOpenAiClient(config, apiKey, httpClient, retryPolicy), LlmClient {

    override suspend fun complete(systemPrompt: String, userPrompt: String, jsonMode: Boolean): Result<LlmCompletionResponse> =
        resultOf {
            requireApiKey()
            val payload = buildJsonObject {
                put("model", config.model)
                putJsonArray("messages") {
                    add(buildJsonObject { put("role", "system"); put("content", systemPrompt) })
                    add(buildJsonObject { put("role", "user"); put("content", userPrompt) })
                }
                if (jsonMode) putJsonObject("response_format") { put("type", "json_object") }
            }
            val body = Json.encodeToString(JsonObject.serializer(), payload)
            val response = http.execute(request("/chat/completions").post(http.json(body)).build())
            val root = OpenAiJson.parseRoot(response.body)
            val content = OpenAiJson.firstContent(root)
                ?: throw AiClientException(AiErrorType.NON_RETRYABLE_PARSE, null, "Response is missing choices[0].message.content")
            LlmCompletionResponse(content = content, usage = OpenAiJson.parseUsage(root))
        }
}
