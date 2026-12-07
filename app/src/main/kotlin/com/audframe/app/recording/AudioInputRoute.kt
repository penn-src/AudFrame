package com.audframe.app.recording

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.annotation.StringRes
import com.audframe.app.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Routing priority class for an audio input device (higher wins). */
enum class AudioInputRouteType {
    USB_MIC,
    WIRED_HEADSET,
    BLUETOOTH_MIC,
    BUILTIN_MIC,
    UNKNOWN,
}

enum class AudioRouteChange {
    NONE,
    INITIAL,
    SWITCHED,
    REMOVED,
}

/** Android `AudioDeviceInfo` type constants mirrored as plain ints to keep the classifier pure JVM. */
object AudioInputDeviceTypes {
    const val TYPE_WIRED_HEADSET: Int = 3
    const val TYPE_BLUETOOTH_SCO: Int = 7
    const val TYPE_USB_DEVICE: Int = 11
    const val TYPE_BUILTIN_MIC: Int = 15
    const val TYPE_USB_HEADSET: Int = 22
    const val TYPE_BLE_HEADSET: Int = 26
}

/** Platform-agnostic description of one candidate input device. */
data class InputDeviceCandidate(
    val deviceId: Int,
    val productName: String?,
    val deviceType: Int,
    val maxChannelCount: Int,
)

/** Currently selected input route exposed to the UI badge and the capture engine. */
data class AudioInputRouteState(
    val deviceId: Int,
    val routeType: AudioInputRouteType,
    val displayName: String,
    val supportsStereo: Boolean,
)

/** Pure-JVM routing and hot-plug logic (fully unit-testable without Android). */
object AudioInputRouteClassifier {

    fun routeTypeFor(deviceType: Int): AudioInputRouteType = when (deviceType) {
        AudioInputDeviceTypes.TYPE_USB_DEVICE,
        AudioInputDeviceTypes.TYPE_USB_HEADSET,
        -> AudioInputRouteType.USB_MIC

        AudioInputDeviceTypes.TYPE_WIRED_HEADSET -> AudioInputRouteType.WIRED_HEADSET
        AudioInputDeviceTypes.TYPE_BLUETOOTH_SCO,
        AudioInputDeviceTypes.TYPE_BLE_HEADSET,
        -> AudioInputRouteType.BLUETOOTH_MIC

        AudioInputDeviceTypes.TYPE_BUILTIN_MIC -> AudioInputRouteType.BUILTIN_MIC
        else -> AudioInputRouteType.UNKNOWN
    }

    fun priorityOf(routeType: AudioInputRouteType): Int = when (routeType) {
        AudioInputRouteType.USB_MIC -> 4
        AudioInputRouteType.WIRED_HEADSET -> 3
        AudioInputRouteType.BLUETOOTH_MIC -> 2
        AudioInputRouteType.BUILTIN_MIC -> 1
        AudioInputRouteType.UNKNOWN -> 0
    }

    /**
     * Picks the highest-priority classified input. Ties are broken by the lower device id so the
     * choice is deterministic across hot-plug refreshes. Returns null if nothing classified exists.
     */
    fun pickPreferredInput(candidates: List<InputDeviceCandidate>): InputDeviceCandidate? {
        return candidates
            .filter { routeTypeFor(it.deviceType) != AudioInputRouteType.UNKNOWN }
            .sortedWith(
                compareByDescending<InputDeviceCandidate> { priorityOf(routeTypeFor(it.deviceType)) }
                    .thenBy { it.deviceId },
            )
            .firstOrNull()
    }

    fun supportsStereo(candidate: InputDeviceCandidate): Boolean = candidate.maxChannelCount >= 2

    fun resolveChange(
        previous: AudioInputRouteState?,
        current: AudioInputRouteState?,
    ): AudioRouteChange = when {
        previous == null && current == null -> AudioRouteChange.NONE
        previous == null -> AudioRouteChange.INITIAL
        current == null -> AudioRouteChange.REMOVED
        previous.deviceId != current.deviceId || previous.routeType != current.routeType -> AudioRouteChange.SWITCHED
        else -> AudioRouteChange.NONE
    }
}

/** Localized labels for [AudioInputRouteType] (kept out of the pure classifier). */
object AudioInputRouteLabels {
    @StringRes
    fun labelRes(routeType: AudioInputRouteType): Int = when (routeType) {
        AudioInputRouteType.USB_MIC -> R.string.audio_route_usb_mic
        AudioInputRouteType.WIRED_HEADSET -> R.string.audio_route_wired_headset
        AudioInputRouteType.BLUETOOTH_MIC -> R.string.audio_route_bluetooth_mic
        AudioInputRouteType.BUILTIN_MIC -> R.string.audio_route_builtin_mic
        AudioInputRouteType.UNKNOWN -> R.string.audio_route_unknown
    }
}

/**
 * Live input-route monitor built on `AudioManager.registerAudioDeviceCallback`.
 *
 * Refreshes [state] on every hot-plug event; the active capture engine observes the flow and
 * re-routes `AudioRecord.setPreferredDevice` accordingly. Call [close] to unregister.
 */
class AudioInputRouteMonitor(
    private val appContext: Context,
    private val audioManager: AudioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager,
) {
    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            refresh()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            refresh()
        }
    }

    @Volatile
    private var registered: Boolean = false

    private val _state = MutableStateFlow<AudioInputRouteState?>(null)
    val state: StateFlow<AudioInputRouteState?> = _state.asStateFlow()

    @Synchronized
    fun start() {
        if (registered) return
        audioManager.registerAudioDeviceCallback(callback, null)
        registered = true
        refresh()
    }

    @Synchronized
    fun close() {
        if (!registered) return
        runCatching { audioManager.unregisterAudioDeviceCallback(callback) }
        registered = false
    }

    fun refresh() {
        val preferred = AudioInputRouteClassifier.pickPreferredInput(listInputDevices().map { it.toCandidate() })
        _state.value = preferred?.let { candidate ->
            val routeType = AudioInputRouteClassifier.routeTypeFor(candidate.deviceType)
            AudioInputRouteState(
                deviceId = candidate.deviceId,
                routeType = routeType,
                displayName = candidate.productName
                    ?: appContext.getString(AudioInputRouteLabels.labelRes(routeType)),
                supportsStereo = AudioInputRouteClassifier.supportsStereo(candidate),
            )
        }
    }

    fun findInputDevice(deviceId: Int): AudioDeviceInfo? =
        listInputDevices().firstOrNull { it.id == deviceId }

    private fun listInputDevices(): List<AudioDeviceInfo> =
        audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).filter { it.isSource }

    private fun AudioDeviceInfo.toCandidate(): InputDeviceCandidate = InputDeviceCandidate(
        deviceId = id,
        productName = productName?.toString()?.takeIf { it.isNotBlank() },
        deviceType = type,
        maxChannelCount = channelCounts.maxOrNull() ?: 0,
    )
}
