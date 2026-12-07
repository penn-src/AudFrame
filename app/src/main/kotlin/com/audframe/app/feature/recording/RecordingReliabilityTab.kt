package com.audframe.app.feature.recording

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.audframe.app.R
import com.audframe.app.ui.components.EchoHaptics
import com.audframe.app.ui.components.LiquidGlassCard
import com.audframe.app.ui.theme.AudFrameShapes
import com.audframe.app.ui.theme.AudFrameSpacing
import com.audframe.app.ui.theme.LocalAudFrameExtendedColors

/** Long-recording permission, battery whitelist and OEM guidance, embedded in Settings. */
@Composable
fun RecordingReliabilitySection(state: RecordingDebugUiState, onEvent: (RecordingDebugUiEvent) -> Unit) {
    val haptics = LocalHapticFeedback.current
    val extendedColors = LocalAudFrameExtendedColors.current
    val report = state.reliability

    // Always re-check permissions and battery exemption immediately upon returning from system settings.
    LifecycleResumeEffect(Unit) {
        onEvent(RecordingDebugUiEvent.RefreshReliability)
        onPauseOrDispose { }
    }

    LiquidGlassCard(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AudFrameSpacing.cardPadding),
        ) {
            Text(
                text = stringResource(
                    if (report?.isReadyForLongRecording == true) R.string.reliability_ready else R.string.reliability_not_ready,
                ),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (report?.isReadyForLongRecording == true) {
                    extendedColors.vadSpeechGreen
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
            Spacer(Modifier.height(12.dp))
            if (report == null) {
                Text(stringResource(R.string.reliability_checking), style = MaterialTheme.typography.bodyMedium)
            } else {
                ReliabilityRow(
                    title = stringResource(R.string.reliability_mic_permission),
                    ready = report.hasRecordAudioPermission,
                    readyText = stringResource(R.string.reliability_granted),
                    notReadyText = stringResource(R.string.reliability_not_granted),
                    actionText = stringResource(R.string.reliability_go_grant),
                    onAction = {
                        EchoHaptics.tabSelection(haptics)
                        onEvent(RecordingDebugUiEvent.OpenAppPermissionSettings)
                    },
                )
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                )
                ReliabilityRow(
                    title = stringResource(R.string.reliability_notification_permission),
                    ready = report.hasPostNotificationsPermission,
                    readyText = stringResource(R.string.reliability_granted),
                    notReadyText = stringResource(R.string.reliability_not_granted),
                    actionText = stringResource(R.string.reliability_go_grant),
                    onAction = {
                        EchoHaptics.tabSelection(haptics)
                        onEvent(RecordingDebugUiEvent.OpenAppPermissionSettings)
                    },
                )
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                )
                ReliabilityRow(
                    title = stringResource(R.string.reliability_battery_whitelist),
                    ready = report.isIgnoringBatteryOptimizations,
                    readyText = stringResource(R.string.reliability_whitelisted),
                    notReadyText = stringResource(R.string.reliability_not_whitelisted),
                    actionText = stringResource(R.string.reliability_go_settings),
                    onAction = {
                        EchoHaptics.tabSelection(haptics)
                        onEvent(RecordingDebugUiEvent.OpenBatterySettings)
                    },
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = stringResource(report.guidanceTitleRes),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(report.guidanceStepsRes),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(
                onClick = {
                    EchoHaptics.tabSelection(haptics)
                    onEvent(RecordingDebugUiEvent.RefreshReliability)
                },
                modifier = Modifier.align(Alignment.End),
            ) {
                Text(stringResource(R.string.reliability_refresh))
            }
        }
    }
}

@Composable
private fun ReliabilityRow(
    title: String,
    ready: Boolean,
    readyText: String,
    notReadyText: String,
    actionText: String,
    onAction: () -> Unit,
) {
    val extendedColors = LocalAudFrameExtendedColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                text = if (ready) readyText else notReadyText,
                style = MaterialTheme.typography.labelMedium,
                color = if (ready) extendedColors.vadSpeechGreen else MaterialTheme.colorScheme.error,
            )
        }
        if (!ready) {
            FilledTonalButton(
                onClick = onAction,
                shape = RoundedCornerShape(AudFrameShapes.capsule),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Text(
                    text = actionText,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}
