package com.audframe.app.feature.recording

import androidx.activity.ComponentActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.audframe.app.R
import com.audframe.app.feature.capture.AnchorQuickTagBanner
import com.audframe.app.feature.capture.PhotoFileStore
import com.audframe.app.feature.capture.RecordingAnchorTimeline
import com.audframe.app.feature.capture.RecordingAnchorUiEvent
import com.audframe.app.feature.capture.RecordingAnchorUiState
import com.audframe.app.recording.AudioInputRouteState
import com.audframe.app.recording.RecordingFormat
import com.audframe.app.recording.RecordingLiveState
import com.audframe.app.recording.RecordingStatus
import com.audframe.app.recording.StereoHealth
import com.audframe.app.ui.components.EchoHaptics
import com.audframe.app.ui.components.AudFrameAmbientBackdrop
import com.audframe.app.ui.components.LiquidGlassCard
import com.audframe.app.ui.components.LocalBackdropHazeState
import com.audframe.app.ui.theme.AudFrameMonoTimerStyle
import com.audframe.app.ui.theme.AudFrameShapes
import com.audframe.app.ui.theme.AudFrameSpacing
import com.audframe.app.ui.theme.AudFrameTabularStyle
import com.audframe.app.ui.theme.LocalAudFrameExtendedColors
import com.audframe.core.domain.model.ChannelMode
import com.audframe.core.domain.model.ScenePreset
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

/** Bottom padding keeping scroll content clear of the floating glass navigation pill. */
val BottomNavContentPadding: Dp = 112.dp

/**
 * Immersive Atmospheric Glass acoustic workbench for live recording.
 * Shared UI effects are hosted by the activity shell; no `hazeEffect` is applied to any list item
 * or the waveform canvas.
 */
@Composable
fun RecordingDebugScreen(
    activity: ComponentActivity,
    viewModel: RecordingDebugViewModel,
    state: RecordingDebugUiState,
    targetSessionId: String?,
    anchorState: RecordingAnchorUiState,
    photoFileStore: PhotoFileStore,
    showAnchorBanner: Boolean,
    blindCaptureEnabled: Boolean,
    onBlindCaptureChange: (Boolean) -> Unit,
    onOpenCamera: () -> Unit,
    onBookmark: () -> Unit,
    onAnchorEvent: (RecordingAnchorUiEvent) -> Unit,
    oledShieldActive: Boolean = false,
    onEnterOledShield: () -> Unit = {},
    topContentPadding: Dp = 0.dp,
    bottomContentPadding: Dp = 0.dp,
    onShowErrorDetail: ((String) -> Unit)? = null,
    onCreateCustomScene: () -> Unit = {},
) {
    Box(Modifier.fillMaxSize()) {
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
            if (state.recoveryBannerVisible && state.recoveryReport != null) {
                item(key = "recovery", contentType = "banner") {
                    RecoveryBanner(
                        state = state,
                        viewModel = viewModel,
                        modifier = recordingItemModifier(),
                    )
                }
            }
            item(key = "acoustic-stage", contentType = "stage") {
                AcousticFocusStageCard(
                    state = state,
                    oledShieldActive = oledShieldActive,
                    modifier = recordingItemModifier(),
                )
            }
            state.live.errorMessage?.let { message ->
                item(key = "error", contentType = "error") {
                    RecordingErrorStatusStrip(
                        message = message,
                        onClick = onShowErrorDetail?.let { handler -> { handler(message) } },
                        modifier = recordingItemModifier(),
                    )
                }
            }
            item(key = "actions", contentType = "actions") {
                ActionArea(
                    state = state,
                    viewModel = viewModel,
                    activity = activity,
                    blindCaptureEnabled = blindCaptureEnabled,
                    onBlindCaptureChange = onBlindCaptureChange,
                    onOpenCamera = onOpenCamera,
                    onBookmark = onBookmark,
                    onEnterOledShield = onEnterOledShield,
                    modifier = recordingItemModifier(),
                )
            }
            item(key = "scene", contentType = "selector") {
                RecordingConfigCard(
                    state = state,
                    viewModel = viewModel,
                    onCreateCustomScene = onCreateCustomScene,
                    modifier = recordingItemModifier(),
                )
            }
            val showAnchorCard = targetSessionId != null && anchorState.anchors.isNotEmpty()
            if (showAnchorCard) {
                item(key = "anchors", contentType = "anchors") {
                    RecordingAnchorTimeline(
                        sessionId = targetSessionId,
                        anchors = anchorState.anchors,
                        photoFileStore = photoFileStore,
                        onEvent = onAnchorEvent,
                        modifier = recordingItemModifier(),
                    )
                }
            }
        }
        AnimatedVisibility(
            visible = showAnchorBanner && anchorState.bannerAnchor != null,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = topContentPadding),
            enter = fadeIn(tween(200)) + slideInVertically(tween(200)) { -it / 2 },
            exit = fadeOut(tween(160)) + slideOutVertically(tween(160)) { -it / 2 },
        ) {
            AnchorQuickTagBanner(
                state = anchorState,
                anchors = anchorState.anchors,
                onEvent = onAnchorEvent,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(horizontal = AudFrameSpacing.screenHorizontal, vertical = AudFrameSpacing.unit),
            )
        }
    }
}

