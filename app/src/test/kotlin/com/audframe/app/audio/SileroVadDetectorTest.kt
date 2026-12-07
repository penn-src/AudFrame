package com.audframe.app.audio

import com.audframe.core.domain.audio.VadSplitConfig
import com.audframe.core.domain.audio.VadSplitDecision
import com.audframe.core.domain.audio.VadSplitPolicy
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets

class SileroVadDetectorTest {

    @Test
    fun bundledOnnxAssetAndAttribution_existAndAreValidBinary() {
        val modelsDir = locateModelsDir()
        val onnxFile = File(modelsDir, "silero_vad.onnx")
        val attributionFile = File(modelsDir, "MODEL_ATTRIBUTION.md")

        assertTrue("Expected bundled model at ${onnxFile.absolutePath}", onnxFile.isFile)
        assertTrue("Expected attribution file at ${attributionFile.absolutePath}", attributionFile.isFile)

        val sizeBytes = onnxFile.length()
        assertTrue(
            "Expected silero_vad.onnx size in 1.5MB..3.0MB, got $sizeBytes",
            sizeBytes in 1_500_000L..3_000_000L,
        )

        val headerBytes = onnxFile.inputStream().use { input ->
            val buf = ByteArray(128)
            val read = input.read(buf)
            if (read > 0) buf.copyOf(read) else ByteArray(0)
        }
        val headerText = String(headerBytes, StandardCharsets.UTF_8).lowercase()
        assertFalse("ONNX asset looks like an HTML error page", headerText.contains("<html"))
        assertFalse("ONNX asset looks like an HTML document", headerText.contains("<!doctype"))
        assertFalse("ONNX asset looks like a Git LFS pointer", headerText.contains("git-lfs.github.com"))

        val attribution = attributionFile.readText(StandardCharsets.UTF_8)
        assertTrue(attribution.contains("snakers4/silero-vad"))
        assertTrue(attribution.contains("MIT License"))
        assertTrue(attribution.contains("SHA-256"))

        // Verify the bundled binary carries expected Silero VAD v5 tensor names.
        val binaryLatin1 = String(onnxFile.readBytes(), StandardCharsets.ISO_8859_1)
        assertTrue(binaryLatin1.contains("input"))
        assertTrue(binaryLatin1.contains("state"))
        assertTrue(binaryLatin1.contains("stateN"))
        assertTrue(binaryLatin1.contains("output"))
    }

