package com.audframe.app.ui.components

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.unit.dp
import com.audframe.app.ui.theme.AudFrameShapes
import com.audframe.app.ui.theme.LocalAudFrameExtendedColors
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect

/**
 * Shared backdrop [HazeState] provided by each screen host (main shell, session detail,
 * global search, and each independent ModalBottomSheet window) so every [LiquidGlassCard]
 * can refract the sibling ambient aurora layer without creating a Haze cycle.
 */
val LocalBackdropHazeState = staticCompositionLocalOf<HazeState?> { null }

/**
 * Global kill-switch for real-time backdrop blur (set to `false` when OLED blackout shield is active).
 */
val LocalGlassBlurEnabled = staticCompositionLocalOf { true }

/**
 * Unified neutral backdrop canvas.
 *
 * Paints a 100% opaque theme background first (so overlays never bleed through). When
 * [ambientGlows] is empty, zero radial gradient brushes are allocated; if glows are supplied,
 * they are cached in [drawWithCache] with zero per-frame allocations.
 */
@Composable
fun AudFrameAmbientBackdrop(modifier: Modifier = Modifier) {
    val backgroundColor = MaterialTheme.colorScheme.background
    val glows = LocalAudFrameExtendedColors.current.ambientGlows
    Box(
        modifier = modifier.drawWithCache {
            if (glows.isEmpty()) {
                onDrawBehind {
                    drawRect(color = backgroundColor)
                }
            } else {
                val w = size.width.coerceAtLeast(1f)
                val h = size.height.coerceAtLeast(1f)
                val span = maxOf(w, h)
                val specs = listOf(
                    Triple(Offset(w * 0.14f, h * 0.12f), span * 0.68f, glows.getOrElse(0) { Color.Transparent }),
                    Triple(Offset(w * 0.88f, h * 0.24f), span * 0.62f, glows.getOrElse(1) { Color.Transparent }),
                    Triple(Offset(w * 0.20f, h * 0.64f), span * 0.72f, glows.getOrElse(2) { Color.Transparent }),
                    Triple(Offset(w * 0.82f, h * 0.86f), span * 0.66f, glows.getOrElse(3) { Color.Transparent }),
                )
                val brushes = specs.map { (center, radius, color) ->
                    Brush.radialGradient(
                        colorStops = arrayOf(
                            0.0f to color,
                            0.55f to color.copy(alpha = color.alpha * 0.42f),
                            1.0f to Color.Transparent,
                        ),
                        center = center,
                        radius = radius,
                    )
                }
                onDrawBehind {
                    drawRect(color = backgroundColor)
                    brushes.forEach { brush -> drawRect(brush = brush) }
                }
            }
        },
    )
}

/**
 * Single centralized blur modifier across the entire codebase.
 *
 * Every floating Liquid Glass chrome surface routes through this helper so there is
 * strictly one blur modifier call site in the repository.
 */
private fun Modifier.applyLiquidGlassBlur(
    hazeState: HazeState?,
    enabled: Boolean,
    style: HazeStyle,
    fallbackBrush: Brush,
): Modifier = if (enabled && hazeState != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
    this.hazeEffect(state = hazeState, style = style)
} else {
    this.background(fallbackBrush)
}

