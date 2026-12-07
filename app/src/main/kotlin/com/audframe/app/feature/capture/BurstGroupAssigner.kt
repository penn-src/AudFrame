package com.audframe.app.feature.capture

import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.MediaAnchor
import java.util.UUID
import kotlin.math.abs

data class BurstGroupDecision(
    val burstGroupId: String?,
    val previousAnchorIdToUpdate: String? = null,
)

/** Assigns a photo to the nearest same-session photo when it falls inside the burst window. */
class BurstGroupAssigner(
    private val burstWindowMs: Long = DEFAULT_BURST_WINDOW_MS,
    private val groupIdFactory: () -> String = { UUID.randomUUID().toString() },
) {
    init {
        require(burstWindowMs >= 0L)
    }

    fun assign(
        newAnchorId: String,
        sessionId: String,
        offsetMs: Long,
        existingAnchors: List<MediaAnchor>,
    ): BurstGroupDecision {
        require(newAnchorId.isNotBlank())
        val previous = existingAnchors.asSequence()
            .filter {
                it.sessionId == sessionId && it.type == AnchorType.PHOTO &&
                    abs(offsetMs - it.offsetMs) <= burstWindowMs
            }
            .minWithOrNull(
                compareBy<MediaAnchor> { abs(offsetMs - it.offsetMs) }
                    .thenByDescending { it.offsetMs }
                    .thenBy { it.id },
            )
            ?: return BurstGroupDecision(null)

        val groupId = previous.burstGroupId
        return if (groupId != null) {
            BurstGroupDecision(groupId)
        } else {
            BurstGroupDecision(groupIdFactory(), previous.id)
        }
    }

    companion object {
        const val DEFAULT_BURST_WINDOW_MS: Long = 30_000L
    }
}
