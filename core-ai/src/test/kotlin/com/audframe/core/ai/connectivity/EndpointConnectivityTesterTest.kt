package com.audframe.core.ai.connectivity

import com.audframe.core.ai.config.AiEndpointConfig
import com.audframe.core.ai.config.AiMode
import com.audframe.core.ai.config.EndpointRole
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.Interceptor
import java.io.IOException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit

class EndpointConnectivityTesterTest {
    private val server = MockWebServer()
    private val tester = EndpointConnectivityTester()
    private val secret = "sk-test-never-leak-this-value"

    @AfterEach fun tearDown() = server.shutdown()

    @Test fun `offline fixture returns without validation or network`() = runTest {
        val result = tester.test(AiMode.OFFLINE_FIXTURE, EndpointRole.LLM, config(""), secret)
        assertEquals(ConnectivityTestResult.OfflineFixtureReady, result)
        assertEquals(0, server.requestCount)
    }

    @Test fun `local validation catches empty fields`() = runTest {
        assertFailure(ConnectivityFailureReason.EMPTY_BASE_URL, config(""))
        assertFailure(ConnectivityFailureReason.INVALID_BASE_URL, config("not a url"))
        assertFailure(ConnectivityFailureReason.INVALID_BASE_URL, result = config("http://[invalid").let {
            tester.test(AiMode.LIVE_BYOK, EndpointRole.LLM, it, secret)
        })
        assertEquals(ConnectivityFailureReason.EMPTY_API_KEY, failureFor(config("/v1"), apiKey = " ").reason)
        assertEquals(ConnectivityFailureReason.EMPTY_MODEL, failureFor(config("/v1").copy(model = " ")).reason)
        assertEquals(0, server.requestCount)
    }

