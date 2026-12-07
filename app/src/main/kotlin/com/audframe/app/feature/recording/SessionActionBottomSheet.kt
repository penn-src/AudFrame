package com.audframe.app.feature.recording

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.audframe.app.R
import com.audframe.app.ui.components.AppFeedbackSheetState
import com.audframe.app.ui.components.AudFrameAmbientBackdrop
import com.audframe.app.ui.components.FeedbackAction
import com.audframe.app.ui.components.FeedbackSeverity
import com.audframe.app.ui.components.LiquidGlassCard
import com.audframe.app.ui.components.LocalBackdropHazeState
import com.audframe.app.ui.theme.AudFrameSpacing
import com.audframe.app.ui.theme.AudFrameTabularStyle
import com.audframe.core.domain.model.ScenePreset
import com.audframe.core.domain.model.SessionStatus
import com.audframe.core.domain.storage.SessionDeleteBlockReason
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

/**
 * Layer 3 Liquid Glass action bottom sheet for long-pressing a session card in the recording library.
 *
 * Hosts an independent ambient backdrop + [HazeState] inside the sheet Window per `DESIGN.md`
 * Layer 3 rules so the single action [LiquidGlassCard] refracts its sibling aurora backdrop.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionActionBottomSheet(
    summary: RecordedSessionSummary,
    scenes: List<ScenePreset>,
    onShareExport: () -> Unit,
    onRename: () -> Unit,
    onArchiveAudio: () -> Unit,
    onDeleteSession: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sheetBackdropHazeState = remember { HazeState() }
    val workActive = summary.pipeline?.state == "ENQUEUED" || summary.pipeline?.state == "RUNNING"
    val effectiveStatus = if (workActive) SessionStatus.PROCESSING else summary.session.status
    val metaLine = buildSessionMetaLine(summary, scenes)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.background,
        dragHandle = null,
    ) {
        Box(Modifier.fillMaxWidth()) {
            AudFrameAmbientBackdrop(
                modifier = Modifier
                    .matchParentSize()
                    .hazeSource(sheetBackdropHazeState, zIndex = 0f),
            )
            CompositionLocalProvider(
                LocalBackdropHazeState provides sheetBackdropHazeState,
                LocalContentColor provides MaterialTheme.colorScheme.onBackground,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    BottomSheetDefaults.DragHandle()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = AudFrameSpacing.screenHorizontal)
                            .padding(top = 4.dp, bottom = AudFrameSpacing.sectionGap),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        // Header: session title + semantic status pill + single-line tabular meta.
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    text = summary.session.title,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                SessionStatusPill(status = effectiveStatus)
                            }
                            Text(
                                text = metaLine,
                                style = AudFrameTabularStyle,
                                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.72f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        // Single LiquidGlassCard holding all actions separated by 0.5dp hairlines.
                        LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
                            val dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                            Column(modifier = Modifier.fillMaxWidth()) {
                                SessionActionRow(
                                    icon = Icons.Rounded.Share,
                                    label = stringResource(R.string.session_action_share_export),
                                    onClick = onShareExport,
                                )
                                HorizontalDivider(thickness = 0.5.dp, color = dividerColor)
                                SessionActionRow(
                                    icon = Icons.Rounded.Edit,
                                    label = stringResource(R.string.session_action_rename),
                                    onClick = onRename,
                                )
                                if (!summary.session.isAudioDeleted) {
                                    HorizontalDivider(thickness = 0.5.dp, color = dividerColor)
                                    SessionActionRow(
                                        icon = Icons.Rounded.CleaningServices,
                                        label = stringResource(R.string.session_action_archive_audio),
                                        onClick = onArchiveAudio,
                                    )
                                }
                                HorizontalDivider(thickness = 0.5.dp, color = dividerColor)
                                SessionActionRow(
                                    icon = Icons.Rounded.DeleteOutline,
                                    label = stringResource(R.string.session_action_delete_permanently),
                                    tint = MaterialTheme.colorScheme.error,
                                    onClick = onDeleteSession,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionActionRow(
    icon: ImageVector,
    label: String,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = true),
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = AudFrameSpacing.cardPadding, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(22.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Concise rename dialog triggered from the library session action sheet. */
@Composable
fun RenameSessionDialog(
    state: RenameSessionDialogState,
    onInputChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!state.isSaving) onDismiss() },
        title = { Text(stringResource(R.string.session_rename_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = state.input,
                    onValueChange = onInputChange,
                    singleLine = true,
                    enabled = !state.isSaving,
                    isError = state.showBlankError,
                    label = { Text(stringResource(R.string.session_rename_field_label)) },
                    supportingText = if (state.showBlankError) {
                        { Text(stringResource(R.string.session_rename_blank_error)) }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = !state.isSaving,
            ) {
                Text(
                    if (state.isSaving) {
                        stringResource(R.string.session_rename_saving)
                    } else {
                        stringResource(R.string.session_rename_confirm)
                    },
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !state.isSaving) {
                Text(stringResource(R.string.capture_cancel))
            }
        },
    )
}

/** Explicit destructive confirmation dialog before permanently deleting a session. */
@Composable
fun DeleteSessionConfirmDialog(
    state: DeleteSessionConfirmState,
    isDeleting: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!isDeleting) onDismiss() },
        title = { Text(stringResource(R.string.session_delete_confirm_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = state.sessionTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(R.string.session_delete_confirm_message),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = !isDeleting,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) {
                Text(
                    if (isDeleting) {
                        stringResource(R.string.session_delete_in_progress)
                    } else {
                        stringResource(R.string.session_delete_confirm_button)
                    },
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isDeleting) {
                Text(stringResource(R.string.capture_cancel))
            }
        },
    )
}

