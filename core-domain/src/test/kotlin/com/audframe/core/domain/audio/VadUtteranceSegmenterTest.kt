package com.audframe.core.domain.audio

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VadUtteranceSegmenterTest {

    private val segmenter = VadUtteranceSegmenter()

    @Test
    fun `all silence returns empty list`() {
        val probs = FloatArray(100) { 0.05f } // 3.2s of silence
        val spans = segmenter.segment(probs)
        assertTrue(spans.isEmpty())
    }

    @Test
    fun `empty input returns empty list`() {
        assertTrue(segmenter.segment(FloatArray(0)).isEmpty())
        assertTrue(segmenter.segment(emptyList()).isEmpty())
    }

    @Test
    fun `single speech span receives 200ms padding clamped to audio bounds`() {
        // 100 frames = 3200ms total. Speech on frames 20..49 => [640ms, 1600ms] (960ms speech).
        val probs = FloatArray(100) { idx -> if (idx in 20..49) 0.9f else 0.05f }

        val spans = segmenter.segment(probs)

        assertEquals(1, spans.size)
        assertEquals(SpeechSpan(startMs = 440L, endMs = 1_800L), spans.single())
    }

    @Test
    fun `padding clamps to zero at start and totalDurationMs at end`() {
        // Speech spans frames 0..19 => [0ms, 640ms], total duration = 640ms.
        val probs = FloatArray(20) { 0.85f }

        val spans = segmenter.segment(probs, totalDurationMs = 640L)

        assertEquals(1, spans.size)
        assertEquals(SpeechSpan(startMs = 0L, endMs = 640L), spans.single())
    }

    @Test
    fun `short silence under 600ms tolerance does not split utterance`() {
        // 10 frames speech (320ms) + 12 frames silence (384ms < 600ms) + 10 frames speech (320ms)
        // Surrounded by silence so padding stays within bounds.
        val probs = buildList {
            repeat(10) { add(0.05f) } // 0..320ms silence
            repeat(10) { add(0.85f) } // 320..640ms speech
            repeat(12) { add(0.10f) } // 640..1024ms short silence (384ms)
            repeat(10) { add(0.90f) } // 1024..1344ms speech
            repeat(20) { add(0.05f) } // 1344..1984ms silence
        }

        val spans = segmenter.segment(probs)

        assertEquals(1, spans.size)
        assertEquals(SpeechSpan(startMs = 120L, endMs = 1_544L), spans.single())
    }

    @Test
    fun `long silence over 600ms splits into two distinct spans`() {
        // 15 frames speech (480ms) + 25 frames silence (800ms >= 600ms) + 15 frames speech (480ms)
        val probs = buildList {
            repeat(10) { add(0.05f) } // 0..320ms
            repeat(15) { add(0.90f) } // 320..800ms
            repeat(25) { add(0.05f) } // 800..1600ms (800ms silence; padded gap = 400ms >= 150ms)
            repeat(15) { add(0.90f) } // 1600..2080ms
            repeat(10) { add(0.05f) } // 2080..2400ms
        }

        val spans = segmenter.segment(probs)

        assertEquals(2, spans.size)
        assertEquals(SpeechSpan(startMs = 120L, endMs = 1_000L), spans[0])
        assertEquals(SpeechSpan(startMs = 1_400L, endMs = 2_280L), spans[1])
    }

    @Test
    fun `continuous speech exceeding 28 seconds force splits within hard cap`() {
        // 1250 frames * 32ms = 40,000ms of continuous speech
        val probs = FloatArray(1250) { 0.95f }

        val spans = segmenter.segment(probs)

        assertTrue(spans.size >= 2, "Expected at least 2 segments, got $spans")
        spans.forEach { span ->
            assertTrue(
                span.durationMs <= VadUtteranceSegmenterConfig.DEFAULT_MAX_SEGMENT_DURATION_MS,
                "Span $span exceeds 28s hard cap (${span.durationMs}ms)",
            )
        }
        assertEquals(0L, spans.first().startMs)
        assertEquals(40_000L, spans.last().endMs)
        // Adjacent segments must cover the full 40s without gaps.
        for (i in 0 until spans.lastIndex) {
            assertTrue(
                spans[i + 1].startMs <= spans[i].endMs,
                "Unexpected gap between ${spans[i]} and ${spans[i + 1]}",
            )
        }
    }

    @Test
    fun `speech exceeding 20 seconds prefers splitting at first low-energy valley before 28s`() {
        // 660 frames speech (21,120ms > 20,000ms) + 2 frames low-probability valley (64ms) + 200 frames speech (6,400ms)
        val probs = buildList {
            repeat(660) { add(0.92f) } // 0..21_120ms
            repeat(2) { add(0.10f) }   // 21_120..21_184ms valley
            repeat(200) { add(0.92f) } // 21_184..27_584ms
            repeat(30) { add(0.05f) }  // trailing silence
        }
        // Total speech spans 27,584ms, which with a valley at 21,120ms should split at the valley;
        // add enough frames after the valley so total exceeds 28s and cannot be re-merged.
        val longProbs = probs.toMutableList().apply {
            clear()
            repeat(660) { add(0.92f) } // 0..21_120ms
            repeat(2) { add(0.10f) }   // 21_120..21_184ms valley
            repeat(300) { add(0.92f) } // 21_184..30_784ms
            repeat(30) { add(0.05f) }
        }

        val spans = segmenter.segment(longProbs)

        assertEquals(2, spans.size)
        // First span ends around the 21_120ms valley (+200ms padding = 21_320ms), well below 28_000ms.
        assertEquals(21_320L, spans[0].endMs)
        assertTrue(spans[0].durationMs <= 28_000L)
        assertTrue(spans[1].durationMs <= 28_000L)
        assertEquals(20_984L, spans[1].startMs)
    }

    @Test
    fun `very short noise bursts under 250ms are filtered out`() {
        // 5 frames = 160ms (< 250ms) noise burst, followed by silence, then 15 frames = 480ms valid speech
        val probs = buildList {
            repeat(10) { add(0.05f) }
            repeat(5) { add(0.90f) }  // 160ms noise burst -> dropped
            repeat(30) { add(0.05f) } // 960ms silence
            repeat(15) { add(0.90f) } // 480ms speech -> kept
            repeat(10) { add(0.05f) }
        }

        val spans = segmenter.segment(probs)

        assertEquals(1, spans.size)
        // Valid speech starts at frame 45 (1440ms) to frame 60 (1920ms); with 200ms padding => [1240, 2120].
        assertEquals(SpeechSpan(startMs = 1_240L, endMs = 2_120L), spans.single())
    }

    @Test
    fun `adjacent padded spans with gap under 150ms are merged if under 28s`() {
        // Custom config with 400ms silence tolerance and 200ms padding:
        // 15 frames silence (480ms >= 400ms) splits raw spans, then +/-200ms padding leaves an 80ms gap (< 150ms)
        // which should be merged back into a single span.
        val customSegmenter = VadUtteranceSegmenter(
            VadUtteranceSegmenterConfig(
                silenceToleranceMs = 400L,
                paddingMs = 200L,
                mergeGapMs = 150L,
            ),
        )
        val probs = buildList {
            repeat(10) { add(0.05f) } // 0..320ms
            repeat(10) { add(0.90f) } // 320..640ms
            repeat(15) { add(0.05f) } // 640..1120ms (480ms silence)
            repeat(10) { add(0.90f) } // 1120..1440ms
            repeat(10) { add(0.05f) } // 1440..1760ms
        }

        val spans = customSegmenter.segment(probs)

        assertEquals(1, spans.size)
        assertEquals(SpeechSpan(startMs = 120L, endMs = 1_640L), spans.single())
    }

    @Test
    fun `nan probabilities are treated safely as silence`() {
        val probs = floatArrayOf(Float.NaN, Float.NaN, Float.NaN, Float.NaN)
        assertTrue(segmenter.segment(probs).isEmpty())
    }
}
