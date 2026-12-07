package com.audframe.app.feature.recording

import com.audframe.app.recording.RecordingStatus
import kotlin.math.abs

/** Pure state transitions for OLED locking, accessibility fallback and volume-key gating. */
class OledShieldLogic {
    var isActive: Boolean = false
        private set

    fun activate(status: RecordingStatus): Boolean {
        isActive = status == RecordingStatus.RECORDING || status == RecordingStatus.PAUSED
        return isActive
    }

    fun onRecordingStatusChanged(status: RecordingStatus) {
        if (status != RecordingStatus.RECORDING && status != RecordingStatus.PAUSED) isActive = false
    }

    fun unlock(): Boolean = isActive.also { if (it) isActive = false }

    fun canBlindCapture(status: RecordingStatus, requested: Boolean): Boolean =
        requested && !isActive && status == RecordingStatus.RECORDING
}

fun shouldUnlockOledShield(dragDistancePx: Float, trackWidthPx: Float): Boolean =
    trackWidthPx > 0f && dragDistancePx.coerceAtLeast(0f) / trackWidthPx >= OLED_UNLOCK_THRESHOLD

/** Rejected releases return zero, so the slider can animate smoothly back to its origin. */
fun settledOledDragProgress(dragDistancePx: Float, trackWidthPx: Float): Float =
    if (shouldUnlockOledShield(dragDistancePx, trackWidthPx)) 1f else 0f

/** Accumulates coarse scroll deltas and only emits a compact-state change after hysteresis. */
class FloatingNavScrollLogic(
    private val thresholdPx: Float = 72f,
    private val jitterTolerancePx: Float = 12f,
) {
    var compact: Boolean = false
        private set
    private var accumulatedPx = 0f
    private var awaitingOppositeDirection = false

    fun onScroll(deltaPx: Float): Boolean {
        val previous = compact
        if (awaitingOppositeDirection) {
            val movingTowardExpansion = compact && deltaPx < 0f
            val movingTowardCompaction = !compact && deltaPx > 0f
            if (!movingTowardExpansion && !movingTowardCompaction) return false
            awaitingOppositeDirection = false
        }
        accumulatedPx = when {
            deltaPx > 0f && accumulatedPx < 0f -> deltaPx
            deltaPx < 0f && accumulatedPx > 0f -> deltaPx
            else -> accumulatedPx + deltaPx
        }
        if (abs(accumulatedPx) <= jitterTolerancePx) return false
        if (accumulatedPx >= thresholdPx) {
            compact = true
            awaitingOppositeDirection = true
            accumulatedPx = 0f
        } else if (accumulatedPx <= -thresholdPx) {
            compact = false
            awaitingOppositeDirection = true
            accumulatedPx = 0f
        }
        return previous != compact
    }

    fun reset() {
        compact = false
        awaitingOppositeDirection = false
        accumulatedPx = 0f
    }
}

const val OLED_UNLOCK_THRESHOLD = 0.85f
