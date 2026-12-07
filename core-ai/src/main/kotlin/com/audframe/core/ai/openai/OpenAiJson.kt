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

    /** `choices[0].message.content` as a string; null when the shape is unexpected. */
    fun firstContent(root: JsonObject): String? = root["choices"]
        ?.let { it as? JsonArray }
        ?.firstOrNull()
        ?.let { it as? JsonObject }
        ?.get("message")
        ?.let { it as? JsonObject }
        ?.get("content")
        .let { it as? JsonPrimitive }
        .takeIf { it?.isString == true }
        ?.content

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

    /** Strips a leading/trailing ```json fence that some providers wrap around JSON content. */
    fun stripCodeFence(text: String): String {
        var s = text.trim()
        if (!s.startsWith("```")) return s
        s = s.removePrefix("```json").removePrefix("```JSON").removePrefix("```").trim()
        if (s.endsWith("```")) s = s.removeSuffix("```").trim()
        return s
    }
}
