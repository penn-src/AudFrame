package com.audframe.core.domain.timeline

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class ExifTimelineAlignerTest {

    private val shanghai = ZoneId.of("Asia/Shanghai")

    @Test
    fun `parses EXIF datetime with explicit offset and subseconds`() {
        val metadata = ExifTimestampMetadata(
            dateTimeOriginal = "2026:12:04 19:35:12",
            offsetTimeOriginal = "+08:00",
            subSecTimeOriginal = "45",
        )
        val parsed = ExifTimelineAligner.parsePhotoEpochMs(metadata, fallbackZone = ZoneId.of("UTC"))
        val expected = ZonedDateTime.of(2026, 12, 4, 19, 35, 12, 450_000_000, ZoneId.of("+08:00"))
            .toInstant().toEpochMilli()
        assertEquals(expected, parsed)
    }

    @Test
    fun `falls back to digitized or datetime and fallback zone when offset missing`() {
        val metadata = ExifTimestampMetadata(
            dateTimeOriginal = null,
            dateTimeDigitized = "2026:12:04 20:00:00",
            dateTime = "2026:12:04 20:01:00",
        )
        val parsed = ExifTimelineAligner.parsePhotoEpochMs(metadata, fallbackZone = shanghai)
        val expected = ZonedDateTime.of(2026, 12, 4, 20, 0, 0, 0, shanghai).toInstant().toEpochMilli()
        assertEquals(expected, parsed)

        assertNull(ExifTimelineAligner.parsePhotoEpochMs(ExifTimestampMetadata(), fallbackZone = shanghai))
        assertNull(ExifTimelineAligner.parsePhotoEpochMs(ExifTimestampMetadata(dateTimeOriginal = "invalid"), fallbackZone = shanghai))
    }

    @Test
    fun `aligns photo falling inside audio window and clamps trailing tolerance`() {
        val audioStart = ZonedDateTime.of(2026, 12, 4, 19, 30, 0, 0, shanghai).toInstant().toEpochMilli()
        val durationMs = 300_000L // 5 minutes
        val window = AudioTimeWindow.fromStartEpochMs(audioStart, durationMs)

        // Photo taken 90s into recording
        val inside = ExifTimelineAligner.align(
            ExifTimestampMetadata(dateTimeOriginal = "2026:12:04 19:31:30", offsetTimeOriginal = "+08:00"),
            window = window,
            fallbackZone = shanghai,
        )
        assertTrue(inside.matchedByExif)
        assertEquals(90_000L, inside.offsetMs)
        assertNotNull(inside.photoEpochMs)

        // Photo taken 3s after audio end -> within 5000ms tail tolerance, clamped to totalDurationMs
        val trailing = ExifTimelineAligner.align(
            ExifTimestampMetadata(dateTimeOriginal = "2026:12:04 19:35:03", offsetTimeOriginal = "+08:00"),
            window = window,
            fallbackZone = shanghai,
        )
        assertTrue(trailing.matchedByExif)
        assertEquals(durationMs, trailing.offsetMs)
    }

    @Test
    fun `photo outside audio window or without EXIF defaults to 0ms with matchedByExif false`() {
        val audioEnd = ZonedDateTime.of(2026, 12, 4, 19, 35, 0, 0, shanghai).toInstant().toEpochMilli()
        val window = AudioTimeWindow.fromEndEpochMs(endEpochMs = audioEnd, totalDurationMs = 300_000L)

        // Too early (1 hour before)
        val tooEarly = ExifTimelineAligner.align(
            ExifTimestampMetadata(dateTimeOriginal = "2026:12:04 18:30:00", offsetTimeOriginal = "+08:00"),
            window = window,
            fallbackZone = shanghai,
        )
        assertFalse(tooEarly.matchedByExif)
        assertEquals(0L, tooEarly.offsetMs)

        // Too late (+10 seconds > 5000ms tolerance)
        val tooLate = ExifTimelineAligner.align(
            ExifTimestampMetadata(dateTimeOriginal = "2026:12:04 19:35:10", offsetTimeOriginal = "+08:00"),
            window = window,
            fallbackZone = shanghai,
        )
        assertFalse(tooLate.matchedByExif)
        assertEquals(0L, tooLate.offsetMs)

        // Missing EXIF
        val noExif = ExifTimelineAligner.align(
            ExifTimestampMetadata(),
            window = window,
            fallbackZone = shanghai,
        )
        assertFalse(noExif.matchedByExif)
        assertEquals(0L, noExif.offsetMs)
        assertNull(noExif.photoEpochMs)
    }

    @Test
    fun `clampManualOffset and realignAfterWindowChange work cleanly`() {
        assertEquals(0L, ExifTimelineAligner.clampManualOffset(-500L, 120_000L))
        assertEquals(60_000L, ExifTimelineAligner.clampManualOffset(60_000L, 120_000L))
        assertEquals(120_000L, ExifTimelineAligner.clampManualOffset(180_000L, 120_000L))

        val base = ZonedDateTime.of(2026, 12, 4, 10, 0, 0, 0, shanghai).toInstant().toEpochMilli()
        val updatedWindow = AudioTimeWindow.fromStartEpochMs(base, 300_000L)
        val realigned = ExifTimelineAligner.alignEpochMs(
            photoEpochMs = base + 42_500L,
            window = updatedWindow,
        )
        assertTrue(realigned.matchedByExif)
        assertEquals(42_500L, realigned.offsetMs)
    }
}
