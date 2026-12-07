package com.audframe.app.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioInputRouteClassifierTest {
    private fun device(id: Int, type: Int, channels: Int = 1) = InputDeviceCandidate(
        deviceId = id, productName = "Mic $id", deviceType = type, maxChannelCount = channels,
    )

    @Test fun `external inputs follow usb wired bluetooth builtin priority`() {
        val usb = device(8, AudioInputDeviceTypes.TYPE_USB_DEVICE, 2)
        val wired = device(7, AudioInputDeviceTypes.TYPE_WIRED_HEADSET, 2)
        val bluetooth = device(6, AudioInputDeviceTypes.TYPE_BLUETOOTH_SCO)
        val builtin = device(5, AudioInputDeviceTypes.TYPE_BUILTIN_MIC)
        val candidates = listOf(builtin, bluetooth, wired, usb)
        assertEquals(usb, AudioInputRouteClassifier.pickPreferredInput(candidates))
        assertEquals(wired, AudioInputRouteClassifier.pickPreferredInput(candidates - usb))
        assertEquals(bluetooth, AudioInputRouteClassifier.pickPreferredInput(candidates - usb - wired))
        assertEquals(builtin, AudioInputRouteClassifier.pickPreferredInput(listOf(builtin)))
    }

    @Test fun `usb headset ble headset and stereo capability are recognized`() {
        assertEquals(AudioInputRouteType.USB_MIC, AudioInputRouteClassifier.routeTypeFor(AudioInputDeviceTypes.TYPE_USB_HEADSET))
        assertEquals(AudioInputRouteType.BLUETOOTH_MIC, AudioInputRouteClassifier.routeTypeFor(AudioInputDeviceTypes.TYPE_BLE_HEADSET))
        assertTrue(AudioInputRouteClassifier.supportsStereo(device(1, AudioInputDeviceTypes.TYPE_USB_DEVICE, 2)))
        assertFalse(AudioInputRouteClassifier.supportsStereo(device(1, AudioInputDeviceTypes.TYPE_USB_DEVICE, 1)))
    }

    @Test fun `hot plug changes are distinguished from capability refresh`() {
        val before = AudioInputRouteState(1, AudioInputRouteType.USB_MIC, "USB", true)
        assertEquals(AudioRouteChange.INITIAL, AudioInputRouteClassifier.resolveChange(null, before))
        assertEquals(AudioRouteChange.REMOVED, AudioInputRouteClassifier.resolveChange(before, null))
        assertEquals(AudioRouteChange.SWITCHED, AudioInputRouteClassifier.resolveChange(before, before.copy(deviceId = 2)))
        assertEquals(AudioRouteChange.NONE, AudioInputRouteClassifier.resolveChange(before, before.copy(supportsStereo = false)))
    }
}
