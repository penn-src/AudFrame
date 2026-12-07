package com.audframe.core.ai.http

/**
 * Explicit failure taxonomy shared by every AI transport. Retryable types are handled by [RetryPolicy];
 * non-retryable types must surface to the UI immediately with a human-readable recovery action.
 */
enum class AiErrorType {
    RETRYABLE_RATE_LIMIT,
    RETRYABLE_SERVER,
    RETRYABLE_NETWORK,
    NON_RETRYABLE_AUTH,
    NON_RETRYABLE_BAD_REQUEST,
    NON_RETRYABLE_PARSE,
}

/**
 * The only exception type thrown out of the AI transport layer.
 *
 * [safeMessage] is sanitized: it never contains the API key, request bodies or authorization
 * headers, and the exception carries no [cause] so a nested exception cannot leak them either.
 */
class AiClientException(
    val errorType: AiErrorType,
    val httpCode: Int?,
    safeMessage: String,
    val retryAfterMs: Long? = null,
) : RuntimeException(sanitize(safeMessage)) {

    /** Redacted description; safe for logs, crash reports and UI. */
    val safeMessage: String get() = message.orEmpty()

    override fun toString(): String = "AiClientException(errorType=$errorType, httpCode=$httpCode, message=$safeMessage)"

    companion object {
        private val BEARER = Regex("""(?i)bearer\s+\S+""", RegexOption.MULTILINE)
        private val SK_LIKE = Regex("""\bsk-[A-Za-z0-9_-]{8,}""")

        /** Strips bearer tokens and `sk-...` style key material from any upstream error text. */
        fun sanitize(message: String): String = message
            .replace(BEARER, "Bearer [REDACTED]")
            .replace(SK_LIKE, "[REDACTED]")
            .trim()
            .take(MAX_MESSAGE_CHARS)

        private const val MAX_MESSAGE_CHARS = 600
    }
}

/** Maps transport failures to an explicit [AiErrorType]. */
object ErrorClassifier {

    fun fromHttpCode(code: Int): AiErrorType = when (code) {
        429 -> AiErrorType.RETRYABLE_RATE_LIMIT
        408 -> AiErrorType.RETRYABLE_NETWORK
        in 500..599 -> AiErrorType.RETRYABLE_SERVER
        401, 403 -> AiErrorType.NON_RETRYABLE_AUTH
        else -> AiErrorType.NON_RETRYABLE_BAD_REQUEST
    }

    fun fromException(error: Exception): AiErrorType = when (error) {
        is java.net.SocketTimeoutException, is java.net.UnknownHostException, is javax.net.ssl.SSLException -> AiErrorType.RETRYABLE_NETWORK
        is java.io.IOException -> AiErrorType.RETRYABLE_NETWORK
        else -> AiErrorType.NON_RETRYABLE_PARSE
    }
}

/** `Retry-After` header parser: numeric seconds only (HTTP-date values are ignored → null). */
object RetryAfter {
    fun parseMs(raw: String?): Long? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || !text.all { it.isDigit() || it == '.' }) return null
        return text.toDoubleOrNull()?.let { seconds -> if (seconds.isFinite() && seconds >= 0.0) (seconds * 1_000L).toLong() else null }
    }
}
