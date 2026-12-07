package com.audframe.app.playback

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.audframe.app.R
import com.audframe.app.ui.components.EchoHaptics
import com.audframe.app.ui.theme.AudFrameTabularStyle
import kotlin.math.roundToLong

/**
 * Floating mini player body. It must only be hosted by the single `MiniPlayerHostSlot`
 * inside `LiquidGlassBottomNavBar` so no extra `hazeEffect` is introduced anywhere.
 */
@Composable
fun FloatingMiniPlayer(
    state: PlaybackState,
    modifier: Modifier = Modifier,
    onPlayPause: () -> Unit,
    onClose: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onCycleSpeed: () -> Unit,
    onToggleSkipSilence: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    var draggingMs by remember(state.sessionId) { mutableStateOf<Long?>(null) }
    val shownMs = draggingMs ?: state.currentSessionMs
    val duration = state.totalDurationMs.coerceAtLeast(1L)
    val progress = (shownMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PlaybackToggleButton(state.isPlaying, state.isBuffering) {
                EchoHaptics.tabSelection(haptics)
                onPlayPause()
            }
            Spacer(Modifier.width(10.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = state.sessionTitle,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(
                        R.string.playback_time_format,
                        PlaybackTimeFormat.format(shownMs, state.totalDurationMs),
                        PlaybackTimeFormat.format(state.totalDurationMs, state.totalDurationMs),
                    ),
                    style = AudFrameTabularStyle.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Clip,
                )
            }
            Spacer(Modifier.width(6.dp))
            SpeedPill(state.playbackSpeed) { EchoHaptics.tabSelection(haptics); onCycleSpeed() }
            Spacer(Modifier.width(4.dp))
            SkipSilenceButton(state.skipSilenceEnabled) { EchoHaptics.tabSelection(haptics); onToggleSkipSilence() }
            IconButton(onClick = { EchoHaptics.tabSelection(haptics); onClose() }, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Rounded.Close, stringResource(R.string.playback_action_close), Modifier.size(18.dp))
            }
        }
        MiniPlayerScrubber(
            progress = progress,
            onScrub = { fraction ->
                draggingMs = (fraction * duration).roundToLong().coerceIn(0L, state.totalDurationMs)
            },
            onScrubFinished = { finalFraction ->
                val targetMs = (finalFraction * duration).roundToLong().coerceIn(0L, state.totalDurationMs)
                draggingMs = null
                onSeekTo(targetMs)
            },
            onScrubCancelled = {
                draggingMs = null
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Refined 4dp capsule scrubber with a soft circular thumb (12dp idle, 14dp while dragging)
 * and a subtle halo ring. Uses default `PointerEventPass.Main` gesture handling so sheet drag
 * and edge back gestures remain undisturbed.
 */
@Composable
private fun MiniPlayerScrubber(
    progress: Float,
    onScrub: (Float) -> Unit,
    onScrubFinished: (Float) -> Unit,
    onScrubCancelled: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var isDragging by remember { mutableStateOf(false) }
    val thumbDiameter by animateDpAsState(
        targetValue = if (isDragging) 14.dp else 12.dp,
        animationSpec = tween(durationMillis = 160),
        label = "mini-player-thumb-diameter",
    )
    val activeColor = MaterialTheme.colorScheme.primary
    val inactiveColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.18f)
    val haloColor = activeColor.copy(alpha = if (isDragging) 0.24f else 0.14f)
    val thumbRimColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)

    val currentOnScrub by rememberUpdatedState(onScrub)
    val currentOnScrubFinished by rememberUpdatedState(onScrubFinished)
    val currentOnScrubCancelled by rememberUpdatedState(onScrubCancelled)
    val clampedProgress = progress.coerceIn(0f, 1f)

    Canvas(
        modifier = modifier
            .height(22.dp)
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(clampedProgress, 0f..1f)
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val horizontalInset = 9.dp.toPx()
                    val usableWidth = (size.width.toFloat() - horizontalInset * 2f).coerceAtLeast(1f)
                    fun fractionFor(x: Float): Float = ((x - horizontalInset) / usableWidth).coerceIn(0f, 1f)

                    var latestFraction = fractionFor(down.position.x)
                    isDragging = true
                    currentOnScrub(latestFraction)
                    down.consume()

                    var releasedCleanly = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            if (!change.isConsumed) change.consume()
                            releasedCleanly = true
                            break
                        }
                        if (change.positionChanged()) {
                            latestFraction = fractionFor(change.position.x)
                            currentOnScrub(latestFraction)
                            change.consume()
                        }
                    }
                    isDragging = false
                    if (releasedCleanly) {
                        currentOnScrubFinished(latestFraction)
                    } else {
                        currentOnScrubCancelled()
                    }
                }
            },
    ) {
        val horizontalInset = 9.dp.toPx()
        val trackHeight = 4.dp.toPx()
        val trackTop = (size.height - trackHeight) / 2f
        val trackWidth = (size.width - horizontalInset * 2f).coerceAtLeast(1f)
        val cornerRadius = CornerRadius(trackHeight / 2f, trackHeight / 2f)

        // Inactive capsule track (no abrupt end dots).
        drawRoundRect(
            color = inactiveColor,
            topLeft = Offset(horizontalInset, trackTop),
            size = Size(trackWidth, trackHeight),
            cornerRadius = cornerRadius,
        )

        // Active played capsule fill.
        val playedWidth = (trackWidth * clampedProgress).coerceIn(0f, trackWidth)
        if (playedWidth > 0.5f) {
            drawRoundRect(
                color = activeColor,
                topLeft = Offset(horizontalInset, trackTop),
                size = Size(playedWidth, trackHeight),
                cornerRadius = cornerRadius,
            )
        }

        // Soft circular thumb with gentle outer halo and crisp subtle rim.
        val thumbCenter = Offset(horizontalInset + playedWidth, size.height / 2f)
        val thumbRadius = thumbDiameter.toPx() / 2f
        drawCircle(
            color = haloColor,
            radius = thumbRadius + 3.dp.toPx(),
            center = thumbCenter,
        )
        drawCircle(
            color = activeColor,
            radius = thumbRadius,
            center = thumbCenter,
        )
        drawCircle(
            color = thumbRimColor,
            radius = (thumbRadius - 0.5.dp.toPx()).coerceAtLeast(1f),
            center = thumbCenter,
            style = Stroke(width = 1.dp.toPx()),
        )
    }
}

@Composable
private fun PlaybackToggleButton(isPlaying: Boolean, isBuffering: Boolean, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(999.dp), color = MaterialTheme.colorScheme.primary) {
        Row(
            Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (isBuffering) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
            } else {
                Icon(
                    if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    stringResource(if (isPlaying) R.string.playback_action_pause else R.string.playback_action_play),
                    Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onPrimary,
                )
            }
        }
    }
}

@Composable
private fun SpeedPill(speed: Float, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(999.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
        Text(
            stringResource(R.string.playback_speed_format, speed),
            Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun SkipSilenceButton(enabled: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = if (enabled) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Row(
            Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(Icons.Rounded.GraphicEq, stringResource(R.string.playback_action_skip_silence), Modifier.size(16.dp))
            if (enabled) {
                Text(
                    text = stringResource(R.string.playback_action_skip_silence),
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}
