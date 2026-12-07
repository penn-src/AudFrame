package com.audframe.app.feature.capture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Photo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.audframe.app.R
import com.audframe.app.ui.components.LiquidGlassCard
import com.audframe.app.ui.theme.AudFrameSpacing
import com.audframe.app.ui.theme.AudFrameTabularStyle
import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.MediaAnchor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val thumbnailCache = object : LruCache<String, Bitmap>(2_048) {
    override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1_024).coerceAtLeast(1)
}

@Composable
fun RecordingAnchorTimeline(
    sessionId: String,
    anchors: List<MediaAnchor>,
    photoFileStore: PhotoFileStore,
    onEvent: (RecordingAnchorUiEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    var editingAnchor by remember { mutableStateOf<MediaAnchor?>(null) }
    val burstCounts = remember(anchors) {
        anchors.mapNotNull { it.burstGroupId }.groupingBy { it }.eachCount()
    }
    LiquidGlassCard(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AudFrameSpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.capture_timeline_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.weight(1f))
                if (anchors.isNotEmpty()) {
                    Text(
                        text = anchors.size.toString(),
                        style = AudFrameTabularStyle.copy(fontSize = 12.5.sp, lineHeight = 18.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (anchors.isEmpty()) {
                Text(
                    text = stringResource(R.string.capture_timeline_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(anchors, key = { it.id }, contentType = { it.type }) { anchor ->
                        AnchorTimelineItem(
                            sessionId = sessionId,
                            anchor = anchor,
                            photoFileStore = photoFileStore,
                            burstCount = anchor.burstGroupId?.let { burstCounts[it] } ?: 0,
                            onClick = { editingAnchor = anchor },
                        )
                    }
                }
            }
        }
    }

    editingAnchor?.let { anchor ->
        var tag by remember(anchor.id) { mutableStateOf(anchor.tag.orEmpty()) }
        var note by remember(anchor.id) { mutableStateOf(anchor.userNote.orEmpty()) }
        AlertDialog(
            onDismissRequest = { editingAnchor = null },
            title = { Text(stringResource(R.string.capture_edit_anchor)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = tag,
                        onValueChange = { tag = it },
                        label = { Text(stringResource(R.string.capture_tag_label)) },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = note,
                        onValueChange = { note = it },
                        label = { Text(stringResource(R.string.capture_note_label)) },
                        minLines = 2,
                        maxLines = 4,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onEvent(RecordingAnchorUiEvent.SaveAnnotation(anchor.id, tag.trim().ifEmpty { null }, note.trim().ifEmpty { null }))
                    editingAnchor = null
                }) { Text(stringResource(R.string.capture_save)) }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        onEvent(RecordingAnchorUiEvent.Undo(anchor.id))
                        editingAnchor = null
                    }) { Text(stringResource(R.string.capture_delete)) }
                    TextButton(onClick = { editingAnchor = null }) { Text(stringResource(R.string.capture_cancel)) }
                }
            },
        )
    }
}

@Composable
private fun AnchorTimelineItem(
    sessionId: String,
    anchor: MediaAnchor,
    photoFileStore: PhotoFileStore,
    burstCount: Int,
    onClick: () -> Unit,
) {
    val itemShape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .width(116.dp)
            .clip(itemShape)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.34f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = true),
                onClick = onClick,
            )
            .padding(6.dp),
    ) {
        if (anchor.type == AnchorType.PHOTO && anchor.photoRelativePath != null) {
            PhotoThumbnail(sessionId, anchor, photoFileStore, burstCount)
        } else {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(72.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Bookmark, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = formatAnchorTime(anchor.offsetMs),
                style = AudFrameTabularStyle.copy(fontSize = 11.5.sp, lineHeight = 16.sp),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
            )
            Spacer(Modifier.width(4.dp))
            val label = anchor.tag ?: anchor.userNote
            if (label != null) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (burstCount > 1) {
            Text(
                text = stringResource(R.string.capture_burst_badge),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun PhotoThumbnail(sessionId: String, anchor: MediaAnchor, photoFileStore: PhotoFileStore, burstCount: Int) {
    val photoPath = anchor.photoRelativePath ?: return
    val bitmap by produceState<Bitmap?>(initialValue = null, sessionId, photoPath) {
        value = withContext(Dispatchers.IO) {
            val file = photoFileStore.thumbnailFileFor(sessionId, photoPath)
            val key = file.absolutePath
            thumbnailCache.get(key) ?: if (file.isFile) {
                BitmapFactory.decodeFile(key)?.also { thumbnailCache.put(key, it) }
            } else {
                null
            }
        }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .height(72.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        val loadedBitmap = bitmap
        if (loadedBitmap != null) {
            Image(
                bitmap = loadedBitmap.asImageBitmap(),
                contentDescription = stringResource(R.string.capture_photo_thumbnail),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(72.dp),
                contentScale = ContentScale.Crop,
            )
        } else {
            Icon(Icons.Rounded.Photo, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val badge = anchor.tag ?: if (burstCount > 1) stringResource(R.string.capture_burst_badge) else null
        if (badge != null) {
            Text(
                badge,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.9f))
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
