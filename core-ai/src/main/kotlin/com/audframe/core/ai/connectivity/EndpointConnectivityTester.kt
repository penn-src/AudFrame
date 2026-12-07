package com.audframe.core.ai.connectivity

import com.audframe.core.ai.config.AiEndpointConfig
import com.audframe.core.ai.config.AiMode
import com.audframe.core.ai.config.EndpointRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

enum class ConnectivityFailureReason {
    EMPTY_BASE_URL, INVALID_BASE_URL, BASE_URL_MISSING_V1,
    EMPTY_API_KEY, EMPTY_MODEL,
    UNAUTHORIZED, FORBIDDEN,
    ENDPOINT_OR_MODEL_NOT_FOUND, MODEL_NOT_FOUND, ENDPOINT_NOT_FOUND,
    RATE_LIMITED, SERVER_ERROR,
    TIMEOUT, NETWORK_UNREACHABLE, SSL_ERROR, UNKNOWN,
}

data class RemoteModelInfo(
    val id: String,
    val ownedBy: String? = null,
)

sealed interface ModelListFetchResult {
    data class Success(val models: List<RemoteModelInfo>, val latencyMs: Long) : ModelListFetchResult
    data class Failure(
        val reason: ConnectivityFailureReason,
        val httpCode: Int? = null,
        val detail: String? = null,
    ) : ModelListFetchResult
}

sealed interface ConnectivityTestResult {
    data object OfflineFixtureReady : ConnectivityTestResult
    data class Success(val latencyMs: Long, val modelVerified: Boolean, val reportedModelCount: Int) : ConnectivityTestResult
    data class Failure(val reason: ConnectivityFailureReason, val httpCode: Int? = null, val detail: String? = null) : ConnectivityTestResult
}

/** Performs only metadata GET /models requests: no generation, transcription or inference charge. */
class EndpointConnectivityTester(timeoutMillis: Long = 10_000L, client: OkHttpClient? = null) {
    private val client = client ?: OkHttpClient.Builder()
        .connectTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
        .readTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
        .writeTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
        .callTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
        .build()

    /**
     * Fetches the live model catalog from `GET {baseUrl}/models` using [apiKey] without requiring
     * a pre-filled model name and with zero inference cost.
     */
    suspend fun fetchAvailableModels(baseUrl: String, apiKey: String): ModelListFetchResult =
        withContext(Dispatchers.IO) {
            val trimmedBaseUrl = baseUrl.trim().trimEnd('/')
            if (trimmedBaseUrl.isEmpty()) return@withContext fetchFailure(ConnectivityFailureReason.EMPTY_BASE_URL)
            val parsed = trimmedBaseUrl.toHttpUrlOrNull()
            if (parsed == null || (parsed.scheme != "http" && parsed.scheme != "https")) {
                return@withContext fetchFailure(ConnectivityFailureReason.INVALID_BASE_URL)
            }
            if (apiKey.isBlank() || apiKey.any { it == '\r' || it == '\n' }) {
                return@withContext fetchFailure(ConnectivityFailureReason.EMPTY_API_KEY)
            }
            val started = System.nanoTime()
            try {
                val request = Request.Builder()
                    .url("$trimmedBaseUrl/models")
                    .get()
                    .header("Authorization", "Bearer $apiKey")
                    .build()
                client.newCall(request).execute().use { response ->
                    val elapsed = (System.nanoTime() - started) / 1_000_000L
                    val body = response.body?.string().orEmpty()
                    when (response.code) {
                        200 -> {
                            val models = parseRemoteModelCatalog(body)
                            if (models != null) {
                                ModelListFetchResult.Success(models = models, latencyMs = elapsed)
                            } else {
                                fetchFailure(
                                    reason = if (!hasV1Path(parsed)) {
                                        ConnectivityFailureReason.BASE_URL_MISSING_V1
                                    } else {
                                        ConnectivityFailureReason.ENDPOINT_NOT_FOUND
                                    },
                                    code = 200,
                                    detail = "Response did not contain a valid model catalog",
                                )
                            }
                        }
                        401 -> fetchFailure(ConnectivityFailureReason.UNAUTHORIZED, 401)
                        403 -> fetchFailure(ConnectivityFailureReason.FORBIDDEN, 403)
                        404, 405 -> fetchFailure(
                            if (!hasV1Path(parsed)) ConnectivityFailureReason.BASE_URL_MISSING_V1 else ConnectivityFailureReason.ENDPOINT_NOT_FOUND,
                            response.code,
                        )
                        429 -> fetchFailure(ConnectivityFailureReason.RATE_LIMITED, 429)
                        in 500..599 -> fetchFailure(ConnectivityFailureReason.SERVER_ERROR, response.code)
                        else -> fetchFailure(ConnectivityFailureReason.UNKNOWN, response.code)
                    }
                }
            } catch (_: SocketTimeoutException) {
                fetchFailure(ConnectivityFailureReason.TIMEOUT)
            } catch (_: UnknownHostException) {
                fetchFailure(ConnectivityFailureReason.NETWORK_UNREACHABLE)
            } catch (_: SSLException) {
                fetchFailure(ConnectivityFailureReason.SSL_ERROR)
            } catch (e: IOException) {
                fetchFailure(if (e.message?.contains("timeout", true) == true) ConnectivityFailureReason.TIMEOUT else ConnectivityFailureReason.NETWORK_UNREACHABLE)
            } catch (e: CancellationException) {
                throw e
            } catch (_: IllegalArgumentException) {
                fetchFailure(ConnectivityFailureReason.UNKNOWN, detail = "Invalid request configuration")
            } catch (_: Exception) {
                fetchFailure(ConnectivityFailureReason.UNKNOWN)
            }
        }

