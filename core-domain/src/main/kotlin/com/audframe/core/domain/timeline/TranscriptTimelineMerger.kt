package com.audframe.core.domain.timeline

import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.TranscriptSegment

/** One chronological row of the transcript tab: either a transcript sentence or a media anchor. */
sealed interface TimelineEntry {
    data class SegmentEntry(val segment: TranscriptSegment, val segmentIndex: Int) : TimelineEntry
    data class AnchorEntry(val anchor: MediaAnchor) : TimelineEntry
}

/**
 * Stable merge of transcript sentences and media anchors onto the single authoritative
 * `sessionOffsetMs` timeline (ARCHITECTURE 3.1). Each segment keeps the exact index it has in the
 * chronologically sorted DAO list so the merged row maps 1:1 onto
 * [TranscriptPlaybackLocator.findActiveSegmentIndex] with zero drift.
 */
object TranscriptTimelineMerger {

    /**
     * @param segments transcript in any order; it is sorted chronologically exactly like the DAO
     * (`startSessionMs`, `endSessionMs`, `id`) before indices are assigned.
     * @param anchors anchors in any order; rows from other sessions are ignored. When [segments] is
     * empty the target session is unknown, so pass [sessionId] to keep foreign rows out.
     */
    fun merge(
        segments: List<TranscriptSegment>,
        anchors: List<MediaAnchor>,
        sessionId: String? = segments.firstOrNull()?.sessionId,
    ): List<TimelineEntry> {
        val sortedSegments = segments.sortedWith(compareBy({ it.startSessionMs }, { it.endSessionMs }, { it.id }))
        val sortedAnchors = anchors
            .asSequence()
            .filter { sessionId == null || it.sessionId == sessionId }
            .filter { it.type == AnchorType.PHOTO || it.type == AnchorType.BOOKMARK }
            .sortedWith(compareBy({ it.offsetMs }, { it.id }))
            .toList()

        val entries = ArrayList<TimelineEntry>(sortedSegments.size + sortedAnchors.size)
        var segmentCursor = 0
        var anchorCursor = 0
        while (segmentCursor < sortedSegments.size || anchorCursor < sortedAnchors.size) {
            val segment = sortedSegments.getOrNull(segmentCursor)
            val anchor = sortedAnchors.getOrNull(anchorCursor)
            val segmentIsNext = when {
                anchor == null -> true
                segment == null -> false
                // Ties place the anchor first so a photo taken at the instant a sentence starts reads
                // as "the photo belongs to this sentence", matching the recording-time timeline.
                else -> segment.startSessionMs < anchor.offsetMs
            }
            if (segmentIsNext && segment != null) {
                entries += TimelineEntry.SegmentEntry(segment, segmentCursor)
                segmentCursor++
            } else if (anchor != null) {
                entries += TimelineEntry.AnchorEntry(anchor)
                anchorCursor++
            }
        }
        return entries
    }

    /** Lazy-list position of the segment whose authoritative index is [segmentIndex], or -1. */
    fun timelineIndexForSegment(entries: List<TimelineEntry>, segmentIndex: Int): Int {
        if (segmentIndex < 0) return -1
        return entries.indexOfFirst { it is TimelineEntry.SegmentEntry && it.segmentIndex == segmentIndex }
    }
}


