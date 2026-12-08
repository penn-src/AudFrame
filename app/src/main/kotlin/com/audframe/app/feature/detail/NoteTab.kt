package com.audframe.app.feature.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.audframe.app.R
import com.audframe.app.feature.capture.PhotoFileStore
import com.audframe.app.ui.components.EchoHaptics
import com.audframe.app.ui.components.LiquidGlassCard
import com.audframe.app.ui.theme.AudFrameShapes
import com.audframe.app.ui.theme.AudFrameSpacing
import com.audframe.app.ui.theme.AudFrameTabularStyle
import com.audframe.core.domain.markdown.InlineSpan
import com.audframe.core.domain.markdown.NoteBlock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * AI note tab: editorial Markdown + LaTeX + tabular timestamp citations + inline photo cards.
 * Text blocks are grouped into magazine-grade [LiquidGlassCard] reading cards, naturally
 * split around standalone photo cards and block formulas so no glass card nests another card.
 */
@Composable
fun NoteTab(
    state: SessionDetailUiState,
    photoFileStore: PhotoFileStore,
    topContentPadding: Dp,
    bottomContentPadding: Dp,
    onEvent: (SessionDetailUiEvent) -> Unit,
    onCopyLatex: (String) -> Unit,
) {
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val photoById = remember(state.photoAnchors) { state.photoAnchors.associateBy { it.id } }
    val renderSections = remember(state.parsedNoteBlocks, photoById) {
        groupNoteBlocksIntoSections(state.parsedNoteBlocks, photoById.keys)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = AudFrameSpacing.screenHorizontal,
            end = AudFrameSpacing.screenHorizontal,
            top = topContentPadding + 14.dp,
            bottom = navBarBottom + bottomContentPadding + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(AudFrameSpacing.cardGap),
    ) {
        item(key = "note-versions", contentType = "versions") {
            NoteVersionBar(state, onEvent)
        }
        val pipelineActive = state.pipelineState?.state == "ENQUEUED" || state.pipelineState?.state == "RUNNING"
        if (pipelineActive) {
            item(key = "note-pipeline", contentType = "pipeline") { PipelineProgressRow(state, onEvent) }
        }
        if (state.notes.isEmpty() || state.activeNote == null) {
            item(key = "note-empty", contentType = "empty") { NoteEmptyState(pipelineActive, onEvent) }
            return@LazyColumn
        }
        val sessionId = state.session?.id.orEmpty()
        val activeNoteId = state.activeNote.id
        items(
            items = renderSections,
            key = { section -> "$activeNoteId-${section.keySuffix}" },
            contentType = { section -> section.contentType },
        ) { section ->
            when (section) {
                is NoteRenderSection.EditorialCard -> EditorialReadingCard(
                    blocks = section.blocks,
                    onEvent = onEvent,
                )
                is NoteRenderSection.MathCard -> MathBlockCard(section.block, onCopyLatex)
                is NoteRenderSection.PhotoCardSection -> photoById[section.block.anchorId]?.let { anchor ->
                    InlinePhotoCard(
                        anchor = anchor,
                        sessionId = sessionId,
                        photoFileStore = photoFileStore,
                        onOpen = { onEvent(SessionDetailUiEvent.OpenPhotoViewer(anchor.id)) },
                        onPlay = { onEvent(SessionDetailUiEvent.SeekToPhoto(anchor)) },
                    )
                }
            }
        }
    }
}

private sealed interface NoteRenderSection {
    val keySuffix: String
    val contentType: String

    data class EditorialCard(val startIndex: Int, val blocks: List<NoteBlock>) : NoteRenderSection {
        override val keySuffix: String = "editorial-$startIndex"
        override val contentType: String = "editorial-card"
    }

    data class MathCard(val index: Int, val block: NoteBlock.MathBlock) : NoteRenderSection {
        override val keySuffix: String = "math-$index"
        override val contentType: String = "math"
    }

    data class PhotoCardSection(val index: Int, val block: NoteBlock.PhotoCard) : NoteRenderSection {
        override val keySuffix: String = "photo-$index-${block.anchorId}"
        override val contentType: String = "photo-card"
    }
}

