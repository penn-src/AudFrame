package com.audframe.core.ai.openai

import com.audframe.core.ai.config.AiEndpointConfig
import com.audframe.core.ai.http.AiClientException
import com.audframe.core.ai.http.AiErrorType
import com.audframe.core.ai.http.RetryPolicy
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.TimeUnit

class OpenAiClientsTest {

    private lateinit var server: MockWebServer
    private lateinit var config: AiEndpointConfig
    private lateinit var fastRetry: RetryPolicy

    private val secret = "sk-test-secret-DO-NOT-LEAK-987654321"

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
        config = AiEndpointConfig(
            providerId = "custom", displayName = "Test", baseUrl = server.url("/v1").toString().trimEnd('/'),
            model = "test-model", maxContextTokens = 8_000,
            pricing = com.audframe.core.ai.config.ModelPricing(0.5, 1.5, 0.006),
        )
        fastRetry = RetryPolicy(maxAttempts = 3, baseDelayMs = 1L, maxDelayMs = 2L, delayFn = {})
    }

    @AfterEach
    fun tearDown() {
        server.shutdown()
    }

    private fun client(readTimeoutMs: Long = 5_000L) = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .build()

    // ------------------------------------------------------------------ LLM

    @Test
    fun `llm posts chat completions with bearer auth and parses content and usage`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":"c1","choices":[{"index":0,"message":{"role":"assistant","content":"## 纪要\n- 要点 [00:30]"},"finish_reason":"stop"}],"usage":{"prompt_tokens":120,"completion_tokens":45,"total_tokens":165}}""",
            ),
        )
        val llm = OpenAiLlmClient(config, secret, client(), fastRetry)
        val response = llm.complete("system", "user prompt", jsonMode = true).getOrThrow()
        assertEquals("## 纪要\n- 要点 [00:30]", response.content)
        assertEquals(120L, response.usage.promptTokens)
        assertEquals(45L, response.usage.completionTokens)

        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/v1/chat/completions", recorded.path)
        assertEquals("Bearer $secret", recorded.getHeader("Authorization"))
        val body = recorded.body.readUtf8()
        assertTrue(body.contains("\"model\":\"test-model\""))
        assertTrue(body.contains("\"response_format\":{\"type\":\"json_object\"}"))
        assertTrue(body.contains("\"messages\""))
    }

    @Test
    fun `llm without json mode omits response_format`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":[{"message":{"content":"ok"}}],"usage":{"prompt_tokens":1,"completion_tokens":1}}"""))
        OpenAiLlmClient(config, secret, client(), fastRetry).complete("s", "u", jsonMode = false).getOrThrow()
        assertFalse(server.takeRequest().body.readUtf8().contains("response_format"))
    }

    @Test
    fun `llm retries 429 with Retry-After then succeeds`() = runTest {
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "3").setBody("""{"error":{"message":"rate"}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":[{"message":{"content":"after retry"}}],"usage":{"prompt_tokens":1,"completion_tokens":1}}"""))
        val response = OpenAiLlmClient(config, secret, client(), fastRetry).complete("s", "u").getOrThrow()
        assertEquals("after retry", response.content)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `llm retries 500 and 503 then succeeds`() = runTest {
        server.enqueue(MockResponse().setResponseCode(500).setBody("oops"))
        server.enqueue(MockResponse().setResponseCode(503).setBody("busy"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":[{"message":{"content":"finally"}}],"usage":{"prompt_tokens":1,"completion_tokens":1}}"""))
        val response = OpenAiLlmClient(config, secret, client(), fastRetry).complete("s", "u").getOrThrow()
        assertEquals("finally", response.content)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `llm gives up after exhausting retries on persistent 500`() = runTest {
        repeat(3) { server.enqueue(MockResponse().setResponseCode(500).setBody("oops")) }
        val error = assertThrowsAi {
            OpenAiLlmClient(config, secret, client(), fastRetry).complete("s", "u").getOrThrow()
        }
        assertEquals(AiErrorType.RETRYABLE_SERVER, error.errorType)
        assertEquals(500, error.httpCode)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `llm 401 and 403 fail immediately without retry and never leak the key`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"Incorrect API key provided: $secret"}}"""))
        val error401 = assertThrowsAi {
            OpenAiLlmClient(config, secret, client(), fastRetry).complete("s", "u").getOrThrow()
        }
        assertEquals(AiErrorType.NON_RETRYABLE_AUTH, error401.errorType)
        assertEquals(1, server.requestCount)
        assertFalse(error401.message.orEmpty().contains(secret))
        assertFalse(error401.toString().contains(secret))
        assertFalse(error401.safeMessage.contains(secret))

        server.enqueue(MockResponse().setResponseCode(403).setBody("forbidden"))
        val error403 = assertThrowsAi {
            OpenAiLlmClient(config, secret, client(), fastRetry).complete("s", "u").getOrThrow()
        }
        assertEquals(AiErrorType.NON_RETRYABLE_AUTH, error403.errorType)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `llm 400 bad request fails immediately`() = runTest {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"bad"}}"""))
        val error = assertThrowsAi {
            OpenAiLlmClient(config, secret, client(), fastRetry).complete("s", "u").getOrThrow()
        }
        assertEquals(AiErrorType.NON_RETRYABLE_BAD_REQUEST, error.errorType)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `llm read timeout is retryable network error`() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":[{"message":{"content":"recovered"}}],"usage":{"prompt_tokens":1,"completion_tokens":1}}"""))
        val response = OpenAiLlmClient(config, secret, client(readTimeoutMs = 300L), fastRetry).complete("s", "u").getOrThrow()
        assertEquals("recovered", response.content)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `llm malformed json is non retryable parse error`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("not json at all"))
        val error = assertThrowsAi {
            OpenAiLlmClient(config, secret, client(), fastRetry).complete("s", "u").getOrThrow()
        }
        assertEquals(AiErrorType.NON_RETRYABLE_PARSE, error.errorType)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `llm missing choices is non retryable parse error`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"object":"chat.completion"}"""))
        val error = assertThrowsAi {
            OpenAiLlmClient(config, secret, client(), fastRetry).complete("s", "u").getOrThrow()
        }
        assertEquals(AiErrorType.NON_RETRYABLE_PARSE, error.errorType)
    }

    // ------------------------------------------------------------------ Vision

    @Test
    fun `vision posts base64 data url with json response_format and parses result`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"message":{"content":"{\"summary\":\"板书：极限公式\",\"extractedMarkdown\":\"$$\\\\lim_{x \\\\to 0} f(x)$$\",\"extractedTerms\":[\"极限\",\"洛必达\"],\"errorDiagnosis\":\"漏写负号\"}"}}],"usage":{"prompt_tokens":300,"completion_tokens":80}}""",
            ),
        )
        val image = File.createTempFile("audframe_vision", ".jpg").apply { writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)) }
        try {
            val vision = OpenAiVisionClient(config, secret, client(), fastRetry)
            val response = vision.analyzePhoto(image.absolutePath, "system prompt", contextHint = "连拍第 2/3 张").getOrThrow()
            assertEquals("板书：极限公式", response.result.summary)
            assertEquals(listOf("极限", "洛必达"), response.result.extractedTerms)
            assertEquals("漏写负号", response.result.errorDiagnosis)
            assertTrue(response.result.extractedMarkdown.contains("\\lim"))
            assertEquals(300L, response.usage.promptTokens)

            val recorded = server.takeRequest()
            assertEquals("/v1/chat/completions", recorded.path)
            assertEquals("Bearer $secret", recorded.getHeader("Authorization"))
            val body = recorded.body.readUtf8()
            assertTrue(body.contains("\"response_format\":{\"type\":\"json_object\"}"))
            assertTrue(body.contains("data:image/jpeg;base64,/9j/"))
            assertTrue(body.contains("连拍第 2/3 张"))
            assertTrue(body.contains("\"type\":\"image_url\""))
        } finally {
            image.delete()
        }
    }

    @Test
    fun `vision falls back to plain text when json mode is rejected with 400`() = runTest {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"response_format is not supported"}}"""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"message":{"content":"```json\n{\"summary\":\"纯文本降级\",\"extractedMarkdown\":\"\",\"extractedTerms\":[\"a\"]}\n```"}}],"usage":{"prompt_tokens":10,"completion_tokens":5}}""",
            ),
        )
        val image = File.createTempFile("audframe_vision", ".jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        try {
            val response = OpenAiVisionClient(config, secret, client(), fastRetry).analyzePhoto(image.absolutePath, "s").getOrThrow()
            assertEquals("纯文本降级", response.result.summary)
            assertEquals(2, server.requestCount)
            server.takeRequest()
            val fallback = server.takeRequest()
            assertFalse(fallback.body.readUtf8().contains("response_format"))
        } finally {
            image.delete()
        }
    }

    @Test
    fun `vision accepts markdown fenced json without falling back`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"message":{"content":"```json\n{\"summary\":\"围栏\",\"extractedMarkdown\":\"\"}\n```"}}],"usage":{"prompt_tokens":1,"completion_tokens":1}}""",
            ),
        )
        val image = File.createTempFile("audframe_vision", ".jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        try {
            val response = OpenAiVisionClient(config, secret, client(), fastRetry).analyzePhoto(image.absolutePath, "s").getOrThrow()
            assertEquals("围栏", response.result.summary)
            assertEquals(1, server.requestCount)
        } finally {
            image.delete()
        }
    }

    @Test
    fun `vision 401 is non retryable and key never leaks`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"key $secret"}}"""))
        val image = File.createTempFile("audframe_vision", ".jpg").apply { writeBytes(byteArrayOf(1)) }
        try {
            val error = assertThrowsAi {
                OpenAiVisionClient(config, secret, client(), fastRetry).analyzePhoto(image.absolutePath, "s").getOrThrow()
            }
            assertEquals(AiErrorType.NON_RETRYABLE_AUTH, error.errorType)
            assertFalse(error.safeMessage.contains(secret))
        } finally {
            image.delete()
        }
    }

    @Test
    fun `vision missing image file is non retryable bad request`() = runTest {
        val error = assertThrowsAi {
            OpenAiVisionClient(config, secret, client(), fastRetry).analyzePhoto("C:/definitely/missing/file.jpg", "s").getOrThrow()
        }
        assertEquals(AiErrorType.NON_RETRYABLE_BAD_REQUEST, error.errorType)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `vision system prompt includes json schema and all required fields`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"message":{"content":"{\"summary\":\"黑板推导\",\"extractedMarkdown\":\"x=1\",\"extractedTerms\":[\"微积分\"]}"}}],"usage":{"prompt_tokens":10,"completion_tokens":5}}""",
            ),
        )
        val image = File.createTempFile("audframe_vision", ".jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        try {
            OpenAiVisionClient(config, secret, client(), fastRetry)
                .analyzePhoto(image.absolutePath, "请重点提取黑板上的数学推导")
                .getOrThrow()
            val body = server.takeRequest().body.readUtf8()
            val root = Json.parseToJsonElement(body).jsonObject
            val systemContent = root["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonPrimitive.content
            assertTrue(systemContent.contains("请重点提取黑板上的数学推导"))
            assertTrue(systemContent.contains("json", ignoreCase = true))
            assertTrue(systemContent.contains("summary"))
            assertTrue(systemContent.contains("extractedMarkdown"))
            assertTrue(systemContent.contains("extractedTerms"))
            assertTrue(systemContent.contains("errorDiagnosis"))
        } finally {
            image.delete()
        }
    }

    @Test
    fun `vision falls back without response_format when provider rejects with 422`() = runTest {
        server.enqueue(MockResponse().setResponseCode(422).setBody("""{"error":{"message":"unprocessable response_format"}}"""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"message":{"content":"{\"summary\":\"422降级成功\",\"extractedMarkdown\":\"内容\"}"}}],"usage":{"prompt_tokens":10,"completion_tokens":5}}""",
            ),
        )
        val image = File.createTempFile("audframe_vision", ".jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        try {
            val response = OpenAiVisionClient(config, secret, client(), fastRetry)
                .analyzePhoto(image.absolutePath, "s")
                .getOrThrow()
            assertEquals("422降级成功", response.result.summary)
            assertEquals(2, server.requestCount)
            assertTrue(server.takeRequest().body.readUtf8().contains("response_format"))
            assertFalse(server.takeRequest().body.readUtf8().contains("response_format"))
        } finally {
            image.delete()
        }
    }

    @Test
    fun `vision parses json preceded by chinese preamble fence or thinking tags`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"message":{"content":"好的，以下是图片分析结果：\n```json\n{\"summary\":\"导数与极限\",\"extractedMarkdown\":\"内容包含 {花括号} 与 \\\"引号\\\"\",\"extractedTerms\":[\"导数\"]}\n```\n希望有帮助。"}}]}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"message":{"content":"<think>先观察图片中的公式和文字，准备输出 JSON。</think>\n{\"summary\":\"推理模型结果\",\"extractedMarkdown\":\"## 笔记\",\"extractedTerms\":[\"公式\"]}"}}]}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"message":{"content":"游离思考前缀\n</THINK>\n{\"summary\":\"游离标签结果\",\"extractedMarkdown\":\"正文\"}"}}]}""",
            ),
        )
        val image = File.createTempFile("audframe_vision", ".jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        try {
            val vision = OpenAiVisionClient(config, secret, client(), fastRetry)
            val r1 = vision.analyzePhoto(image.absolutePath, "s").getOrThrow().result
            assertEquals("导数与极限", r1.summary)
            assertEquals("内容包含 {花括号} 与 \"引号\"", r1.extractedMarkdown)
            assertEquals(listOf("导数"), r1.extractedTerms)

            val r2 = vision.analyzePhoto(image.absolutePath, "s").getOrThrow().result
            assertEquals("推理模型结果", r2.summary)
            assertEquals("## 笔记", r2.extractedMarkdown)

            val r3 = vision.analyzePhoto(image.absolutePath, "s").getOrThrow().result
            assertEquals("游离标签结果", r3.summary)
        } finally {
            image.delete()
        }
    }

    @Test
    fun `vision parses multimodal array choices content`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"message":{"content":[{"type":"text","text":"{\"summary\":\"数组分片响应\","},{"type":"text","text":"\"extractedMarkdown\":\"分片内容\",\"extractedTerms\":[\"多模态\"]}"}]}}]}""",
            ),
        )
        val image = File.createTempFile("audframe_vision", ".jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        try {
            val result = OpenAiVisionClient(config, secret, client(), fastRetry)
                .analyzePhoto(image.absolutePath, "s")
                .getOrThrow()
                .result
            assertEquals("数组分片响应", result.summary)
            assertEquals("分片内容", result.extractedMarkdown)
            assertEquals(listOf("多模态"), result.extractedTerms)
        } finally {
            image.delete()
        }
    }

    @Test
    fun `vision maps snake_case fields comma terms string and missing summary`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"message":{"content":"{\"extracted_markdown\":\"# 微积分板书\\n核心结论：极限存在。\",\"extracted_terms\":\"泰勒展开，洛必达法则、拉格朗日;傅里叶\",\"error_diagnosis\":\"   \"}"}}]}""",
            ),
        )
        val image = File.createTempFile("audframe_vision", ".jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        try {
            val result = OpenAiVisionClient(config, secret, client(), fastRetry)
                .analyzePhoto(image.absolutePath, "s")
                .getOrThrow()
                .result
            assertTrue(result.summary.isNotBlank())
            assertTrue(result.summary.contains("微积分板书"))
            assertTrue(result.extractedMarkdown.contains("核心结论"))
            assertEquals(listOf("泰勒展开", "洛必达法则", "拉格朗日", "傅里叶"), result.extractedTerms)
            assertNull(result.errorDiagnosis)
        } finally {
            image.delete()
        }
    }

    @Test
    fun `vision degrades gracefully to markdown text when provider returns non-json prose`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"message":{"content":"<think>用户需要总结黑板</think>\n# 高等数学课堂板书\n- 本节课主要讲解了 **泰勒公式** 与 **麦克劳林展开**。\n- 重点注意 `余项估计` 的收敛条件。"}}]}""",
            ),
        )
        val image = File.createTempFile("audframe_vision", ".jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        try {
            val result = OpenAiVisionClient(config, secret, client(), fastRetry)
                .analyzePhoto(image.absolutePath, "s")
                .getOrThrow()
                .result
            assertEquals("高等数学课堂板书", result.summary)
            assertTrue(result.extractedMarkdown.contains("# 高等数学课堂板书"))
            assertFalse(result.extractedMarkdown.contains("<think>"))
            assertTrue(result.extractedTerms.containsAll(listOf("泰勒公式", "麦克劳林展开")))
            assertNull(result.errorDiagnosis)
        } finally {
            image.delete()
        }
    }

    @Test
    fun `vision rejects empty response and html gateway error page as non retryable parse error`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":[{"message":{"content":"   "}}]}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":[{"message":{"content":"<html><body>502 Bad Gateway</body></html>"}}]}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":[{"message":{"content":"<think>thinking</think>\n<!DOCTYPE html><html><body>Error</body></html>"}}]}"""))
        val image = File.createTempFile("audframe_vision", ".jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        try {
            val vision = OpenAiVisionClient(config, secret, client(), fastRetry)
            repeat(3) {
                val err = assertThrowsAi { vision.analyzePhoto(image.absolutePath, "s").getOrThrow() }
                assertEquals(AiErrorType.NON_RETRYABLE_PARSE, err.errorType)
            }
        } finally {
            image.delete()
        }
    }

    // ------------------------------------------------------------------ ASR

    @Test
    fun `asr uploads multipart to audio transcriptions with verbose json when supported`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"task":"transcribe","language":"zh","duration":17.2,"text":"我们来看刚才拍下的这道题。嗯，我看到这里应该保留负 x。","segments":[{"id":0,"seek":0,"start":0.0,"end":8.5,"text":"我们来看刚才拍下的这道题。","tokens":[1,2],"temperature":0.0,"avg_logprob":-0.1,"no_speech_prob":0.02},{"id":1,"seek":215,"start":8.5,"end":17.2,"text":"嗯，我看到这里应该保留负 x。","tokens":[3],"temperature":0.0,"avg_logprob":-0.1,"no_speech_prob":0.03}]}""",
            ),
        )
        val asr = OpenAiAsrClient(config.copy(supportsVerboseTimestamps = true), secret, client(), fastRetry)
        val audio = File.createTempFile("audframe_asr", ".m4a").apply { writeBytes(ByteArray(64) { it.toByte() }) }
        try {
            val response = asr.transcribe(audio.absolutePath, prompt = "关键词: 泰勒展开\n前文: 上一句", languageHint = "zh").getOrThrow()
            assertTrue(response.hasWordOrSegmentTimestamps)
            assertEquals(2, response.segments.size)
            assertEquals(0L, response.segments[0].startLocalMs)
            assertEquals(8_500L, response.segments[0].endLocalMs)
            assertEquals(17_200L, response.segments[1].endLocalMs)
            assertEquals("我们来看刚才拍下的这道题。", response.segments[0].text)
            assertEquals(17.2, response.audioSeconds, 0.001)

            val recorded = server.takeRequest()
            assertEquals("POST", recorded.method)
            assertEquals("/v1/audio/transcriptions", recorded.path)
            assertEquals("Bearer $secret", recorded.getHeader("Authorization"))
            assertTrue(recorded.getHeader("Content-Type").orEmpty().startsWith("multipart/form-data"))
            val body = recorded.body.readUtf8()
            assertTrue(body.contains("name=\"model\""))
            assertTrue(body.contains("test-model"))
            assertTrue(body.contains("name=\"response_format\""))
            assertTrue(body.contains("verbose_json"))
            assertTrue(body.contains("name=\"timestamp_granularities[]\""))
            assertTrue(body.contains("name=\"prompt\""))
            assertTrue(body.contains("关键词: 泰勒展开"))
            assertTrue(body.contains("name=\"language\""))
            assertTrue(body.contains("zh"))
        } finally {
            audio.delete()
        }
    }

    @Test
    fun `asr does not request verbose json when endpoint does not support it`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"text":"只有整段文本"}"""))
        val asr = OpenAiAsrClient(config.copy(supportsVerboseTimestamps = false), secret, client(), fastRetry)
        val audio = File.createTempFile("audframe_asr", ".m4a").apply { writeBytes(ByteArray(32)) }
        try {
            val response = asr.transcribe(audio.absolutePath, prompt = "").getOrThrow()
            assertFalse(response.hasWordOrSegmentTimestamps)
            assertEquals(1, response.segments.size)
            val body = server.takeRequest().body.readUtf8()
            assertFalse(body.contains("verbose_json"))
        } finally {
            audio.delete()
        }
    }

    @Test
    fun `asr falls back to single segment when server rejects verbose json with 400`() = runTest {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"response_format verbose_json not supported"}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"text":"降级后的整段文本"}"""))
        val asr = OpenAiAsrClient(config.copy(supportsVerboseTimestamps = true), secret, client(), fastRetry)
        val audio = File.createTempFile("audframe_asr", ".m4a").apply { writeBytes(ByteArray(32)) }
        try {
            val response = asr.transcribe(audio.absolutePath, prompt = "").getOrThrow()
            assertFalse(response.hasWordOrSegmentTimestamps)
            assertEquals("降级后的整段文本", response.segments.single().text)
            assertEquals(2, server.requestCount)
            server.takeRequest()
            assertFalse(server.takeRequest().body.readUtf8().contains("verbose_json"))
        } finally {
            audio.delete()
        }
    }

    @Test
    fun `asr falls back when server rejects verbose json with 422`() = runTest {
        server.enqueue(MockResponse().setResponseCode(422).setBody("""{"error":"unprocessable"}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"text":"422 降级"}"""))
        val asr = OpenAiAsrClient(config.copy(supportsVerboseTimestamps = true), secret, client(), fastRetry)
        val audio = File.createTempFile("audframe_asr", ".m4a").apply { writeBytes(ByteArray(16)) }
        try {
            val response = asr.transcribe(audio.absolutePath, prompt = "").getOrThrow()
            assertEquals("422 降级", response.segments.single().text)
            assertEquals(2, server.requestCount)
        } finally {
            audio.delete()
        }
    }

    @Test
    fun `asr degrades to single segment when response has no segments array`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"text":"没有 segments 字段"}"""))
        val asr = OpenAiAsrClient(config.copy(supportsVerboseTimestamps = true), secret, client(), fastRetry)
        val audio = File.createTempFile("audframe_asr", ".m4a").apply { writeBytes(ByteArray(16)) }
        try {
            val response = asr.transcribe(audio.absolutePath, prompt = "").getOrThrow()
            assertFalse(response.hasWordOrSegmentTimestamps)
            assertEquals(1, response.segments.size)
            assertEquals(0L, response.segments[0].startLocalMs)
            assertEquals(1, server.requestCount)
        } finally {
            audio.delete()
        }
    }

    @Test
    fun `asr degrades when server returns plain text body`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("纯文本转写结果，不是 JSON"))
        val asr = OpenAiAsrClient(config.copy(supportsVerboseTimestamps = true), secret, client(), fastRetry)
        val audio = File.createTempFile("audframe_asr", ".m4a").apply { writeBytes(ByteArray(16)) }
        try {
            val response = asr.transcribe(audio.absolutePath, prompt = "").getOrThrow()
            assertFalse(response.hasWordOrSegmentTimestamps)
            assertEquals("纯文本转写结果，不是 JSON", response.segments.single().text)
        } finally {
            audio.delete()
        }
    }

    @Test
    fun `asr output is cleaned by the whisper hallucination filter`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"text":"正文 字幕由 Amara.org 社区提供","segments":[{"id":0,"start":0.0,"end":4.0,"text":"正文"},{"id":1,"start":4.0,"end":5.0,"text":"字幕由 Amara.org 社区提供"}]}""",
            ),
        )
        val asr = OpenAiAsrClient(config.copy(supportsVerboseTimestamps = true), secret, client(), fastRetry)
        val audio = File.createTempFile("audframe_asr", ".m4a").apply { writeBytes(ByteArray(16)) }
        try {
            val response = asr.transcribe(audio.absolutePath, prompt = "").getOrThrow()
            assertEquals(listOf("正文"), response.segments.map { it.text })
        } finally {
            audio.delete()
        }
    }

    @Test
    fun `asr retries timeouts then succeeds`() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"text":"重试成功"}"""))
        val asr = OpenAiAsrClient(config.copy(supportsVerboseTimestamps = false), secret, client(readTimeoutMs = 300L), fastRetry)
        val audio = File.createTempFile("audframe_asr", ".m4a").apply { writeBytes(ByteArray(16)) }
        try {
            val response = asr.transcribe(audio.absolutePath, prompt = "").getOrThrow()
            assertEquals("重试成功", response.segments.single().text)
            assertEquals(2, server.requestCount)
        } finally {
            audio.delete()
        }
    }

    @Test
    fun `asr 401 fails fast without retry and never leaks the key`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"Incorrect API key: $secret"}}"""))
        val asr = OpenAiAsrClient(config.copy(supportsVerboseTimestamps = false), secret, client(), fastRetry)
        val audio = File.createTempFile("audframe_asr", ".m4a").apply { writeBytes(ByteArray(16)) }
        try {
            val error = assertThrowsAi { asr.transcribe(audio.absolutePath, prompt = "").getOrThrow() }
            assertEquals(AiErrorType.NON_RETRYABLE_AUTH, error.errorType)
            assertEquals(1, server.requestCount)
            assertFalse(error.message.orEmpty().contains(secret))
            assertFalse(error.toString().contains(secret))
            assertFalse(error.safeMessage.contains(secret))
        } finally {
            audio.delete()
        }
    }

    @Test
    fun `asr missing audio file is non retryable bad request`() = runTest {
        val asr = OpenAiAsrClient(config, secret, client(), fastRetry)
        val error = assertThrowsAi { asr.transcribe("C:/definitely/missing/audio.m4a", prompt = "").getOrThrow() }
        assertEquals(AiErrorType.NON_RETRYABLE_BAD_REQUEST, error.errorType)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `clients never include the api key in toString`() {
        val llm = OpenAiLlmClient(config, secret, client(), fastRetry)
        val vision = OpenAiVisionClient(config, secret, client(), fastRetry)
        val asr = OpenAiAsrClient(config, secret, client(), fastRetry)
        assertFalse(llm.toString().contains(secret))
        assertFalse(vision.toString().contains(secret))
        assertFalse(asr.toString().contains(secret))
    }

    @Test
    fun `default http client uses generous timeouts for llm vision and asr`() {
        val llm = OpenAiLlmClient(config, secret)
        val vision = OpenAiVisionClient(config, secret)
        val asr = OpenAiAsrClient(config, secret)

        listOf(llm, vision, asr).forEach { client ->
            val okHttp = client.http.client
            assertTrue(okHttp.connectTimeoutMillis >= 20_000, "${client.javaClass.simpleName} connectTimeoutMillis=${okHttp.connectTimeoutMillis}")
            assertTrue(okHttp.writeTimeoutMillis >= 60_000, "${client.javaClass.simpleName} writeTimeoutMillis=${okHttp.writeTimeoutMillis}")
            assertTrue(okHttp.readTimeoutMillis >= 120_000, "${client.javaClass.simpleName} readTimeoutMillis=${okHttp.readTimeoutMillis}")
            assertTrue(okHttp.callTimeoutMillis >= 180_000, "${client.javaClass.simpleName} callTimeoutMillis=${okHttp.callTimeoutMillis}")
        }
    }

    /** JUnit 5 `assertThrows` cannot wrap a suspend call; this captures the typed exception instead. */
    private suspend fun assertThrowsAi(block: suspend () -> Unit): AiClientException {
        val thrown = try {
            block()
            null
        } catch (e: AiClientException) {
            e
        }
        assertTrue(thrown != null, "expected AiClientException but nothing was thrown")
        return thrown!!
    }
}
