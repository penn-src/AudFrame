package com.audframe.app.feature.recording

import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.audframe.app.R
import com.audframe.app.recording.RecordingFormat
import com.audframe.app.ui.components.EchoHaptics
import com.audframe.app.ui.components.LiquidGlassCard
import com.audframe.app.ui.theme.AudFrameShapes
import com.audframe.app.ui.theme.AudFrameSpacing
import com.audframe.app.ui.theme.AudFrameTabularStyle
import com.audframe.app.ui.theme.LocalAudFrameExtendedColors
import com.audframe.core.domain.model.ScenePreset
import com.audframe.core.domain.model.SessionSourceType
import com.audframe.core.domain.model.SessionStatus
import com.audframe.core.domain.model.SessionTitlePolicy
import java.util.Locale
import kotlinx.coroutines.launch

/** Maps domain [SessionStatus] enum values to localized user-facing copy (never exposes raw enums). */
@StringRes
internal fun sessionStatusLabelRes(status: SessionStatus): Int = when (status) {
    SessionStatus.RECORDING -> R.string.session_status_recording
    SessionStatus.PAUSED -> R.string.session_status_paused
    SessionStatus.RECOVERING -> R.string.session_status_recovering
    SessionStatus.RECORDED -> R.string.session_status_recorded
    SessionStatus.PROCESSING -> R.string.session_status_processing
    SessionStatus.COMPLETED -> R.string.session_status_completed
    SessionStatus.FAILED -> R.string.session_status_failed
}

/** Editorial recording library listing all local and imported sessions. */
@Composable
fun RecordingLibraryDebugTab(
    state: RecordingDebugUiState,
    topContentPadding: Dp = 0.dp,
    bottomContentPadding: Dp = 0.dp,
    onPlaySession: (String) -> Unit = {},
    onOpenSession: (String) -> Unit = {},
    onImportAudio: () -> Unit = {},
    onEvent: (RecordingDebugUiEvent) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val refreshRotation = remember { Animatable(0f) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = AudFrameSpacing.screenHorizontal,
            end = AudFrameSpacing.screenHorizontal,
            top = topContentPadding + AudFrameSpacing.unit,
            bottom = BottomNavContentPadding + bottomContentPadding +
                WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
        ),
        verticalArrangement = Arrangement.spacedBy(AudFrameSpacing.cardGap),
    ) {
        item(key = "library-header-actions", contentType = "header-actions") {
            LiquidGlassCard(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(AudFrameSpacing.unit),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilledTonalButton(
                        onClick = onImportAudio,
                        shape = RoundedCornerShape(AudFrameShapes.capsule),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.primary,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FileUpload,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.import_library_entry_button),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    if (state.recordedSessions.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.error.copy(alpha = 0.10f))
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = ripple(bounded = true),
                                    role = Role.Button,
                                    onClick = {
                                        EchoHaptics.tabSelection(haptics)
                                        onEvent(RecordingDebugUiEvent.RequestDeleteAllSessions)
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteSweep,
                                contentDescription = stringResource(R.string.library_delete_all_cd),
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = ripple(bounded = true),
                                role = Role.Button,
                                onClick = {
                                    EchoHaptics.tabSelection(haptics)
                                    scope.launch {
                                        refreshRotation.snapTo(0f)
                                        refreshRotation.animateTo(
                                            targetValue = 360f,
                                            animationSpec = tween(durationMillis = 520, easing = FastOutSlowInEasing),
                                        )
                                    }
                                    onEvent(RecordingDebugUiEvent.RefreshRecordedSessions)
                                },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.recording_recent_refresh),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .size(20.dp)
                                .graphicsLayer { rotationZ = refreshRotation.value },
                        )
                    }
                }
            }
        }
        if (state.recordedSessions.isEmpty()) {
            item(key = "library-empty", contentType = "empty") {
                LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 28.dp),
                        verticalArrangement = Arrangement.spacedBy(AudFrameSpacing.unit),
                    ) {
                        Text(
                            text = stringResource(R.string.library_empty_title),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = stringResource(R.string.library_empty_body),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        items(state.recordedSessions, key = { it.session.id }, contentType = { "session" }) { summary ->
            LibrarySessionCard(
                summary = summary,
                scenes = state.scenes,
                onOpen = { onOpenSession(summary.session.id) },
                onLongPress = { onEvent(RecordingDebugUiEvent.OpenSessionActions(summary.session.id)) },
                onRunPipeline = { onEvent(RecordingDebugUiEvent.RunPipeline(summary.session.id)) },
                onCancel = { onEvent(RecordingDebugUiEvent.CancelPipeline(summary.session.id)) },
                onPlay = { onPlaySession(summary.session.id) },
            )
        }
    }
}

