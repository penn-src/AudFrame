package com.audframe.app.feature.importing

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.audframe.app.R
import com.audframe.app.recording.RecordingFormat
import com.audframe.app.ui.components.AudFrameAmbientBackdrop
import com.audframe.app.ui.components.LiquidGlassCard
import com.audframe.app.ui.components.LocalBackdropHazeState
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong

/**
 * Material3 [ModalBottomSheet] for Milestone 4.4 external audio + gallery photo import.
 *
 * Hosts an independent ambient backdrop + [HazeState] inside the sheet window so every
 * [LiquidGlassCard] refracts its sibling backdrop without introducing extra blur call sites
 * or `PointerEventPass.Initial` modifiers.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportSessionSheet(
    state: ImportSessionUiState,
    onEvent: (ImportSessionUiEvent) -> Unit,
    onShowErrorDetail: ((messageRes: Int, detail: String?) -> Unit)? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sheetBackdropHazeState = remember { HazeState() }
    ModalBottomSheet(
        onDismissRequest = { onEvent(ImportSessionUiEvent.Dismiss) },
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
                    ImportSessionSheetContent(
                        state = state,
                        onEvent = onEvent,
                        onShowErrorDetail = onShowErrorDetail,
                        modifier = Modifier.navigationBarsPadding(),
                    )
                }
            }
        }
    }
}

@Composable
internal fun ImportSessionSheetContent(
    state: ImportSessionUiState,
    onEvent: (ImportSessionUiEvent) -> Unit,
    onShowErrorDetail: ((messageRes: Int, detail: String?) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.import_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { onEvent(ImportSessionUiEvent.Dismiss) }) {
                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.import_action_cancel))
            }
        }

        state.errorMessageRes?.let { errRes ->
            LiquidGlassCard(
                modifier = Modifier.fillMaxWidth(),
                onClick = onShowErrorDetail?.let { handler -> { handler(errRes, state.errorDetail) } },
                shape = RoundedCornerShape(16.dp),
                tintOverlay = MaterialTheme.colorScheme.error.copy(alpha = 0.08f),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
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
                            text = stringResource(errRes),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        state.errorDetail?.takeIf(String::isNotBlank)?.let { detail ->
                            Text(
                                text = detail,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (onShowErrorDetail != null) {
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

        // ---- Step A: External audio file selection & decoding ----
        AudioStepSection(state = state, onEvent = onEvent)

        // ---- Step B: Optional gallery photos & EXIF timeline alignment ----
        state.stagedAudio?.let { stagedAudio ->
            PhotosStepSection(
                stagedAudio = stagedAudio,
                state = state,
                onEvent = onEvent,
            )
        }

        Spacer(Modifier.height(4.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = { onEvent(ImportSessionUiEvent.Dismiss) },
                enabled = !state.isCommitting,
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.import_action_cancel))
            }
            Button(
                onClick = { onEvent(ImportSessionUiEvent.ConfirmImport) },
                enabled = state.canConfirm,
                modifier = Modifier.weight(1f),
            ) {
                if (state.isCommitting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(stringResource(R.string.import_action_confirm))
            }
        }
    }
}

@Composable
private fun AudioStepSection(
    state: ImportSessionUiState,
    onEvent: (ImportSessionUiEvent) -> Unit,
) {
    LiquidGlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = stringResource(R.string.import_step_audio_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )

            when {
                state.isDecodingAudio -> {
                    val progress = state.audioProgress
                    val percent = ((progress?.fraction ?: 0f) * 100f).toInt().coerceIn(0, 100)
                    Text(
                        text = stringResource(
                            R.string.import_audio_decoding_progress,
                            percent,
                            RecordingFormat.formatDurationMs(progress?.decodedDurationMs ?: 0L),
                            progress?.completedChunks ?: 0,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (progress != null && progress.fraction > 0f) {
                        LinearProgressIndicator(
                            progress = { progress.fraction.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }

                state.stagedAudio == null -> {
                    Text(
                        text = stringResource(R.string.import_supported_formats_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = { onEvent(ImportSessionUiEvent.PickAudioClicked) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.AudioFile, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.import_action_pick_audio))
                    }
                }

                else -> {
                    val staged = state.stagedAudio
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = staged.sourceMetadata.displayName,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = stringResource(
                                    R.string.import_audio_summary_meta,
                                    staged.sourceMetadata.format.extension.uppercase(),
                                    RecordingFormat.formatDurationMs(staged.totalDurationMs),
                                    staged.chunks.size,
                                    RecordingFormat.formatDurationMs(staged.speechDurationMs),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        TextButton(onClick = { onEvent(ImportSessionUiEvent.PickAudioClicked) }) {
                            Text(stringResource(R.string.import_action_repick_audio))
                        }
                    }

                    OutlinedTextField(
                        value = state.title,
                        onValueChange = { onEvent(ImportSessionUiEvent.UpdateTitle(it)) },
                        label = { Text(stringResource(R.string.import_field_title_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Text(
                        text = stringResource(R.string.import_field_scene_label),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        state.scenes.forEach { preset ->
                            FilterChip(
                                selected = preset.id == state.selectedSceneId,
                                onClick = { onEvent(ImportSessionUiEvent.SelectScene(preset.id)) },
                                label = { Text(preset.name) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PhotosStepSection(
    stagedAudio: StagedAudioImport,
    state: ImportSessionUiState,
    onEvent: (ImportSessionUiEvent) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.import_step_photos_title, state.photos.size),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(
                        if (stagedAudio.sourceMetadata.referenceTimeKnown) {
                            R.string.import_exif_window_available_hint
                        } else {
                            R.string.import_exif_window_missing_hint
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(
                onClick = { onEvent(ImportSessionUiEvent.PickPhotosClicked) },
                enabled = !state.isStagingPhotos && !state.isCommitting,
            ) {
                Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.import_action_add_photos))
            }
        }

        if (state.isStagingPhotos) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        state.photos.forEach { photo ->
            ImportPhotoCard(
                photo = photo,
                totalDurationMs = stagedAudio.totalDurationMs,
                onOffsetChange = { newOffsetMs ->
                    onEvent(ImportSessionUiEvent.UpdatePhotoOffset(photo.id, newOffsetMs))
                },
                onRemove = { onEvent(ImportSessionUiEvent.RemovePhoto(photo.id)) },
            )
        }
    }
}

@Composable
private fun ImportPhotoCard(
    photo: StagedImportPhoto,
    totalDurationMs: Long,
    onOffsetChange: (Long) -> Unit,
    onRemove: () -> Unit,
) {
    val maxRange = totalDurationMs.coerceAtLeast(1L).toFloat()
    val previewBitmap by produceState<ImageBitmap?>(initialValue = null, key1 = photo.previewThumbFile?.absolutePath) {
        val file = photo.previewThumbFile
        value = if (file != null && file.isFile) {
            withContext(Dispatchers.IO) {
                runCatching { BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap() }.getOrNull()
            }
        } else {
            null
        }
    }

    LiquidGlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    val bmp = previewBitmap
                    if (bmp != null) {
                        Image(
                            bitmap = bmp,
                            contentDescription = photo.displayName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(56.dp),
                        )
                    } else {
                        Icon(
                            Icons.Rounded.Image,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = photo.displayName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (photo.matchedByExif) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        },
                    ) {
                        Text(
                            text = stringResource(
                                if (photo.matchedByExif) {
                                    R.string.import_photo_badge_exif_matched
                                } else {
                                    R.string.import_photo_badge_exif_unmatched
                                },
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (photo.matchedByExif) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }

                IconButton(onClick = onRemove) {
                    Icon(
                        Icons.Rounded.DeleteOutline,
                        contentDescription = stringResource(R.string.import_action_remove_photo),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(
                        Icons.Rounded.Schedule,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = stringResource(
                            R.string.import_photo_offset_label,
                            RecordingFormat.formatDurationMs(photo.offsetMs),
                            RecordingFormat.formatDurationMs(totalDurationMs),
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            Slider(
                value = photo.offsetMs.toFloat().coerceIn(0f, maxRange),
                onValueChange = { onOffsetChange(it.roundToLong()) },
                valueRange = 0f..maxRange,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
