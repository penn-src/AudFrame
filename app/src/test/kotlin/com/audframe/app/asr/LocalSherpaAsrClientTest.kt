package com.audframe.app.asr

import com.audframe.core.ai.http.AiClientException
import com.audframe.core.ai.http.AiErrorType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalSherpaAsrClientTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun transcribe_returnsExplicitModelMissingErrorWhenModelNotInstalled() = runTest {
        val audioFile = tempFolder.newFile("chunk_0000.m4a").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val client = LocalSherpaAsrClient(
            modelDirProvider = { null },
            decoder = FakeAudioPcmDecoder(FloatArray(16_000)),
            vadFactory = { FakeVadEvaluator(FloatArray(0)) },
            engineFactory = { _, _ -> FakeSherpaEngine { _, _ -> "unused" } },
        )

        val result = client.transcribe(audioFile.absolutePath, prompt = "")
        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as AiClientException
        assertEquals(AiErrorType.NON_RETRYABLE_BAD_REQUEST, error.errorType)
        assertEquals(LocalSherpaAsrClient.ERROR_MODEL_MISSING, error.safeMessage)
    }

    @Test
    fun transcribe_segmentsMultipleUtterancesWithAccurateLocalTimestamps() = runTest {
        val modelDir = createFakeModelDir()
        val audioFile = tempFolder.newFile("lecture_chunk.m4a").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        // 75 frames * 512 samples = 38,400 samples = 2,400 ms @ 16 kHz.
        // Speech 1: frames 10..24 => [320ms, 800ms] -> padded [120ms, 1000ms]
        // Silence:  frames 25..49 => 800ms (>= 600ms tolerance)
        // Speech 2: frames 50..64 => [1600ms, 2080ms] -> padded [1400ms, 2280ms]
        val frameProbs = FloatArray(75) { idx ->
            when (idx) {
                in 10..24, in 50..64 -> 0.92f
                else -> 0.05f
            }
        }
        val samples = FloatArray(75 * 512) { 0.1f }

        var decodeIndex = 0
        val outputs = listOf("第一段讲话内容", "第二段讲话内容")
        val recordedSliceLengths = mutableListOf<Int>()

        val client = LocalSherpaAsrClient(
            modelDirProvider = { modelDir },
            decoder = FakeAudioPcmDecoder(samples),
            vadFactory = { FakeVadEvaluator(frameProbs) },
            engineFactory = { _, _ ->
                FakeSherpaEngine { slice, sampleRate ->
                    assertEquals(16_000, sampleRate)
                    recordedSliceLengths.add(slice.size)
                    outputs[decodeIndex++]
                }
            },
        )

        val response = client.transcribe(audioFile.absolutePath, prompt = "").getOrThrow()

        assertEquals(2, response.segments.size)
        assertEquals(true, response.hasWordOrSegmentTimestamps)
        assertEquals(2.4, response.audioSeconds, 1e-3)

        assertEquals(120L, response.segments[0].startLocalMs)
        assertEquals(1_000L, response.segments[0].endLocalMs)
        assertEquals("第一段讲话内容", response.segments[0].text)

        assertEquals(1_400L, response.segments[1].startLocalMs)
        assertEquals(2_280L, response.segments[1].endLocalMs)
        assertEquals("第二段讲话内容", response.segments[1].text)

        // Each utterance slice corresponds to 880ms @ 16 kHz = 14,080 samples.
        assertEquals(listOf(14_080, 14_080), recordedSliceLengths)
        client.close()
    }

    @Test
    fun transcribe_stripsSenseVoiceControlTagsAndWhisperHallucinations() = runTest {
        val modelDir = createFakeModelDir()
        val audioFile = tempFolder.newFile("tags_test.m4a").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        val frameProbs = FloatArray(30) { idx -> if (idx in 5..20) 0.9f else 0.02f }
        val samples = FloatArray(30 * 512) { 0.05f }

        val client = LocalSherpaAsrClient(
            modelDirProvider = { modelDir },
            decoder = FakeAudioPcmDecoder(samples),
            vadFactory = { FakeVadEvaluator(frameProbs) },
            engineFactory = { _, _ ->
                FakeSherpaEngine { _, _ ->
                    "<|zh|><|NEUTRAL|><|Speech|><|withitn|>今天讨论端侧离线语音识别。"
                }
            },
        )

        val response = client.transcribe(audioFile.absolutePath, prompt = "").getOrThrow()

        assertEquals(1, response.segments.size)
        assertEquals("今天讨论端侧离线语音识别。", response.segments.single().text)
        // Also verify standalone helper strips multiple tags and drops pure boilerplate hallucinations.
        assertEquals("", LocalSherpaAsrClient.cleanSenseVoiceOutput("<|en|><|NEUTRAL|><|Speech|>Thank you for watching!"))
        client.close()
    }

    @Test
    fun transcribe_fallsBackToWholeClipWhenShortQuietAudioHasNoVadSpeech() = runTest {
        val modelDir = createFakeModelDir()
        val audioFile = tempFolder.newFile("quiet_short.m4a").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        // 5 seconds @ 16 kHz (<= 28s), VAD outputs all silence (0.05f).
        val samples = FloatArray(5 * 16_000) { 0.002f }
        val frameProbs = FloatArray((samples.size + 511) / 512) { 0.05f }
        var decodeCalls = 0

        val client = LocalSherpaAsrClient(
            modelDirProvider = { modelDir },
            decoder = FakeAudioPcmDecoder(samples),
            vadFactory = { FakeVadEvaluator(frameProbs) },
            engineFactory = { _, _ ->
                FakeSherpaEngine { slice, _ ->
                    decodeCalls += 1
                    assertEquals(samples.size, slice.size)
                    "<|zh|><|Speech|>小声测试内容"
                }
            },
        )

        val response = client.transcribe(audioFile.absolutePath, prompt = "").getOrThrow()

        assertEquals(1, decodeCalls)
        assertEquals(1, response.segments.size)
        assertEquals(0L, response.segments.single().startLocalMs)
        assertEquals(5_000L, response.segments.single().endLocalMs)
        assertEquals("小声测试内容", response.segments.single().text)
        client.close()
    }

    @Test(expected = CancellationException::class)
    fun transcribe_propagatesCancellationExceptionWithoutSwallowing() = runTest {
        val modelDir = createFakeModelDir()
        val audioFile = tempFolder.newFile("cancel_chunk.m4a").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        val client = LocalSherpaAsrClient(
            modelDirProvider = { modelDir },
            decoder = object : AudioPcmDecoder {
                override suspend fun decodeStreaming(
                    audioFile: File,
                    onChunk: suspend (samples: FloatArray, sampleCount: Int) -> Unit,
                ): DecodedAudioInfo {
                    cancel("User cancelled transcription")
                    return DecodedAudioInfo(0L)
                }
            },
            vadFactory = { FakeVadEvaluator(FloatArray(0)) },
            engineFactory = { _, _ -> FakeSherpaEngine { _, _ -> "never" } },
        )

        client.transcribe(audioFile.absolutePath, prompt = "")
    }

    private fun createFakeModelDir(): File {
        val dir = tempFolder.newFolder("sense-voice-int8")
        File(dir, LocalAsrModelManager.MODEL_FILE_NAME).writeBytes(byteArrayOf(0x0A, 0x0B))
        File(dir, LocalAsrModelManager.TOKENS_FILE_NAME).writeText("0 <blank>\n1 你好\n")
        return dir
    }

    private class FakeAudioPcmDecoder(
        private val samples: FloatArray,
    ) : AudioPcmDecoder {
        override suspend fun decodeStreaming(
            audioFile: File,
            onChunk: suspend (samples: FloatArray, sampleCount: Int) -> Unit,
        ): DecodedAudioInfo {
            if (samples.isNotEmpty()) {
                onChunk(samples, samples.size)
            }
            return DecodedAudioInfo(totalSamples = samples.size.toLong())
        }
    }

    private class FakeVadEvaluator(
        private val probabilities: FloatArray,
    ) : FloatFrameVadEvaluator {
        private var cursor = 0

        override fun speechProbability(frame512: FloatArray): Float {
            val prob = if (cursor < probabilities.size) probabilities[cursor] else 0f
            cursor += 1
            return prob
        }

        override fun reset() {
            cursor = 0
        }

        override fun close() = Unit
    }

    private class FakeSherpaEngine(
        private val onDecode: (FloatArray, Int) -> String,
    ) : SherpaRecognizerEngine {
        var closed: Boolean = false
            private set

        override fun decode(samples: FloatArray, sampleRate: Int): String = onDecode(samples, sampleRate)

        override fun close() {
            closed = true
        }
    }
}
