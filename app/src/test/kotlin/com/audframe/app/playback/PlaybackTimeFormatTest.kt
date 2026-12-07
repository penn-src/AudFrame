package com.audframe.app.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackTimeFormatTest {
    @Test fun `durations under one hour render MM SS for both current and total`() {
        assertEquals("00:00", PlaybackTimeFormat.format(0L, 59_999L))
        assertEquals("01:05", PlaybackTimeFormat.format(65_000L, 3_599_999L))
        assertEquals("59:59", PlaybackTimeFormat.format(3_599_999L, 3_599_999L))
    }

    @Test fun `one hour or more switches both sides to H MM SS`() {
        assertEquals("0:00:15", PlaybackTimeFormat.format(15_000L, 3_600_000L))
        assertEquals("1:00:00", PlaybackTimeFormat.format(3_600_000L, 3_600_000L))
        assertEquals("2:03:04", PlaybackTimeFormat.format(7_384_000L, 10_000_000L))
        assertEquals("124:09:59", PlaybackTimeFormat.format(446_999_000L, 900_000_000L))
    }

    @Test fun `negative values clamp to zero`() {
        assertEquals("00:00", PlaybackTimeFormat.format(-5L, 1_000L))
        assertEquals("0:00:00", PlaybackTimeFormat.format(-5L, 3_600_000L))
    }
}
