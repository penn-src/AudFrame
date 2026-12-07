package com.audframe.core.domain.timeline

import com.audframe.core.domain.model.TranscriptSegment

/** Pure playback-anchor calculations shared by transcript, notes and photo UI. */
object TranscriptPlaybackLocator {
    const val DEFAULT_CITATION_REWIND_MS = 3_000L
    const val DEFAULT_PHOTO_REWIND_MS = 12_000L

    /**
     * Returns the index containing `sessionMs` in `[start, end)`. In a silence gap,
     * returns the nearest preceding segment; before the first segment, returns -1.
     * Input is the chronologically sorted transcript exposed by the DAO. O(log N).
     */
    fun findActiveSegmentIndex(segments: List<TranscriptSegment>, sessionMs: Long): Int {
        if (segments.isEmpty() || sessionMs < segments.first().startSessionMs) return -1
        var low = 0
        var high = segments.lastIndex
        var preceding = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (segments[mid].startSessionMs <= sessionMs) {
                preceding = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        if (preceding < 0) return -1
        val candidate = segments[preceding]
        if (sessionMs < candidate.endSessionMs) return preceding
        val next = segments.getOrNull(preceding + 1)
        return if (next != null && sessionMs >= next.startSessionMs && sessionMs < next.endSessionMs) {
            preceding + 1
        } else {
            preceding
        }
    }

    fun computeCitationSeekTarget(
        timeMap: SessionTimeMap,
        targetMs: Long,
        rewindBufferMs: Long = DEFAULT_CITATION_REWIND_MS,
    ): Long = timeMap.applyRewindBuffer(targetMs, rewindBufferMs)

    fun computePhotoSeekTarget(
        timeMap: SessionTimeMap,
        photoOffsetMs: Long,
        rewindBufferMs: Long = DEFAULT_PHOTO_REWIND_MS,
    ): Long = timeMap.applyRewindBuffer(photoOffsetMs, rewindBufferMs)
}
