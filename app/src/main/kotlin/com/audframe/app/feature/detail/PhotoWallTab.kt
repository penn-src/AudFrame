package com.audframe.app.feature.detail

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.audframe.app.R
import com.audframe.app.feature.capture.PhotoFileStore
import com.audframe.app.ui.components.LiquidGlassCard
import com.audframe.app.ui.theme.AudFrameShapes
import com.audframe.app.ui.theme.AudFrameSpacing
import com.audframe.app.ui.theme.AudFrameTabularStyle
import com.audframe.app.ui.theme.LocalAudFrameExtendedColors
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.StepStatus

/**
 * Photo wall: chronological gallery cards with thumbnail, tabular timestamp, localized vision status,
 * hairline divider, summary preview, restrained replay-12s pill and optional per-photo analysis action.
 * Tapping anywhere on a card opens [PhotoDetailViewerDialog].
 */
@Composable
fun PhotoWallTab(
    state: SessionDetailUiState,
    photoFileStore: PhotoFileStore,
    topContentPadding: Dp = 0.dp,
    bottomContentPadding: Dp,
    onEvent: (SessionDetailUiEvent) -> Unit,
) {
    val sessionId = state.session?.id.orEmpty()
    val burstCounts = state.photoAnchors.groupingBy { it.burstGroupId }.eachCount()
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = AudFrameSpacing.screenHorizontal,
            end = AudFrameSpacing.screenHorizontal,
            top = topContentPadding + 8.dp,
            bottom = navBarBottom + bottomContentPadding + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(AudFrameSpacing.cardGap),
    ) {
        item(key = "photos-insert", contentType = "action") {
            FilledTonalButton(
                onClick = { onEvent(SessionDetailUiEvent.OpenInsertPhotoDialog) },
                shape = RoundedCornerShape(AudFrameShapes.capsule),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.detail_photos_insert),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
        if (state.photoAnchors.isEmpty()) {
            item(key = "photos-empty", contentType = "empty") {
                LiquidGlassCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(AudFrameSpacing.cardPadding)) {
                        Text(
                            text = stringResource(R.string.detail_photos_empty_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.detail_photos_empty_body),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }
            }
            return@LazyColumn
        }
        items(state.photoAnchors, key = { it.id }, contentType = { "photo" }) { anchor ->
            PhotoWallCard(
                anchor = anchor,
                sessionId = sessionId,
                burstCount = anchor.burstGroupId?.let { burstCounts[it] } ?: 0,
                analyzing = anchor.id in state.analyzingPhotoIds,
                photoFileStore = photoFileStore,
                onOpen = { onEvent(SessionDetailUiEvent.OpenPhotoViewer(anchor.id)) },
                onPlay = { onEvent(SessionDetailUiEvent.SeekToPhoto(anchor)) },
                onAnalyze = { onEvent(SessionDetailUiEvent.AnalyzePhoto(anchor.id)) },
            )
        }
    }
}

@Composable
private fun PhotoWallCard(
    anchor: MediaAnchor,
    sessionId: String,
    burstCount: Int,
    analyzing: Boolean,
    photoFileStore: PhotoFileStore,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
    onAnalyze: () -> Unit,
) {
    val relativePath = anchor.photoRelativePath ?: return
    val summary = anchor.visionResult?.summary?.takeIf(String::isNotBlank)
    LiquidGlassCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = onOpen,
    ) {
        Column(Modifier.fillMaxWidth()) {
            AsyncThumbnail(
                store = photoFileStore,
                sessionId = sessionId,
                relativePath = relativePath,
                contentDescription = stringResource(R.string.capture_photo_thumbnail),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(204.dp)
                    .clip(RoundedCornerShape(topStart = AudFrameShapes.card, topEnd = AudFrameShapes.card)),
                maxLongEdgePx = 1_024,
            )
            Column(Modifier.padding(AudFrameSpacing.cardPadding)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = formatOffsetInput(anchor.offsetMs),
                        style = AudFrameTabularStyle,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (burstCount > 1) {
                        Spacer(Modifier.width(8.dp))
                        StatusPill(
                            text = stringResource(R.string.detail_photos_burst),
                            container = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    VisionStatusBadge(anchor.visionStatus)
                }
                anchor.tag?.takeIf(String::isNotBlank)?.let { tag ->
                    Text(
                        text = tag,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                anchor.userNote?.takeIf(String::isNotBlank)?.let { note ->
                    Text(
                        text = note,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                )
                if (summary != null) {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(14.dp))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilledTonalButton(
                        onClick = onPlay,
                        shape = RoundedCornerShape(AudFrameShapes.capsule),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = stringResource(R.string.detail_note_photo_play),
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.detail_photo_play_before_short),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    when {
                        analyzing -> {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text(
                                text = stringResource(R.string.detail_photos_analyzing),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                        anchor.visionStatus == StepStatus.PENDING || anchor.visionStatus == StepStatus.FAILED -> {
                            TextButton(
                                onClick = onAnalyze,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = stringResource(
                                        if (anchor.visionStatus == StepStatus.FAILED) {
                                            R.string.detail_photos_retry
                                        } else {
                                            R.string.detail_photos_analyze
                                        },
                                    ),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        }
                        else -> Unit
                    }
                }
            }
        }
    }
}

@Composable
private fun VisionStatusBadge(status: StepStatus) {
    val extendedColors = LocalAudFrameExtendedColors.current
    val (labelRes, container, contentColor) = when (status) {
        StepStatus.PENDING -> Triple(
            R.string.detail_photos_status_pending,
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
        StepStatus.RUNNING -> Triple(
            R.string.detail_photos_status_running,
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.8f),
            MaterialTheme.colorScheme.onSecondaryContainer,
        )
        StepStatus.COMPLETED -> Triple(
            R.string.detail_photos_status_completed,
            extendedColors.vadSpeechGreen.copy(alpha = 0.16f),
            extendedColors.vadSpeechGreen,
        )
        StepStatus.FAILED -> Triple(
            R.string.detail_photos_status_failed,
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.85f),
            MaterialTheme.colorScheme.onErrorContainer,
        )
        StepStatus.SKIPPED, StepStatus.SKIPPED_SILENCE -> Triple(
            R.string.detail_photos_status_skipped,
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    StatusPill(
        text = stringResource(labelRes),
        container = container,
        contentColor = contentColor,
    )
}

@Composable
private fun StatusPill(text: String, container: Color, contentColor: Color) {
    Surface(
        shape = RoundedCornerShape(AudFrameShapes.capsule),
        color = container,
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelMedium,
            color = contentColor,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}
