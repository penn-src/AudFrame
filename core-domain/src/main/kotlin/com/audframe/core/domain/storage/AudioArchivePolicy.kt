package com.audframe.core.domain.storage

import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.SessionStatus
import java.util.Locale

enum class ArchiveBlockReason {
    ALREADY_ARCHIVED,
    RECORDING_ACTIVE,
    PIPELINE_PROCESSING,
    NO_AUDIO_FILES,
}

sealed interface ArchiveEligibility {
    data class Eligible(
        val reclaimableBytes: Long,
        val audioFileCount: Int,
    ) : ArchiveEligibility

    data class Blocked(
        val reason: ArchiveBlockReason,
    ) : ArchiveEligibility
}

data class SessionAudioUsage(
    val session: RecordingSession,
    val audioBytes: Long,
    val audioFileCount: Int,
) {
    val eligibility: ArchiveEligibility
        get() = AudioArchivePolicy.evaluate(session, audioBytes, audioFileCount)
}

data class StorageOverview(
    val totalAudioBytes: Long,
    val archivableSessionCount: Int,
    val archivedSessionCount: Int,
    val items: List<SessionAudioUsage>,
) {
    val archivableItems: List<SessionAudioUsage>
        get() = items.filter { it.eligibility is ArchiveEligibility.Eligible }
}

/**
 * Pure JVM policy for audio-only archival (M4.3): evaluates eligibility, formats byte counts,
 * and aggregates per-session audio disk usage without touching Android or filesystem APIs.
 */
object AudioArchivePolicy {

    private const val KB_BYTES = 1_024L
    private const val MB_BYTES = 1_048_576L
    private const val GB_BYTES = 1_073_741_824L

    fun evaluate(
        session: RecordingSession,
        reclaimableBytes: Long,
        audioFileCount: Int,
    ): ArchiveEligibility = when {
        session.isAudioDeleted -> ArchiveEligibility.Blocked(ArchiveBlockReason.ALREADY_ARCHIVED)
        session.status == SessionStatus.RECORDING ||
            session.status == SessionStatus.PAUSED ||
            session.status == SessionStatus.RECOVERING ->
            ArchiveEligibility.Blocked(ArchiveBlockReason.RECORDING_ACTIVE)
        session.status == SessionStatus.PROCESSING ->
            ArchiveEligibility.Blocked(ArchiveBlockReason.PIPELINE_PROCESSING)
        audioFileCount <= 0 && reclaimableBytes <= 0L ->
            ArchiveEligibility.Blocked(ArchiveBlockReason.NO_AUDIO_FILES)
        else -> ArchiveEligibility.Eligible(
            reclaimableBytes = reclaimableBytes.coerceAtLeast(0L),
            audioFileCount = audioFileCount.coerceAtLeast(0),
        )
    }

    fun formatReclaimableSize(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe >= GB_BYTES -> String.format(Locale.US, "%.2f GB", safe / GB_BYTES.toDouble())
            safe >= MB_BYTES -> String.format(Locale.US, "%.1f MB", safe / MB_BYTES.toDouble())
            safe >= KB_BYTES -> String.format(Locale.US, "%.1f KB", safe / KB_BYTES.toDouble())
            else -> "$safe B"
        }
    }

    fun summarizeStorage(items: List<SessionAudioUsage>): StorageOverview {
        val sorted = items.sortedWith(
            compareByDescending<SessionAudioUsage> { it.audioBytes.coerceAtLeast(0L) }
                .thenByDescending { it.session.createdAtEpochMs },
        )
        var totalBytes = 0L
        var archivableCount = 0
        var archivedCount = 0
        for (item in sorted) {
            totalBytes += item.audioBytes.coerceAtLeast(0L)
            if (item.session.isAudioDeleted) {
                archivedCount++
            } else if (evaluate(item.session, item.audioBytes, item.audioFileCount) is ArchiveEligibility.Eligible) {
                archivableCount++
            }
        }
        return StorageOverview(
            totalAudioBytes = totalBytes,
            archivableSessionCount = archivableCount,
            archivedSessionCount = archivedCount,
            items = sorted,
        )
    }
}
