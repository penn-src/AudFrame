package com.audframe.core.ai.http

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Exponential backoff (base * 2^attempt, capped at [maxDelayMs], honours `Retry-After`) applied only to
 * [AiErrorType]s classified as retryable. Non-retryable errors propagate immediately.
 *
 * [delayFn] is injectable so unit tests run with zero wall-clock waiting; production defaults to
 * [kotlinx.coroutines.delay]. [CancellationException] is always rethrown untouched.
 */
class RetryPolicy(
    val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
    val baseDelayMs: Long = DEFAULT_BASE_DELAY_MS,
    val maxDelayMs: Long = DEFAULT_MAX_DELAY_MS,
    val delayFn: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
) {
    init {
        require(maxAttempts >= 1) { "maxAttempts must be >= 1" }
        require(baseDelayMs > 0L) { "baseDelayMs must be positive" }
        require(maxDelayMs >= baseDelayMs) { "maxDelayMs must be >= baseDelayMs" }
    }

    fun isRetryable(type: AiErrorType): Boolean = type in RETRYABLE

    /**
     * Runs [block]; on a retryable [AiClientException] waits and retries up to [maxAttempts] total
     * attempts. [retryAfterMs] receives the 0-based attempt index of the just-failed call so the
     * caller can surface a `Retry-After` header; a non-null value overrides the computed backoff.
     */
    suspend fun <T> execute(retryAfterMs: (Int) -> Long? = { null }, block: suspend () -> T): T {
        var attempt = 0
        while (true) {
            try {
                return block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: AiClientException) {
                if (!isRetryable(e.errorType) || attempt >= maxAttempts - 1) throw e
                val override = retryAfterMs(attempt) ?: e.retryAfterMs
                val backoff = computeDelayMs(attempt)
                delayFn(override?.takeIf { it >= 0L } ?: backoff)
                currentCoroutineContext().ensureActive()
                attempt++
            }
        }
    }

    fun computeDelayMs(attempt: Int): Long {
        val shifted = if (attempt >= 62) Long.MAX_VALUE else baseDelayMs shl attempt
        return if (shifted > maxDelayMs || shifted <= 0L) maxDelayMs else shifted
    }

    companion object {
        const val DEFAULT_MAX_ATTEMPTS: Int = 4
        const val DEFAULT_BASE_DELAY_MS: Long = 1_000L
        const val DEFAULT_MAX_DELAY_MS: Long = 20_000L
        private val RETRYABLE = setOf(
            AiErrorType.RETRYABLE_RATE_LIMIT,
            AiErrorType.RETRYABLE_SERVER,
            AiErrorType.RETRYABLE_NETWORK,
        )
    }
}
