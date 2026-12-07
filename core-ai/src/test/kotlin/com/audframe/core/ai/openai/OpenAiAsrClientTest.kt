package com.audframe.core.ai.openai

import com.audframe.core.ai.config.AiEndpointConfig
import com.audframe.core.ai.config.ModelPricing
import com.audframe.core.ai.http.AiClientException
import com.audframe.core.ai.http.AiErrorType
import com.audframe.core.ai.http.RetryPolicy
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.util.Base64
import java.util.concurrent.TimeUnit

class OpenAiAsrClientTest {

    private lateinit var server: MockWebServer
    private lateinit var baseConfig: AiEndpointConfig
    private lateinit var fastRetry: RetryPolicy

    private val secret = "sk-asr-test-secret-DO-NOT-LEAK-654321"

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
        baseConfig = AiEndpointConfig(
            providerId = "custom",
            displayName = "TestASR",
            baseUrl = server.url("/v1").toString().trimEnd('/'),
            model = "whisper-1",
            maxContextTokens = 8_000,
            supportsVerboseTimestamps = true,
            pricing = ModelPricing(audioUsdPerMinute = 0.006),
        )
        fastRetry = RetryPolicy(maxAttempts = 1, baseDelayMs = 1L, maxDelayMs = 1L, delayFn = {})
    }

    @AfterEach
    fun tearDown() {
        server.shutdown()
    }

    private fun httpClient() = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .build()

    @Test
    fun `uploads real audio mime types and filenames instead of application octet-stream`() = runTest {
        val cases = listOf(
            ".m4a" to ("audio/mp4" to "audio.m4a"),
            ".aac" to ("audio/aac" to "audio.aac"),
            ".mp3" to ("audio/mpeg" to "audio.mp3"),
            ".wav" to ("audio/wav" to "audio.wav"),
            ".ogg" to ("audio/ogg" to "audio.ogg"),
            ".flac" to ("audio/flac" to "audio.flac"),
            ".unknown" to ("audio/mp4" to "audio.m4a"),
        )
        val asr = OpenAiAsrClient(baseConfig.copy(supportsVerboseTimestamps = false), secret, httpClient(), fastRetry)

        for ((ext, expected) in cases) {
            val (expectedMime, expectedFileName) = expected
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"text":"ok $ext"}"""))
            val audio = File.createTempFile("audframe_mime_", ext).apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            try {
                val result = asr.transcribe(audio.absolutePath, prompt = "").getOrThrow()
                assertEquals("ok $ext", result.segments.single().text)

                val recorded = server.takeRequest()
                val body = recorded.body.readUtf8()
                assertTrue(body.contains("filename=\"$expectedFileName\""), "Expected filename $expectedFileName for $ext")
                assertTrue(body.contains("Content-Type: $expectedMime"), "Expected MIME $expectedMime for $ext, body=$body")
                assertFalse(body.contains("application/octet-stream"), "Must not use application/octet-stream for $ext")
            } finally {
                audio.delete()
            }
        }
    }

    @Test
    fun `transcriptions degrades across 3 tiers verbose to no-verbose to minimal file+model`() = runTest {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"message":"verbose_json unsupported"}"""))
        server.enqueue(MockResponse().setResponseCode(422).setBody("""{"detail":"prompt and language unsupported"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"text":"硅基流动 SenseVoice 最小字段成功"}"""))

        val asr = OpenAiAsrClient(
            baseConfig.copy(model = "FunAudioLLM/SenseVoiceSmall", supportsVerboseTimestamps = true),
            secret,
            httpClient(),
            fastRetry,
        )
        val audio = File.createTempFile("audframe_tier3_", ".m4a").apply { writeBytes(byteArrayOf(9, 8, 7, 6)) }
        try {
            val response = asr.transcribe(audio.absolutePath, prompt = "关键词: 泰勒展开", languageHint = "zh").getOrThrow()
            assertFalse(response.hasWordOrSegmentTimestamps)
            assertEquals("硅基流动 SenseVoice 最小字段成功", response.segments.single().text)
            assertEquals(3, server.requestCount)

            val tier1 = server.takeRequest()
            assertEquals("/v1/audio/transcriptions", tier1.path)
            val body1 = tier1.body.readUtf8()
            assertTrue(body1.contains("verbose_json"))
            assertTrue(body1.contains("timestamp_granularities[]"))
            assertTrue(body1.contains("name=\"prompt\""))
            assertTrue(body1.contains("name=\"language\""))

            val tier2 = server.takeRequest()
            assertEquals("/v1/audio/transcriptions", tier2.path)
            val body2 = tier2.body.readUtf8()
            assertFalse(body2.contains("verbose_json"))
            assertFalse(body2.contains("timestamp_granularities[]"))
            assertTrue(body2.contains("name=\"prompt\""))
            assertTrue(body2.contains("name=\"language\""))

            val tier3 = server.takeRequest()
            assertEquals("/v1/audio/transcriptions", tier3.path)
            val body3 = tier3.body.readUtf8()
            assertFalse(body3.contains("verbose_json"))
            assertFalse(body3.contains("name=\"prompt\""))
            assertFalse(body3.contains("name=\"language\""))
            assertTrue(body3.contains("name=\"file\""))
            assertTrue(body3.contains("name=\"model\""))
            assertTrue(body3.contains("FunAudioLLM/SenseVoiceSmall"))
        } finally {
            audio.delete()
        }
    }

    @Test
    fun `falls back to chat completions input_audio when transcriptions returns 404`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":"Not Found"}"""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"message":{"content":"这是通过多模态接口转写的内容。 字幕由 Amara.org 社区提供"}}]}""",
            ),
        )

        val audioBytes = byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55)
        val expectedBase64 = Base64.getEncoder().encodeToString(audioBytes)
        val asr = OpenAiAsrClient(
            baseConfig.copy(model = "custom-multimodal-v1", supportsVerboseTimestamps = true),
            secret,
            httpClient(),
            fastRetry,
        )
        val audio = File.createTempFile("audframe_404_", ".mp3").apply { writeBytes(audioBytes) }
        try {
            val response = asr.transcribe(audio.absolutePath, prompt = "关键词: 拉格朗日中值定理", languageHint = "zh").getOrThrow()
            assertFalse(response.hasWordOrSegmentTimestamps)
            assertEquals("这是通过多模态接口转写的内容。", response.segments.single().text)
            assertEquals(2, server.requestCount)

            val firstReq = server.takeRequest()
            assertEquals("/v1/audio/transcriptions", firstReq.path)

            val fallbackReq = server.takeRequest()
            assertEquals("/v1/chat/completions", fallbackReq.path)
            val body = fallbackReq.body.readUtf8()
            assertTrue(body.contains("\"model\":\"custom-multimodal-v1\""))
            assertTrue(body.contains("\"type\":\"input_audio\""))
            assertTrue(body.contains("\"data\":\"$expectedBase64\""))
            assertTrue(body.contains("\"format\":\"mp3\""))
            assertTrue(body.contains("拉格朗日中值定理"))
        } finally {
            audio.delete()
        }
    }

    @Test
    fun `falls back to chat completions input_audio when all transcription tiers return 400`() = runTest {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"model not supported on transcriptions"}}"""))
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"model not supported on transcriptions"}}"""))
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"model not supported on transcriptions"}}"""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"message":{"content":"400 降级后多模态转写成功"}}]}""",
            ),
        )

        val asr = OpenAiAsrClient(
            baseConfig.copy(model = "some-chat-model", supportsVerboseTimestamps = true),
            secret,
            httpClient(),
            fastRetry,
        )
        val audio = File.createTempFile("audframe_400_fallback_", ".m4a").apply { writeBytes(byteArrayOf(5, 6, 7)) }
        try {
            val response = asr.transcribe(audio.absolutePath, prompt = "").getOrThrow()
            assertFalse(response.hasWordOrSegmentTimestamps)
            assertEquals("400 降级后多模态转写成功", response.segments.single().text)
            assertEquals(4, server.requestCount)

            assertEquals("/v1/audio/transcriptions", server.takeRequest().path)
            assertEquals("/v1/audio/transcriptions", server.takeRequest().path)
            assertEquals("/v1/audio/transcriptions", server.takeRequest().path)
            val chatReq = server.takeRequest()
            assertEquals("/v1/chat/completions", chatReq.path)
            assertTrue(chatReq.body.readUtf8().contains("\"format\":\"m4a\""))
        } finally {
            audio.delete()
        }
    }

    @Test
    fun `native multimodal audio models route directly to chat completions input_audio`() = runTest {
        val nativeModels = listOf("gemini-2.5-flash", "google/gemini-2.5-pro", "gpt-4o-audio-preview", "qwen2.5-omni-7b")
        for (modelName in nativeModels) {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"choices":[{"message":{"content":"直连 $modelName 转写结果"}}]}""",
                ),
            )
            val asr = OpenAiAsrClient(baseConfig.copy(model = modelName), secret, httpClient(), fastRetry)
            val audio = File.createTempFile("audframe_native_", ".wav").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            try {
                val response = asr.transcribe(audio.absolutePath, prompt = "微积分").getOrThrow()
                assertFalse(response.hasWordOrSegmentTimestamps)
                assertEquals("直连 $modelName 转写结果", response.segments.single().text)
                val req = server.takeRequest()
                assertEquals("/v1/chat/completions", req.path, "Model $modelName should route directly to /chat/completions")
                val body = req.body.readUtf8()
                assertTrue(body.contains("\"type\":\"input_audio\""))
                assertTrue(body.contains("\"format\":\"wav\""))
            } finally {
                audio.delete()
            }
        }
    }

    @Test
    fun `returns actionable non-retryable error when both transcriptions and input_audio fail`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"message":"audio endpoint not found"}}"""))
        server.enqueue(
            MockResponse().setResponseCode(400).setBody(
                """{"error":{"message":"input_audio is not supported by deepseek-chat ($secret)"}}""",
            ),
        )

        val asr = OpenAiAsrClient(
            baseConfig.copy(model = "deepseek-chat", supportsVerboseTimestamps = false),
            secret,
            httpClient(),
            fastRetry,
        )
        val audio = File.createTempFile("audframe_unsupported_", ".m4a").apply { writeBytes(byteArrayOf(1, 2)) }
        try {
            val error = runCatching { asr.transcribe(audio.absolutePath, prompt = "").getOrThrow() }
                .exceptionOrNull() as AiClientException
            assertEquals(AiErrorType.NON_RETRYABLE_BAD_REQUEST, error.errorType)
            assertEquals(400, error.httpCode)
            assertTrue(error.safeMessage.contains("input_audio is not supported by deepseek-chat"))
            assertTrue(error.safeMessage.contains("当前模型不支持语音转文字（ASR）"))
            assertTrue(error.safeMessage.contains("分端独立"))
            assertTrue(error.safeMessage.contains("Whisper"))
            assertFalse(error.safeMessage.contains(secret))
            assertFalse(error.toString().contains(secret))
        } finally {
            audio.delete()
        }
    }

    @Test
    fun `input_audio empty transcription response returns empty segments without failing`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"choices":[{"message":{"content":"   "}}]}"""),
        )
        val asr = OpenAiAsrClient(baseConfig.copy(model = "gemini-2.5-flash"), secret, httpClient(), fastRetry)
        val audio = File.createTempFile("audframe_silent_", ".m4a").apply { writeBytes(byteArrayOf(0, 0, 0)) }
        try {
            val response = asr.transcribe(audio.absolutePath, prompt = "").getOrThrow()
            assertFalse(response.hasWordOrSegmentTimestamps)
            assertTrue(response.segments.isEmpty())
        } finally {
            audio.delete()
        }
    }
}