private fun groupNoteBlocksIntoSections(
    blocks: List<NoteBlock>,
    validPhotoIds: Set<String>,
): List<NoteRenderSection> {
    if (blocks.isEmpty()) return emptyList()
    val sections = ArrayList<NoteRenderSection>()
    var pendingEditorial = ArrayList<NoteBlock>()
    var editorialStartIndex = 0

    fun flushEditorial() {
        if (pendingEditorial.isNotEmpty()) {
            sections += NoteRenderSection.EditorialCard(editorialStartIndex, pendingEditorial)
            pendingEditorial = ArrayList()
        }
    }

    blocks.forEachIndexed { index, block ->
        when (block) {
            is NoteBlock.MathBlock -> {
                flushEditorial()
                sections += NoteRenderSection.MathCard(index, block)
            }
            is NoteBlock.PhotoCard -> {
                if (block.anchorId in validPhotoIds) {
                    flushEditorial()
                    sections += NoteRenderSection.PhotoCardSection(index, block)
                }
            }
            is NoteBlock.Heading,
            is NoteBlock.Paragraph,
            is NoteBlock.BulletItem,
            is NoteBlock.Quote,
            is NoteBlock.Table,
            NoteBlock.Divider,
            -> {
                if (pendingEditorial.isEmpty()) editorialStartIndex = index
                pendingEditorial += block
            }
        }
    }
    flushEditorial()
    return sections
}

// ------------------------------------------------------------------ version bar