/**
 * Pearl-jade (light) and obsidian (dark) Liquid Glass card for main screens, detail tabs,
 * search results, and bottom sheets—zero per-list real-time blur for 120fps scrolling.
 *
 * Renders a soft diffused shadow (light mode), a two-stop vertical translucent glass fill,
 * and a specular pure-white highlight rim with top sheen.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LiquidGlassCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    shape: RoundedCornerShape = RoundedCornerShape(AudFrameShapes.card),
    tintOverlay: Color = Color.Unspecified,
    content: @Composable () -> Unit,
) {
    val colors = LocalAudFrameExtendedColors.current
    val contentColor = MaterialTheme.colorScheme.onSurface
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val cardBrush = remember(colors.glassCardTint) {
        Brush.verticalGradient(
            listOf(
                colors.glassCardTint.copy(alpha = (colors.glassCardTint.alpha + 0.06f).coerceAtMost(0.97f)),
                colors.glassCardTint.copy(alpha = (colors.glassCardTint.alpha - 0.08f).coerceAtLeast(0.76f)),
            ),
        )
    }

    Box(
        modifier = modifier
            .shadow(
                elevation = if (isLight) 10.dp else 0.dp,
                shape = shape,
                ambientColor = Color(0x10000000),
                spotColor = Color(0x18000000),
            )
            .clip(shape)
            .background(cardBrush)
            .then(
                if (tintOverlay != Color.Unspecified) {
                    Modifier.background(tintOverlay)
                } else {
                    Modifier
                },
            )
            .then(
                if (onClick != null || onLongClick != null) {
                    Modifier.combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(bounded = true),
                        enabled = enabled,
                        onClick = onClick ?: {},
                        onLongClick = onLongClick,
                    )
                } else {
                    Modifier
                },
            )
            .liquidGlassBorder(shape = shape, isChrome = false),
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            content()
        }
    }
}

/**
 * Floating Liquid Glass chrome (top bar, bottom navigation pill, floating mini player, search bar).
 *
 * Uses real-time backdrop blur (API 31+) with subtle floating elevation and specular rim to
 * establish a clear glass hierarchy over scrolled cards.
 */
@Composable
fun LiquidGlassChromeSurface(
    hazeState: HazeState,
    hazeEnabled: Boolean,
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = RoundedCornerShape(AudFrameShapes.capsule),
    content: @Composable BoxScope.() -> Unit,
) {
    val colors = LocalAudFrameExtendedColors.current
    val surfaceColor = MaterialTheme.colorScheme.surface
    val contentColor = MaterialTheme.colorScheme.onSurface
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val effectiveEnabled = hazeEnabled && LocalGlassBlurEnabled.current

    val chromeStyle = remember(surfaceColor, colors.glassChromeTint, colors.glassSurface) {
        HazeStyle(
            backgroundColor = surfaceColor,
            tint = HazeTint(colors.glassChromeTint),
            blurRadius = 28.dp,
            noiseFactor = 0.025f,
            fallbackTint = HazeTint(colors.glassSurface),
        )
    }
    val fallbackBrush = remember(colors.glassSurface) {
        Brush.verticalGradient(
            listOf(
                colors.glassSurface,
                colors.glassSurface.copy(alpha = (colors.glassSurface.alpha * 0.94f).coerceIn(0.72f, 1f)),
            ),
        )
    }

    Box(
        modifier = modifier
            .shadow(
                elevation = if (isLight) 14.dp else 4.dp,
                shape = shape,
                ambientColor = Color(0x14000000),
                spotColor = Color(0x1E000000),
            )
            .clip(shape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            )
            .applyLiquidGlassBlur(
                hazeState = hazeState,
                enabled = effectiveEnabled,
                style = chromeStyle,
                fallbackBrush = fallbackBrush,
            )
            .liquidGlassBorder(shape = shape, isChrome = true),
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            content()
        }
    }
}

