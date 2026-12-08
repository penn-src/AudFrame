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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
 * Appends a strict JSON output schema to the system prompt, requests `response_format = json_object`,
 * retries once without `response_format` when the provider returns 400 or 422, and parses JSON
 * with lenient schema mapping plus safe Markdown/plain-text fallback. The API key never leaves this instance.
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
            val effectiveSystemPrompt = buildEffectiveSystemPrompt(systemPrompt)
            val userText = if (contextHint.isNullOrBlank()) "请分析这张照片。" else "[拍摄上下文] ${contextHint.trim()}"

            fun payload(withJsonMode: Boolean): String = Json.encodeToString(
                JsonObject.serializer(),
                buildJsonObject {
                    put("model", config.model)
                    putJsonArray("messages") {
                        add(buildJsonObject { put("role", "system"); put("content", effectiveSystemPrompt) })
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
                if (e.errorType == AiErrorType.NON_RETRYABLE_BAD_REQUEST && (e.httpCode == 400 || e.httpCode == 422)) {
                    OpenAiJson.parseRoot(http.execute(request("/chat/completions").post(http.json(payload(false))).build()).body)
                } else {
                    throw e
                }
            }
            val content = OpenAiJson.firstContent(root)
                ?: throw AiClientException(AiErrorType.NON_RETRYABLE_PARSE, null, "Vision response is missing choices[0].message.content")
            VisionResponse(result = parseVisionJson(content), usage = OpenAiJson.parseUsage(root))
        }

    private fun buildEffectiveSystemPrompt(systemPrompt: String): String {
        val schemaInstruction = """
            请严格只输出单个合法的 JSON 对象（不要输出任何额外闲聊、开场白或多余解释），所有文本内容请使用中文（专业术语/公式原文除外），并包含以下 JSON 字段：
            {
              "summary": "string，必填，一句话概括图片核心内容（不超过60字）",
              "extractedMarkdown": "string，必填，完整提取图片中的文字、公式（LaTeX）或结构化信息（Markdown 格式）",
              "extractedTerms": ["string 数组，可选，提取图中的关键专业术语或专有名词，无则为空数组 []"],
              "errorDiagnosis": "string 或 null，可选，仅当图片包含错题或错误代码时给出原因诊断，否则为 null"
            }
        """.trimIndent()
        val trimmed = systemPrompt.trim()
        return if (trimmed.isEmpty()) schemaInstruction else "$trimmed\n\n$schemaInstruction"
    }

    /**
     * Parses model output into [VisionAnalysisResult]:
     * rejects empty or HTML error responses, extracts JSON objects across fences/thinking tags,
     * maps lenient/snake_case fields, and safely falls back to structured Markdown/plain text.
     */
    internal fun parseVisionJson(content: String): VisionAnalysisResult {
        val stripped = OpenAiJson.stripThinkingTags(content)
        if (stripped.isBlank() || isHtmlErrorPage(stripped)) {
            throw AiClientException(AiErrorType.NON_RETRYABLE_PARSE, null, "Vision payload is not valid JSON")
        }

        val jsonCandidate = OpenAiJson.extractJsonObjectCandidate(stripped)
        if (jsonCandidate != null) {
            val obj = OpenAiJson.parseElement(jsonCandidate) as? JsonObject
            if (obj != null) {
                val direct = try {
                    OpenAiJson.lenient.decodeFromJsonElement(VisionAnalysisResult.serializer(), obj)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (direct != null && direct.summary.isNotBlank()) {
                    return direct.copy(
                        errorDiagnosis = direct.errorDiagnosis?.takeIf { it.isNotBlank() },
                    )
                }

                val extractedMarkdown = firstNonBlankString(
                    obj,
                    listOf("extractedMarkdown", "extracted_markdown", "markdown", "content", "text"),
                ).orEmpty()
                val rawSummary = firstNonBlankString(obj, listOf("summary", "title", "caption", "overview"))
                val extractedTerms = extractTermsFromJson(
                    obj,
                    listOf("extractedTerms", "extracted_terms", "terms", "keywords"),
                )
                val errorDiagnosis = firstNonBlankString(
                    obj,
                    listOf("errorDiagnosis", "error_diagnosis", "diagnosis"),
                )
                val summary = rawSummary ?: summarizePlainText(extractedMarkdown)

                if (summary.isNotBlank() || extractedMarkdown.isNotBlank() || extractedTerms.isNotEmpty() || errorDiagnosis != null) {
                    return VisionAnalysisResult(
                        summary = summary,
                        extractedMarkdown = extractedMarkdown,
                        extractedTerms = extractedTerms,
                        errorDiagnosis = errorDiagnosis,
                    )
                }
            }
        }

        val plainText = OpenAiJson.stripCodeFence(stripped).trim()
        if (plainText.isBlank() || isHtmlErrorPage(plainText) || isEmptyJsonSkeleton(plainText)) {
            throw AiClientException(AiErrorType.NON_RETRYABLE_PARSE, null, "Vision payload is not valid JSON")
        }
        return VisionAnalysisResult(
            summary = summarizePlainText(plainText),
            extractedMarkdown = plainText,
            extractedTerms = extractTermsFromMarkdown(plainText),
            errorDiagnosis = null,
        )
    }

    private fun isHtmlErrorPage(text: String): Boolean {
        val trimmed = text.trimStart()
        return trimmed.startsWith("<!doctype", ignoreCase = true) || trimmed.startsWith("<html", ignoreCase = true)
    }

    private fun isEmptyJsonSkeleton(text: String): Boolean {
        val compact = text.filterNot { it.isWhitespace() }
        return compact == "{}" || compact == "[]"
    }

    private fun firstNonBlankString(obj: JsonObject, keys: List<String>): String? {
        for (key in keys) {
            val element = obj[key] ?: continue
            if (element is JsonNull) continue
            val value = OpenAiJson.asStringOrNull(element)?.trim()
            if (!value.isNullOrEmpty()) return value
        }
        return null
    }

    private fun extractTermsFromJson(obj: JsonObject, keys: List<String>): List<String> {
        for (key in keys) {
            val element = obj[key] ?: continue
            if (element is JsonNull) continue
            when (element) {
                is JsonArray -> {
                    val items = element.mapNotNull { item ->
                        OpenAiJson.asStringOrNull(item)?.trim()?.takeIf { it.isNotEmpty() }
                    }.distinct()
                    return items
                }
                is JsonPrimitive -> {
                    val raw = OpenAiJson.asStringOrNull(element)?.trim().orEmpty()
                    if (raw.isNotEmpty()) {
                        return raw.split(TERM_SPLIT_REGEX)
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                            .distinct()
                    }
                }
                else -> Unit
            }
        }
        return emptyList()
    }

    private fun summarizePlainText(text: String): String {
        if (text.isBlank()) return ""
        val firstLine = text.lineSequence()
            .map { raw ->
                raw.trim()
                    .replace(MARKDOWN_PREFIX_REGEX, "")
                    .replace(ORDERED_LIST_PREFIX_REGEX, "")
                    .replace("**", "")
                    .replace("__", "")
                    .replace("`", "")
                    .trim()
            }
            .firstOrNull { it.isNotEmpty() }
            ?: text.replace(WHITESPACE_RUN_REGEX, " ").trim()
        return firstLine.take(MAX_SUMMARY_CHARS)
    }

    private fun extractTermsFromMarkdown(text: String): List<String> {
        val terms = linkedSetOf<String>()
        fun addCandidate(raw: String) {
            if (terms.size >= MAX_FALLBACK_TERMS) return
            val cleaned = raw.trim().trimEnd(':', '：', ',', '，', '、', ';', '；', '.', '。')
            if (cleaned.isNotEmpty() && cleaned.length <= MAX_TERM_LENGTH && cleaned.any { it.isLetter() }) {
                terms.add(cleaned)
            }
        }
        BOLD_TERM_REGEX.findAll(text).forEach { addCandidate(it.groupValues[1]) }
        INLINE_CODE_TERM_REGEX.findAll(text).forEach { addCandidate(it.groupValues[1]) }
        return terms.toList()
    }

    private companion object {
        const val MAX_SUMMARY_CHARS = 120
        const val MAX_FALLBACK_TERMS = 10
        const val MAX_TERM_LENGTH = 24
        val TERM_SPLIT_REGEX = Regex("[,，、;；\\r\\n]+")
        val MARKDOWN_PREFIX_REGEX = Regex("^[#*\\->+\\s]+")
        val ORDERED_LIST_PREFIX_REGEX = Regex("^\\d+[.)]\\s+")
        val WHITESPACE_RUN_REGEX = Regex("\\s+")
        val BOLD_TERM_REGEX = Regex("\\*\\*([^*\\r\\n]{1,24}?)\\*\\*")
        val INLINE_CODE_TERM_REGEX = Regex("`([^`\\r\\n]{1,24}?)`")
    }
}