@Composable
private fun NoteVersionBar(state: SessionDetailUiState, onEvent: (SessionDetailUiEvent) -> Unit) {
    val haptics = LocalHapticFeedback.current
    val presetName = state.activeNote?.presetId?.let { id -> state.scenePresets.firstOrNull { it.id == id }?.name } ?: ""
    val capsuleShape = RoundedCornerShape(AudFrameShapes.capsule)
    LiquidGlassCard(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = AudFrameSpacing.cardPadding, vertical = 14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.detail_note_versions),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = { onEvent(SessionDetailUiEvent.OpenRegenerateDialog) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.detail_note_regenerate),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
            if (state.notes.size > 1 || presetName.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val maxChipWidth = maxWidth.coerceAtLeast(180.dp)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(state.notes, key = { it.id }, contentType = { "note-version" }) { note ->
                            val selected = note.id == state.activeNote?.id
                            val containerColor = if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f)
                            }
                            val contentColor = if (selected) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            val prefix = buildString {
                                append(state.scenePresets.firstOrNull { it.id == note.presetId }?.name ?: note.presetId)
                                append(" · ").append(note.modelUsed)
                            }
                            Row(
                                modifier = Modifier
                                    .widthIn(max = maxChipWidth)
                                    .clip(capsuleShape)
                                    .background(containerColor)
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = ripple(bounded = true),
                                        onClick = {
                                            EchoHaptics.tabSelection(haptics)
                                            onEvent(SessionDetailUiEvent.SwitchNote(note.id))
                                        },
                                    )
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Text(
                                    text = prefix,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = contentColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Text(
                                    text = "·",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = contentColor.copy(alpha = 0.7f),
                                    maxLines = 1,
                                    softWrap = false,
                                )
                                Text(
                                    text = formatNoteTime(note.createdAtEpochMs),
                                    style = AudFrameTabularStyle,
                                    color = contentColor,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PipelineProgressRow(state: SessionDetailUiState, onEvent: (SessionDetailUiEvent) -> Unit) {
    val pipeline = state.pipelineState ?: return
    LiquidGlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = AudFrameSpacing.cardPadding, vertical = 14.dp)) {
            val stage = pipeline.stageLabelRes?.let { stringResource(it) } ?: ""
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = when {
                        pipeline.state == "ENQUEUED" -> stringResource(R.string.detail_pipeline_enqueued)
                        pipeline.total > 0 -> stringResource(R.string.pipeline_status_processing, stage, pipeline.completed, pipeline.total)
                        else -> stringResource(R.string.detail_note_regenerating)
                    },
                    style = AudFrameTabularStyle,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = { onEvent(SessionDetailUiEvent.CancelPipeline) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.pipeline_action_cancel),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            if (pipeline.state == "RUNNING" && pipeline.total > 0) {
                LinearProgressIndicator(
                    progress = { (pipeline.completed.toFloat() / pipeline.total).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun NoteEmptyState(pipelineActive: Boolean, onEvent: (SessionDetailUiEvent) -> Unit) {
    LiquidGlassCard(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AudFrameSpacing.cardPadding),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.detail_note_empty_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.detail_note_empty_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
            FilledTonalButton(
                onClick = { onEvent(SessionDetailUiEvent.OpenRegenerateDialog) },
                enabled = !pipelineActive,
                shape = RoundedCornerShape(AudFrameShapes.capsule),
                modifier = Modifier.padding(top = 16.dp),
            ) {
                Text(
                    stringResource(
                        if (pipelineActive) R.string.detail_note_generating_in_progress else R.string.detail_note_generate_first,
                    ),
                )
            }
        }
    }
}

// ------------------------------------------------------------------ editorial reading card & blocks

@Composable
private fun EditorialReadingCard(
    blocks: List<NoteBlock>,
    onEvent: (SessionDetailUiEvent) -> Unit,
) {
    val dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AudFrameSpacing.cardPadding),
        ) {
            blocks.forEachIndexed { index, block ->
                val prev = blocks.getOrNull(index - 1)
                when (block) {
                    is NoteBlock.Heading -> {
                        if (index > 0) {
                            if (block.level <= 2) {
                                Spacer(Modifier.height(14.dp))
                                HorizontalDivider(thickness = 0.5.dp, color = dividerColor)
                                Spacer(Modifier.height(14.dp))
                            } else {
                                Spacer(Modifier.height(14.dp))
                            }
                        }
                        NoteHeading(block = block, onEvent = onEvent)
                    }
                    is NoteBlock.Paragraph -> {
                        if (index > 0) {
                            Spacer(Modifier.height(if (prev is NoteBlock.Heading) 8.dp else 10.dp))
                        }
                        InlineSpanText(
                            spans = block.spans,
                            style = MaterialTheme.typography.bodyLarge,
                            onSeek = { ms -> onEvent(SessionDetailUiEvent.SeekToCitation(ms)) },
                            onOpenPhoto = { id -> onEvent(SessionDetailUiEvent.OpenPhotoViewer(id)) },
                        )
                    }
                    is NoteBlock.BulletItem -> {
                        if (index > 0) {
                            val gap = when (prev) {
                                is NoteBlock.Heading, is NoteBlock.BulletItem -> 8.dp
                                else -> 10.dp
                            }
                            Spacer(Modifier.height(gap))
                        }
                        BulletRow(
                            block = block,
                            onSeek = { ms -> onEvent(SessionDetailUiEvent.SeekToCitation(ms)) },
                            onOpenPhoto = { id -> onEvent(SessionDetailUiEvent.OpenPhotoViewer(id)) },
                        )
                    }
                    is NoteBlock.Quote -> {
                        if (index > 0) Spacer(Modifier.height(10.dp))
                        NoteQuoteBlock(
                            block = block,
                            onSeek = { ms -> onEvent(SessionDetailUiEvent.SeekToCitation(ms)) },
                            onOpenPhoto = { id -> onEvent(SessionDetailUiEvent.OpenPhotoViewer(id)) },
                        )
                    }
                    is NoteBlock.Table -> {
                        if (index > 0) Spacer(Modifier.height(12.dp))
                        NoteTableBlock(
                            block = block,
                            onSeek = { ms -> onEvent(SessionDetailUiEvent.SeekToCitation(ms)) },
                            onOpenPhoto = { id -> onEvent(SessionDetailUiEvent.OpenPhotoViewer(id)) },
                        )
                    }
                    NoteBlock.Divider -> {
                        if (index > 0) Spacer(Modifier.height(12.dp))
                        HorizontalDivider(thickness = 0.5.dp, color = dividerColor)
                        if (index < blocks.lastIndex) Spacer(Modifier.height(4.dp))
                    }
                    is NoteBlock.MathBlock, is NoteBlock.PhotoCard -> Unit
                }
            }
        }
    }
}

@Composable
private fun NoteHeading(
    block: NoteBlock.Heading,
    onEvent: (SessionDetailUiEvent) -> Unit,
) {
    val style = when (block.level) {
        1 -> MaterialTheme.typography.headlineSmall
        2 -> MaterialTheme.typography.titleLarge
        else -> MaterialTheme.typography.titleMedium
    }.copy(fontWeight = FontWeight.SemiBold)

    val hasInteractiveSpans = remember(block.spans) {
        block.spans.any { it is InlineSpan.TimestampCapsule || it is InlineSpan.PhotoChip }
    }
    if (hasInteractiveSpans) {
        InlineSpanText(
            spans = block.spans,
            style = style,
            onSeek = { ms -> onEvent(SessionDetailUiEvent.SeekToCitation(ms)) },
            onOpenPhoto = { id -> onEvent(SessionDetailUiEvent.OpenPhotoViewer(id)) },
        )
    } else {
        Text(
            text = plainText(block.spans),
            style = style,
            color = LocalContentColor.current,
        )
    }
}

@Composable
internal fun BulletRow(
    block: NoteBlock.BulletItem,
    onSeek: (Long) -> Unit,
    onOpenPhoto: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = (block.indentLevel * 16).dp),
        verticalAlignment = Alignment.Top,
    ) {
        val checked = block.checked
        val ordered = block.orderedIndex
        when {
            checked != null -> {
                Box(
                    modifier = Modifier
                        .width(24.dp)
                        .padding(top = 3.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Icon(
                        imageVector = if (checked) Icons.Rounded.CheckBox else Icons.Rounded.CheckBoxOutlineBlank,
                        contentDescription = null,
                        tint = if (checked) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.72f)
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.62f)
                        },
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            ordered != null -> {
                Text(
                    text = "$ordered.",
                    style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.82f),
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.width(26.dp),
                )
            }
            else -> {
                Box(
                    modifier = Modifier
                        .width(18.dp)
                        .padding(top = 10.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .background(
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.50f),
                                CircleShape,
                            ),
                    )
                }
            }
        }
        Box(Modifier.weight(1f)) {
            InlineSpanText(
                spans = block.spans,
                style = MaterialTheme.typography.bodyLarge,
                onSeek = onSeek,
                onOpenPhoto = onOpenPhoto,
            )
        }
    }
}

