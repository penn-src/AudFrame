package com.audframe.app.feature.detail

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.audframe.app.R
import com.audframe.app.feature.capture.PhotoFileStore
import com.audframe.app.feature.export.ExportSessionDialog
import com.audframe.app.feature.storage.ArchiveAudioConfirmDialog
import com.audframe.app.ui.components.EchoHaptics
import com.audframe.app.ui.components.AudFrameAmbientBackdrop
import com.audframe.app.ui.components.LiquidGlassChromeSurface
import com.audframe.app.ui.components.LocalBackdropHazeState
import com.audframe.app.ui.theme.AudFrameShapes
import com.audframe.core.ai.config.AiMode
import com.audframe.core.domain.model.SessionTitlePolicy
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

/**
 * Session detail host (M3.3): back + title + 4-segment capsule on top, tab content below.
 * Only the top chrome uses blur effect; every list / card below stays blur-free (ARCHITECTURE 5).
 */
@Suppress("UNUSED_PARAMETER")
@Composable
fun SessionDetailScreen(
    state: SessionDetailUiState,
    hazeState: HazeState,
    aiMode: AiMode,
    photoFileStore: PhotoFileStore,
    topContentPadding: androidx.compose.ui.unit.Dp,
    bottomContentPadding: androidx.compose.ui.unit.Dp,
    onEvent: (SessionDetailUiEvent) -> Unit,
    onBack: () -> Unit,
    onMessage: (Int) -> Unit,
    onCreateCustomScene: () -> Unit = {},
) {
    // The host owns the single BackHandler so camera / OLED shields win over the detail page.
    val haptics = LocalHapticFeedback.current
    val clipboard = LocalClipboardManager.current

    val density = LocalDensity.current
    val detailBackdropHazeState = remember { HazeState() }
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    var topChromeHeight by remember { mutableStateOf(statusBarTop + 132.dp) }

    // Three flat sibling layers: ambient aurora backdrop (z=0), scrollable tabs (z=1),
    // and floating glass top chrome sampling both (no haze cycle).
    Box(
        Modifier
            .fillMaxSize()
            // Silent click sink blocks taps to siblings below without consuming scrolls or child taps.
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {},
    ) {
        AudFrameAmbientBackdrop(
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(detailBackdropHazeState, zIndex = 0f)
                .hazeSource(hazeState, zIndex = 0f),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                // Content is a strict sibling of DetailTopChrome: top chrome blurs z=0 and z=1.
                .hazeSource(hazeState, zIndex = 1f),
        ) {
            CompositionLocalProvider(
                LocalBackdropHazeState provides detailBackdropHazeState,
                LocalContentColor provides MaterialTheme.colorScheme.onBackground,
            ) {
                val effectiveTopPadding = topContentPadding + topChromeHeight
                AnimatedContent(
                    targetState = state.selectedTab,
                    transitionSpec = { (fadeIn(tween(180)) + slideInVertically(tween(180)) { it / 40 }).togetherWith(fadeOut(tween(150))) },
                    label = "detail-tab",
                    modifier = Modifier.fillMaxSize(),
                ) { tab ->
                    when (tab) {
                        SessionDetailTab.NOTE -> NoteTab(
                            state = state,
                            photoFileStore = photoFileStore,
                            topContentPadding = effectiveTopPadding,
                            bottomContentPadding = bottomContentPadding,
                            onEvent = onEvent,
                            onCopyLatex = { raw ->
                                clipboard.setText(AnnotatedString(raw))
                                onMessage(R.string.detail_note_math_copied)
                            },
                        )
                        SessionDetailTab.TRANSCRIPT -> TranscriptTab(
                            state = state,
                            photoFileStore = photoFileStore,
                            topContentPadding = effectiveTopPadding,
                            bottomContentPadding = bottomContentPadding,
                            onEvent = onEvent,
                        )
                        SessionDetailTab.PHOTOS -> PhotoWallTab(
                            state = state,
                            photoFileStore = photoFileStore,
                            topContentPadding = effectiveTopPadding,
                            bottomContentPadding = bottomContentPadding,
                            onEvent = onEvent,
                        )
                        SessionDetailTab.QA -> QaTab(
                            state = state,
                            topContentPadding = effectiveTopPadding,
                            bottomContentPadding = bottomContentPadding,
                            onCopyLatex = { raw ->
                                clipboard.setText(AnnotatedString(raw))
                                onMessage(R.string.detail_note_math_copied)
                            },
                            onEvent = onEvent,
                        )
                    }
                }
            }
        }
        DetailTopChrome(
            state = state,
            hazeState = hazeState,
            onEvent = onEvent,
            onBack = onBack,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .onSizeChanged { size ->
                    if (size.height > 0) {
                        topChromeHeight = with(density) { size.height.toDp() }
                    }
                },
        )
    }

    // ---- dialogs hosted above the tab content -------------------------------------------
    state.archiveConfirm?.let { confirm ->
        ArchiveAudioConfirmDialog(
            state = confirm,
            isArchiving = state.isArchivingAudio,
            onConfirm = {
                EchoHaptics.tabSelection(haptics)
                onEvent(SessionDetailUiEvent.ConfirmArchiveAudio)
            },
            onDismiss = { onEvent(SessionDetailUiEvent.DismissArchiveDialog) },
        )
    }
    if (state.showExportDialog) {
        ExportSessionDialog(
            includeTranscript = state.exportIncludeTranscript,
            isExporting = state.isExporting,
            isPicking = state.exportPickerRequestId != null,
            onIncludeTranscriptChange = { onEvent(SessionDetailUiEvent.SetExportIncludeTranscript(it)) },
            onPickDirectory = { onEvent(SessionDetailUiEvent.PickExportDirectory) },
            onShareZip = { onEvent(SessionDetailUiEvent.ExportZip) },
            onDismiss = { onEvent(SessionDetailUiEvent.DismissExportDialog) },
        )
    }
    state.editingSegment?.let { segment ->
        var text by remember(segment.id) { mutableStateOf(segment.text) }
        AlertDialog(
            onDismissRequest = { onEvent(SessionDetailUiEvent.CancelEditSegment) },
            title = { Text(stringResource(R.string.detail_transcript_edit_title)) },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(stringResource(R.string.detail_transcript_edit_hint)) },
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = { EchoHaptics.tabSelection(haptics); onEvent(SessionDetailUiEvent.SaveSegmentEdit(text)) }) {
                    Text(stringResource(R.string.capture_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { onEvent(SessionDetailUiEvent.CancelEditSegment) }) {
                    Text(stringResource(R.string.capture_cancel))
                }
            },
        )
    }

    if (state.showRegenerateDialog) {
        val orderedPresets = remember(state.scenePresets) {
            state.scenePresets.sortedWith(compareBy({ it.isBuiltIn }, { it.name }))
        }
        AlertDialog(
            onDismissRequest = { onEvent(SessionDetailUiEvent.DismissRegenerateDialog) },
            title = { Text(stringResource(R.string.detail_note_regenerate_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(stringResource(R.string.detail_note_regenerate_body), style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(4.dp))
                    orderedPresets.forEach { preset ->
                        Surface(
                            onClick = { EchoHaptics.tabSelection(haptics); onEvent(SessionDetailUiEvent.ConfirmRegenerate(preset.id)) },
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = preset.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (!preset.isBuiltIn) {
                                        Surface(
                                            shape = RoundedCornerShape(AudFrameShapes.capsule),
                                            color = MaterialTheme.colorScheme.primaryContainer,
                                        ) {
                                            Text(
                                                text = stringResource(R.string.settings_scene_custom_badge),
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                }
                                if (preset.description.isNotBlank()) {
                                    Text(
                                        text = preset.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                    OutlinedButton(
                        onClick = onCreateCustomScene,
                        shape = RoundedCornerShape(AudFrameShapes.capsule),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = stringResource(R.string.settings_new_scene_cta),
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { onEvent(SessionDetailUiEvent.DismissRegenerateDialog) }) {
                    Text(stringResource(R.string.capture_cancel))
                }
            },
        )
    }

    if (state.insertPhotoDialogVisible) {
        InsertPhotoDialog(state = state, onEvent = onEvent)
    }

    state.viewerAnchorId?.let { anchorId ->
        val anchor = state.photoAnchors.firstOrNull { it.id == anchorId }
        if (anchor != null) {
            PhotoDetailViewerDialog(
                anchor = anchor,
                sessionId = state.session?.id.orEmpty(),
                photoFileStore = photoFileStore,
                analyzing = anchorId in state.analyzingPhotoIds,
                onDismiss = { onEvent(SessionDetailUiEvent.ClosePhotoViewer) },
                onPlayBefore = { onEvent(SessionDetailUiEvent.SeekToPhoto(anchor)) },
                onAnalyze = { onEvent(SessionDetailUiEvent.AnalyzePhoto(anchorId)) },
                onCopyOcr = { text ->
                    clipboard.setText(AnnotatedString(text))
                    onMessage(R.string.detail_viewer_copied)
                },
            )
        }
    }
}

@Composable
private fun DetailTopChrome(
    state: SessionDetailUiState,
    hazeState: HazeState,
    onEvent: (SessionDetailUiEvent) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val scrimColor = MaterialTheme.colorScheme.background
    Box(modifier.fillMaxWidth()) {
        // Soft top scrim above the scrollable tabs and below the glass pill to mask status-bar overlap.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(statusBarTop + 20.dp)
                .drawWithCache {
                    val brush = Brush.verticalGradient(
                        0f to scrimColor,
                        0.78f to scrimColor.copy(alpha = 0.96f),
                        1f to Color.Transparent,
                    )
                    onDrawBehind { drawRect(brush) }
                },
        )
        // Full-width source for the glass bar.
        LiquidGlassChromeSurface(
            hazeState = hazeState,
            hazeEnabled = true,
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            shape = RoundedCornerShape(20.dp),
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(onClick = { EchoHaptics.tabSelection(haptics); onBack() }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.detail_action_back))
                    }
                    Column(Modifier.weight(1f).padding(end = 6.dp)) {
                        Text(
                            text = state.session?.title?.let(SessionTitlePolicy::formatDisplayTitle)
                                ?: stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val subtitle = listOfNotNull(
                            (state.activeNote?.presetId ?: state.session?.scenePresetId)?.let { id ->
                                state.scenePresets.firstOrNull { it.id == id }?.name
                            },
                            state.notes.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.pipeline_note_versions, it.size) },
                            stringResource(R.string.archive_badge_audio_deleted).takeIf { state.session?.isAudioDeleted == true },
                        ).joinToString(" · ")
                        if (subtitle.isNotBlank()) {
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    val session = state.session
                    if (session != null && !session.isAudioDeleted) {
                        val archiveBusy = state.isInspectingArchive || state.isArchivingAudio
                        IconButton(
                            onClick = {
                                EchoHaptics.tabSelection(haptics)
                                onEvent(SessionDetailUiEvent.RequestArchiveAudio)
                            },
                            enabled = !archiveBusy,
                        ) {
                            Icon(Icons.Rounded.CleaningServices, stringResource(R.string.archive_action_label))
                        }
                    }
                    IconButton(
                        onClick = { onEvent(SessionDetailUiEvent.OpenExportDialog) },
                        enabled = state.session != null && !state.isExporting && state.exportPickerRequestId == null,
                    ) {
                        Icon(Icons.Rounded.Share, stringResource(R.string.detail_action_export))
                    }
                }
                Spacer(Modifier.height(10.dp))
                DetailSegmentedCapsule(state.selectedTab, onEvent)
            }
        }
    }
}

@Composable
private fun DetailSegmentedCapsule(selected: SessionDetailTab, onEvent: (SessionDetailUiEvent) -> Unit) {
    val haptics = LocalHapticFeedback.current
    val capsuleShape = RoundedCornerShape(AudFrameShapes.capsule)
    val labels = listOf(
        SessionDetailTab.NOTE to stringResource(R.string.detail_tab_note),
        SessionDetailTab.TRANSCRIPT to stringResource(R.string.detail_tab_transcript),
        SessionDetailTab.PHOTOS to stringResource(R.string.detail_tab_photos),
        SessionDetailTab.QA to stringResource(R.string.detail_tab_qa),
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(capsuleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.32f))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        labels.forEach { (tab, label) ->
            val isSelected = tab == selected
            val containerColor by animateColorAsState(
                targetValue = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent,
                animationSpec = tween(200),
                label = "detail-segment-bg",
            )
            val contentColor by animateColorAsState(
                targetValue = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                animationSpec = tween(200),
                label = "detail-segment-text",
            )
            val interactionSource = remember { MutableInteractionSource() }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(capsuleShape)
                    .background(containerColor)
                    .clickable(
                        interactionSource = interactionSource,
                        indication = ripple(bounded = true),
                        role = Role.Tab,
                        onClick = {
                            EchoHaptics.tabSelection(haptics)
                            onEvent(SessionDetailUiEvent.SelectTab(tab))
                        },
                    )
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    color = contentColor,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Offset picker + system photo picker. The launcher is created here so the picked bytes go straight
 * into [SessionDetailUiEvent.InsertPhotoBytes] with the confirmed offset; nothing is read on the main thread.
 */
@Composable
private fun InsertPhotoDialog(state: SessionDetailUiState, onEvent: (SessionDetailUiEvent) -> Unit) {
    var offsetText by remember(state.insertPhotoDialogVisible) {
        mutableStateOf(formatOffsetInput(state.insertPhotoOffsetMs))
    }
    val parsed = parseOffsetInput(offsetText)
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val resolverScope = remember(scope, context) { InsertPhotoLaunchContext(scope, context) { event -> onEvent(event) } }
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) resolverScope.launchInsert(uri, parsed ?: state.insertPhotoOffsetMs)
    }
    AlertDialog(
        onDismissRequest = { onEvent(SessionDetailUiEvent.DismissInsertPhotoDialog) },
        title = { Text(stringResource(R.string.detail_photos_insert_title)) },
        text = {
            Column {
                Text(stringResource(R.string.detail_photos_insert_body), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = offsetText,
                    onValueChange = { offsetText = it },
                    label = { Text(stringResource(R.string.detail_photos_insert_offset)) },
                    supportingText = { Text(stringResource(R.string.detail_photos_insert_offset_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = parsed != null,
                onClick = {
                    parsed?.let { onEvent(SessionDetailUiEvent.AdjustInsertPhotoOffset(it)) }
                    picker.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
            ) { Text(stringResource(R.string.detail_photos_insert_pick)) }
        },
        dismissButton = {
            TextButton(onClick = { onEvent(SessionDetailUiEvent.DismissInsertPhotoDialog) }) {
                Text(stringResource(R.string.capture_cancel))
            }
        },
    )
}

/** Small holder so the picker callback can read bytes off the main thread without capturing stale state. */
private class InsertPhotoLaunchContext(
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val context: android.content.Context,
    private val onEvent: (SessionDetailUiEvent) -> Unit,
) {
    fun launchInsert(uri: android.net.Uri, offsetMs: Long) {
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
            }
            if (bytes == null || bytes.isEmpty()) {
                onEvent(SessionDetailUiEvent.DismissInsertPhotoDialog)
                return@launch
            }
            onEvent(SessionDetailUiEvent.InsertPhotoBytes(bytes, offsetMs))
        }
    }
}


/** `MM:SS` / `H:MM:SS` / plain seconds → ms; invalid → null. */
internal fun parseOffsetInput(raw: String): Long? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    text.toLongOrNull()?.let { seconds -> return if (seconds < 0L) null else seconds * 1_000L }
    val parts = text.split(':')
    if (parts.size !in 2..3) return null
    val numbers = parts.map { part -> part.toIntOrNull()?.takeIf { it >= 0 } ?: return null }
    if (numbers.last() !in 0..59) return null
    if (numbers.size == 3 && numbers[1] !in 0..59) return null
    return when (numbers.size) {
        2 -> numbers[0] * 60_000L + numbers[1] * 1_000L
        else -> numbers[0] * 3_600_000L + numbers[1] * 60_000L + numbers[2] * 1_000L
    }
}

internal fun formatOffsetInput(ms: Long): String {
    val totalSeconds = ms.coerceAtLeast(0L) / 1_000L
    val h = totalSeconds / 3_600L
    val m = (totalSeconds % 3_600L) / 60L
    val s = totalSeconds % 60L
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}
