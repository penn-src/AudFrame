package com.audframe.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.audframe.app.R
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

enum class FeedbackSeverity { WARNING, ERROR, INFO }

data class FeedbackAction(
    val label: String,
    val onClick: () -> Unit,
)

data class AppFeedbackSheetState(
    val severity: FeedbackSeverity,
    val title: String,
    val summary: String,
    val details: List<String> = emptyList(),
    val primaryAction: FeedbackAction? = null,
    val dismissLabel: String? = null,
)

private data class SeverityVisuals(
    val icon: ImageVector,
    val accentColor: Color,
    val badgeOuterColor: Color,
    val badgeInnerColor: Color,
    val cardTintOverlay: Color,
)

/**
 * Unified Liquid Glass bottom sheet for validation errors, blocked actions, missing permissions,
 * and runtime failures.
 *
 * Hosts an independent ambient backdrop + [HazeState] inside the sheet window so [LiquidGlassCard]
 * refracts its sibling backdrop without introducing extra blur call sites or initial-pass pointer
 * interception.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppFeedbackBottomSheet(
    state: AppFeedbackSheetState,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sheetBackdropHazeState = remember { HazeState() }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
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
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    BottomSheetDefaults.DragHandle()
                    AppFeedbackSheetContent(
                        state = state,
                        onDismiss = onDismiss,
                        modifier = Modifier.navigationBarsPadding(),
                    )
                }
            }
        }
    }
}

@Composable
private fun AppFeedbackSheetContent(
    state: AppFeedbackSheetState,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val visuals = severityVisuals(state.severity)
    val sanitizedDetails = remember(state.details) {
        state.details.map(String::trim).filter(String::isNotEmpty)
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(top = 6.dp, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            modifier = Modifier
                .size(68.dp)
                .clip(CircleShape)
                .background(visuals.badgeOuterColor),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(50.dp)
                    .clip(CircleShape)
                    .background(visuals.badgeInnerColor),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = visuals.icon,
                    contentDescription = null,
                    tint = visuals.accentColor,
                    modifier = Modifier.size(28.dp),
                )
            }
        }

        Text(
            text = state.title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )

        LiquidGlassCard(
            modifier = Modifier.fillMaxWidth(),
            tintOverlay = visuals.cardTintOverlay,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (state.summary.isNotBlank()) {
                    Text(
                        text = state.summary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                if (state.summary.isNotBlank() && sanitizedDetails.isNotEmpty()) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                    )
                }
                if (sanitizedDetails.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        sanitizedDetails.forEach { line ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .padding(top = 8.dp)
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(visuals.accentColor),
                                )
                                Text(
                                    text = line,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(2.dp))

        val primary = state.primaryAction
        if (primary != null) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = {
                        onDismiss()
                        primary.onClick()
                    },
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                ) {
                    Text(
                        text = primary.label,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                OutlinedButton(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text(
                        text = state.dismissLabel ?: stringResource(R.string.feedback_action_later),
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
            }
        } else {
            Button(
                onClick = onDismiss,
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
            ) {
                Text(
                    text = state.dismissLabel ?: stringResource(R.string.feedback_action_got_it),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun severityVisuals(severity: FeedbackSeverity): SeverityVisuals {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val scheme = MaterialTheme.colorScheme
    return when (severity) {
        FeedbackSeverity.WARNING -> {
            val amber = if (isDark) Color(0xFFFFB74D) else Color(0xFFD97706)
            SeverityVisuals(
                icon = Icons.Rounded.WarningAmber,
                accentColor = amber,
                badgeOuterColor = amber.copy(alpha = if (isDark) 0.16f else 0.14f),
                badgeInnerColor = amber.copy(alpha = if (isDark) 0.24f else 0.20f),
                cardTintOverlay = amber.copy(alpha = if (isDark) 0.12f else 0.10f),
            )
        }
        FeedbackSeverity.ERROR -> {
            val coral = if (isDark) Color(0xFFFF7A70) else Color(0xFFD9383A)
            SeverityVisuals(
                icon = Icons.Rounded.ErrorOutline,
                accentColor = coral,
                badgeOuterColor = coral.copy(alpha = if (isDark) 0.16f else 0.14f),
                badgeInnerColor = coral.copy(alpha = if (isDark) 0.24f else 0.20f),
                cardTintOverlay = coral.copy(alpha = if (isDark) 0.12f else 0.10f),
            )
        }
        FeedbackSeverity.INFO -> {
            val infoBlue = scheme.primary
            SeverityVisuals(
                icon = Icons.Rounded.Info,
                accentColor = infoBlue,
                badgeOuterColor = infoBlue.copy(alpha = if (isDark) 0.16f else 0.13f),
                badgeInnerColor = infoBlue.copy(alpha = if (isDark) 0.24f else 0.18f),
                cardTintOverlay = infoBlue.copy(alpha = if (isDark) 0.10f else 0.08f),
            )
        }
    }
}
