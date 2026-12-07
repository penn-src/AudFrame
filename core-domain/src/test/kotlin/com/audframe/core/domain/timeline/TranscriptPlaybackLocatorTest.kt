package com.audframe.core.domain.timeline

import com.audframe.core.domain.model.AudioChunk
import com.audframe.core.domain.model.TranscriptSegment
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TranscriptPlaybackLocatorTest {
    private val segments = listOf(
        segment("a", 1_000L, 3_000L),
        segment("b", 5_000L, 8_000L),
        segment("c", 8_000L, 10_000L),
    )

    @Test fun `binary search finds exact start middle and excludes end`() {
        assertEquals(0, TranscriptPlaybackLocator.findActiveSegmentIndex(segments, 1_000L))
        assertEquals(0, TranscriptPlaybackLocator.findActiveSegmentIndex(segments, 2_999L))
        assertEquals(-1, TranscriptPlaybackLocator.findActiveSegmentIndex(emptyList(), 2_000L))
        assertEquals(1, TranscriptPlaybackLocator.findActiveSegmentIndex(segments, 5_000L))
        assertEquals(2, TranscriptPlaybackLocator.findActiveSegmentIndex(segments, 8_000L))
        assertEquals(2, TranscriptPlaybackLocator.findActiveSegmentIndex(segments, 9_999L))
    }

    @Test fun `silence gaps resolve to nearest preceding segment and leading gap to none`() {
        assertEquals(-1, TranscriptPlaybackLocator.findActiveSegmentIndex(segments, 999L))
        assertEquals(0, TranscriptPlaybackLocator.findActiveSegmentIndex(segments, 3_000L))
        assertEquals(0, TranscriptPlaybackLocator.findActiveSegmentIndex(segments, 4_999L))
        assertEquals(2, TranscriptPlaybackLocator.findActiveSegmentIndex(segments, 10_000L))
        assertEquals(2, TranscriptPlaybackLocator.findActiveSegmentIndex(segments, 99_000L))
    }

    @Test fun `citation rewind clamps to both ends of authoritative duration`() {
        val timeMap = timeMap(totalDurationMs = 60_000L)
        assertEquals(47_000L, TranscriptPlaybackLocator.computeCitationSeekTarget(timeMap, 50_000L))
        assertEquals(0L, TranscriptPlaybackLocator.computeCitationSeekTarget(timeMap, 2_999L))
        assertEquals(60_000L, TranscriptPlaybackLocator.computeCitationSeekTarget(timeMap, 99_000L))
        assertEquals(3_000L, TranscriptPlaybackLocator.DEFAULT_CITATION_REWIND_MS)
    }

    @Test fun `photo rewind clamps to zero and total duration`() {
        val timeMap = timeMap(totalDurationMs = 60_000L)
        assertEquals(38_000L, TranscriptPlaybackLocator.computePhotoSeekTarget(timeMap, 50_000L))
        assertEquals(0L, TranscriptPlaybackLocator.computePhotoSeekTarget(timeMap, 11_999L))
        assertEquals(60_000L, TranscriptPlaybackLocator.computePhotoSeekTarget(timeMap, Long.MAX_VALUE))
        assertEquals(12_000L, TranscriptPlaybackLocator.DEFAULT_PHOTO_REWIND_MS)
    }

    private fun segment(id: String, start: Long, end: Long) = TranscriptSegment(
        id = id, sessionId = "s1", chunkId = "c1", startSessionMs = start,
        endSessionMs = end, text = id,
    )

    private fun timeMap(totalDurationMs: Long) = SessionTimeMap(listOf(AudioChunk(
        id = "c1", sessionId = "s1", chunkIndex = 0, filePath = "chunks/chunk_0000.m4a",
        startSessionMs = 0L, actualDurationMs = totalDurationMs,
    )))
}
