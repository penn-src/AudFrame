package com.audframe.app.feature.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.audframe.app.R
import com.audframe.app.ui.components.LiquidGlassCard
import com.audframe.app.ui.theme.AudFrameShapes
import com.audframe.app.ui.theme.AudFrameSpacing
import com.audframe.app.ui.theme.AudFrameTabularStyle
import com.audframe.core.domain.markdown.InlineSpan
import com.audframe.core.domain.markdown.NoteBlock
import com.audframe.core.domain.markdown.NoteMarkdownParser
import com.audframe.core.domain.model.QaMessage
import com.audframe.core.domain.model.QaRole

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QaTab(
    state: SessionDetailUiState,
    topContentPadding: Dp = 0.dp,
    bottomContentPadding: Dp,
    onCopyLatex: (String) -> Unit,
    onEvent: (SessionDetailUiEvent) -> Unit,
) {
    val density = LocalDensity.current
    val listState = rememberLazyListState()
    val imeBottom = with(density) { WindowInsets.ime.getBottom(this).toDp() }
    val navBarBottom = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
    val restingBottom = navBarBottom + bottomContentPadding + 16.dp
    val bottomInset = if (imeBottom > 0.dp) maxOf(imeBottom + 12.dp, navBarBottom + 12.dp) else restingBottom

    LaunchedEffect(state.qaMessages.size) {
        if (state.qaMessages.isNotEmpty()) {
            runCatching { listState.animateScrollToItem(state.qaMessages.lastIndex) }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        }
    }

    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(
                start = AudFrameSpacing.screenHorizontal,
                top = topContentPadding + 8.dp,
                end = AudFrameSpacing.screenHorizontal,
                bottom = 12.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(AudFrameSpacing.cardGap),
        ) {
            if (state.qaMessages.isEmpty()) {
                item(key = "qa-empty") {
                    LiquidGlassCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(AudFrameSpacing.cardPadding)) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = stringResource(R.string.qa_empty_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(top = 12.dp),
                            )
                            Text(
                                text = stringResource(R.string.qa_empty_body),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                            FlowRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 14.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                listOf(
                                    R.string.qa_quick_key_points,
                                    R.string.qa_quick_formulas,
                                    R.string.qa_quick_todos,
                                ).forEach { prompt ->
                                    val text = stringResource(prompt)
                                    SoftCapsuleButton(
                                        text = text,
                                        enabled = !state.isAskingQa,
                                        containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.48f),
                                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                        onClick = { onEvent(SessionDetailUiEvent.SelectQaQuickPrompt(text)) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            items(state.qaMessages, key = { it.id }) { message ->
                QaMessageItem(message, onCopyLatex, onEvent)
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = AudFrameSpacing.screenHorizontal,
                    end = AudFrameSpacing.screenHorizontal,
                    top = 8.dp,
                    bottom = bottomInset,
                ),
        ) {
            LiquidGlassCard(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(28.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 6.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextField(
                        value = state.qaInput,
                        onValueChange = { onEvent(SessionDetailUiEvent.UpdateQaInput(it)) },
                        modifier = Modifier.weight(1f),
                        enabled = !state.isAskingQa,
                        minLines = 1,
                        maxLines = 4,
                        textStyle = MaterialTheme.typography.bodyLarge,
                        placeholder = {
                            Text(
                                text = stringResource(R.string.qa_input_hint),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            disabledContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            disabledIndicatorColor = Color.Transparent,
                        ),
                    )
                    Spacer(Modifier.width(6.dp))
                    val canSend = state.qaInput.isNotBlank() && !state.isAskingQa
                    Surface(
                        onClick = { onEvent(SessionDetailUiEvent.SubmitQaQuestion) },
                        enabled = canSend,
                        shape = CircleShape,
                        color = if (canSend) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                        },
                        contentColor = if (canSend) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                        },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (state.isAskingQa) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.Send,
                                    contentDescription = stringResource(R.string.qa_send),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QaMessageItem(
    message: QaMessage,
    onCopyLatex: (String) -> Unit,
    onEvent: (SessionDetailUiEvent) -> Unit,
) {
    val parsedBlocks = remember(message.id, message.contentMarkdown) { NoteMarkdownParser.parse(message.contentMarkdown) }
    val isUser = message.role == QaRole.USER
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start) {
        if (isUser) {
            Surface(
                color = MaterialTheme.colorScheme.primary,
                shape = RoundedCornerShape(22.dp, 22.dp, 6.dp, 22.dp),
                modifier = Modifier.widthIn(max = 310.dp),
            ) {
                Text(
                    text = message.contentMarkdown,
                    color = MaterialTheme.colorScheme.onPrimary,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        } else {
            LiquidGlassCard(Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(AudFrameSpacing.cardPadding),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    parsedBlocks.forEach { block ->
                        when (block) {
                            is NoteBlock.MathBlock -> QaInlineMathBlock(block, onCopyLatex)
                            is NoteBlock.Heading -> InlineSpanText(
                                spans = block.spans,
                                style = MaterialTheme.typography.titleMedium,
                                onSeek = { onEvent(SessionDetailUiEvent.SeekToCitation(it)) },
                                onOpenPhoto = { onEvent(SessionDetailUiEvent.OpenPhotoViewer(it)) },
                            )
                            is NoteBlock.BulletItem -> BulletRow(
                                block = block,
                                onSeek = { onEvent(SessionDetailUiEvent.SeekToCitation(it)) },
                                onOpenPhoto = { onEvent(SessionDetailUiEvent.OpenPhotoViewer(it)) },
                            )
                            is NoteBlock.Quote -> NoteQuoteBlock(
                                block = block,
                                onSeek = { onEvent(SessionDetailUiEvent.SeekToCitation(it)) },
                                onOpenPhoto = { onEvent(SessionDetailUiEvent.OpenPhotoViewer(it)) },
                            )
                            is NoteBlock.Table -> NoteTableBlock(
                                block = block,
                                onSeek = { onEvent(SessionDetailUiEvent.SeekToCitation(it)) },
                                onOpenPhoto = { onEvent(SessionDetailUiEvent.OpenPhotoViewer(it)) },
                            )
                            NoteBlock.Divider -> HorizontalDivider(
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                            )
                            is NoteBlock.PhotoCard -> InlineSpanText(
                                spans = listOf(InlineSpan.PhotoChip(block.label, block.anchorId)),
                                style = MaterialTheme.typography.bodyLarge,
                                onSeek = { onEvent(SessionDetailUiEvent.SeekToCitation(it)) },
                                onOpenPhoto = { onEvent(SessionDetailUiEvent.OpenPhotoViewer(it)) },
                            )
                            is NoteBlock.Paragraph -> InlineSpanText(
                                spans = block.spans,
                                style = MaterialTheme.typography.bodyLarge,
                                onSeek = { onEvent(SessionDetailUiEvent.SeekToCitation(it)) },
                                onOpenPhoto = { onEvent(SessionDetailUiEvent.OpenPhotoViewer(it)) },
                            )
                        }
                    }
                    if (message.citations.isNotEmpty()) {
                        HorizontalDivider(
                            modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                        )
                        Text(
                            text = stringResource(R.string.qa_evidence),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            message.citations.forEach { citation ->
                                val isPhoto = citation.anchorId != null
                                CitationCapsule(
                                    label = citation.label,
                                    isPhoto = isPhoto,
                                    onClick = {
                                        citation.anchorId?.let { onEvent(SessionDetailUiEvent.OpenPhotoViewer(it)) }
                                            ?: onEvent(SessionDetailUiEvent.SeekToCitation(citation.offsetMs))
                                    },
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
private fun QaInlineMathBlock(
    block: NoteBlock.MathBlock,
    onCopyLatex: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.36f))
            .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = block.displayText,
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        IconButton(onClick = { onCopyLatex(block.rawLatex) }) {
            Icon(
                imageVector = Icons.Rounded.ContentCopy,
                contentDescription = stringResource(R.string.detail_note_math_copy),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun SoftCapsuleButton(
    text: String,
    enabled: Boolean,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
) {
    val capsuleShape = RoundedCornerShape(AudFrameShapes.capsule)
    Box(
        modifier = Modifier
            .clip(capsuleShape)
            .background(if (enabled) containerColor else containerColor.copy(alpha = 0.45f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = true),
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = if (enabled) contentColor else contentColor.copy(alpha = 0.55f),
        )
    }
}

@Composable
private fun CitationCapsule(
    label: String,
    isPhoto: Boolean,
    onClick: () -> Unit,
) {
    val capsuleShape = RoundedCornerShape(AudFrameShapes.capsule)
    Row(
        modifier = Modifier
            .clip(capsuleShape)
            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.58f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = true),
                onClick = onClick,
            )
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = if (isPhoto) Icons.Rounded.Image else Icons.Rounded.PlayArrow,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = label,
            style = AudFrameTabularStyle.copy(
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = MaterialTheme.colorScheme.onPrimaryContainer,
        )
    }
}