    @Test
    fun detectModelSchema_identifiesV5AndV4AndRejectsUnknown() {
        assertEquals(
            SileroModelSchema.V5_COMBINED_STATE,
            detectSileroModelSchema(setOf("input", "state", "sr")),
        )
        assertEquals(
            SileroModelSchema.V4_SPLIT_HC,
            detectSileroModelSchema(setOf("input", "h", "c", "sr")),
        )

        var threw = false
        try {
            detectSileroModelSchema(setOf("audio", "sr"))
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("Expected unsupported input schema to throw IllegalArgumentException", threw)
    }

    @Test
    fun pcm16NormalizationAndStereoDeinterleaving_preservesExtremeSampleAccuracy() {
        val backend = RecordingV5Backend()
        val detector = SileroVadDetector(backend)

        // Stereo 512 samples: verify extreme values (-32768, 0, 32767) and distinct L/R signals.
        val leftShorts = ShortArray(SileroVadDetector.FRAME_SAMPLES) { idx ->
            when (idx) {
                0 -> Short.MIN_VALUE
                1 -> 0
                2 -> Short.MAX_VALUE
                else -> (idx * 17 - 4000).toShort()
            }
        }
        val rightShorts = ShortArray(SileroVadDetector.FRAME_SAMPLES) { idx ->
            when (idx) {
                0 -> Short.MAX_VALUE
                1 -> Short.MIN_VALUE
                2 -> 0
                else -> (-idx * 13 + 3000).toShort()
            }
        }

        val stereoBytes = interleaveStereoPcm16Le(leftShorts, rightShorts)
        val results = detector.processPcm16(stereoBytes, channelCount = 2)

        assertEquals(1, results.size)
        assertEquals(2, backend.v5Calls.size)

        val leftInput = backend.v5Calls[0].input576
        val rightInput = backend.v5Calls[1].input576
        val ctx = SileroVadDetector.V5_CONTEXT_SAMPLES

        // First frame context prefix must be zero-initialized.
        for (i in 0 until ctx) {
            assertEquals(0f, leftInput[i], 0f)
            assertEquals(0f, rightInput[i], 0f)
        }

        // Exact normalization bounds for Short.MIN_VALUE (-32768), 0, Short.MAX_VALUE (32767).
        assertEquals(-1.0f, leftInput[ctx + 0], 1e-6f)
        assertEquals(0.0f, leftInput[ctx + 1], 1e-6f)
        assertEquals(32767f / 32768f, leftInput[ctx + 2], 1e-6f)

        assertEquals(32767f / 32768f, rightInput[ctx + 0], 1e-6f)
        assertEquals(-1.0f, rightInput[ctx + 1], 1e-6f)
        assertEquals(0.0f, rightInput[ctx + 2], 1e-6f)

        // Verify remaining samples match exact deinterleaved normalized values.
        for (i in 3 until SileroVadDetector.FRAME_SAMPLES) {
            assertEquals(leftShorts[i] / 32768f, leftInput[ctx + i], 1e-6f)
            assertEquals(rightShorts[i] / 32768f, rightInput[ctx + i], 1e-6f)
        }
    }

    @Test
    fun processPcm16_arbitraryChunkSizes_framesExact512SamplesAcrossCalls() {
        val backend = RecordingV5Backend()
        val detector = SileroVadDetector(backend)

        // 3 full mono frames + 100 trailing samples = 1636 samples = 3272 bytes.
        val totalSamples = SileroVadDetector.FRAME_SAMPLES * 3 + 100
        val monoShorts = ShortArray(totalSamples) { idx -> ((idx * 19) % 30000 - 15000).toShort() }
        val allBytes = encodeMonoPcm16Le(monoShorts)

        val collected = mutableListOf<VadFrameResult>()
        val chunkSizes = intArrayOf(300, 1024, 301, 511, 200, 936) // includes odd byte lengths!
        var cursor = 0
        var chunkIndex = 0
        while (cursor < allBytes.size) {
            val size = minOf(chunkSizes[chunkIndex % chunkSizes.size], allBytes.size - cursor)
            collected += detector.processPcm16(allBytes, offset = cursor, length = size, channelCount = 1)
            cursor += size
            chunkIndex += 1
        }

        assertEquals(3, collected.size)
        assertEquals(3, backend.v5Calls.size)

        val ctx = SileroVadDetector.V5_CONTEXT_SAMPLES
        // Verify each emitted frame matches exact contiguous samples and rolling 64-sample context.
        for (frameIdx in 0 until 3) {
            val input = backend.v5Calls[frameIdx].input576
            val frameStartSample = frameIdx * SileroVadDetector.FRAME_SAMPLES
            for (s in 0 until SileroVadDetector.FRAME_SAMPLES) {
                assertEquals(
                    monoShorts[frameStartSample + s] / 32768f,
                    input[ctx + s],
                    1e-6f,
                )
            }
            if (frameIdx == 0) {
                for (c in 0 until ctx) {
                    assertEquals(0f, input[c], 0f)
                }
            } else {
                val prevFrameTailStart = frameStartSample - ctx
                for (c in 0 until ctx) {
                    assertEquals(
                        monoShorts[prevFrameTailStart + c] / 32768f,
                        input[c],
                        1e-6f,
                    )
                }
            }
        }

        // Feed remaining 412 samples (824 bytes) to complete the 4th frame from buffered 100 samples.
        val extraShorts = ShortArray(SileroVadDetector.FRAME_SAMPLES - 100) { idx ->
            ((idx + 500) * 7).toShort()
        }
        val fourthResults = detector.processPcm16(encodeMonoPcm16Le(extraShorts), channelCount = 1)
        assertEquals(1, fourthResults.size)
        assertEquals(4, backend.v5Calls.size)
    }

    @Test
    fun stereoHiddenStatesAndV5Context_areStrictlyIsolatedBetweenLeftAndRight() {
        val backend = StateTrackingV5Backend()
        val detector = SileroVadDetector(backend)

        val leftFrame1 = FloatArray(SileroVadDetector.FRAME_SAMPLES) { 0.25f }
        val rightFrame1 = FloatArray(SileroVadDetector.FRAME_SAMPLES) { -0.75f }
        val leftFrame2 = FloatArray(SileroVadDetector.FRAME_SAMPLES) { 0.50f }
        val rightFrame2 = FloatArray(SileroVadDetector.FRAME_SAMPLES) { -0.10f }

        detector.processStereoFrame(leftFrame1, rightFrame1)
        detector.processStereoFrame(leftFrame2, rightFrame2)

        assertEquals(4, backend.observedStateBeforeCall.size)
        // Call 0 (L1) and Call 1 (R1) both start from zeroed states.
        assertEquals(0f, backend.observedStateBeforeCall[0][0], 0f)
        assertEquals(0f, backend.observedStateBeforeCall[1][0], 0f)

        // Call 2 (L2) must observe L1's updated state (+0.25f) and L1's trailing context (+0.25f),
        // never contaminated by R1 (-0.75f).
        assertEquals(0.25f, backend.observedStateBeforeCall[2][0], 1e-6f)
        for (i in 0 until SileroVadDetector.V5_CONTEXT_SAMPLES) {
            assertEquals(0.25f, backend.observedInputs[2][i], 1e-6f)
        }

        // Call 3 (R2) must observe R1's updated state (-0.75f) and R1's trailing context (-0.75f),
        // never contaminated by L1 (+0.25f) or L2 (+0.50f).
        assertEquals(-0.75f, backend.observedStateBeforeCall[3][0], 1e-6f)
        for (i in 0 until SileroVadDetector.V5_CONTEXT_SAMPLES) {
            assertEquals(-0.75f, backend.observedInputs[3][i], 1e-6f)
        }
    }

    @Test
    fun v4SplitHiddenStateSchema_tracksHAndCIndependentlyPerChannel() {
        val backend = StateTrackingV4Backend()
        val detector = SileroVadDetector(backend)

        val left1 = FloatArray(SileroVadDetector.FRAME_SAMPLES) { 0.4f }
        val right1 = FloatArray(SileroVadDetector.FRAME_SAMPLES) { -0.6f }
        val left2 = FloatArray(SileroVadDetector.FRAME_SAMPLES) { 0.1f }
        val right2 = FloatArray(SileroVadDetector.FRAME_SAMPLES) { -0.2f }

        detector.processStereoFrame(left1, right1)
        detector.processStereoFrame(left2, right2)

        assertEquals(4, backend.observedHBefore.size)
        assertEquals(0f, backend.observedHBefore[0][0], 0f)
        assertEquals(0f, backend.observedHBefore[1][0], 0f)
        assertEquals(0.4f, backend.observedHBefore[2][0], 1e-6f)
        assertEquals(0.8f, backend.observedCBefore[2][0], 1e-6f)
        assertEquals(-0.6f, backend.observedHBefore[3][0], 1e-6f)
        assertEquals(-1.2f, backend.observedCBefore[3][0], 1e-6f)
    }

    @Test
    fun stereoSilenceAggregation_combinesViaMaxAndIntegratesWithVadSplitPolicy() {
        // Backend outputs frame[0].coerceIn(0f, 1f) as the channel speech probability.
        val backend = object : VadInferenceBackend {
            override val schema: SileroModelSchema = SileroModelSchema.V5_COMBINED_STATE
            override fun inferV5(input576: FloatArray, state: FloatArray): Float {
                return input576[SileroVadDetector.V5_CONTEXT_SAMPLES].coerceIn(0f, 1f)
            }
            override fun inferV4(input512: FloatArray, h: FloatArray, c: FloatArray): Float = 0f
            override fun close() = Unit
        }
        val detector = SileroVadDetector(backend)

        fun constantFrame(value: Float) = FloatArray(SileroVadDetector.FRAME_SAMPLES) { value }

        // 1) Mono result leaves rightProbability null.
        val monoResult = detector.processMonoFrame(constantFrame(0.82f))
        assertEquals(0.82f, monoResult.speechProbability, 1e-6f)
        assertEquals(0.82f, monoResult.leftProbability, 1e-6f)
        assertNull(monoResult.rightProbability)
        assertEquals(32L, monoResult.frameDurationMs)

        // 2) Stereo: left speech + right silence => speech.
        val leftOnly = detector.processStereoFrame(constantFrame(0.85f), constantFrame(0.05f))
        assertEquals(0.85f, leftOnly.speechProbability, 1e-6f)
        assertEquals(0.85f, leftOnly.leftProbability, 1e-6f)
        assertEquals(0.05f, requireNotNull(leftOnly.rightProbability), 1e-6f)

        // 3) Stereo: left silence + right speech => speech.
        val rightOnly = detector.processStereoFrame(constantFrame(0.08f), constantFrame(0.79f))
        assertEquals(0.79f, rightOnly.speechProbability, 1e-6f)

        // 4) Stereo: both silent => silence.
        val bothSilent = detector.processStereoFrame(constantFrame(0.10f), constantFrame(0.12f))
        assertEquals(0.12f, bothSilent.speechProbability, 1e-6f)

        // 5) End-to-end integration with M1.1 VadSplitPolicy:
        // Soft limit 320ms, silence pause 160ms (5 frames of 32ms).
        val policy = VadSplitPolicy(
            VadSplitConfig(
                speechThreshold = 0.5f,
                softLimitMs = 320L,
                hardLimitMs = 1_600L,
                minSilencePauseToSplitMs = 160L,
                minSpeechMsForHasSpeech = 64L,
            ),
        )

        // 10 frames (320ms): alternating left-only and right-only speech must NEVER accumulate silence.
        repeat(10) { idx ->
            val frameResult = if (idx % 2 == 0) {
                detector.processStereoFrame(constantFrame(0.90f), constantFrame(0.02f))
            } else {
                detector.processStereoFrame(constantFrame(0.03f), constantFrame(0.88f))
            }
            val snapshot = policy.onFrame(frameResult.speechProbability, frameResult.frameDurationMs)
            assertEquals(VadSplitDecision.CONTINUE, snapshot.decision)
            assertEquals(0L, snapshot.consecutiveSilenceMs)
            assertEquals(idx >= 1, snapshot.hasSpeech)
        }

        // Next 4 silent frames (128ms < 160ms): still CONTINUE.
        repeat(4) {
            val res = detector.processStereoFrame(constantFrame(0.05f), constantFrame(0.04f))
            val snap = policy.onFrame(res.speechProbability, res.frameDurationMs)
            assertEquals(VadSplitDecision.CONTINUE, snap.decision)
        }

        // 5th consecutive dual-silent frame (160ms >= 160ms) triggers SPLIT_ON_SILENCE.
        val splitRes = detector.processStereoFrame(constantFrame(0.02f), constantFrame(0.09f))
        val splitSnap = policy.onFrame(splitRes.speechProbability, splitRes.frameDurationMs)
        assertEquals(VadSplitDecision.SPLIT_ON_SILENCE, splitSnap.decision)
        assertEquals(160L, splitSnap.consecutiveSilenceMs)
        assertTrue(splitSnap.hasSpeech)
    }

    @Test
    fun reset_clearsHiddenStatesContextAndPendingPcmBuffer() {
        val backend = StateTrackingV5Backend()
        val detector = SileroVadDetector(backend)

        // Feed 1 full frame + 200 trailing samples to populate state, context, and streaming buffer.
        val samples = ShortArray(SileroVadDetector.FRAME_SAMPLES + 200) { 10_000 }
        val firstBatch = detector.processPcm16(encodeMonoPcm16Le(samples), channelCount = 1)
        assertEquals(1, firstBatch.size)

        detector.reset()

        // Feeding 400 samples after reset should NOT emit a frame because previous 200 were cleared.
        val partialAfterReset = detector.processPcm16(
            encodeMonoPcm16Le(ShortArray(400) { 5_000 }),
            channelCount = 1,
        )
        assertTrue(partialAfterReset.isEmpty())

        // Feeding 112 more samples completes 1 clean frame whose state and context must be zeroed.
        val completeAfterReset = detector.processPcm16(
            encodeMonoPcm16Le(ShortArray(112) { 5_000 }),
            channelCount = 1,
        )
        assertEquals(1, completeAfterReset.size)
        assertEquals(2, backend.observedStateBeforeCall.size)

        assertArrayEquals(
            FloatArray(SileroVadDetector.V5_STATE_SIZE),
            backend.observedStateBeforeCall[1],
            0f,
        )
        for (i in 0 until SileroVadDetector.V5_CONTEXT_SAMPLES) {
            assertEquals(0f, backend.observedInputs[1][i], 0f)
        }
    }

    @Test
    fun close_isIdempotentAndSubsequentCallsFailFast() {
        var closeCount = 0
        val backend = object : VadInferenceBackend {
            override val schema: SileroModelSchema = SileroModelSchema.V5_COMBINED_STATE
            override fun inferV5(input576: FloatArray, state: FloatArray): Float = 0.5f
            override fun inferV4(input512: FloatArray, h: FloatArray, c: FloatArray): Float = 0.5f
            override fun close() {
                closeCount += 1
            }
        }
        val detector = SileroVadDetector(backend)

        detector.close()
        detector.close()
        assertEquals(1, closeCount)

        assertThrowsIllegalState {
            detector.processMonoFrame(FloatArray(SileroVadDetector.FRAME_SAMPLES))
        }
        assertThrowsIllegalState {
            detector.processStereoFrame(
                FloatArray(SileroVadDetector.FRAME_SAMPLES),
                FloatArray(SileroVadDetector.FRAME_SAMPLES),
            )
        }
        assertThrowsIllegalState {
            detector.processPcm16(ByteArray(1024), channelCount = 1)
        }
        assertThrowsIllegalState {
            detector.reset()
        }
    }

    private fun assertThrowsIllegalState(block: () -> Unit) {
        var threw = false
        try {
            block()
        } catch (_: IllegalStateException) {
            threw = true
        }
        assertTrue("Expected IllegalStateException after close()", threw)
    }

    private fun locateModelsDir(): File {
        val candidates = listOf(
            File("src/main/assets/models"),
            File("app/src/main/assets/models"),
        )
        val found = candidates.firstOrNull { it.isDirectory }
        assertNotNull(
            "Could not locate assets/models directory from working dir ${File(".").absolutePath}",
            found,
        )
        return requireNotNull(found)
    }

    private fun encodeMonoPcm16Le(samples: ShortArray): ByteArray {
        val bytes = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val v = samples[i].toInt()
            bytes[i * 2] = (v and 0xFF).toByte()
            bytes[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
        }
        return bytes
    }

    private fun interleaveStereoPcm16Le(left: ShortArray, right: ShortArray): ByteArray {
        require(left.size == right.size)
        val bytes = ByteArray(left.size * 4)
        for (i in left.indices) {
            val l = left[i].toInt()
            val r = right[i].toInt()
            val base = i * 4
            bytes[base] = (l and 0xFF).toByte()
            bytes[base + 1] = ((l ushr 8) and 0xFF).toByte()
            bytes[base + 2] = (r and 0xFF).toByte()
            bytes[base + 3] = ((r ushr 8) and 0xFF).toByte()
        }
        return bytes
    }

    private data class RecordedV5Call(val input576: FloatArray)

    private class RecordingV5Backend : VadInferenceBackend {
        override val schema: SileroModelSchema = SileroModelSchema.V5_COMBINED_STATE
        val v5Calls = mutableListOf<RecordedV5Call>()

        override fun inferV5(input576: FloatArray, state: FloatArray): Float {
            v5Calls += RecordedV5Call(input576.copyOf())
            return 0.5f
        }

        override fun inferV4(input512: FloatArray, h: FloatArray, c: FloatArray): Float = 0f

        override fun close() = Unit
    }

    private class StateTrackingV5Backend : VadInferenceBackend {
        override val schema: SileroModelSchema = SileroModelSchema.V5_COMBINED_STATE
        val observedStateBeforeCall = mutableListOf<FloatArray>()
        val observedInputs = mutableListOf<FloatArray>()

        override fun inferV5(input576: FloatArray, state: FloatArray): Float {
            observedStateBeforeCall += state.copyOf()
            observedInputs += input576.copyOf()
            val marker = input576[SileroVadDetector.V5_CONTEXT_SAMPLES]
            state[0] = marker
            return 0.5f
        }

        override fun inferV4(input512: FloatArray, h: FloatArray, c: FloatArray): Float = 0f

        override fun close() = Unit
    }

    private class StateTrackingV4Backend : VadInferenceBackend {
        override val schema: SileroModelSchema = SileroModelSchema.V4_SPLIT_HC
        val observedHBefore = mutableListOf<FloatArray>()
        val observedCBefore = mutableListOf<FloatArray>()

        override fun inferV5(input576: FloatArray, state: FloatArray): Float = 0f

        override fun inferV4(input512: FloatArray, h: FloatArray, c: FloatArray): Float {
            observedHBefore += h.copyOf()
            observedCBefore += c.copyOf()
            val marker = input512[0]
            h[0] = marker
            c[0] = marker * 2f
            return 0.5f
        }

        override fun close() = Unit
    }
}
