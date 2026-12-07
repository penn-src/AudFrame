package com.audframe.app.feature.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.audframe.app.R
import com.audframe.app.feature.capture.PhotoFileStore
import com.audframe.app.ui.components.EchoHaptics
import com.audframe.app.ui.components.LiquidGlassCard
import com.audframe.app.ui.theme.AudFrameShapes
import com.audframe.app.ui.theme.AudFrameSpacing
import com.audframe.app.ui.theme.AudFrameTabularStyle
import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.TranscriptSegment
import com.audframe.core.domain.timeline.TimelineEntry

/**
 * Transcript tab: speaker-labelled sentences interleaved with photo mini-cards and bookmark strips on
 * the merged timeline. Auto-follow scrolls the active sentence into view when playback belongs to this
 * session.
 */
@Composable
fun TranscriptTab(
    state: SessionDetailUiState,
    photoFileStore: PhotoFileStore,
    topContentPadding: Dp = 0.dp,
    bottomContentPadding: Dp,
    onEvent: (SessionDetailUiEvent) -> Unit,
) {
    val listState = rememberLazyListState()
    val haptics = LocalHapticFeedback.current
    val sessionId = state.session?.id.orEmpty()
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    LaunchedEffect(state.activeTimelineIndex, state.autoScrollTranscript) {
        val target = state.activeTimelineIndex
        if (state.autoScrollTranscript && target >= 0 && state.timelineEntries.isNotEmpty()) {
            // Offset by +1 because the auto-scroll toggle card occupies index 0 of the LazyColumn.
            val lazyIndex = (target + 1).coerceIn(1, state.timelineEntries.size)
            runCatching { listState.animateScrollToItem(lazyIndex) }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = AudFrameSpacing.screenHorizontal,
            end = AudFrameSpacing.screenHorizontal,
            top = topContentPadding + 8.dp,
            bottom = navBarBottom + bottomContentPadding + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(AudFrameSpacing.cardGap),
    ) {
        item(key = "transcript-controls", contentType = "controls") {
            LiquidGlassCard(Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = AudFrameSpacing.cardPadding, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.detail_transcript_auto_scroll),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = state.autoScrollTranscript,
                        onCheckedChange = { enabled ->
                            EchoHaptics.tabSelection(haptics)
                            onEvent(SessionDetailUiEvent.SetAutoScroll(enabled))
                        },
                    )
                }
            }
        }
        if (state.timelineEntries.isEmpty()) {
            item(key = "transcript-empty", contentType = "empty") {
                TranscriptEmptyState(onEvent)
            }
            return@LazyColumn
        }
        if (state.segments.isEmpty()) {
            item(key = "transcript-empty-segments", contentType = "empty") {
                TranscriptEmptyState(onEvent)
            }
        }
        itemsIndexed(
            items = state.timelineEntries,
            key = { index, entry -> timelineKey(index, entry) },
            contentType = { _, entry -> if (entry is TimelineEntry.SegmentEntry) "segment" else "anchor" },
        ) { _, entry ->
            when (entry) {
                is TimelineEntry.SegmentEntry -> TranscriptSegmentRow(
                    segment = entry.segment,
                    active = entry.segmentIndex == state.activeSegmentIndex,
                    onSeek = { onEvent(SessionDetailUiEvent.SeekToCitation(entry.segment.startSessionMs)) },
                    onEdit = { onEvent(SessionDetailUiEvent.StartEditSegment(entry.segment)) },
                )
                is TimelineEntry.AnchorEntry -> TimelineAnchorRow(
                    anchor = entry.anchor,
                    sessionId = sessionId,
                    photoFileStore = photoFileStore,
                    onOpenPhoto = { onEvent(SessionDetailUiEvent.OpenPhotoViewer(entry.anchor.id)) },
                    onPlay = { onEvent(SessionDetailUiEvent.SeekToPhoto(entry.anchor)) },
                )
            }
        }
    }
}

private fun timelineKey(index: Int, entry: TimelineEntry): String = when (entry) {
    is TimelineEntry.SegmentEntry -> "seg-${entry.segment.id}"
    is TimelineEntry.AnchorEntry -> "anchor-${entry.anchor.id}"
}

