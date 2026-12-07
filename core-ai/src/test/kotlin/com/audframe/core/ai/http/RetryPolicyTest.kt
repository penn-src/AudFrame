package com.audframe.core.ai.http

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.net.SocketTimeoutException

class RetryPolicyTest {

    @Test
    fun `retries only retryable error types and exhausts after max attempts`() {
        val policy = RetryPolicy(maxAttempts = 3, baseDelayMs = 100L, maxDelayMs = 1_000L)
        assertTrue(policy.isRetryable(AiErrorType.RETRYABLE_RATE_LIMIT))
        assertTrue(policy.isRetryable(AiErrorType.RETRYABLE_SERVER))
        assertTrue(policy.isRetryable(AiErrorType.RETRYABLE_NETWORK))
        assertFalse(policy.isRetryable(AiErrorType.NON_RETRYABLE_AUTH))
        assertFalse(policy.isRetryable(AiErrorType.NON_RETRYABLE_BAD_REQUEST))
        assertFalse(policy.isRetryable(AiErrorType.NON_RETRYABLE_PARSE))
    }

    @Test
    fun `succeeds on first attempt without any delay`() = runTest {
        val delays = mutableListOf<Long>()
        val policy = RetryPolicy(maxAttempts = 3, baseDelayMs = 100L, maxDelayMs = 1_000L, delayFn = { delays += it })
        val result = policy.execute { 42 }
        assertEquals(42, result)
        assertTrue(delays.isEmpty())
    }

    @Test
    fun `exponential backoff with Retry-After override`() = runTest {
        val delays = mutableListOf<Long>()
        val policy = RetryPolicy(maxAttempts = 4, baseDelayMs = 100L, maxDelayMs = 10_000L, delayFn = { delays += it })
        var calls = 0
        val result = policy.execute(
            retryAfterMs = { attempt -> if (attempt == 0) 7_000L else null },
        ) {
            calls++
            if (calls < 4) throw AiClientException(AiErrorType.RETRYABLE_SERVER, 500, "boom") else "ok"
        }
        assertEquals("ok", result)
        assertEquals(listOf(7_000L, 200L, 400L), delays)
    }


    @Test
    fun `concurrent retries use each exception Retry-After without cross request interference`() = runTest {
        val delays = ConcurrentLinkedQueue<Long>()
        val firstFailed = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val policy = RetryPolicy(
            maxAttempts = 2,
            baseDelayMs = 1L,
            maxDelayMs = 2L,
            delayFn = { delay ->
                delays += delay
                if (delay == 10L) {
                    firstFailed.complete(Unit)
                    releaseFirst.await()
                } else {
                    firstFailed.await()
                    releaseFirst.complete(Unit)
                }
            },
        )

        val first = async {
            policy.execute {
                if (delays.isEmpty()) {
                    throw AiClientException(AiErrorType.RETRYABLE_RATE_LIMIT, 429, "first", retryAfterMs = 10L)
                }
                "first"
            }
        }
        val second = async {
            policy.execute {
                if (delays.size < 2) {
                    throw AiClientException(AiErrorType.RETRYABLE_RATE_LIMIT, 429, "second", retryAfterMs = 20L)
                }
                "second"
            }
        }

        awaitAll(first, second)
        assertEquals(listOf(10L, 20L), delays.toList())
    }

    @Test
    fun `delay is capped at maxDelay`() = runTest {
        val delays = mutableListOf<Long>()
        val policy = RetryPolicy(maxAttempts = 6, baseDelayMs = 1_000L, maxDelayMs = 2_500L, delayFn = { delays += it })
        var calls = 0
        policy.execute { calls++; if (calls < 6) throw AiClientException(AiErrorType.RETRYABLE_NETWORK, null, "x") }
        assertEquals(listOf(1_000L, 2_000L, 2_500L, 2_500L, 2_500L), delays)
    }

