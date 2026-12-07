package com.audframe.app.feature.storage

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.audframe.app.R
import com.audframe.app.ui.components.AppFeedbackSheetState
import com.audframe.app.ui.components.FeedbackAction
import com.audframe.app.ui.components.FeedbackSeverity
import com.audframe.core.domain.storage.ArchiveBlockReason
import com.audframe.core.domain.storage.AudioArchivePolicy

data class ArchiveConfirmationState(
    val sessionId: String,
    val sessionTitle: String,
    val reclaimableBytes: Long,
    val audioFileCount: Int,
)

internal fun ArchiveBlockReason.messageRes(): Int = when (this) {
    ArchiveBlockReason.ALREADY_ARCHIVED -> R.string.archive_blocked_already_archived
    ArchiveBlockReason.RECORDING_ACTIVE -> R.string.archive_blocked_recording_active
    ArchiveBlockReason.PIPELINE_PROCESSING -> R.string.archive_blocked_processing
    ArchiveBlockReason.NO_AUDIO_FILES -> R.string.archive_blocked_no_audio
}

internal fun buildArchiveBlockedFeedback(
    context: Context,
    reason: ArchiveBlockReason,
    onGoToRecording: () -> Unit,
): AppFeedbackSheetState = when (reason) {
    ArchiveBlockReason.RECORDING_ACTIVE -> AppFeedbackSheetState(
        severity = FeedbackSeverity.WARNING,
        title = context.getString(R.string.feedback_archive_blocked_title),
        summary = context.getString(R.string.feedback_archive_blocked_recording_summary),
        primaryAction = FeedbackAction(
            label = context.getString(R.string.feedback_action_go_recording),
            onClick = onGoToRecording,
        ),
        dismissLabel = context.getString(R.string.feedback_action_got_it),
    )
    ArchiveBlockReason.PIPELINE_PROCESSING -> AppFeedbackSheetState(
        severity = FeedbackSeverity.WARNING,
        title = context.getString(R.string.feedback_archive_blocked_title),
        summary = context.getString(R.string.feedback_archive_blocked_processing_summary),
        dismissLabel = context.getString(R.string.feedback_action_got_it),
    )
    ArchiveBlockReason.ALREADY_ARCHIVED -> AppFeedbackSheetState(
        severity = FeedbackSeverity.INFO,
        title = context.getString(R.string.feedback_archive_blocked_already_title),
        summary = context.getString(R.string.feedback_archive_blocked_already_summary),
        dismissLabel = context.getString(R.string.feedback_action_got_it),
    )
    ArchiveBlockReason.NO_AUDIO_FILES -> AppFeedbackSheetState(
        severity = FeedbackSeverity.INFO,
        title = context.getString(R.string.feedback_archive_blocked_no_audio_title),
        summary = context.getString(R.string.feedback_archive_blocked_no_audio_summary),
        dismissLabel = context.getString(R.string.feedback_action_got_it),
    )
}

internal fun buildArchiveFailedFeedback(
    context: Context,
    @StringRes messageRes: Int,
): AppFeedbackSheetState = AppFeedbackSheetState(
    severity = FeedbackSeverity.ERROR,
    title = context.getString(R.string.feedback_archive_error_title),
    summary = context.getString(messageRes),
    dismissLabel = context.getString(R.string.feedback_action_got_it),
)

/**
 * Shared confirmation dialog for audio-only archival (M4.3).
 * Blur-free Material3 AlertDialog per Haze performance boundaries.
 */
@Composable
fun ArchiveAudioConfirmDialog(
    state: ArchiveConfirmationState,
    isArchiving: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val formattedSize = AudioArchivePolicy.formatReclaimableSize(state.reclaimableBytes)
    AlertDialog(
        onDismissRequest = { if (!isArchiving) onDismiss() },
        title = { Text(stringResource(R.string.archive_confirm_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(
                        R.string.archive_confirm_summary,
                        state.sessionTitle,
                        state.audioFileCount,
                        formattedSize,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(R.string.archive_confirm_keep_promise),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = !isArchiving,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) {
                Text(
                    if (isArchiving) {
                        stringResource(R.string.archive_in_progress)
                    } else {
                        stringResource(R.string.archive_confirm_button, formattedSize)
                    },
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isArchiving) {
                Text(stringResource(R.string.capture_cancel))
            }
        },
    )
}
