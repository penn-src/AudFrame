package com.audframe.core.domain.timeline

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

data class ExifTimestampMetadata(
    val dateTimeOriginal: String? = null,
    val dateTimeDigitized: String? = null,
    val dateTime: String? = null,
    val offsetTimeOriginal: String? = null,
    val subSecTimeOriginal: String? = null,
)

data class AudioTimeWindow(
    val startEpochMs: Long,
    val endEpochMs: Long,
    val totalDurationMs: Long,
) {
    init {
        require(totalDurationMs >= 0L) { "totalDurationMs must not be negative" }
    }

    companion object {
        fun fromEndEpochMs(endEpochMs: Long, totalDurationMs: Long): AudioTimeWindow {
            val safeDuration = totalDurationMs.coerceAtLeast(0L)
            return AudioTimeWindow(
                startEpochMs = endEpochMs - safeDuration,
                endEpochMs = endEpochMs,
                totalDurationMs = safeDuration,
            )
        }

        fun fromStartEpochMs(startEpochMs: Long, totalDurationMs: Long): AudioTimeWindow {
            val safeDuration = totalDurationMs.coerceAtLeast(0L)
            return AudioTimeWindow(
                startEpochMs = startEpochMs,
                endEpochMs = startEpochMs + safeDuration,
                totalDurationMs = safeDuration,
            )
        }
    }
}

data class ExifAlignmentResult(
    val photoEpochMs: Long?,
    val offsetMs: Long,
    val matchedByExif: Boolean,
)

/**
 * Pure-JVM EXIF timestamp parser and timeline aligner.
 *
 * Aligns imported gallery photos onto an imported audio recording window `[startEpochMs, endEpochMs]`
 * while gracefully falling back to `offsetMs = 0L` when EXIF is absent or outside the window.
 */
object ExifTimelineAligner {

    const val DEFAULT_TRAILING_TOLERANCE_MS: Long = 5_000L
    const val DEFAULT_LEADING_TOLERANCE_MS: Long = 0L

    private val EXIF_LOCAL_FORMATTERS = listOf(
        DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss"),
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
        DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss.SSS"),
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS"),
    )

    fun parsePhotoEpochMs(
        metadata: ExifTimestampMetadata,
        fallbackZone: ZoneId = ZoneId.systemDefault(),
    ): Long? {
        val rawDateTime = sequenceOf(
            metadata.dateTimeOriginal,
            metadata.dateTimeDigitized,
            metadata.dateTime,
        ).mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }.firstOrNull() ?: return null

        val localDateTime = parseLocalDateTime(rawDateTime) ?: return null
        val zone: ZoneId = parseZoneOffsetOrNull(metadata.offsetTimeOriginal) ?: fallbackZone
        val baseEpochMs = ZonedDateTime.of(localDateTime, zone).toInstant().toEpochMilli()
        val subSecMillis = parseSubSecMillis(metadata.subSecTimeOriginal)
        return baseEpochMs + subSecMillis
    }

    fun align(
        metadata: ExifTimestampMetadata,
        window: AudioTimeWindow?,
        fallbackZone: ZoneId = ZoneId.systemDefault(),
        leadingToleranceMs: Long = DEFAULT_LEADING_TOLERANCE_MS,
        trailingToleranceMs: Long = DEFAULT_TRAILING_TOLERANCE_MS,
    ): ExifAlignmentResult {
        val photoEpochMs = parsePhotoEpochMs(metadata, fallbackZone)
        return alignEpochMs(
            photoEpochMs = photoEpochMs,
            window = window,
            leadingToleranceMs = leadingToleranceMs,
            trailingToleranceMs = trailingToleranceMs,
        )
    }

    fun alignEpochMs(
        photoEpochMs: Long?,
        window: AudioTimeWindow?,
        leadingToleranceMs: Long = DEFAULT_LEADING_TOLERANCE_MS,
        trailingToleranceMs: Long = DEFAULT_TRAILING_TOLERANCE_MS,
    ): ExifAlignmentResult {
        if (photoEpochMs == null || window == null || window.totalDurationMs <= 0L) {
            return ExifAlignmentResult(
                photoEpochMs = photoEpochMs,
                offsetMs = 0L,
                matchedByExif = false,
            )
        }
        val minEpoch = window.startEpochMs - leadingToleranceMs.coerceAtLeast(0L)
        val maxEpoch = window.endEpochMs + trailingToleranceMs.coerceAtLeast(0L)
        if (photoEpochMs !in minEpoch..maxEpoch) {
            return ExifAlignmentResult(
                photoEpochMs = photoEpochMs,
                offsetMs = 0L,
                matchedByExif = false,
            )
        }
        val offsetMs = clampManualOffset(
            offsetMs = photoEpochMs - window.startEpochMs,
            totalDurationMs = window.totalDurationMs,
        )
        return ExifAlignmentResult(
            photoEpochMs = photoEpochMs,
            offsetMs = offsetMs,
            matchedByExif = true,
        )
    }

    fun clampManualOffset(offsetMs: Long, totalDurationMs: Long): Long =
        offsetMs.coerceIn(0L, totalDurationMs.coerceAtLeast(0L))

    private fun parseLocalDateTime(raw: String): LocalDateTime? {
        for (formatter in EXIF_LOCAL_FORMATTERS) {
            try {
                return LocalDateTime.parse(raw, formatter)
            } catch (_: DateTimeParseException) {
                // Try next supported EXIF date pattern.
            }
        }
        return null
    }

    private fun parseZoneOffsetOrNull(raw: String?): ZoneOffset? {
        val trimmed = raw?.trim()?.takeIf(String::isNotEmpty) ?: return null
        return try {
            val normalized = when {
                trimmed.equals("Z", ignoreCase = true) -> "Z"
                trimmed.matches(Regex("[+-]\\d{4}")) -> "${trimmed.substring(0, 3)}:${trimmed.substring(3, 5)}"
                else -> trimmed
            }
            ZoneOffset.of(normalized)
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun parseSubSecMillis(raw: String?): Long {
        val digits = raw?.trim()?.filter(Character::isDigit).orEmpty()
        if (digits.isEmpty()) return 0L
        return digits.take(3).padEnd(3, '0').toLongOrNull() ?: 0L
    }
}
