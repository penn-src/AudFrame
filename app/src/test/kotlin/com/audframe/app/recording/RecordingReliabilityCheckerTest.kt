package com.audframe.app.recording

import android.content.ActivityNotFoundException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingReliabilityCheckerTest {
    @Test fun `vendors including sub brands are classified`() {
        val cases = mapOf(
            "Xiaomi" to RomVendor.MIUI_HYPEROS, "Redmi" to RomVendor.MIUI_HYPEROS,
            "OPPO" to RomVendor.COLOR_OS, "OnePlus" to RomVendor.COLOR_OS,
            "vivo" to RomVendor.ORIGIN_OS, "iQOO" to RomVendor.ORIGIN_OS,
            "HUAWEI" to RomVendor.HARMONY_EMUI_MAGIC, "HONOR" to RomVendor.HARMONY_EMUI_MAGIC,
            "samsung" to RomVendor.SAMSUNG_ONE_UI, "google" to RomVendor.GENERIC_ANDROID,
        )
        cases.forEach { (brand, expected) -> assertEquals(expected, RomVendorClassifier.classify(brand, brand)) }
    }

    @Test fun `api 33 requires notification permission and battery whitelist`() {
        val ready = RecordingReliabilityChecker.evaluate(true, true, true, RomVendor.MIUI_HYPEROS, 35)
        assertTrue(ready.isReadyForLongRecording)
        assertFalse(RecordingReliabilityChecker.evaluate(true, false, true, RomVendor.MIUI_HYPEROS, 33).isReadyForLongRecording)
        assertFalse(RecordingReliabilityChecker.evaluate(true, true, false, RomVendor.MIUI_HYPEROS, 33).isReadyForLongRecording)
    }

    @Test fun `before api 33 notification permission is not required`() {
        assertTrue(RecordingReliabilityChecker.evaluate(true, false, true, RomVendor.GENERIC_ANDROID, 32).isReadyForLongRecording)
        assertFalse(RecordingReliabilityChecker.evaluate(false, false, true, RomVendor.GENERIC_ANDROID, 32).isReadyForLongRecording)
    }

    @Test fun `launchFirstSupportedIntent falls back across SecurityException and ActivityNotFoundException`() {
        val tried = mutableListOf<String>()
        val candidates = listOf("request_dialog", "optimization_list", "app_details")

        val launched = launchFirstSupportedIntent(candidates) { action ->
            tried += action
            when (action) {
                "request_dialog" -> throw SecurityException("OEM blocked direct dialog")
                "optimization_list" -> throw ActivityNotFoundException("No list screen")
                "app_details" -> Unit
            }
        }

        assertTrue(launched)
        assertEquals(listOf("request_dialog", "optimization_list", "app_details"), tried)
    }

    @Test fun `launchFirstSupportedIntent stops at first succeeding candidate`() {
        val tried = mutableListOf<String>()
        val launched = launchFirstSupportedIntent(listOf("request_dialog", "optimization_list", "app_details")) { action ->
            tried += action
        }

        assertTrue(launched)
        assertEquals(listOf("request_dialog"), tried)
    }

    @Test fun `launchFirstSupportedIntent returns false only when every candidate fails`() {
        val launched = launchFirstSupportedIntent(listOf("a", "b")) {
            throw ActivityNotFoundException("missing")
        }
        assertFalse(launched)
    }
}