private fun LazyItemScope.recordingItemModifier(): Modifier = Modifier.animateItem(
    fadeInSpec = tween(200),
    fadeOutSpec = tween(150),
    placementSpec = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow,
    ),
)

@Composable
private fun semanticWarningColor(): Color =
    if (MaterialTheme.colorScheme.background.luminance() < 0.5f) {
        Color(0xFFFFB74D)
    } else {
        Color(0xFFD97706)
    }

@Composable
private fun RecoveryBanner(
    state: RecordingDebugUiState,
    viewModel: RecordingDebugViewModel,
    modifier: Modifier = Modifier,
) {
    val report = state.recoveryReport ?: return
    val warningColor = semanticWarningColor()
    LiquidGlassCard(
        modifier = modifier.fillMaxWidth(),
        tintOverlay = warningColor.copy(alpha = 0.10f),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AudFrameSpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(AudFrameSpacing.unit),
        ) {
            Text(
                text = stringResource(R.string.recording_recovery_banner_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(
                    R.string.recording_recovery_recovered,
                    report.recoveredSessions,
                    report.recoveredChunkCount,
                    RecordingFormat.formatDurationMs(report.totalRecoveredDurationMs),
                ),
                style = AudFrameTabularStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (report.failures.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.recording_recovery_failures),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                TextButton(onClick = { viewModel.onEvent(RecordingDebugUiEvent.DismissRecoveryBanner) }) {
                    Text(stringResource(R.string.recording_recovery_dismiss))
                }
            }
        }
    }
}

internal fun displayStageStatus(status: RecordingStatus): RecordingStatus =
    if (status == RecordingStatus.STOPPED) RecordingStatus.IDLE else status

internal fun displayStageElapsedMs(live: RecordingLiveState): Long =
    if (live.status == RecordingStatus.STOPPED || live.status == RecordingStatus.IDLE) 0L else live.elapsedMs

private fun statusLabelRes(status: RecordingStatus): Int = when (status) {
    RecordingStatus.IDLE -> R.string.recording_status_idle
    RecordingStatus.STARTING -> R.string.recording_status_starting
    RecordingStatus.RECORDING -> R.string.recording_status_recording
    RecordingStatus.PAUSED -> R.string.recording_status_paused
    RecordingStatus.STOPPING -> R.string.recording_status_stopping
    RecordingStatus.STOPPED -> R.string.recording_status_stopped
    RecordingStatus.ERROR -> R.string.recording_status_error
}

