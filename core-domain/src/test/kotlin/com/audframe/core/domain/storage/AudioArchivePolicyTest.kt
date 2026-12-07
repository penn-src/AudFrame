package com.audframe.core.domain.storage

import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.SessionStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AudioArchivePolicyTest {

    private fun session(
        id: String = "s1",
        status: SessionStatus = SessionStatus.COMPLETED,
        isAudioDeleted: Boolean = false,
        createdAtEpochMs: Long = 1_000L,
    ) = RecordingSession(
        id = id,
        title = "Session $id",
        scenePresetId = "tutoring",
        status = status,
        createdAtEpochMs = createdAtEpochMs,
        isAudioDeleted = isAudioDeleted,
    )

    @Test
    fun `evaluate blocks already archived sessions regardless of status or residual bytes`() {
        val result = AudioArchivePolicy.evaluate(
            session = session(status = SessionStatus.COMPLETED, isAudioDeleted = true),
            reclaimableBytes = 10_000L,
            audioFileCount = 2,
        )
        assertEquals(ArchiveEligibility.Blocked(ArchiveBlockReason.ALREADY_ARCHIVED), result)
    }

    @Test
    fun `evaluate blocks active recording paused and recovering sessions`() {
        listOf(SessionStatus.RECORDING, SessionStatus.PAUSED, SessionStatus.RECOVERING).forEach { status ->
            val result = AudioArchivePolicy.evaluate(
                session = session(status = status),
                reclaimableBytes = 4_096L,
                audioFileCount = 1,
            )
            assertEquals(
                ArchiveEligibility.Blocked(ArchiveBlockReason.RECORDING_ACTIVE),
                result,
                "Expected RECORDING_ACTIVE block for $status",
            )
        }
    }

    @Test
    fun `evaluate blocks processing sessions`() {
        val result = AudioArchivePolicy.evaluate(
            session = session(status = SessionStatus.PROCESSING),
            reclaimableBytes = 8_192L,
            audioFileCount = 3,
        )
        assertEquals(ArchiveEligibility.Blocked(ArchiveBlockReason.PIPELINE_PROCESSING), result)
    }

    @Test
    fun `evaluate blocks when no audio files and zero bytes exist`() {
        val result = AudioArchivePolicy.evaluate(
            session = session(status = SessionStatus.COMPLETED),
            reclaimableBytes = 0L,
            audioFileCount = 0,
        )
        assertEquals(ArchiveEligibility.Blocked(ArchiveBlockReason.NO_AUDIO_FILES), result)
    }

    @Test
    fun `evaluate allows recorded completed and failed sessions when audio files exist`() {
        listOf(SessionStatus.RECORDED, SessionStatus.COMPLETED, SessionStatus.FAILED).forEach { status ->
            val result = AudioArchivePolicy.evaluate(
                session = session(status = status),
                reclaimableBytes = 2_097_152L,
                audioFileCount = 4,
            )
            assertEquals(ArchiveEligibility.Eligible(reclaimableBytes = 2_097_152L, audioFileCount = 4), result)
        }
    }

    @Test
    fun `evaluate clamps negative reclaimable bytes in eligible result`() {
        val result = AudioArchivePolicy.evaluate(
            session = session(status = SessionStatus.RECORDED),
            reclaimableBytes = -5L,
            audioFileCount = 1,
        )
        assertEquals(ArchiveEligibility.Eligible(reclaimableBytes = 0L, audioFileCount = 1), result)
    }

    @Test
    fun `formatReclaimableSize formats non-negative B KB MB GB in US locale`() {
        assertEquals("0 B", AudioArchivePolicy.formatReclaimableSize(-128L))
        assertEquals("0 B", AudioArchivePolicy.formatReclaimableSize(0L))
        assertEquals("512 B", AudioArchivePolicy.formatReclaimableSize(512L))
        assertEquals("1023 B", AudioArchivePolicy.formatReclaimableSize(1_023L))
        assertEquals("1.0 KB", AudioArchivePolicy.formatReclaimableSize(1_024L))
        assertEquals("1.5 KB", AudioArchivePolicy.formatReclaimableSize(1_536L))
        assertEquals("1.0 MB", AudioArchivePolicy.formatReclaimableSize(1_048_576L))
        assertEquals("12.5 MB", AudioArchivePolicy.formatReclaimableSize(13_107_200L))
        assertEquals("1.00 GB", AudioArchivePolicy.formatReclaimableSize(1_073_741_824L))
        assertEquals("2.50 GB", AudioArchivePolicy.formatReclaimableSize(2_684_354_560L))
    }

    @Test
    fun `summarizeStorage aggregates totals counts and sorts by audioBytes desc then createdAt desc`() {
        val items = listOf(
            SessionAudioUsage(session("s-old-tie", createdAtEpochMs = 100L), audioBytes = 1_000L, audioFileCount = 1),
            SessionAudioUsage(session("s-archived", isAudioDeleted = true, createdAtEpochMs = 500L), audioBytes = 0L, audioFileCount = 0),
            SessionAudioUsage(session("s-big", createdAtEpochMs = 200L), audioBytes = 5_000L, audioFileCount = 2),
            SessionAudioUsage(session("s-new-tie", createdAtEpochMs = 300L), audioBytes = 1_000L, audioFileCount = 1),
            SessionAudioUsage(session("s-recording", status = SessionStatus.RECORDING, createdAtEpochMs = 400L), audioBytes = 2_000L, audioFileCount = 1),
        )

        val overview = AudioArchivePolicy.summarizeStorage(items)

        assertEquals(9_000L, overview.totalAudioBytes)
        assertEquals(3, overview.archivableSessionCount)
        assertEquals(1, overview.archivedSessionCount)
        assertEquals(
            listOf("s-big", "s-recording", "s-new-tie", "s-old-tie", "s-archived"),
            overview.items.map { it.session.id },
        )
        assertTrue(overview.archivableItems.map { it.session.id } == listOf("s-big", "s-new-tie", "s-old-tie"))
    }
}
