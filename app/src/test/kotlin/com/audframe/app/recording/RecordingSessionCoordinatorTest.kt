package com.audframe.app.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class RecordingSessionCoordinatorTest {
    @Test fun `lifecycle action does not block service caller`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        val coordinator = RecordingSessionCoordinator(
            start = {
                entered.countDown()
                assertTrue(release.await(2, TimeUnit.SECONDS))
                RecordingActionResult.RECORDING
            },
            pause = { RecordingActionResult.PAUSED },
            resume = { RecordingActionResult.RECORDING },
            stop = { RecordingActionResult.STOPPED },
            commandExecutor = executor::execute,
        )
        val caller = Executors.newSingleThreadExecutor()
        try {
            val returned = caller.submit<Boolean> {
                coordinator.dispatch(RecordingServiceAction.START)
            }
            assertTrue(returned.get(250, TimeUnit.MILLISECONDS))
            assertTrue(entered.await(1, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            caller.shutdownNow()
            executor.shutdownNow()
        }
    }

    @Test fun `actions are serialized and destruction cleans up paused session`() {
        val events = mutableListOf<String>()
        val executor = Executors.newSingleThreadExecutor()
        val coordinator = RecordingSessionCoordinator(
            start = { events += "start"; RecordingActionResult.RECORDING },
            pause = { events += "pause"; RecordingActionResult.PAUSED },
            resume = { events += "resume"; RecordingActionResult.RECORDING },
            stop = { events += "stop"; RecordingActionResult.STOPPED },
            destroy = { events += "destroy" },
            commandExecutor = executor::execute,
        )
        try {
            coordinator.dispatch(RecordingServiceAction.START)
            coordinator.dispatch(RecordingServiceAction.PAUSE)
            coordinator.dispatch(RecordingServiceAction.RESUME)
            coordinator.dispatch(RecordingServiceAction.STOP)
            coordinator.dispatch(RecordingServiceAction.DESTROY)
            executor.shutdown()
            assertTrue(executor.awaitTermination(2, TimeUnit.SECONDS))
            assertEquals(listOf("start", "pause", "resume", "stop", "destroy"), events)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test fun `duplicate start and destroy are idempotent`() {
        var starts = 0
        var destroys = 0
        val coordinator = RecordingSessionCoordinator(
            start = { starts++; RecordingActionResult.RECORDING },
            pause = { RecordingActionResult.PAUSED },
            resume = { RecordingActionResult.RECORDING },
            stop = { RecordingActionResult.STOPPED },
            destroy = { destroys++ },
            commandExecutor = Runnable::run,
        )
        assertTrue(coordinator.dispatch(RecordingServiceAction.START))
        assertFalse(coordinator.dispatch(RecordingServiceAction.START))
        assertTrue(coordinator.dispatch(RecordingServiceAction.DESTROY))
        assertFalse(coordinator.dispatch(RecordingServiceAction.DESTROY))
        assertEquals(1, starts)
        assertEquals(1, destroys)
    }

    @Test fun `failed lifecycle action cleans media before reporting error`() {
        val events = mutableListOf<String>()
        val coordinator = RecordingSessionCoordinator(
            start = { events += "start"; throw IllegalStateException("codec") },
            pause = { RecordingActionResult.PAUSED },
            resume = { RecordingActionResult.RECORDING },
            stop = { events += "cleanup"; RecordingActionResult.STOPPED },
            onFailure = { events += "reported" },
            commandExecutor = Runnable::run,
        )

        assertTrue(coordinator.dispatch(RecordingServiceAction.START))
        assertEquals(listOf("start", "cleanup", "reported"), events)
        assertFalse(coordinator.isActive)
        assertFalse(coordinator.shouldHoldWakeLock)
    }

    @Test fun `destroy retries cleanup after stop failure`() {
        val events = mutableListOf<String>()
        var cleanupAttempts = 0
        val coordinator = RecordingSessionCoordinator(
            start = { RecordingActionResult.RECORDING },
            pause = { RecordingActionResult.PAUSED },
            resume = { RecordingActionResult.RECORDING },
            stop = {
                cleanupAttempts++
                if (cleanupAttempts <= 2) throw IllegalStateException("media cleanup")
                RecordingActionResult.STOPPED
            },
            destroy = { events += "destroy cleanup" },
            onFailure = { events += "reported" },
            onDestroyed = { events += "lock released" },
            commandExecutor = Runnable::run,
        )

        coordinator.dispatch(RecordingServiceAction.START)
        coordinator.dispatch(RecordingServiceAction.STOP)
        assertTrue(coordinator.isActive)
        assertTrue(coordinator.dispatch(RecordingServiceAction.DESTROY))
        assertEquals(listOf("reported", "destroy cleanup", "lock released"), events)
    }

    @Test fun `wake lock is not reacquired by paused notification updates`() {
        val coordinator = RecordingSessionCoordinator(
            start = { RecordingActionResult.RECORDING },
            pause = { RecordingActionResult.PAUSED },
            resume = { RecordingActionResult.RECORDING },
            stop = { RecordingActionResult.STOPPED },
            commandExecutor = Runnable::run,
        )
        assertTrue(coordinator.dispatch(RecordingServiceAction.START))
        assertTrue(coordinator.shouldHoldWakeLock)
        assertTrue(coordinator.dispatch(RecordingServiceAction.PAUSE))
        assertFalse(coordinator.shouldHoldWakeLock)
        assertTrue(coordinator.dispatch(RecordingServiceAction.UPDATE))
        assertFalse(coordinator.shouldHoldWakeLock)
        assertTrue(coordinator.dispatch(RecordingServiceAction.RESUME))
        assertTrue(coordinator.shouldHoldWakeLock)
        assertTrue(coordinator.dispatch(RecordingServiceAction.STOP))
        assertFalse(coordinator.shouldHoldWakeLock)
    }

    @Test fun `next chunk index advances after pause and split`() {
        var index = 0
        assertEquals(0, index)
        index = nextRecordingChunkIndex(index, RecordingChunkBoundary.PAUSE)
        assertEquals(1, index)
        index = nextRecordingChunkIndex(index, RecordingChunkBoundary.VAD_SPLIT)
        assertEquals(2, index)
    }

}
