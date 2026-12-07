package com.audframe.core.domain.storage

import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.SessionStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SessionDeletionPolicyTest {

    private fun session(
        id: String = "s1",
        status: SessionStatus = SessionStatus.COMPLETED,
        isAudioDeleted: Boolean = false,
    ) = RecordingSession(
        id = id,
        title = "Session $id",
        scenePresetId = "tutoring",
        status = status,
        createdAtEpochMs = 1_000L,
        isAudioDeleted = isAudioDeleted,
    )

    @Test
    fun `evaluate blocks recording and paused sessions as RECORDING_ACTIVE`() {
        listOf(SessionStatus.RECORDING, SessionStatus.PAUSED).forEach { status ->
            listOf(false, true).forEach { workActive ->
                assertEquals(
                    SessionDeleteEligibility.Blocked(SessionDeleteBlockReason.RECORDING_ACTIVE),
                    SessionDeletionPolicy.evaluate(session(status = status), workActive = workActive),
                    "Expected RECORDING_ACTIVE block for $status (workActive=$workActive)",
                )
            }
        }
    }

    @Test
    fun `evaluate blocks recovering sessions as RECOVERING`() {
        listOf(false, true).forEach { workActive ->
            assertEquals(
                SessionDeleteEligibility.Blocked(SessionDeleteBlockReason.RECOVERING),
                SessionDeletionPolicy.evaluate(session(status = SessionStatus.RECOVERING), workActive = workActive),
            )
        }
    }

    @Test
    fun `evaluate blocks processing sessions or active work as PROCESSING`() {
        assertEquals(
            SessionDeleteEligibility.Blocked(SessionDeleteBlockReason.PROCESSING),
            SessionDeletionPolicy.evaluate(session(status = SessionStatus.PROCESSING), workActive = false),
        )
        assertEquals(
            SessionDeleteEligibility.Blocked(SessionDeleteBlockReason.PROCESSING),
            SessionDeletionPolicy.evaluate(session(status = SessionStatus.PROCESSING), workActive = true),
        )
        listOf(SessionStatus.RECORDED, SessionStatus.COMPLETED, SessionStatus.FAILED).forEach { status ->
            assertEquals(
                SessionDeleteEligibility.Blocked(SessionDeleteBlockReason.PROCESSING),
                SessionDeletionPolicy.evaluate(session(status = status), workActive = true),
                "Expected PROCESSING block when workActive=true for $status",
            )
        }
    }

    @Test
    fun `evaluate allows recorded completed and failed sessions regardless of isAudioDeleted`() {
        listOf(SessionStatus.RECORDED, SessionStatus.COMPLETED, SessionStatus.FAILED).forEach { status ->
            listOf(false, true).forEach { isAudioDeleted ->
                assertEquals(
                    SessionDeleteEligibility.Eligible,
                    SessionDeletionPolicy.evaluate(
                        session = session(status = status, isAudioDeleted = isAudioDeleted),
                        workActive = false,
                    ),
                    "Expected Eligible for $status (isAudioDeleted=$isAudioDeleted)",
                )
            }
        }
    }
}