@Composable
private fun TranscriptEmptyState(onEvent: (SessionDetailUiEvent) -> Unit) {
    LiquidGlassCard(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AudFrameSpacing.cardPadding),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.detail_transcript_empty_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.detail_transcript_empty_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
            FilledTonalButton(
                onClick = { onEvent(SessionDetailUiEvent.StartGenerateFirstNote) },
                shape = RoundedCornerShape(AudFrameShapes.capsule),
                modifier = Modifier.padding(top = 16.dp),
            ) {
                Text(stringResource(R.string.detail_transcript_start_transcribe))
            }
        }
    }
}

// ------------------------------------------------------------------ rows

@Composable
private fun TranscriptSegmentRow(
    segment: TranscriptSegment,
    active: Boolean,
    onSeek: () -> Unit,
    onEdit: () -> Unit,
) {
    val activeTint = if (active) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.34f) else Color.Unspecified
    LiquidGlassCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = onSeek,
        tintOverlay = activeTint,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
        ) {
            if (active) {
                Box(
                    modifier = Modifier
                        .padding(start = 10.dp, top = 16.dp, bottom = 16.dp)
                        .width(3.dp)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(AudFrameShapes.capsule))
                        .background(MaterialTheme.colorScheme.primary),
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(
                        start = if (active) 12.dp else AudFrameSpacing.cardPadding,
                        end = AudFrameSpacing.cardPadding,
                        top = 16.dp,
                        bottom = 16.dp,
                    ),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SpeakerBadge(segment.speakerLabel)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = formatOffsetInput(segment.startSessionMs),
                        style = AudFrameTabularStyle,
                        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = onSeek, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = stringResource(R.string.playback_action_play),
                            tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Edit,
                            contentDescription = stringResource(R.string.detail_transcript_edit),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                Text(
                    text = segment.text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun SpeakerBadge(label: String?) {
    val text = label ?: stringResource(R.string.detail_transcript_speaker_unlabeled)
    val color = speakerColor(label)
    Surface(
        shape = RoundedCornerShape(AudFrameShapes.capsule),
        color = color.copy(alpha = 0.16f),
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelMedium,
            color = color,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun speakerColor(label: String?): Color {
    val scheme = MaterialTheme.colorScheme
    return when {
        label == null -> scheme.onSurfaceVariant
        label.contains("老师") || label.contains("左") -> scheme.primary
        label.contains("学生") || label.contains("右") -> scheme.tertiary
        else -> scheme.secondary
    }
}

@Composable
private fun TimelineAnchorRow(
    anchor: MediaAnchor,
    sessionId: String,
    photoFileStore: PhotoFileStore,
    onOpenPhoto: () -> Unit,
    onPlay: () -> Unit,
) {
    val photoPath = anchor.photoRelativePath
    if (anchor.type == AnchorType.PHOTO && photoPath != null) {
        LiquidGlassCard(
            modifier = Modifier.fillMaxWidth(),
            onClick = onOpenPhoto,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AsyncThumbnail(
                    store = photoFileStore,
                    sessionId = sessionId,
                    relativePath = photoPath,
                    contentDescription = stringResource(R.string.capture_photo_thumbnail),
                    modifier = Modifier
                        .size(64.dp)
                        .clip(RoundedCornerShape(14.dp)),
                    maxLongEdgePx = 512,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.detail_transcript_photo_taken),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    val burstLabel = stringResource(R.string.detail_photos_burst)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(top = 2.dp),
                    ) {
                        Text(
                            text = formatOffsetInput(anchor.offsetMs),
                            style = AudFrameTabularStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (anchor.burstGroupId != null) {
                            Text(
                                text = "· $burstLabel",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    anchor.tag?.takeIf(String::isNotBlank)?.let { tag ->
                        Text(
                            text = tag,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
                IconButton(onClick = onPlay) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = stringResource(R.string.detail_note_photo_play),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    } else {
        BookmarkStrip(anchor, onPlay)
    }
}

@Composable
private fun BookmarkStrip(anchor: MediaAnchor, onPlay: () -> Unit) {
    LiquidGlassCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = onPlay,
        shape = RoundedCornerShape(AudFrameShapes.panel),
        tintOverlay = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.32f),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = AudFrameSpacing.cardPadding, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Bookmark,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.secondary,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.detail_transcript_bookmark),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.secondary,
            )
            Text(
                text = formatOffsetInput(anchor.offsetMs),
                style = AudFrameTabularStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp),
            )
            val tag = anchor.tag?.takeIf(String::isNotBlank)
            if (tag != null) {
                Text(
                    text = " · $tag",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            IconButton(onClick = onPlay, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = stringResource(R.string.playback_action_play),
                    tint = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
