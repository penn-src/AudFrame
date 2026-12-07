package com.audframe.core.domain.timeline

import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.TranscriptSegment
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TranscriptTimelineMergerTest {

    private fun segment(id: String, start: Long, end: Long, text: String = id) =
        TranscriptSegment(id = id, sessionId = "s1", chunkId = "c0", startSessionMs = start, endSessionMs = end, text = text)

    private fun photo(id: String, offsetMs: Long) = MediaAnchor(
        id = id, sessionId = "s1", type = AnchorType.PHOTO, offsetMs = offsetMs, photoRelativePath = "photos/$id.jpg",
    )

    private fun bookmark(id: String, offsetMs: Long, tag: String? = null) = MediaAnchor(
        id = id, sessionId = "s1", type = AnchorType.BOOKMARK, offsetMs = offsetMs, tag = tag,
    )

    @Test
    fun `anchors are interleaved by offset and segment indices stay authoritative`() {
        val segments = listOf(segment("t1", 0L, 4_000L), segment("t2", 5_000L, 9_000L), segment("t3", 10_000L, 12_000L))
        val anchors = listOf(photo("p1", 4_500L), bookmark("b1", 9_500L, "考点"))

        val entries = TranscriptTimelineMerger.merge(segments, anchors)

        assertEquals(
            listOf(
                TimelineEntry.SegmentEntry(segments[0], 0),
                TimelineEntry.AnchorEntry(anchors[0]),
                TimelineEntry.SegmentEntry(segments[1], 1),
                TimelineEntry.AnchorEntry(anchors[1]),
                TimelineEntry.SegmentEntry(segments[2], 2),
            ),
            entries,
        )
    }

    @Test
    fun `ties place the anchor before the segment that starts at the same instant`() {
        val segments = listOf(segment("t1", 5_000L, 9_000L))
        val anchors = listOf(photo("p1", 5_000L))

        val entries = TranscriptTimelineMerger.merge(segments, anchors)

        assertEquals(
            listOf(TimelineEntry.AnchorEntry(anchors[0]), TimelineEntry.SegmentEntry(segments[0], 0)),
            entries,
        )
    }

    @Test
    fun `anchors are stable for equal offsets and other sessions are filtered out`() {
        val anchors = listOf(
            photo("p-late", 1_000L).copy(id = "p-late"),
            bookmark("b-early", 1_000L, "先"),
            photo("other", 100L).copy(sessionId = "s2"),
        )

        val entries = TranscriptTimelineMerger.merge(emptyList(), anchors, sessionId = "s1")

        assertEquals(
            listOf(
                TimelineEntry.AnchorEntry(anchors[1]),
                TimelineEntry.AnchorEntry(anchors[0]),
            ),
            entries,
        )
    }

    @Test
    fun `segment index matches findActiveSegmentIndex result`() {
        val segments = listOf(
            segment("t1", 0L, 4_000L),
            segment("t2", 10_000L, 14_000L),
            segment("t3", 20_000L, 24_000L),
        )
        val anchors = listOf(photo("p1", 4_500L), photo("p2", 14_500L))
        val merged = TranscriptTimelineMerger.merge(segments, anchors)

        // Playback is at 21s → locator says segment index 2. The merged list must expose the same index
        // for the entry that contains it, never the lazy-list position.
        val activeSegmentIndex = TranscriptPlaybackLocator.findActiveSegmentIndex(segments, 21_000L)
        assertEquals(2, activeSegmentIndex)
        val entryAt = merged.filterIsInstance<TimelineEntry.SegmentEntry>().first { it.segment.id == "t3" }
        assertEquals(activeSegmentIndex, entryAt.segmentIndex)

        val timelineIndex = TranscriptTimelineMerger.timelineIndexForSegment(merged, activeSegmentIndex)
        assertEquals(4, timelineIndex, "two anchors precede the third segment: t1 p1 t2 p2 t3")
        assertTrue(merged[timelineIndex] is TimelineEntry.SegmentEntry)
    }

    @Test
    fun `input ordering does not change the merged result`() {
        val segments = listOf(segment("t2", 5_000L, 9_000L), segment("t1", 0L, 4_000L))
        val anchors = listOf(photo("p2", 9_500L), photo("p1", 4_500L))

        val merged = TranscriptTimelineMerger.merge(segments, anchors)

        assertEquals(listOf("t1", "p1", "t2", "p2"), merged.map { entryName(it) })
        // The segmentIndex is derived from the chronologically sorted list, which is what the DAO emits.
        assertEquals(0, (merged[0] as TimelineEntry.SegmentEntry).segmentIndex)
        assertEquals(1, (merged[2] as TimelineEntry.SegmentEntry).segmentIndex)
    }

    private fun entryName(entry: TimelineEntry): String = when (entry) {
        is TimelineEntry.SegmentEntry -> entry.segment.id
        is TimelineEntry.AnchorEntry -> entry.anchor.id
    }
}

