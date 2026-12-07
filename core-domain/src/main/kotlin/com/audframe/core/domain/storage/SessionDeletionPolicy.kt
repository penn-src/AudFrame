package com.audframe.core.domain.storage

import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.SessionStatus

enum class SessionDeleteBlockReason {
    RECORDING_ACTIVE,
    RECOVERING,
    PROCESSING,
}

sealed interface SessionDeleteEligibility {
    data object Eligible : SessionDeleteEligibility

    data class Blocked(
        val reason: SessionDeleteBlockReason,
    ) : SessionDeleteEligibility
}

/**
 * Pure JVM policy deciding whether a recording session can be permanently deleted.
 *
 * Active capture, crash recovery, and running/enqueued AI pipeline work must finish or be stopped
 * before deleting session rows and files so writers never race with deletion.
 */
object SessionDeletionPolicy {

    fun evaluate(
        session: RecordingSession,
        workActive: Boolean = false,
    ): SessionDeleteEligibility = when {
        session.status == SessionStatus.RECORDING || session.status == SessionStatus.PAUSED ->
            SessionDeleteEligibility.Blocked(SessionDeleteBlockReason.RECORDING_ACTIVE)
        session.status == SessionStatus.RECOVERING ->
            SessionDeleteEligibility.Blocked(SessionDeleteBlockReason.RECOVERING)
        session.status == SessionStatus.PROCESSING || workActive ->
            SessionDeleteEligibility.Blocked(SessionDeleteBlockReason.PROCESSING)
        else -> SessionDeleteEligibility.Eligible
    }
}
