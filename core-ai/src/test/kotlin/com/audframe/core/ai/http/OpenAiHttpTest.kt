package com.audframe.core.ai.http

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class OpenAiHttpTest {

    private lateinit var server: MockWebServer
    private lateinit var http: OpenAiHttp
    private val secret = "sk-provider-secret-do-not-expose-123456"

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
        http = OpenAiHttp(
            client = OkHttpClient(),
            retryPolicy = RetryPolicy(maxAttempts = 1, baseDelayMs = 1L, maxDelayMs = 1L, delayFn = {}),
        )
    }

    @AfterEach
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `extractProviderMessage parses error object message field`() {
        val body = """{"error":{"message":"Model not found for endpoint","type":"invalid_request_error"}}"""
        assertEquals("Model not found for endpoint", http.extractProviderMessage(body))
    }

    @Test
    fun `extractProviderMessage parses string error field`() {
        val body = """{"error":"invalid_api_key_format"}"""
        assertEquals("invalid_api_key_format", http.extractProviderMessage(body))
    }

    @Test
    fun `extractProviderMessage parses top-level message field`() {
        val body = """{"code":20015,"message":"Invalid parameter: response_format"}"""
        assertEquals("Invalid parameter: response_format", http.extractProviderMessage(body))
    }

    @Test
    fun `extractProviderMessage parses top-level detail field`() {
        val body = """{"detail":"Unsupported media type application/octet-stream"}"""
        assertEquals("Unsupported media type application/octet-stream", http.extractProviderMessage(body))
    }

    @Test
    fun `extractProviderMessage respects priority order error_message then error then message then detail`() {
        val allFour = """{"error":{"message":"from-error-message"},"message":"from-message","detail":"from-detail"}"""
        assertEquals("from-error-message", http.extractProviderMessage(allFour))

        val errorStringAndRest = """{"error":"from-error-string","message":"from-message","detail":"from-detail"}"""
        assertEquals("from-error-string", http.extractProviderMessage(errorStringAndRest))

        val messageAndDetail = """{"error":{"code":400},"message":"from-message","detail":"from-detail"}"""
        assertEquals("from-message", http.extractProviderMessage(messageAndDetail))

        val onlyDetail = """{"error":{"message":"   "},"message":"","detail":"from-detail"}"""
        assertEquals("from-detail", http.extractProviderMessage(onlyDetail))
    }

    @Test
    fun `extractProviderMessage sanitizes keys and truncates to 240 chars`() {
        val longMessage = "Bad key $secret and Bearer supersecrettoken12345 " + "x".repeat(300)
        val body = """{"detail":"$longMessage"}"""
        val extracted = http.extractProviderMessage(body)

        assertFalse(extracted.contains(secret))
        assertFalse(extracted.contains("supersecrettoken12345"))
        assertTrue(extracted.contains("[REDACTED]"))
        assertTrue(extracted.length <= 240)
    }

    @Test
    fun `execute surfaces top-level message and detail in AiClientException safeMessage`() = runTest {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"message":"Audio format not supported"}"""))
        val error1 = runCatching {
            http.execute(Request.Builder().url(server.url("/v1/audio/transcriptions")).get().build())
        }.exceptionOrNull() as AiClientException
        assertEquals("HTTP 400: Audio format not supported", error1.safeMessage)

        server.enqueue(MockResponse().setResponseCode(422).setBody("""{"detail":"Field file is required ($secret)"}"""))
        val error2 = runCatching {
            http.execute(Request.Builder().url(server.url("/v1/audio/transcriptions")).get().build())
        }.exceptionOrNull() as AiClientException
        assertTrue(error2.safeMessage.startsWith("HTTP 422: Field file is required"))
        assertFalse(error2.safeMessage.contains(secret))
    }
}
