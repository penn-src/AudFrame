package com.audframe.app.recording

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import com.audframe.app.R
import java.util.Locale

enum class RomVendor { MIUI_HYPEROS, COLOR_OS, ORIGIN_OS, HARMONY_EMUI_MAGIC, SAMSUNG_ONE_UI, GENERIC_ANDROID }

object RomVendorClassifier {
    fun classify(manufacturer: String, brand: String = ""): RomVendor {
        val value = "$manufacturer $brand".lowercase(Locale.ROOT)
        return when {
            listOf("xiaomi", "redmi", "poco").any(value::contains) -> RomVendor.MIUI_HYPEROS
            listOf("oppo", "oneplus", "realme").any(value::contains) -> RomVendor.COLOR_OS
            listOf("vivo", "iqoo").any(value::contains) -> RomVendor.ORIGIN_OS
            listOf("huawei", "honor").any(value::contains) -> RomVendor.HARMONY_EMUI_MAGIC
            "samsung" in value -> RomVendor.SAMSUNG_ONE_UI
            else -> RomVendor.GENERIC_ANDROID
        }
    }
}
data class RecordingReliabilityReport(
    val hasRecordAudioPermission: Boolean,
    val hasPostNotificationsPermission: Boolean,
    val isIgnoringBatteryOptimizations: Boolean,
    val romVendor: RomVendor,
    val isReadyForLongRecording: Boolean,
    @StringRes val guidanceTitleRes: Int,
    @StringRes val guidanceStepsRes: Int,
)

class RecordingReliabilityChecker(private val context: Context) {
    fun check(): RecordingReliabilityReport {
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return evaluate(
            hasRecordAudioPermission = ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
            hasPostNotificationsPermission = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
            isIgnoringBatteryOptimizations = power.isIgnoringBatteryOptimizations(context.packageName),
            romVendor = RomVendorClassifier.classify(Build.MANUFACTURER, Build.BRAND),
            sdkInt = Build.VERSION.SDK_INT,
        )
    }

    /**
     * Ordered battery optimization intents from most direct to universal fallback:
     * 1. Direct system dialog requesting battery optimization exemption.
     * 2. System battery optimization list page.
     * 3. App details page (always reachable, contains battery/power management on all OEMs).
     */
    fun batteryOptimizationIntents(): List<Intent> {
        val packageUri = Uri.parse("package:${context.packageName}")
        return listOf(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri),
        )
    }

    fun batteryOptimizationIntent(): Intent? {
        return try {
            batteryOptimizationIntents().firstOrNull { it.resolveActivity(context.packageManager) != null }
        } catch (_: Exception) {
            null
        }
    }

    fun openBatteryOptimizationSettings(): Boolean =
        launchFirstSupportedIntent(batteryOptimizationIntents()) { intent ->
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

    companion object {
        fun evaluate(
            hasRecordAudioPermission: Boolean,
            hasPostNotificationsPermission: Boolean,
            isIgnoringBatteryOptimizations: Boolean,
            romVendor: RomVendor,
            sdkInt: Int,
        ): RecordingReliabilityReport {
            val notificationReady = sdkInt < 33 || hasPostNotificationsPermission
            val ready = hasRecordAudioPermission && notificationReady && isIgnoringBatteryOptimizations
            val title = when (romVendor) {
                RomVendor.MIUI_HYPEROS -> R.string.reliability_title_xiaomi
                RomVendor.COLOR_OS -> R.string.reliability_title_oppo
                RomVendor.ORIGIN_OS -> R.string.reliability_title_vivo
                RomVendor.HARMONY_EMUI_MAGIC -> R.string.reliability_title_huawei
                RomVendor.SAMSUNG_ONE_UI -> R.string.reliability_title_samsung
                RomVendor.GENERIC_ANDROID -> R.string.reliability_title_android
            }
            val steps = when (romVendor) {
                RomVendor.MIUI_HYPEROS -> R.string.reliability_steps_xiaomi
                RomVendor.COLOR_OS -> R.string.reliability_steps_oppo
                RomVendor.ORIGIN_OS -> R.string.reliability_steps_vivo
                RomVendor.HARMONY_EMUI_MAGIC -> R.string.reliability_steps_huawei
                RomVendor.SAMSUNG_ONE_UI -> R.string.reliability_steps_samsung
                RomVendor.GENERIC_ANDROID -> R.string.reliability_steps_android
            }
            return RecordingReliabilityReport(hasRecordAudioPermission, hasPostNotificationsPermission,
                isIgnoringBatteryOptimizations, romVendor, ready, title, steps)
        }
    }
}

/**
 * Tries each candidate [Intent] in priority order, catching [ActivityNotFoundException] and
 * [SecurityException] so OEM restrictions automatically fall back to the next reachable target.
 */
internal fun <T> launchFirstSupportedIntent(
    intents: List<T>,
    launcher: (T) -> Unit,
): Boolean {
    for (intent in intents) {
        try {
            launcher(intent)
            return true
        } catch (_: ActivityNotFoundException) {
            // Try the next fallback candidate.
        } catch (_: SecurityException) {
            // OEM or permission restriction blocked this candidate; try the next one.
        }
    }
    return false
}