@Composable
private fun Modifier.liquidGlassBorder(
    shape: RoundedCornerShape,
    isChrome: Boolean,
): Modifier {
    val colors = LocalAudFrameExtendedColors.current
    return drawWithCache {
        val strokeWidth = 1.2.dp.toPx()
        val halfStroke = strokeWidth / 2f
        val stroke = Stroke(width = strokeWidth)

        val borderBrush = Brush.linearGradient(
            colorStops = arrayOf(
                0.0f to colors.glassHighlightBorder,
                0.45f to colors.glassEdgeGlow,
                1.0f to colors.glassBottomBorder,
            ),
            start = Offset.Zero,
            end = Offset(size.width.coerceAtLeast(1f), size.height.coerceAtLeast(1f)),
        )

        val topSheenAlpha = if (isChrome) 0.36f else 0.28f
        val topSheenHeight = minOf(size.height, 24.dp.toPx()).coerceAtLeast(1f)
        val topSheenBrush = Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = topSheenAlpha),
                Color.Transparent,
            ),
            startY = 0f,
            endY = topSheenHeight,
        )

        val borderPath = Path().apply {
            val outline = shape.createOutline(size, layoutDirection, this@drawWithCache)
            when (outline) {
                is Outline.Rounded -> {
                    val rr = outline.roundRect
                    if (size.width > strokeWidth && size.height > strokeWidth) {
                        addRoundRect(
                            RoundRect(
                                left = rr.left + halfStroke,
                                top = rr.top + halfStroke,
                                right = rr.right - halfStroke,
                                bottom = rr.bottom - halfStroke,
                                topLeftCornerRadius = CornerRadius(
                                    (rr.topLeftCornerRadius.x - halfStroke).coerceAtLeast(0f),
                                    (rr.topLeftCornerRadius.y - halfStroke).coerceAtLeast(0f),
                                ),
                                topRightCornerRadius = CornerRadius(
                                    (rr.topRightCornerRadius.x - halfStroke).coerceAtLeast(0f),
                                    (rr.topRightCornerRadius.y - halfStroke).coerceAtLeast(0f),
                                ),
                                bottomRightCornerRadius = CornerRadius(
                                    (rr.bottomRightCornerRadius.x - halfStroke).coerceAtLeast(0f),
                                    (rr.bottomRightCornerRadius.y - halfStroke).coerceAtLeast(0f),
                                ),
                                bottomLeftCornerRadius = CornerRadius(
                                    (rr.bottomLeftCornerRadius.x - halfStroke).coerceAtLeast(0f),
                                    (rr.bottomLeftCornerRadius.y - halfStroke).coerceAtLeast(0f),
                                ),
                            ),
                        )
                    } else {
                        addRoundRect(rr)
                    }
                }
                is Outline.Rectangle -> {
                    if (size.width > strokeWidth && size.height > strokeWidth) {
                        addRect(
                            Rect(
                                left = halfStroke,
                                top = halfStroke,
                                right = size.width - halfStroke,
                                bottom = size.height - halfStroke,
                            ),
                        )
                    } else {
                        addRect(outline.rect)
                    }
                }
                is Outline.Generic -> addPath(outline.path)
            }
        }

        onDrawWithContent {
            drawRect(brush = topSheenBrush, size = size.copy(height = topSheenHeight))
            drawContent()
            drawPath(path = borderPath, brush = borderBrush, style = stroke)
        }
    }
}

/** Centralized, intentionally restrained haptics for meaningful user actions only. */
object EchoHaptics {
    fun recordingBoundary(haptics: androidx.compose.ui.hapticfeedback.HapticFeedback) = haptics.performHapticFeedback(HapticFeedbackType.LongPress)
    fun capture(haptics: androidx.compose.ui.hapticfeedback.HapticFeedback) = haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    fun tabSelection(haptics: androidx.compose.ui.hapticfeedback.HapticFeedback) = haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    fun shieldLock(haptics: androidx.compose.ui.hapticfeedback.HapticFeedback) = haptics.performHapticFeedback(HapticFeedbackType.LongPress)
    fun shieldUnlock(haptics: androidx.compose.ui.hapticfeedback.HapticFeedback) = haptics.performHapticFeedback(HapticFeedbackType.LongPress)
}

/**
 * The single sanctioned host for the floating mini player (M3.1 reserved, M3.2 fills it).
 * Content animates in/out; when `content` is null nothing is composed, so it consumes no height
 * and performs zero drawing (OLED blackout unloads the player through the host).
 */
@Composable
fun MiniPlayerHostSlot(
    hazeState: HazeState,
    hazeEnabled: Boolean,
    modifier: Modifier = Modifier,
    content: (@Composable () -> Unit)? = null,
) {
    AnimatedVisibility(
        visible = content != null,
        enter = fadeIn(tween(200)) + expandVertically(tween(200)),
        exit = fadeOut(tween(160)) + shrinkVertically(tween(160)),
        modifier = modifier,
    ) {
        // Explicit card shape: the slot must not inherit the default capsule shape and clip
        // the mini player's corners. The trailing spacer lives *inside* AnimatedVisibility so
        // it contributes zero height while hidden.
        Column(Modifier.fillMaxWidth()) {
            LiquidGlassChromeSurface(hazeState, hazeEnabled, Modifier.fillMaxWidth(), RoundedCornerShape(AudFrameShapes.card)) {
                content?.invoke()
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}