@Composable
private fun AcousticFocusStageCard(
    state: RecordingDebugUiState,
    oledShieldActive: Boolean,
    modifier: Modifier = Modifier,
) {
    val live = state.live
    val displayStatus = displayStageStatus(live.status)
    val displayElapsedMs = displayStageElapsedMs(live)
    val extendedColors = LocalAudFrameExtendedColors.current
    val warningColor = semanticWarningColor()
    val showLiveWaveform = !oledShieldActive && (state.isRecording || state.isPaused)
    val showFakeStereoWarning = live.stereoHealth == StereoHealth.FAKE_STEREO_DETECTED
    val showInlineStereoHealth = state.isStereo &&
        (live.stereoHealth == StereoHealth.TRUE_STEREO || live.stereoHealth == StereoHealth.UNKNOWN)
    var lastInlineStereoHealth by remember { mutableStateOf(StereoHealth.UNKNOWN) }
    if (live.stereoHealth == StereoHealth.TRUE_STEREO || live.stereoHealth == StereoHealth.UNKNOWN) {
        lastInlineStereoHealth = live.stereoHealth
    }

    LiquidGlassCard(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AudFrameSpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Top status row: semantic status dot + label on the left, borderless route capsule on the right.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AudFrameSpacing.unit),
                ) {
                    StatusDot(status = displayStatus, warningColor = warningColor)
                    Text(
                        text = stringResource(statusLabelRes(displayStatus)),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.weight(1f))
                InputRoutePill(
                    route = live.inputRoute,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }

            // Central visual hero: large tabular sans-serif timer with zero digit jitter.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = RecordingFormat.formatDurationMs(displayElapsedMs),
                    style = AudFrameMonoTimerStyle.copy(
                        fontSize = 52.sp,
                        lineHeight = 58.sp,
                        letterSpacing = (-1.0).sp,
                    ),
                    color = if (state.isSessionActive) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f)
                    },
                    maxLines = 1,
                )
            }

            // Fixed-height waveform stage (pure Canvas, strictly zero hazeEffect). Crossfades
            // between the quiet idle baseline and live bars inside a constant 96.dp container so
            // starting or stopping capture triggers zero card height jumps or shadow relayouts.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(96.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (!oledShieldActive) {
                    Crossfade(
                        targetState = showLiveWaveform,
                        animationSpec = tween(160),
                        label = "acoustic-stage-waveform",
                    ) { liveWaveform ->
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (liveWaveform) {
                                RecordingWaveformCanvas(
                                    samples = state.waveform,
                                    isStereo = state.isStereo,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else {
                                IdleAcousticBaseline(modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
            }

            // Bottom acoustic readout row: fixed-height single line for VAD + compact stereo health +
            // saved segment counter (0px height jump across IDLE/STARTING/RECORDING/STOPPING). Only an
            // abnormal FAKE_STEREO_DETECTED alert expands smoothly below via spring animation.
            Column(modifier = Modifier.fillMaxWidth()) {
                val speaking = live.isSpeech && state.isRecording
                val vadDotColor by animateColorAsState(
                    targetValue = if (speaking) {
                        extendedColors.vadSpeechGreen
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                    },
                    animationSpec = tween(200),
                    label = "recording-vad-dot-color",
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AudFrameSpacing.unit),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AudFrameSpacing.unit),
                        modifier = Modifier.weight(1f),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(
                                    color = vadDotColor,
                                    shape = CircleShape,
                                ),
                        )
                        Text(
                            text = stringResource(
                                if (speaking) R.string.recording_vad_speech else R.string.recording_vad_silence,
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (speaking) {
                                extendedColors.vadSpeechGreen
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            fontWeight = if (speaking) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    AnimatedVisibility(
                        visible = state.isSessionActive,
                        enter = fadeIn(tween(200)),
                        exit = fadeOut(tween(150)),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(AudFrameSpacing.unit),
                        ) {
                            AnimatedVisibility(
                                visible = showInlineStereoHealth,
                                enter = fadeIn(tween(200)),
                                exit = fadeOut(tween(150)),
                            ) {
                                CompactStereoHealthBadge(health = lastInlineStereoHealth)
                            }
                            Text(
                                text = stringResource(R.string.recording_segments_saved, live.completedChunkCount),
                                style = AudFrameTabularStyle.copy(fontSize = 12.sp, lineHeight = 16.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
                AnimatedVisibility(
                    visible = showFakeStereoWarning,
                    enter = fadeIn(tween(200)) + expandVertically(
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMediumLow,
                        ),
                    ),
                    exit = fadeOut(tween(150)) + shrinkVertically(tween(150)),
                ) {
                    StereoHealthInlineNotice(
                        health = StereoHealth.FAKE_STEREO_DETECTED,
                        warningColor = warningColor,
                        modifier = Modifier.padding(top = AudFrameSpacing.unit),
                    )
                }
            }
        }
    }
}

@Composable
private fun IdleAcousticBaseline(modifier: Modifier = Modifier) {
    val lineColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val accentColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.32f)
    Canvas(
        modifier = modifier
            .height(20.dp)
            .drawWithCache {
                val cy = size.height / 2f
                val centerX = size.width / 2f
                onDrawBehind {
                    drawLine(
                        color = lineColor,
                        start = Offset(0f, cy),
                        end = Offset(size.width, cy),
                        strokeWidth = 1.dp.toPx(),
                    )
                    drawCircle(
                        color = accentColor,
                        radius = 2.5.dp.toPx(),
                        center = Offset(centerX, cy),
                    )
                }
            },
    ) {}
}

@Composable
private fun StatusDot(status: RecordingStatus, warningColor: Color) {
    val extendedColors = LocalAudFrameExtendedColors.current
    val targetColor = when (status) {
        RecordingStatus.RECORDING -> extendedColors.recordingPulseRed
        RecordingStatus.PAUSED -> warningColor
        RecordingStatus.ERROR -> MaterialTheme.colorScheme.error
        RecordingStatus.STARTING, RecordingStatus.STOPPING -> MaterialTheme.colorScheme.primary
        RecordingStatus.IDLE, RecordingStatus.STOPPED -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.42f)
    }
    val color by animateColorAsState(
        targetValue = targetColor,
        animationSpec = tween(200),
        label = "recording-status-dot-color",
    )
    Box(
        modifier = Modifier
            .size(10.dp)
            .background(color, CircleShape),
    )
}

@Composable
private fun InputRoutePill(
    route: AudioInputRouteState?,
    modifier: Modifier = Modifier,
) {
    val routeName = route?.displayName ?: stringResource(R.string.recording_route_none)
    val capability = route?.let {
        stringResource(
            if (it.supportsStereo) R.string.recording_input_stereo_supported else R.string.recording_input_mono_only,
        )
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(AudFrameShapes.capsule))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Mic,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = if (capability != null) "$routeName · $capability" else routeName,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CompactStereoHealthBadge(
    health: StereoHealth,
    modifier: Modifier = Modifier,
) {
    val extendedColors = LocalAudFrameExtendedColors.current
    val (textRes, targetTint) = when (health) {
        StereoHealth.TRUE_STEREO -> R.string.recording_stereo_health_true to extendedColors.vadSpeechGreen
        StereoHealth.UNKNOWN -> R.string.recording_stereo_health_detecting to MaterialTheme.colorScheme.onSurfaceVariant
        StereoHealth.FAKE_STEREO_DETECTED -> R.string.recording_stereo_health_fake to semanticWarningColor()
        StereoHealth.NOT_APPLICABLE -> R.string.recording_stereo_health_na to MaterialTheme.colorScheme.onSurfaceVariant
    }
    val tint by animateColorAsState(
        targetValue = targetTint,
        animationSpec = tween(200),
        label = "compact-stereo-health-tint",
    )
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .background(tint, CircleShape),
        )
        Text(
            text = stringResource(textRes),
            style = MaterialTheme.typography.labelMedium,
            color = tint,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun StereoHealthInlineNotice(
    health: StereoHealth,
    warningColor: Color,
    modifier: Modifier = Modifier,
) {
    val extendedColors = LocalAudFrameExtendedColors.current
    val (textRes, tint) = when (health) {
        StereoHealth.TRUE_STEREO -> R.string.recording_stereo_health_true to extendedColors.vadSpeechGreen
        StereoHealth.FAKE_STEREO_DETECTED -> R.string.recording_stereo_health_fake to warningColor
        StereoHealth.UNKNOWN -> R.string.recording_stereo_health_detecting to MaterialTheme.colorScheme.onSurfaceVariant
        StereoHealth.NOT_APPLICABLE -> R.string.recording_stereo_health_na to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AudFrameSpacing.unit),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .background(tint, CircleShape),
        )
        Text(
            text = stringResource(textRes),
            style = MaterialTheme.typography.labelMedium,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RecordingConfigCard(
    state: RecordingDebugUiState,
    viewModel: RecordingDebugViewModel,
    onCreateCustomScene: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val locked = state.isSessionActive
    val contentAlpha by animateFloatAsState(
        targetValue = if (locked) 0.56f else 1f,
        animationSpec = tween(200),
        label = "recording-config-alpha",
    )
    var scenePickerOpen by remember { mutableStateOf(false) }

    LiquidGlassCard(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AudFrameSpacing.cardPadding)
                .alpha(contentAlpha),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(bounded = true),
                        enabled = !locked,
                        role = Role.Button,
                        onClick = {
                            EchoHaptics.tabSelection(haptics)
                            scenePickerOpen = true
                        },
                    )
                    .padding(horizontal = 12.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Tune,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.recording_scene_template_label),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    softWrap = false,
                )
                Text(
                    text = state.selectedScene.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
            if (state.selectedScene.description.isNotBlank()) {
                Text(
                    text = state.selectedScene.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
            )
            ChannelModeSegmentedToggle(
                selectedMode = state.selectedChannelMode,
                enabled = !locked,
                onSelect = { mode -> viewModel.onEvent(RecordingDebugUiEvent.SelectChannelMode(mode)) },
            )
        }
    }

    if (scenePickerOpen && !locked) {
        ScenePickerBottomSheet(
            scenes = state.scenes,
            selectedSceneId = state.selectedSceneId,
            onSelect = { sceneId ->
                scenePickerOpen = false
                viewModel.onEvent(RecordingDebugUiEvent.SelectScene(sceneId))
            },
            onCreateCustomScene = {
                scenePickerOpen = false
                onCreateCustomScene()
            },
            onDismiss = { scenePickerOpen = false },
        )
    }
}

/**
 * Layer 3 Atmospheric Glass modal sheet for selecting a recording scene template.
 * Hosts its own sibling [AudFrameAmbientBackdrop] and [HazeState] inside the sheet window.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScenePickerBottomSheet(
    scenes: List<ScenePreset>,
    selectedSceneId: String,
    onSelect: (String) -> Unit,
    onCreateCustomScene: () -> Unit,
    onDismiss: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sheetBackdropHazeState = remember { HazeState() }
    val customScenes = remember(scenes) { scenes.filter { !it.isBuiltIn } }
    val builtInScenes = remember(scenes) { scenes.filter { it.isBuiltIn } }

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
                        .navigationBarsPadding()
                        .padding(horizontal = AudFrameSpacing.screenHorizontal)
                        .padding(bottom = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    BottomSheetDefaults.DragHandle()

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.recording_scene_picker_title),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = stringResource(R.string.recording_scene_picker_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (customScenes.isNotEmpty()) {
                            ScenePickerGroupSection(
                                title = stringResource(R.string.settings_scenes_group_custom),
                                scenes = customScenes,
                                selectedSceneId = selectedSceneId,
                                onSelect = { id ->
                                    EchoHaptics.tabSelection(haptics)
                                    onSelect(id)
                                },
                            )
                        }
                        if (builtInScenes.isNotEmpty()) {
                            ScenePickerGroupSection(
                                title = stringResource(R.string.settings_scenes_group_builtin),
                                scenes = builtInScenes,
                                selectedSceneId = selectedSceneId,
                                onSelect = { id ->
                                    EchoHaptics.tabSelection(haptics)
                                    onSelect(id)
                                },
                            )
                        }
                    }

                    Button(
                        onClick = {
                            EchoHaptics.tabSelection(haptics)
                            onCreateCustomScene()
                        },
                        shape = RoundedCornerShape(AudFrameShapes.capsule),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.settings_new_scene_cta),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ScenePickerGroupSection(
    title: String,
    scenes: List<ScenePreset>,
    selectedSceneId: String,
    onSelect: (String) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.fillMaxWidth()) {
                scenes.forEachIndexed { index, scene ->
                    val selected = scene.id == selectedSceneId
                    if (index > 0) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = AudFrameSpacing.cardPadding),
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = ripple(bounded = true),
                                role = Role.RadioButton,
                                onClick = { onSelect(scene.id) },
                            )
                            .padding(horizontal = AudFrameSpacing.cardPadding, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = scene.name,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (scene.description.isNotBlank()) {
                                Text(
                                    text = scene.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (selected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChannelModeSegmentedToggle(
    selectedMode: ChannelMode,
    enabled: Boolean,
    onSelect: (ChannelMode) -> Unit,
) {
    val monoSelected = selectedMode == ChannelMode.MONO
    val stereoSelected = selectedMode != ChannelMode.MONO
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(AudFrameShapes.capsule))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChannelModeSegmentItem(
            label = stringResource(R.string.channel_mono),
            selected = monoSelected,
            enabled = enabled,
            onClick = { onSelect(ChannelMode.MONO) },
            modifier = Modifier.weight(1f),
        )
        ChannelModeSegmentItem(
            label = stringResource(R.string.channel_stereo),
            selected = stereoSelected,
            enabled = enabled,
            onClick = { onSelect(ChannelMode.STEREO_ENERGY_DIARIZATION) },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ChannelModeSegmentItem(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val capsuleShape = RoundedCornerShape(AudFrameShapes.capsule)
    Box(
        modifier = modifier
            .clip(capsuleShape)
            .background(
                if (selected) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                } else {
                    Color.Transparent
                },
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = true),
                enabled = enabled,
                role = Role.Tab,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RecordingErrorStatusStrip(
    message: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    LiquidGlassCard(
        modifier = modifier.fillMaxWidth(),
        onClick = onClick,
        shape = RoundedCornerShape(AudFrameShapes.panel),
        tintOverlay = MaterialTheme.colorScheme.error.copy(alpha = 0.08f),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(18.dp),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.feedback_recording_error_inline_hint),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (onClick != null) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun ActionArea(
    state: RecordingDebugUiState,
    viewModel: RecordingDebugViewModel,
    activity: ComponentActivity,
    blindCaptureEnabled: Boolean,
    onBlindCaptureChange: (Boolean) -> Unit,
    onOpenCamera: () -> Unit,
    onBookmark: () -> Unit,
    onEnterOledShield: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val extendedColors = LocalAudFrameExtendedColors.current
    val capsuleShape = RoundedCornerShape(AudFrameShapes.capsule)

    AnimatedContent(
        targetState = state.isSessionActive,
        modifier = modifier.fillMaxWidth(),
        transitionSpec = {
            (
                fadeIn(tween(220, easing = FastOutSlowInEasing)) +
                    scaleIn(
                        initialScale = 0.96f,
                        animationSpec = tween(220, easing = FastOutSlowInEasing),
                    )
                ).togetherWith(
                fadeOut(tween(150)) +
                    scaleOut(
                        targetScale = 0.96f,
                        animationSpec = tween(150),
                    ),
            ).using(
                SizeTransform(clip = false) { _, _ ->
                    spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    )
                },
            )
        },
        label = "recording-action-area",
    ) { sessionActive ->
        if (!sessionActive) {
            Button(
                onClick = {
                    EchoHaptics.recordingBoundary(haptics)
                    viewModel.onEvent(RecordingDebugUiEvent.StartClicked)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(60.dp),
                shape = capsuleShape,
            ) {
                Icon(Icons.Rounded.Mic, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(AudFrameSpacing.unit))
                Text(
                    text = stringResource(R.string.recording_action_start),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        } else {
            val canCaptureOrShield = state.live.sessionId != null && (state.isRecording || state.isPaused)
            val pauseResumeEnabled = state.isRecording || state.isPaused
            val blindCaptureRowEnabled = canCaptureOrShield && state.isRecording

            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        // High-frequency thumb zone: always rendered at constant height; disabled + dimmed
                        // briefly during STARTING/STOPPING to prevent two-stage layout jumps.
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            QuickCaptureTile(
                                icon = Icons.Rounded.PhotoCamera,
                                label = stringResource(R.string.capture_action_photo),
                                onClick = onOpenCamera,
                                enabled = canCaptureOrShield,
                                modifier = Modifier.weight(1f),
                            )
                            QuickCaptureTile(
                                icon = Icons.Rounded.BookmarkAdd,
                                label = stringResource(R.string.capture_action_bookmark),
                                onClick = {
                                    EchoHaptics.capture(haptics)
                                    onBookmark()
                                },
                                enabled = canCaptureOrShield,
                                modifier = Modifier.weight(1f),
                            )
                        }

                        // Primary transport row: permanently symmetric 50/50 pause/resume and stop capsules.
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Button(
                                onClick = {
                                    EchoHaptics.recordingBoundary(haptics)
                                    if (state.isPaused) {
                                        viewModel.onEvent(RecordingDebugUiEvent.ResumeClicked, activity)
                                    } else {
                                        viewModel.onEvent(RecordingDebugUiEvent.PauseClicked)
                                    }
                                },
                                enabled = pauseResumeEnabled,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(52.dp),
                                shape = capsuleShape,
                            ) {
                                Text(
                                    text = stringResource(
                                        if (state.isPaused) {
                                            R.string.recording_action_resume
                                        } else {
                                            R.string.recording_action_pause
                                        },
                                    ),
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                            FilledTonalButton(
                                onClick = {
                                    EchoHaptics.recordingBoundary(haptics)
                                    viewModel.onEvent(RecordingDebugUiEvent.StopClicked)
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(52.dp),
                                shape = capsuleShape,
                                enabled = state.live.status != RecordingStatus.STOPPING,
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = extendedColors.recordingPulseRed.copy(alpha = 0.14f),
                                    contentColor = extendedColors.recordingPulseRed,
                                ),
                            ) {
                                Text(
                                    text = stringResource(R.string.recording_action_stop),
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                }

                // Compact auxiliary controls: stable two-row structure across STARTING/RECORDING/PAUSED/STOPPING.
                LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .alpha(if (blindCaptureRowEnabled) 1f else 0.45f)
                                .padding(horizontal = AudFrameSpacing.cardPadding, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.capture_blind_shutter),
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                            )
                            Switch(
                                checked = blindCaptureEnabled,
                                onCheckedChange = onBlindCaptureChange,
                                enabled = blindCaptureRowEnabled,
                            )
                        }
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = AudFrameSpacing.cardPadding),
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .alpha(if (canCaptureOrShield) 1f else 0.45f)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = ripple(bounded = true),
                                    enabled = canCaptureOrShield,
                                    onClick = onEnterOledShield,
                                )
                                .padding(horizontal = AudFrameSpacing.cardPadding, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = stringResource(R.string.oled_action_enter),
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickCaptureTile(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Row(
        modifier = modifier
            .height(54.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = true),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(AudFrameSpacing.unit, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
