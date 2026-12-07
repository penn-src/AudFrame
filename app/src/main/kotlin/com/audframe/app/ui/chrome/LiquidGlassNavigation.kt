package com.audframe.app.ui.chrome

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.audframe.app.R
import com.audframe.app.ui.components.EchoHaptics
import com.audframe.app.ui.components.LiquidGlassChromeSurface
import com.audframe.app.ui.components.MiniPlayerHostSlot
import com.audframe.app.ui.theme.AudFrameShapes
import com.audframe.core.ai.config.AiMode
import dev.chrisbanes.haze.HazeState

@Composable
fun LiquidGlassTopBar(
    title: String,
    subtitle: String,
    hazeState: HazeState,
    aiMode: AiMode,
    modifier: Modifier = Modifier,
    onBackClick: (() -> Unit)? = null,
    onSearchClick: (() -> Unit)? = null,
    showModeBadge: Boolean = true,
    trailingAction: (@Composable () -> Unit)? = null,
) {
    val hasTrailingIcon = onSearchClick != null || trailingAction != null
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val scrimColor = MaterialTheme.colorScheme.background
    Box(modifier.fillMaxWidth()) {
        // Soft top scrim above scrolled content and below the floating pill to keep status bar readable.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(statusBarTop + 22.dp)
                .drawWithCache {
                    val brush = Brush.verticalGradient(
                        0f to scrimColor,
                        0.80f to scrimColor.copy(alpha = 0.98f),
                        1f to Color.Transparent,
                    )
                    onDrawBehind { drawRect(brush) }
                },
        )
        LiquidGlassChromeSurface(
            hazeState = hazeState,
            hazeEnabled = true,
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            shape = RoundedCornerShape(20.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = if (onBackClick != null) 6.dp else 18.dp,
                        end = if (hasTrailingIcon) 8.dp else 18.dp,
                        top = 12.dp,
                        bottom = 12.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                onBackClick?.let { onBack ->
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.detail_action_back),
                        )
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (showModeBadge) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (aiMode == AiMode.LIVE_BYOK) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        },
                    ) {
                        Text(
                            text = stringResource(
                                if (aiMode == AiMode.LIVE_BYOK) R.string.chrome_live_byok else R.string.chrome_offline_fixture,
                            ),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                        )
                    }
                }
                trailingAction?.invoke()
                onSearchClick?.let { onClick ->
                    IconButton(onClick = onClick) {
                        Icon(Icons.Rounded.Search, stringResource(R.string.search_open))
                    }
                }
            }
        }
    }
}

@Composable
fun LiquidGlassBottomNavBar(
    selectedTab: Int,
    compact: Boolean,
    hazeState: HazeState,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    miniPlayer: (@Composable () -> Unit)? = null,
) {
    val haptics = LocalHapticFeedback.current
    val height by animateDpAsState(if (compact) 56.dp else 72.dp, tween(200), label = "nav-height")
    Column(modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 24.dp, vertical = 14.dp)) {
        MiniPlayerHostSlot(hazeState, true, content = miniPlayer)
        LiquidGlassChromeSurface(hazeState, true) {
            Row(
                modifier = Modifier.fillMaxWidth().height(height).padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BottomNavTab(
                    selected = selectedTab == 0,
                    compact = compact,
                    onSelect = { EchoHaptics.tabSelection(haptics); onSelect(0) },
                    icon = Icons.Rounded.Folder,
                    label = stringResource(R.string.tab_library),
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
                BottomNavTab(
                    selected = selectedTab == 1,
                    compact = compact,
                    onSelect = { EchoHaptics.tabSelection(haptics); onSelect(1) },
                    icon = Icons.Rounded.Mic,
                    label = stringResource(R.string.tab_record),
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
                BottomNavTab(
                    selected = selectedTab == 2,
                    compact = compact,
                    onSelect = { EchoHaptics.tabSelection(haptics); onSelect(2) },
                    icon = Icons.Rounded.Tune,
                    label = stringResource(R.string.tab_settings),
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
        }
    }
}

@Composable
private fun BottomNavTab(
    selected: Boolean,
    compact: Boolean,
    onSelect: () -> Unit,
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
) {
    val containerColor by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else Color.Transparent,
        tween(200),
        label = "bottom-nav-tab-bg",
    )
    val contentTint by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        tween(200),
        label = "bottom-nav-tab-tint",
    )
    val capsuleShape = RoundedCornerShape(AudFrameShapes.capsule)
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Tab,
                onClick = onSelect,
            )
            .padding(vertical = 6.dp, horizontal = 2.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(capsuleShape)
                .background(containerColor)
                .indication(
                    interactionSource = interactionSource,
                    indication = ripple(bounded = true, color = MaterialTheme.colorScheme.primary),
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (compact) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = contentTint,
                    modifier = Modifier.size(22.dp),
                )
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = label,
                        tint = contentTint,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = contentTint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
