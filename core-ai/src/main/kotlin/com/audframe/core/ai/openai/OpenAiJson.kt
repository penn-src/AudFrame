package com.audframe.core.ai.openai

import com.audframe.core.ai.contract.TokenUsage
import com.audframe.core.ai.http.AiClientException
import com.audframe.core.ai.http.AiErrorType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/** Shared lenient JSON helpers for the OpenAI-compatible clients. */
internal object OpenAiJson {

    val lenient: Json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }

    fun parseRoot(body: String): JsonObject = parseElement(body) as? JsonObject
        ?: throw AiClientException(AiErrorType.NON_RETRYABLE_PARSE, null, "Response is not a JSON object")

    fun parseElement(body: String): JsonElement? = try {
        lenient.parseToJsonElement(body)
    } catch (e: IllegalArgumentException) {
        null
    }

    /** `choices[0].message.content` as a string, including multimodal text-part arrays; null when missing or empty. */
    fun firstContent(root: JsonObject): String? {
        val content = root["choices"]
            ?.let { it as? JsonArray }
            ?.firstOrNull()
            ?.let { it as? JsonObject }
            ?.get("message")
            ?.let { it as? JsonObject }
            ?.get("content")
            ?: return null
        if (content is JsonPrimitive && content.isString) return content.content
        if (content is JsonArray) {
            val parts = content.mapNotNull { item ->
                val obj = item as? JsonObject ?: return@mapNotNull null
                val text = obj["text"]?.let { asStringOrNull(it) }
                    ?: obj["content"]?.let { asStringOrNull(it) }
                text?.takeIf { it.isNotEmpty() }
            }
            if (parts.isEmpty()) return null
            return parts.joinToString("")
        }
        return null
    }

    fun parseUsage(root: JsonObject): TokenUsage {
        val usage = root["usage"] as? JsonObject ?: return TokenUsage()
        fun long(name: String): Long? = usage[name]?.let { asLongOrNull(it) }
        return TokenUsage(
            promptTokens = long("prompt_tokens") ?: long("input_tokens") ?: 0L,
            completionTokens = long("completion_tokens") ?: long("output_tokens") ?: 0L,
        )
    }

    fun asStringOrNull(element: JsonElement): String? = (element as? JsonPrimitive)?.takeIf { it.isString }?.content

    fun asDoubleOrNull(element: JsonElement): Double? = (element as? JsonPrimitive)?.let { p ->
        p.doubleOrNull ?: if (p.isString) p.content.toDoubleOrNull() else null
    }

    fun asFloatOrNull(element: JsonElement): Float? = (element as? JsonPrimitive)?.let { p ->
        p.floatOrNullValue ?: if (p.isString) p.content.toFloatOrNull() else null
    }

    fun asLongOrNull(element: JsonElement): Long? = (element as? JsonPrimitive)?.let { p ->
        p.longOrNull ?: p.doubleOrNull?.toLong()
    }

    fun asIntOrNull(element: JsonElement): Int? = (element as? JsonPrimitive)?.let { p -> p.intOrNull ?: p.doubleOrNull?.toInt() }

    fun asBooleanOrNull(element: JsonElement): Boolean? = (element as? JsonPrimitive)?.booleanOrNull

    private val JsonPrimitive.floatOrNullValue: Float?
        get() = content.toFloatOrNull()

    private val THINK_BLOCK_REGEX = Regex("(?is)<think>.*?</think>")
    private val FENCE_BLOCK_REGEX = Regex("(?is)```(?:(?:json|markdown|md|txt|text)[ \\t]+|[a-z0-9_-]+[ \\t]*\\r?\\n|\\r?\\n)?(.*?)\\s*```")
    private val FENCE_OPEN_LINE_REGEX = Regex("(?is)^```(?:(?:json|markdown|md|txt|text)[ \\t]+|[a-z0-9_-]+[ \\t]*\\r?\\n|\\r?\\n)?")

    /** Strips `<think>...</think>` blocks (and any stray prefix ending at `</think>`), case-insensitively. */
    fun stripThinkingTags(text: String): String {
        var s = THINK_BLOCK_REGEX.replace(text, "")
        val strayClose = s.lastIndexOf("</think>", ignoreCase = true)
        if (strayClose >= 0) {
            s = s.substring(strayClose + "</think>".length)
        }
        return s.trim()
    }

    /**
     * Extracts the first valid JSON object string from [text]:
     * 1. Strips `<think>` tags and trims whitespace.
     * 2. Prefers any ```json / ``` fenced block anywhere in the text.
     * 3. Falls back to direct parse or a quote/escape-aware balanced `{ ... }` scanner.
     */
    fun extractJsonObjectCandidate(text: String): String? {
        val stripped = stripThinkingTags(text)
        if (stripped.isEmpty()) return null

        if (stripped.contains("```")) {
            for (match in FENCE_BLOCK_REGEX.findAll(stripped)) {
                val inner = match.groupValues[1].trim()
                if (inner.isEmpty()) continue
                if (parseElement(inner) is JsonObject) return inner
                scanBalancedJsonObject(inner)?.let { return it }
            }
            val fenceStart = findPreferredFenceStart(stripped)
            if (fenceStart >= 0) {
                val afterOpen = stripFenceOpenTag(stripped.substring(fenceStart))
                val lastFence = afterOpen.lastIndexOf("```")
                val region = if (lastFence > 0) afterOpen.substring(0, lastFence) else afterOpen
                scanBalancedJsonObject(region.trim())?.let { return it }
            }
        }

        if (parseElement(stripped) is JsonObject) return stripped
        return scanBalancedJsonObject(stripped)
    }

    private fun findPreferredFenceStart(text: String): Int {
        val jsonFence = Regex("(?i)```json\\b").find(text)?.range?.first
        return jsonFence ?: text.indexOf("```")
    }

    private fun stripFenceOpenTag(text: String): String =
        FENCE_OPEN_LINE_REGEX.replaceFirst(text, "")

    private fun scanBalancedJsonObject(source: String): String? {
        var i = 0
        while (i < source.length) {
            if (source[i] == '{') {
                var depth = 0
                var inString = false
                var escaped = false
                for (k in i until source.length) {
                    val c = source[k]
                    if (inString) {
                        if (escaped) {
                            escaped = false
                        } else if (c == '\\') {
                            escaped = true
                        } else if (c == '"') {
                            inString = false
                        }
                    } else {
                        when (c) {
                            '"' -> inString = true
                            '{' -> depth++
                            '}' -> {
                                depth--
                                if (depth == 0) {
                                    val candidate = source.substring(i, k + 1)
                                    if (parseElement(candidate) is JsonObject) return candidate
                                    break
                                }
                            }
                        }
                    }
                }
            }
            i++
        }
        return null
    }

    /** Strips an outer markdown code fence (e.g. ```json ... ``` or ```markdown ... ```). */
    fun stripCodeFence(text: String): String {
        var s = text.trim()
        if (!s.startsWith("```")) return s
        s = FENCE_OPEN_LINE_REGEX.replaceFirst(s, "").trim()
        if (s.endsWith("```")) s = s.removeSuffix("```").trim()
        return s
    }
}