/** High-risk destructive confirmation dialog before clearing all deletable sessions in the library. */
@Composable
fun DeleteAllSessionsConfirmDialog(
    state: DeleteAllConfirmState,
    isDeleting: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!isDeleting) onDismiss() },
        title = { Text(stringResource(R.string.library_delete_all_confirm_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.library_delete_all_confirm_message, state.deletableCount),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state.activeSkippedCount > 0) {
                    Text(
                        text = stringResource(
                            R.string.library_delete_all_confirm_active_skipped,
                            state.activeSkippedCount,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = !isDeleting,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) {
                if (isDeleting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onError,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.library_delete_all_in_progress))
                } else {
                    Text(stringResource(R.string.library_delete_all_confirm_button))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isDeleting) {
                Text(stringResource(R.string.capture_cancel))
            }
        },
    )
}

internal fun buildDeleteBlockedFeedback(
    context: Context,
    reason: SessionDeleteBlockReason,
    onGoToRecording: () -> Unit,
): AppFeedbackSheetState = when (reason) {
    SessionDeleteBlockReason.RECORDING_ACTIVE -> AppFeedbackSheetState(
        severity = FeedbackSeverity.WARNING,
        title = context.getString(R.string.feedback_delete_blocked_title),
        summary = context.getString(R.string.feedback_delete_blocked_recording_summary),
        primaryAction = FeedbackAction(
            label = context.getString(R.string.feedback_action_go_recording),
            onClick = onGoToRecording,
        ),
        dismissLabel = context.getString(R.string.feedback_action_got_it),
    )
    SessionDeleteBlockReason.RECOVERING -> AppFeedbackSheetState(
        severity = FeedbackSeverity.WARNING,
        title = context.getString(R.string.feedback_delete_blocked_title),
        summary = context.getString(R.string.feedback_delete_blocked_recovering_summary),
        dismissLabel = context.getString(R.string.feedback_action_got_it),
    )
    SessionDeleteBlockReason.PROCESSING -> AppFeedbackSheetState(
        severity = FeedbackSeverity.WARNING,
        title = context.getString(R.string.feedback_delete_blocked_title),
        summary = context.getString(R.string.feedback_delete_blocked_processing_summary),
        dismissLabel = context.getString(R.string.feedback_action_got_it),
    )
}