@Composable
internal fun NoteQuoteBlock(
    block: NoteBlock.Quote,
    onSeek: (Long) -> Unit,
    onOpenPhoto: (String) -> Unit,
) {
    val barColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f))
            .drawBehind {
                drawRect(
                    color = barColor,
                    topLeft = Offset.Zero,
                    size = Size(width = 3.dp.toPx(), height = size.height),
                )
            }
            .padding(start = 14.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
    ) {
        InlineSpanText(
            spans = block.spans,
            style = MaterialTheme.typography.bodyLarge,
            onSeek = onSeek,
            onOpenPhoto = onOpenPhoto,
        )
    }
}

@Composable
internal fun NoteTableBlock(
    block: NoteBlock.Table,
    onSeek: (Long) -> Unit,
    onOpenPhoto: (String) -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    val borderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val cellWidth = if (block.headers.size <= 2) 144.dp else 124.dp
    val headerStyle = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
    val bodyStyle = MaterialTheme.typography.bodyMedium
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.20f))
            .border(width = 0.5.dp, color = borderColor, shape = shape)
            .horizontalScroll(rememberScrollState()),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.36f))
                    .padding(vertical = 8.dp),
            ) {
                block.headers.forEach { headerSpans ->
                    Box(
                        modifier = Modifier
                            .width(cellWidth)
                            .padding(horizontal = 10.dp),
                    ) {
                        InlineSpanText(
                            spans = headerSpans,
                            style = headerStyle,
                            onSeek = onSeek,
                            onOpenPhoto = onOpenPhoto,
                        )
                    }
                }
            }
            block.rows.forEach { rowCells ->
                HorizontalDivider(thickness = 0.5.dp, color = borderColor)
                Row(modifier = Modifier.padding(vertical = 8.dp)) {
                    block.headers.indices.forEach { colIndex ->
                        val cellSpans = rowCells.getOrNull(colIndex).orEmpty()
                        Box(
                            modifier = Modifier
                                .width(cellWidth)
                                .padding(horizontal = 10.dp),
                        ) {
                            InlineSpanText(
                                spans = cellSpans,
                                style = bodyStyle,
                                onSeek = onSeek,
                                onOpenPhoto = onOpenPhoto,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Inline renderer: bold / code / math / timestamp capsule / photo chip. Clickable spans are real
 * `stringAnnotation` ranges handled by a single `ClickableText`, so no per-span `clickable` modifier
 * is allocated inside a lazy item.
 */
@Composable
fun InlineSpanText(
    spans: List<InlineSpan>,
    style: TextStyle,
    onSeek: (Long) -> Unit,
    onOpenPhoto: (String) -> Unit,
) {
    val annotated = rememberAnnotatedSpans(spans)
    val primary = MaterialTheme.colorScheme.primary
    val capsuleBackground = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
    val rendered = remember(annotated, primary, capsuleBackground) {
        styleCapsules(annotated, primary, capsuleBackground)
    }
    val resolvedStyle = style.copy(color = LocalContentColor.current)
    @Suppress("DEPRECATION")
    androidx.compose.foundation.text.ClickableText(
        text = rendered,
        style = resolvedStyle,
        onClick = { offset ->
            annotated.getStringAnnotations(SEEK_TAG, offset, offset).firstOrNull()?.let { onSeek(it.item.toLong()) }
            annotated.getStringAnnotations(PHOTO_TAG, offset, offset).firstOrNull()?.let { onOpenPhoto(it.item) }
        },
    )
}

private const val SEEK_TAG = "seek"
private const val PHOTO_TAG = "photo"

@Composable
private fun rememberAnnotatedSpans(spans: List<InlineSpan>): AnnotatedString =
    remember(spans) { buildAnnotatedFromSpans(spans) }

private fun buildAnnotatedFromSpans(spans: List<InlineSpan>): AnnotatedString = buildAnnotatedString {
    spans.forEach { span ->
        when (span) {
            is InlineSpan.Text -> append(span.value)
            is InlineSpan.Bold -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(span.value) }
            is InlineSpan.InlineCode -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(span.value) }
            is InlineSpan.InlineMath -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(span.displayText) }
            is InlineSpan.TimestampCapsule -> {
                pushStringAnnotation(SEEK_TAG, span.offsetMs.toString())
                append("\u2009▶ ${span.label}\u2009")
                pop()
            }
            is InlineSpan.PhotoChip -> {
                pushStringAnnotation(PHOTO_TAG, span.anchorId)
                append("\u2009▣ ${span.label}\u2009")
                pop()
            }
        }
    }
}

/** Applies tabular capsule styling only to seek/photo annotated ranges; plain text keeps theme color. */
private fun styleCapsules(
    base: AnnotatedString,
    primary: Color,
    capsuleBackground: Color,
): AnnotatedString {
    val capsuleRanges = base.getStringAnnotations(SEEK_TAG, 0, base.length).map { it.start to it.end } +
        base.getStringAnnotations(PHOTO_TAG, 0, base.length).map { it.start to it.end }
    return AnnotatedString(
        text = base.text,
        spanStyles = base.spanStyles + capsuleRanges.map { (start, end) ->
            AnnotatedString.Range(
                SpanStyle(
                    color = primary,
                    background = capsuleBackground,
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
                start,
                end,
            )
        },
        paragraphStyles = base.paragraphStyles,
    )
}

/** Plain text used by non-interactive headings. */
private fun plainText(spans: List<InlineSpan>): String = buildString {
    spans.forEach { span ->
        when (span) {
            is InlineSpan.Text -> append(span.value)
            is InlineSpan.Bold -> append(span.value)
            is InlineSpan.InlineCode -> append(span.value)
            is InlineSpan.InlineMath -> append(span.displayText)
            is InlineSpan.TimestampCapsule -> append(span.label)
            is InlineSpan.PhotoChip -> append(span.label)
        }
    }
}

// ------------------------------------------------------------------ math + photo cards

@Composable
internal fun MathBlockCard(block: NoteBlock.MathBlock, onCopyLatex: (String) -> Unit) {
    LiquidGlassCard(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = AudFrameSpacing.cardPadding, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = block.displayText,
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(12.dp))
            IconButton(onClick = { onCopyLatex(block.rawLatex) }) {
                Icon(Icons.Rounded.ContentCopy, stringResource(R.string.detail_note_math_copy), Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun InlinePhotoCard(
    anchor: com.audframe.core.domain.model.MediaAnchor,
    sessionId: String,
    photoFileStore: PhotoFileStore,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
) {
    val relativePath = anchor.photoRelativePath ?: return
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
                    .height(188.dp)
                    .clip(RoundedCornerShape(topStart = AudFrameShapes.card, topEnd = AudFrameShapes.card)),
                maxLongEdgePx = 1_024,
            )
            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = AudFrameSpacing.cardPadding, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = formatOffsetInput(anchor.offsetMs),
                        style = AudFrameTabularStyle,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    val caption = anchor.tag?.takeIf(String::isNotBlank)
                        ?: anchor.visionResult?.summary?.takeIf(String::isNotBlank)
                    if (caption != null) {
                        Text(
                            text = caption,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
                FilledTonalButton(
                    onClick = onPlay,
                    shape = RoundedCornerShape(AudFrameShapes.capsule),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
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
            }
        }
    }
}

private fun formatNoteTime(epochMs: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(epochMs))
