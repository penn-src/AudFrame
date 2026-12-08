package com.audframe.core.ai.http

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import java.io.IOException

/** One successful HTTP exchange. */
class AiHttpResponse(val code: Int, val body: String)

/**
 * Executes OkHttp calls off the main thread under a [RetryPolicy], normalizing every failure into
 * [AiClientException]. Never logs or exposes the API key: the bearer header is attached by the caller
 * and the error message is built only from the status code plus a sanitized, length-limited excerpt
 * of the provider's `error.message`.
 */
class OpenAiHttp(
    internal val client: OkHttpClient,
    private val retryPolicy: RetryPolicy,
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }

    fun json(body: String): RequestBody = RequestBody.create(jsonMediaType, body)

    /**
     * Performs the request; `Retry-After` on a retryable failure overrides the backoff schedule.
     * IO failures are classified *inside* the retry loop so timeouts/connectivity errors retry.
     */
    suspend fun execute(request: Request): AiHttpResponse = withContext(Dispatchers.IO) {
        try {
            retryPolicy.execute {
                try {
                    client.newCall(request).execute().use(::handle)
                } catch (e: IOException) {
                    throw AiClientException(ErrorClassifier.fromException(e), null, "Network failure: ${e.javaClass.simpleName}")
                }
            }
        } catch (e: CancellationException) {
            throw e
        }
    }

    private fun handle(response: Response): AiHttpResponse {
        val body = response.body?.string().orEmpty()
        val code = response.code
        if (code in 200..299) return AiHttpResponse(code, body)
        throw AiClientException(
            errorType = ErrorClassifier.fromHttpCode(code),
            httpCode = code,
            safeMessage = describe(code, body),
            retryAfterMs = RetryAfter.parseMs(response.header("Retry-After")),
        )
    }

    /** Human-readable but sanitized: status code + a short excerpt of the provider error message. */
    private fun describe(code: Int, body: String): String {
        val providerMessage = extractProviderMessage(body)
        return AiClientException.sanitize("HTTP $code${if (providerMessage.isNotBlank()) ": $providerMessage" else ""}")
    }

    internal fun extractProviderMessage(body: String): String {
        if (body.isBlank()) return ""
        val raw = runCatching {
            val root = lenientJson.parseToJsonElement(body) as? JsonObject ?: return@runCatching ""
            val errorElement = root["error"]
            val fromErrorObject = (errorElement as? JsonObject)?.get("message")?.asNonBlankStringOrNull()
            val fromErrorString = errorElement?.asNonBlankStringOrNull()
            val fromMessage = root["message"]?.asNonBlankStringOrNull()
            val fromDetail = root["detail"]?.asNonBlankStringOrNull()
            fromErrorObject ?: fromErrorString ?: fromMessage ?: fromDetail ?: ""
        }.getOrDefault("")
        if (raw.isBlank()) return ""
        return AiClientException.sanitize(raw).take(MAX_PROVIDER_MESSAGE_CHARS)
    }

    private fun JsonElement.asNonBlankStringOrNull(): String? =
        (this as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }

    private companion object {
        const val MAX_PROVIDER_MESSAGE_CHARS = 240
    }
}