    suspend fun test(aiMode: AiMode, role: EndpointRole, config: AiEndpointConfig, apiKey: String): ConnectivityTestResult =
        withContext(Dispatchers.IO) {
            if (aiMode == AiMode.OFFLINE_FIXTURE) return@withContext ConnectivityTestResult.OfflineFixtureReady
            val baseUrl = config.baseUrl.trim().trimEnd('/')
            if (baseUrl.isEmpty()) return@withContext failure(ConnectivityFailureReason.EMPTY_BASE_URL)
            val parsed = baseUrl.toHttpUrlOrNull()
            if (parsed == null || (parsed.scheme != "http" && parsed.scheme != "https")) {
                return@withContext failure(ConnectivityFailureReason.INVALID_BASE_URL)
            }
            if (apiKey.isBlank()) return@withContext failure(ConnectivityFailureReason.EMPTY_API_KEY)
            if (apiKey.any { it == '\r' || it == '\n' }) return@withContext failure(ConnectivityFailureReason.EMPTY_API_KEY)
            if (config.model.isBlank()) return@withContext failure(ConnectivityFailureReason.EMPTY_MODEL)
            val started = System.nanoTime()
            try {
                val request = Request.Builder().url("$baseUrl/models").get().header("Authorization", "Bearer $apiKey").build()
                client.newCall(request).execute().use { response ->
                    val elapsed = (System.nanoTime() - started) / 1_000_000L
                    val body = response.body?.string().orEmpty()
                    when (response.code) {
                        200 -> parseModels(body, config.model, elapsed)
                        401 -> failure(ConnectivityFailureReason.UNAUTHORIZED, 401)
                        403 -> failure(ConnectivityFailureReason.FORBIDDEN, 403)
                        404, 405 -> failure(if (!hasV1Path(parsed)) ConnectivityFailureReason.BASE_URL_MISSING_V1 else ConnectivityFailureReason.ENDPOINT_NOT_FOUND, response.code)
                        429 -> failure(ConnectivityFailureReason.RATE_LIMITED, 429)
                        in 500..599 -> failure(ConnectivityFailureReason.SERVER_ERROR, response.code)
                        else -> failure(ConnectivityFailureReason.UNKNOWN, response.code)
                    }
                }
            } catch (_: SocketTimeoutException) {
                failure(ConnectivityFailureReason.TIMEOUT)
            } catch (_: UnknownHostException) {
                failure(ConnectivityFailureReason.NETWORK_UNREACHABLE)
            } catch (_: SSLException) {
                failure(ConnectivityFailureReason.SSL_ERROR)
            } catch (e: IOException) {
                failure(if (e.message?.contains("timeout", true) == true) ConnectivityFailureReason.TIMEOUT else ConnectivityFailureReason.NETWORK_UNREACHABLE)
            } catch (e: CancellationException) {
                throw e
            } catch (_: IllegalArgumentException) {
                failure(ConnectivityFailureReason.UNKNOWN, detail = "Invalid request configuration")
            } catch (_: Exception) {
                failure(ConnectivityFailureReason.UNKNOWN)
            }
        }

    private fun parseModels(body: String, expectedModel: String, latencyMs: Long): ConnectivityTestResult {
        val models = parseRemoteModelCatalog(body)
            ?: return ConnectivityTestResult.Success(latencyMs, false, 0)
        return if (models.any { it.id.equals(expectedModel, ignoreCase = true) }) {
            ConnectivityTestResult.Success(latencyMs, true, models.size)
        } else {
            failure(ConnectivityFailureReason.MODEL_NOT_FOUND, 200, "Selected model is absent from the /models response")
        }
    }

    private fun hasV1Path(url: HttpUrl): Boolean = url.pathSegments.any { it == "v1" || it.startsWith("v1beta") }
    private fun failure(reason: ConnectivityFailureReason, code: Int? = null, detail: String? = null) =
        ConnectivityTestResult.Failure(reason, code, detail?.take(500))
    private fun fetchFailure(reason: ConnectivityFailureReason, code: Int? = null, detail: String? = null) =
        ModelListFetchResult.Failure(reason, code, detail?.take(500))
}

/**
 * Parses OpenAI-standard `{"data": [{"id": "...", "owned_by": "..."}]}` and compatible
 * `{"models": [{"id": "..."}]}` / `{"models": ["..."]}` payloads into a case-insensitively
 * deduplicated and sorted list of [RemoteModelInfo]. Returns null when the response does not
 * carry a recognizable model array.
 */
internal fun parseRemoteModelCatalog(body: String): List<RemoteModelInfo>? {
    val root = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
    val array = (root["data"] as? JsonArray) ?: (root["models"] as? JsonArray) ?: return null
    val deduped = LinkedHashMap<String, RemoteModelInfo>()
    for (element in array) {
        val info = parseRemoteModelElement(element) ?: continue
        val key = info.id.lowercase()
        val existing = deduped[key]
        if (existing == null || (existing.ownedBy.isNullOrBlank() && !info.ownedBy.isNullOrBlank())) {
            deduped[key] = info
        }
    }
    return deduped.values.sortedWith(compareBy<RemoteModelInfo>({ it.id.lowercase() }, { it.id }))
}

private fun parseRemoteModelElement(element: JsonElement): RemoteModelInfo? = when (element) {
    is JsonPrimitive -> {
        if (!element.isString) {
            null
        } else {
            val id = element.content.trim()
            if (id.isEmpty()) null else RemoteModelInfo(id = id)
        }
    }
    is JsonObject -> {
        val id = runCatching {
            (element["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        }.getOrNull()?.trim().orEmpty()
        if (id.isEmpty()) {
            null
        } else {
            val ownedBy = runCatching {
                (element["owned_by"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            RemoteModelInfo(id = id, ownedBy = ownedBy)
        }
    }
    else -> null
}
