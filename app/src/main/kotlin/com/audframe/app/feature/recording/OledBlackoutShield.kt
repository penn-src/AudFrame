package com.audframe.app.feature.recording

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.audframe.app.R
import com.audframe.app.recording.RecordingFormat
import com.audframe.app.recording.RecordingStatus
import com.audframe.app.ui.components.EchoHaptics
import com.audframe.app.ui.theme.LocalAudFrameExtendedColors
import kotlin.math.roundToInt

/** Full-screen low-power shield. The host deliberately unmounts normal content, blur and waveforms. */
@Composable
fun OledBlackoutShield(
    activity: ComponentActivity,
    elapsedSeconds: Long,
    status: RecordingStatus,
    onUnlock: () -> Unit,
) {
    val colors = LocalAudFrameExtendedColors.current
    val haptics = LocalHapticFeedback.current
    val view = LocalView.current
    DisposableEffect(activity, view) {
        val window = activity.window
        val attributes = window.attributes
        attributes.screenBrightness = 0.02f
        window.attributes = attributes
        onDispose {
            val restored = window.attributes
            restored.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            window.attributes = restored
        }
    }
    BackHandler(enabled = true) { /* Consumed while the shield is locked. */ }
    Box(
        Modifier.fillMaxSize()
            .background(colors.oledBackground)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 28.dp, vertical = 36.dp),
    ) {
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            BreathingOledDot()
            Spacer(Modifier.height(24.dp))
            Text(
                RecordingFormat.formatDurationMs(elapsedSeconds * 1_000L),
                color = colors.oledDimText,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Light,
                fontSize = 42.sp,
                lineHeight = 50.sp,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(if (status == RecordingStatus.PAUSED) R.string.oled_status_paused else R.string.oled_status_recording),
                color = colors.oledDimText,
                fontSize = 13.sp,
            )
        }
        OledUnlockSlider(
            onUnlock = {
                EchoHaptics.shieldUnlock(haptics)
                onUnlock()
            },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@Composable
private fun BreathingOledDot() {
    val transition = rememberInfiniteTransition(label = "oled-breath")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2_400, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "oled-dot-alpha",
    )
    Box(Modifier.size(8.dp).alpha(alpha).clip(CircleShape).background(LocalAudFrameExtendedColors.current.oledPulseRed))
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun OledUnlockSlider(onUnlock: () -> Unit, modifier: Modifier = Modifier) {
    val colors = LocalAudFrameExtendedColors.current
    var dragPx by remember { mutableFloatStateOf(0f) }
    var trackWidthPx by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    var releaseProgress by remember { mutableFloatStateOf(0f) }
    val density = LocalDensity.current
    val thumbSizePx = with(density) { 48.dp.toPx() }
    val maxDragPx = (trackWidthPx - thumbSizePx - with(density) { 8.dp.toPx() }).coerceAtLeast(1f)
    val thumbPx by animateFloatAsState(
        targetValue = if (dragging) dragPx else releaseProgress * maxDragPx,
        animationSpec = tween(180),
        label = "oled-thumb",

    )
    val longPressLabel = stringResource(R.string.oled_long_press_unlock)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .onGloballyPositioned { trackWidthPx = it.size.width.toFloat() }
            .height(64.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(Color(0xFF101014))
            .semantics {
                customActions = listOf(CustomAccessibilityAction(longPressLabel) {
                    onUnlock()
                    true
                })
            }
            .combinedClickable(
                onClick = {},
                onLongClick = onUnlock,
                onLongClickLabel = longPressLabel,
            )
            .draggable(
                orientation = Orientation.Horizontal,
                state = rememberDraggableState { delta ->
                    dragging = true
                    dragPx = (dragPx + delta).coerceIn(0f, maxDragPx)
                },
                onDragStarted = { dragging = true },
                onDragStopped = {
                    releaseProgress = settledOledDragProgress(dragPx, maxDragPx)
                    dragging = false
                    dragPx = 0f
                    if (releaseProgress == 1f) onUnlock()
                },
            )
            .padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            Box(
                Modifier.offset { IntOffset(thumbPx.roundToInt(), 0) }
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF25252C)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.ChevronRight, stringResource(R.string.oled_swipe_unlock), tint = colors.oledDimText)
            }
        }
        Spacer(Modifier.width(12.dp))
        Text(stringResource(R.string.oled_swipe_unlock), color = colors.oledDimText, fontSize = 13.sp)
    }
}