    @Test fun `custom api v3 base path is tested without local rejection`() = runTest {
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"test-model"}]}"""))

        val result = tester.test(AiMode.LIVE_BYOK, EndpointRole.LLM, config("/api/v3"), secret)

        assertInstanceOf(ConnectivityTestResult.Success::class.java, result)
        assertEquals("/api/v3/models", server.takeRequest(1, TimeUnit.SECONDS)!!.path)
    }

    @Test fun `missing v1 is suggested after a 404 from a custom base path`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))

        val result = tester.test(AiMode.LIVE_BYOK, EndpointRole.LLM, config("/api"), secret)

        assertFailure(ConnectivityFailureReason.BASE_URL_MISSING_V1, httpCode = 404, result = result)
        assertEquals("/api/models", server.takeRequest(1, TimeUnit.SECONDS)!!.path)
    }

    @Test fun `successful standard model list verifies exact model id`() = runTest {
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"other"},{"id":"Test-Model"}]}"""))
        val result = tester.test(AiMode.LIVE_BYOK, EndpointRole.LLM, config("/v1"), secret)
        val success = assertInstanceOf(ConnectivityTestResult.Success::class.java, result)
        assertTrue(success.modelVerified)
        assertEquals(2, success.reportedModelCount)
        val request = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/v1/models", request.path)
        assertEquals("Bearer $secret", request.getHeader("Authorization"))
    }

    @Test fun `successful list without selected model is a distinct failure`() = runTest {
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"other"}]}"""))
        val result = tester.test(AiMode.LIVE_BYOK, EndpointRole.LLM, config("/v1"), secret)
        assertFailure(ConnectivityFailureReason.MODEL_NOT_FOUND, httpCode = 200, result = result)
        assertSanitized(result)
    }

    @Test fun `non standard success response still proves connectivity`() = runTest {
        server.enqueue(MockResponse().setBody("""{"status":"ok"}"""))
        val result = tester.test(AiMode.LIVE_BYOK, EndpointRole.LLM, config("/v1"), secret)
        val success = assertInstanceOf(ConnectivityTestResult.Success::class.java, result)
        assertFalse(success.modelVerified)
        assertEquals(0, success.reportedModelCount)
    }

    @Test fun `trailing slash and invalid api key are handled without leaking`() = runTest {
        server.enqueue(MockResponse().setBody("""{"status":"ok"}"""))
        val malformedKey = "key\nwith-newline"
        val result = tester.test(AiMode.LIVE_BYOK, EndpointRole.LLM, config("/v1/"), malformedKey)
        assertFailure(ConnectivityFailureReason.EMPTY_API_KEY, result = result)
        assertEquals(0, server.requestCount)
        assertFalse(result.toString().contains("with-newline"))

        val slashResult = tester.test(AiMode.LIVE_BYOK, EndpointRole.LLM, config("/v1/"), secret)
        assertInstanceOf(ConnectivityTestResult.Success::class.java, slashResult)
        assertEquals("/v1/models", server.takeRequest(1, TimeUnit.SECONDS)!!.path)
    }

    @Test fun `transport exception messages are not propagated`() = runTest {
        val rejectingClient = okhttp3.OkHttpClient.Builder().addInterceptor(Interceptor {
            throw IOException("transport rejected $secret")
        }).build()
        val result = EndpointConnectivityTester(client = rejectingClient)
            .test(AiMode.LIVE_BYOK, EndpointRole.LLM, config("/v1"), secret)
        assertFailure(ConnectivityFailureReason.NETWORK_UNREACHABLE, result = result)
        assertSanitized(result)
    }

    @Test fun `http errors have actionable reasons and never leak key`() = runTest {
        val cases = listOf(
            401 to ConnectivityFailureReason.UNAUTHORIZED,
            403 to ConnectivityFailureReason.FORBIDDEN,
            404 to ConnectivityFailureReason.ENDPOINT_NOT_FOUND,
            429 to ConnectivityFailureReason.RATE_LIMITED,
            500 to ConnectivityFailureReason.SERVER_ERROR,
        )
        for ((code, reason) in cases) {
            server.enqueue(MockResponse().setResponseCode(code).setBody("server rejected $secret"))
            val result = tester.test(AiMode.LIVE_BYOK, EndpointRole.LLM, config("/v1"), secret)
            assertFailure(reason, httpCode = code, result = result)
            assertSanitized(result)
        }
    }

    @Test fun `endpoint not found is retained when v1 is already present`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))
        val result = tester.test(AiMode.LIVE_BYOK, EndpointRole.LLM, config("/openai/v1"), secret)
        assertFailure(ConnectivityFailureReason.ENDPOINT_NOT_FOUND, httpCode = 404, result = result)
    }

    @Test fun `method not allowed uses the same endpoint path diagnosis`() = runTest {
        server.enqueue(MockResponse().setResponseCode(405))
        server.enqueue(MockResponse().setResponseCode(405))

        val custom = tester.test(AiMode.LIVE_BYOK, EndpointRole.LLM, config("/openai"), secret)
        val v1 = tester.test(AiMode.LIVE_BYOK, EndpointRole.LLM, config("/v1"), secret)

        assertFailure(ConnectivityFailureReason.BASE_URL_MISSING_V1, httpCode = 405, result = custom)
        assertFailure(ConnectivityFailureReason.ENDPOINT_NOT_FOUND, httpCode = 405, result = v1)
    }

    @Test fun `timeout is explicit and sanitized`() = runTest {
        val shortTester = EndpointConnectivityTester(timeoutMillis = 50)
        server.enqueue(MockResponse().setHeadersDelay(2, TimeUnit.SECONDS))
        val result = shortTester.test(AiMode.LIVE_BYOK, EndpointRole.LLM, config("/v1"), secret)
        assertFailure(ConnectivityFailureReason.TIMEOUT, result = result)
        assertSanitized(result)
    }

    @Test fun `fetchAvailableModels parses standard data array with deduplication and sorting`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "object": "list",
                  "data": [
                    {"id": "gpt-5-mini", "owned_by": "openai"},
                    {"id": "claude-sonnet", "owned_by": "anthropic"},
                    {"id": "GPT-5-MINI"},
                    {"id": "  "},
                    {"id": "deepseek-reasoner", "owned_by": "deepseek"}
                  ]
                }
                """.trimIndent(),
            ),
        )

        val result = tester.fetchAvailableModels(server.url("/v1/").toString(), secret)

        val success = assertInstanceOf(ModelListFetchResult.Success::class.java, result)
        assertEquals(
            listOf(
                RemoteModelInfo("claude-sonnet", "anthropic"),
                RemoteModelInfo("deepseek-reasoner", "deepseek"),
                RemoteModelInfo("gpt-5-mini", "openai"),
            ),
            success.models,
        )
        val request = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("GET", request.method)
        assertEquals("/v1/models", request.path)
        assertEquals("Bearer $secret", request.getHeader("Authorization"))
    }

    @Test fun `fetchAvailableModels supports models object array and string array formats`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"models":[{"id":"z-model","owned_by":"org-z"},{"id":"a-model"},{"id":"A-MODEL","owned_by":"org-a"}]}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"models":["beta-model","alpha-model","BETA-MODEL",""]}""",
            ),
        )

        val objResult = assertInstanceOf(
            ModelListFetchResult.Success::class.java,
            tester.fetchAvailableModels(server.url("/v1").toString(), secret),
        )
        assertEquals(
            listOf(
                RemoteModelInfo("A-MODEL", "org-a"),
                RemoteModelInfo("z-model", "org-z"),
            ),
            objResult.models,
        )

        val strResult = assertInstanceOf(
            ModelListFetchResult.Success::class.java,
            tester.fetchAvailableModels(server.url("/v1").toString(), secret),
        )
        assertEquals(
            listOf(
                RemoteModelInfo("alpha-model", null),
                RemoteModelInfo("beta-model", null),
            ),
            strResult.models,
        )
    }

    @Test fun `fetchAvailableModels rejects empty url invalid url and empty or newline key locally`() = runTest {
        assertFetchFailure(ConnectivityFailureReason.EMPTY_BASE_URL, null, tester.fetchAvailableModels("  ", secret))
        assertFetchFailure(ConnectivityFailureReason.INVALID_BASE_URL, null, tester.fetchAvailableModels("ftp://example.com/v1", secret))
        assertFetchFailure(ConnectivityFailureReason.EMPTY_API_KEY, null, tester.fetchAvailableModels(server.url("/v1").toString(), "  "))
        val newlineKeyResult = tester.fetchAvailableModels(server.url("/v1").toString(), "sk-bad\n$secret")
        assertFetchFailure(ConnectivityFailureReason.EMPTY_API_KEY, null, newlineKeyResult)
        assertFalse(newlineKeyResult.toString().contains(secret))
        assertEquals(0, server.requestCount)
    }

    @Test fun `fetchAvailableModels classifies 401 404 missing v1 and transport errors without leaking key`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("bad key $secret"))
        val unauthorized = tester.fetchAvailableModels(server.url("/v1").toString(), secret)
        assertFetchFailure(ConnectivityFailureReason.UNAUTHORIZED, 401, unauthorized)
        assertFetchSanitized(unauthorized)

        server.enqueue(MockResponse().setResponseCode(404).setBody("not found $secret"))
        val missingV1 = tester.fetchAvailableModels(server.url("/api").toString(), secret)
        assertFetchFailure(ConnectivityFailureReason.BASE_URL_MISSING_V1, 404, missingV1)
        assertFetchSanitized(missingV1)

        server.enqueue(MockResponse().setResponseCode(404).setBody("not found"))
        val hasV1 = tester.fetchAvailableModels(server.url("/v1").toString(), secret)
        assertFetchFailure(ConnectivityFailureReason.ENDPOINT_NOT_FOUND, 404, hasV1)

        server.enqueue(MockResponse().setResponseCode(429))
        assertFetchFailure(ConnectivityFailureReason.RATE_LIMITED, 429, tester.fetchAvailableModels(server.url("/v1").toString(), secret))

        server.enqueue(MockResponse().setResponseCode(503))
        assertFetchFailure(ConnectivityFailureReason.SERVER_ERROR, 503, tester.fetchAvailableModels(server.url("/v1").toString(), secret))

        val failingClient = okhttp3.OkHttpClient.Builder().addInterceptor(Interceptor {
            throw IOException("network fail $secret")
        }).build()
        val netFail = EndpointConnectivityTester(client = failingClient)
            .fetchAvailableModels(server.url("/v1").toString(), secret)
        assertFetchFailure(ConnectivityFailureReason.NETWORK_UNREACHABLE, null, netFail)
        assertFetchSanitized(netFail)
    }

    private fun config(path: String) = AiEndpointConfig(
        "test",
        "Test",
        if (path.isEmpty() || path == "not a url" || path.startsWith("http")) path else server.url(path).toString(),
        "test-model",
    )
    private suspend fun failureFor(config: AiEndpointConfig, apiKey: String = secret) =
        tester.test(AiMode.LIVE_BYOK, EndpointRole.LLM, config, apiKey) as ConnectivityTestResult.Failure
    private suspend fun assertFailure(reason: ConnectivityFailureReason, config: AiEndpointConfig) {
        assertEquals(reason, failureFor(config).reason)
    }
    private fun assertFailure(reason: ConnectivityFailureReason, httpCode: Int? = null, result: ConnectivityTestResult) {
        val failure = assertInstanceOf(ConnectivityTestResult.Failure::class.java, result)
        assertEquals(reason, failure.reason)
        assertEquals(httpCode, failure.httpCode)
    }
    private fun assertSanitized(result: ConnectivityTestResult) {
        assertFalse(result.toString().contains(secret))
        val detail = (result as ConnectivityTestResult.Failure).detail.orEmpty()
        assertFalse(detail.contains(secret))
    }
    private fun assertFetchFailure(reason: ConnectivityFailureReason, httpCode: Int? = null, result: ModelListFetchResult) {
        val failure = assertInstanceOf(ModelListFetchResult.Failure::class.java, result)
        assertEquals(reason, failure.reason)
        assertEquals(httpCode, failure.httpCode)
    }
    private fun assertFetchSanitized(result: ModelListFetchResult) {
        assertFalse(result.toString().contains(secret))
        val detail = (result as ModelListFetchResult.Failure).detail.orEmpty()
        assertFalse(detail.contains(secret))
    }
}