@Composable
private fun LibrarySessionCard(
    summary: RecordedSessionSummary,
    scenes: List<ScenePreset>,
    onOpen: () -> Unit,
    onLongPress: () -> Unit,
    onRunPipeline: () -> Unit,
    onCancel: () -> Unit,
    onPlay: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val workActive = summary.pipeline?.state == "ENQUEUED" || summary.pipeline?.state == "RUNNING"
    val effectiveStatus = if (workActive) SessionStatus.PROCESSING else summary.session.status
    val hasNote = summary.noteCount > 0 || summary.session.status == SessionStatus.COMPLETED
    val isProcessing = workActive || summary.session.status == SessionStatus.PROCESSING
    val playEnabled = summary.session.status != SessionStatus.RECORDING && summary.session.status != SessionStatus.PAUSED
    val canRunPipeline = summary.session.status == SessionStatus.RECORDED ||
        summary.session.status == SessionStatus.FAILED ||
        summary.session.status == SessionStatus.COMPLETED

    LiquidGlassCard(
        onClick = onOpen,
        onLongClick = {
            EchoHaptics.recordingBoundary(haptics)
            onLongPress()
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AudFrameSpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Row 1: Title + single semantic status pill.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = SessionTitlePolicy.formatDisplayTitle(summary.session.title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                SessionStatusPill(status = effectiveStatus)
            }

            // Row 2: Single-line tabular metadata (Scene · Duration · Size/Archived [· Imported]).
            Text(
                text = buildSessionMetaLine(summary, scenes),
                style = AudFrameTabularStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            // Row 3: Note version summary or live AI processing progress.
            LibraryNoteOrProgressSection(
                summary = summary,
                workActive = workActive,
                onCancel = onCancel,
            )

            // Row 4: Compact circular play button on the left + single non-wrapping primary CTA on the right.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Playback stays clickable even when isAudioDeleted == true so the controller can
                // surface the friendly archived-audio AppFeedbackBottomSheet.
                CircularPlayButton(
                    enabled = playEnabled,
                    onClick = onPlay,
                )
                Spacer(Modifier.weight(1f))
                val capsuleShape = RoundedCornerShape(AudFrameShapes.capsule)
                when {
                    isProcessing -> {
                        FilledTonalButton(
                            onClick = onOpen,
                            shape = capsuleShape,
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.library_action_view_progress),
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                    hasNote -> {
                        FilledTonalButton(
                            onClick = onOpen,
                            shape = capsuleShape,
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Description,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.library_action_open_note),
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                    else -> {
                        Button(
                            onClick = onRunPipeline,
                            enabled = canRunPipeline,
                            shape = capsuleShape,
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.pipeline_action_run),
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SessionStatusPill(status: SessionStatus) {
    val extendedColors = LocalAudFrameExtendedColors.current
    val warningColor = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) {
        Color(0xFFFFB74D)
    } else {
        Color(0xFFD97706)
    }
    val (bgColor, fgColor) = when (status) {
        SessionStatus.COMPLETED -> extendedColors.vadSpeechGreen.copy(alpha = 0.14f) to extendedColors.vadSpeechGreen
        SessionStatus.PROCESSING -> MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) to MaterialTheme.colorScheme.primary
        SessionStatus.FAILED -> MaterialTheme.colorScheme.error.copy(alpha = 0.14f) to MaterialTheme.colorScheme.error
        SessionStatus.RECORDING -> extendedColors.recordingPulseRed.copy(alpha = 0.14f) to extendedColors.recordingPulseRed
        SessionStatus.PAUSED, SessionStatus.RECOVERING -> warningColor.copy(alpha = 0.16f) to warningColor
        SessionStatus.RECORDED -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f) to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(AudFrameShapes.capsule))
            .background(bgColor)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(sessionStatusLabelRes(status)),
            style = MaterialTheme.typography.labelMedium,
            color = fgColor,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun LibraryNoteOrProgressSection(
    summary: RecordedSessionSummary,
    workActive: Boolean,
    onCancel: () -> Unit,
) {
    val pipeline = summary.pipeline
    if (workActive && pipeline != null) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AudFrameSpacing.unit),
            ) {
                val statusText = when (pipeline.state) {
                    "RUNNING" -> {
                        val stage = pipeline.stageLabelRes?.let { stringResource(it) }.orEmpty()
                        stringResource(R.string.pipeline_status_processing, stage, pipeline.completed, pipeline.total)
                    }
                    else -> stringResource(R.string.pipeline_status_enqueued)
                }
                Text(
                    text = statusText,
                    style = AudFrameTabularStyle.copy(fontSize = 13.sp, lineHeight = 18.sp),
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onCancel,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.pipeline_action_cancel),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            if (pipeline.state == "RUNNING" && pipeline.total > 0) {
                LinearProgressIndicator(
                    progress = { (pipeline.completed.toFloat() / pipeline.total).coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(AudFrameShapes.capsule)),
                    strokeCap = StrokeCap.Round,
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(AudFrameShapes.capsule)),
                    strokeCap = StrokeCap.Round,
                )
            }
        }
        return
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (pipeline?.state == "FAILED") {
            Text(
                text = stringResource(R.string.pipeline_status_failed, pipeline.error ?: stringResource(R.string.session_status_failed)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (summary.noteCount > 0) {
            Text(
                text = stringResource(R.string.pipeline_note_versions, summary.noteCount),
                style = AudFrameTabularStyle.copy(fontSize = 13.sp, lineHeight = 18.sp),
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        } else {
            Text(
                text = stringResource(R.string.pipeline_note_none),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Normal,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun CircularPlayButton(
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .alpha(if (enabled) 1f else 0.42f)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = true),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.PlayArrow,
            contentDescription = stringResource(R.string.library_action_play_desc),
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
internal fun buildSessionMetaLine(
    summary: RecordedSessionSummary,
    scenes: List<ScenePreset>,
): String {
    val metaParts = buildList {
        add(sceneLabel(summary.session.scenePresetId, scenes))
        add(RecordingFormat.formatDurationMs(summary.session.totalDurationMs))
        when {
            summary.session.isAudioDeleted -> add(stringResource(R.string.archive_badge_audio_deleted))
            summary.totalChunkBytes > 0L -> add(bytesLabel(summary.totalChunkBytes))
        }
        if (summary.session.sourceType == SessionSourceType.IMPORTED_AUDIO) {
            add(stringResource(R.string.import_library_badge_imported))
        }
    }
    return metaParts.joinToString(" · ")
}

@Composable
private fun sceneLabel(presetId: String, scenes: List<ScenePreset>): String {
    scenes.firstOrNull { it.id == presetId }?.let { return it.name }
    val scene = SceneOption.entries.firstOrNull { it.presetId == presetId }
    return if (scene == null) presetId else stringResource(scene.labelRes)
}

private fun bytesLabel(bytes: Long): String = when {
    bytes >= 1_048_576L -> String.format(Locale.US, "%.1f MB", bytes / 1_048_576.0)
    bytes >= 1_024L -> String.format(Locale.US, "%.1f KB", bytes / 1_024.0)
    else -> "$bytes B"
}
