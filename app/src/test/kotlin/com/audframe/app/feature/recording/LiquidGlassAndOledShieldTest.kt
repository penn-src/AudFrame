package com.audframe.app.feature.recording

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import com.audframe.app.recording.RecordingStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidGlassAndOledShieldTest {
    @Test fun `only active recording states can activate shield`() {
        val logic = OledShieldLogic()
        assertFalse(logic.activate(RecordingStatus.IDLE))
        assertTrue(logic.activate(RecordingStatus.RECORDING))
        assertTrue(logic.activate(RecordingStatus.PAUSED))
        logic.onRecordingStatusChanged(RecordingStatus.ERROR)
        assertFalse(logic.isActive)
        assertFalse(logic.activate(RecordingStatus.STOPPED))
    }

    @Test fun `unlock uses exact threshold and rejected release resets`() {
        assertFalse(shouldUnlockOledShield(84.9f, 100f))
        assertEquals(0f, settledOledDragProgress(84.9f, 100f), 0f)
        assertTrue(shouldUnlockOledShield(85f, 100f))
        assertEquals(1f, settledOledDragProgress(100f, 100f), 0f)
        assertFalse(shouldUnlockOledShield(100f, 0f))
        val logic = OledShieldLogic()
        logic.activate(RecordingStatus.PAUSED)
        assertTrue(logic.unlock())
        assertFalse(logic.isActive)
    }

    @Test fun `blind capture is always blocked behind shield`() {
        val logic = OledShieldLogic()
        assertTrue(logic.canBlindCapture(RecordingStatus.RECORDING, requested = true))
        logic.activate(RecordingStatus.RECORDING)
        assertFalse(logic.canBlindCapture(RecordingStatus.RECORDING, requested = true))
        logic.unlock()
        assertTrue(logic.canBlindCapture(RecordingStatus.RECORDING, requested = true))
        assertFalse(logic.canBlindCapture(RecordingStatus.PAUSED, requested = true))
    }

    @Test fun `nested scroll compacts when browsing down and expands when returning up`() {
        val logic = FloatingNavScrollLogic(thresholdPx = 72f, jitterTolerancePx = 12f)
        var callbackCount = 0
        val connection = floatingNavNestedScrollConnection(logic) { compact ->
            callbackCount++
            assertEquals(logic.compact, compact)
        }

        connection.onPostScroll(Offset(0f, -80f), Offset.Zero, NestedScrollSource.UserInput)
        assertTrue(logic.compact)
        connection.onPostScroll(Offset(0f, 80f), Offset.Zero, NestedScrollSource.UserInput)
        assertFalse(logic.compact)
        assertEquals(2, callbackCount)
    }

    @Test fun `nav ignores jitter compacts down and expands up`() {
        val logic = FloatingNavScrollLogic(thresholdPx = 72f, jitterTolerancePx = 12f)
        assertFalse(logic.onScroll(10f))
        assertFalse(logic.compact)
        assertTrue(logic.onScroll(70f))
        assertTrue(logic.compact)
        assertFalse(logic.onScroll(-8f))
        assertTrue(logic.compact)
        assertTrue(logic.onScroll(-70f))
        assertFalse(logic.compact)
    }

    @Test fun `nav reversals and threshold are stable`() {
        val logic = FloatingNavScrollLogic()
        logic.onScroll(50f)
        logic.onScroll(-20f)
        assertFalse(logic.compact)
        logic.onScroll(-80f)
        assertFalse(logic.compact)
        repeat(10) { logic.onScroll(3f) }
        assertFalse(logic.compact)
        logic.onScroll(60f)
        assertTrue(logic.compact)
    }
}
