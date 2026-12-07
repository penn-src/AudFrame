package com.audframe.app.recording

import kotlinx.coroutines.CancellationException

internal enum class RecordingServiceAction { START, PAUSE, RESUME, STOP, UPDATE, DESTROY }

internal enum class RecordingActionResult { RECORDING, PAUSED, STOPPED, UNCHANGED }

internal enum class RecordingChunkBoundary { PAUSE, VAD_SPLIT }

internal fun nextRecordingChunkIndex(currentIndex: Int, boundary: RecordingChunkBoundary): Int {
    require(currentIndex >= 0) { "Chunk index must not be negative" }
    return when (boundary) {
        RecordingChunkBoundary.PAUSE,
        RecordingChunkBoundary.VAD_SPLIT,
        -> Math.addExact(currentIndex, 1)
    }
}

/**
 * Serializes blocking media lifecycle calls away from the Android main thread. Wake-lock intent is
 * changed synchronously so a paused notification update cannot accidentally reacquire it.
 */
internal class RecordingSessionCoordinator(
    private val start: () -> RecordingActionResult,
    private val pause: () -> RecordingActionResult,
    private val resume: () -> RecordingActionResult,
    private val stop: () -> RecordingActionResult,
    private val destroy: () -> Unit = { stop() },
    private val onFailure: (Throwable) -> Unit = {},
    private val onDestroyed: () -> Unit = {},
    private val commandExecutor: (Runnable) -> Unit,
) {
    private val lock = Any()
    private var active = false
    private var destroyed = false

    @Volatile
    var shouldHoldWakeLock: Boolean = false
        private set

    val isActive: Boolean get() = synchronized(lock) { active }

    fun dispatch(action: RecordingServiceAction): Boolean {
        val command: () -> Unit = synchronized(lock) {
            when (action) {
                RecordingServiceAction.START -> {
                    if (active || destroyed) return false
                    active = true
                    shouldHoldWakeLock = true
                    { start() }
                }
                RecordingServiceAction.PAUSE -> {
                    if (!active) return false
                    shouldHoldWakeLock = false
                    { pause() }
                }
                RecordingServiceAction.RESUME -> {
                    if (!active) return false
                    shouldHoldWakeLock = true
                    { resume() }
                }
                RecordingServiceAction.STOP -> {
                    if (!active) return false
                    active = false
                    shouldHoldWakeLock = false
                    { stop() }
                }
                RecordingServiceAction.UPDATE -> return active
                RecordingServiceAction.DESTROY -> {
                    if (destroyed) return false
                    destroyed = true
                    active = false
                    shouldHoldWakeLock = false
                    { destroy() }
                }
            }
        }
        try {
            commandExecutor {
                try {
                    command()
                } catch (e: CancellationException) {
                    try {
                        stop()
                    } catch (cleanupFailure: Throwable) {
                        e.addSuppressed(cleanupFailure)
                    }
                    synchronized(lock) {
                        active = false
                        shouldHoldWakeLock = false
                    }
                    throw e
                } catch (t: Throwable) {
                    val cleanupSucceeded = try {
                        stop()
                        true
                    } catch (cleanupFailure: Throwable) {
                        t.addSuppressed(cleanupFailure)
                        false
                    }
                    synchronized(lock) {
                        active = !cleanupSucceeded
                        shouldHoldWakeLock = false
                    }
                    onFailure(t)
                } finally {
                    if (action == RecordingServiceAction.DESTROY) onDestroyed()
                }
            }
            return true
        } catch (t: Throwable) {
            synchronized(lock) {
                active = false
                shouldHoldWakeLock = false
            }
            throw t
        }
    }

    /** Permits a later foreground-service start after this service instance was destroyed. */
    fun resetAfterDestroy() {
        synchronized(lock) { destroyed = false }
    }
}