    @Test
    fun `gives up after max attempts and rethrows the last retryable exception`() = runTest {
        val policy = RetryPolicy(maxAttempts = 3, baseDelayMs = 1L, maxDelayMs = 10L, delayFn = {})
        var calls = 0
        val error = assertThrows<AiClientException> {
            policy.execute { calls++; throw AiClientException(AiErrorType.RETRYABLE_SERVER, 503, "down") }
        }
        assertEquals(3, calls)
        assertEquals(AiErrorType.RETRYABLE_SERVER, error.errorType)
        assertEquals(503, error.httpCode)
    }

    @Test
    fun `non retryable error fails immediately without delay`() = runTest {
        val delays = mutableListOf<Long>()
        val policy = RetryPolicy(maxAttempts = 5, baseDelayMs = 100L, maxDelayMs = 1_000L, delayFn = { delays += it })
        var calls = 0
        val error = assertThrows<AiClientException> {
            policy.execute { calls++; throw AiClientException(AiErrorType.NON_RETRYABLE_AUTH, 401, "bad key") }
        }
        assertEquals(1, calls)
        assertTrue(delays.isEmpty())
        assertEquals(AiErrorType.NON_RETRYABLE_AUTH, error.errorType)
    }

    @Test
    fun `cancellation is rethrown untouched and never retried`() = runTest {
        val delays = mutableListOf<Long>()
        val policy = RetryPolicy(maxAttempts = 5, baseDelayMs = 100L, maxDelayMs = 1_000L, delayFn = { delays += it })
        var calls = 0
        val cancellation = CancellationException("user cancelled")
        val thrown = assertThrows<CancellationException> {
            policy.execute { calls++; throw cancellation }
        }
        assertSame(cancellation, thrown)
        assertEquals(1, calls)
        assertTrue(delays.isEmpty())
    }

    @Test
    fun `classify maps http codes and io exceptions to explicit error types`() {
        assertEquals(AiErrorType.RETRYABLE_RATE_LIMIT, ErrorClassifier.fromHttpCode(429))
        assertEquals(AiErrorType.RETRYABLE_SERVER, ErrorClassifier.fromHttpCode(500))
        assertEquals(AiErrorType.RETRYABLE_SERVER, ErrorClassifier.fromHttpCode(503))
        assertEquals(AiErrorType.NON_RETRYABLE_AUTH, ErrorClassifier.fromHttpCode(401))
        assertEquals(AiErrorType.NON_RETRYABLE_AUTH, ErrorClassifier.fromHttpCode(403))
        assertEquals(AiErrorType.NON_RETRYABLE_BAD_REQUEST, ErrorClassifier.fromHttpCode(400))
        assertEquals(AiErrorType.NON_RETRYABLE_BAD_REQUEST, ErrorClassifier.fromHttpCode(404))
        assertEquals(AiErrorType.NON_RETRYABLE_BAD_REQUEST, ErrorClassifier.fromHttpCode(422))
        assertEquals(AiErrorType.RETRYABLE_NETWORK, ErrorClassifier.fromHttpCode(408))
        assertEquals(AiErrorType.RETRYABLE_NETWORK, ErrorClassifier.fromException(SocketTimeoutException("slow")))
        assertEquals(AiErrorType.RETRYABLE_NETWORK, ErrorClassifier.fromException(IOException("reset")))
        assertEquals(AiErrorType.NON_RETRYABLE_PARSE, ErrorClassifier.fromException(IllegalArgumentException("json")))
    }

    @Test
    fun `exception message and toString never contain the api key`() {
        val secret = "sk-super-secret-1234567890"
        val error = AiClientException(AiErrorType.NON_RETRYABLE_AUTH, 401, "HTTP 401 for Bearer $secret")
        assertFalse(error.message.orEmpty().contains(secret))
        assertFalse(error.toString().contains(secret))
        assertFalse(error.safeMessage.contains(secret))
        assertNull(error.cause)
    }

    @Test
    fun `retryAfterMs parses numeric header values only`() {
        assertEquals(2_500L, RetryAfter.parseMs("2.5"))
        assertEquals(30_000L, RetryAfter.parseMs("30"))
        assertNull(RetryAfter.parseMs("Wed, 21 Oct 2015 07:28:00 GMT"))
        assertNull(RetryAfter.parseMs(null))
        assertNull(RetryAfter.parseMs(""))
    }
}
