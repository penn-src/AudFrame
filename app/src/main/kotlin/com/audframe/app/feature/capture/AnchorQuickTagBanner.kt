package com.audframe.app.feature.capture

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.audframe.app.R
import com.audframe.app.ui.components.LiquidGlassCard
import kotlinx.coroutines.delay

@Composable
fun AnchorQuickTagBanner(
    state: RecordingAnchorUiState,
    anchors: List<com.audframe.core.domain.model.MediaAnchor>,
    onEvent: (RecordingAnchorUiEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val anchor = state.bannerAnchor ?: return
    var noteDialogOpen by remember(anchor.id) { mutableStateOf(false) }
    var note by remember(anchor.id) { mutableStateOf(anchor.userNote.orEmpty()) }
    var selectedTag by remember(anchor.id) { mutableStateOf(anchor.tag) }

    LaunchedEffect(state.bannerToken, noteDialogOpen, anchor.id) {
        if (!noteDialogOpen) {
            delay(BANNER_DURATION_MS)
            onEvent(RecordingAnchorUiEvent.DismissBanner)
        }
    }

    val burstCount = anchor.burstGroupId?.let { groupId -> anchors.count { it.burstGroupId == groupId } } ?: 0
    LiquidGlassCard(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(formatAnchorTime(anchor.offsetMs), fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(if (anchor.type == com.audframe.core.domain.model.AnchorType.PHOTO) R.string.capture_banner_photo else R.string.capture_banner_bookmark),
                    style = MaterialTheme.typography.labelMedium,
                )
                if (burstCount > 1) {
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.capture_banner_burst_count, burstCount), style = MaterialTheme.typography.labelSmall)
                }
            }
            if (state.quickTags.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(state.quickTags, key = { it }, contentType = { "quick-tag" }) { tag ->
                        FilterChip(
                            selected = selectedTag == tag,
                            onClick = {
                                selectedTag = tag
                                onEvent(RecordingAnchorUiEvent.ApplyQuickTag(anchor.id, tag))
                            },
                            label = { Text(tag) },
                        )
                    }
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { noteDialogOpen = true }) { Text(stringResource(R.string.capture_add_note)) }
                TextButton(onClick = { onEvent(RecordingAnchorUiEvent.Undo(anchor.id)) }) { Text(stringResource(R.string.capture_undo)) }
            }
        }
    }

    if (noteDialogOpen) {
        AlertDialog(
            onDismissRequest = { noteDialogOpen = false },
            title = { Text(stringResource(R.string.capture_note_title)) },
            text = {
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text(stringResource(R.string.capture_note_label)) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 4,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onEvent(RecordingAnchorUiEvent.SaveAnnotation(anchor.id, selectedTag, note.trim().ifEmpty { null }))
                    noteDialogOpen = false
                }) { Text(stringResource(R.string.capture_save)) }
            },
            dismissButton = {
                TextButton(onClick = { noteDialogOpen = false }) { Text(stringResource(R.string.capture_cancel)) }
            },
        )
    }
}

fun formatAnchorTime(offsetMs: Long): String {
    val totalSeconds = offsetMs.coerceAtLeast(0L) / 1_000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "[%02d:%02d]".format(java.util.Locale.ROOT, minutes, seconds)
}

private const val BANNER_DURATION_MS = 3_000L
