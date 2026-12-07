package com.audframe.app.feature.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.audframe.app.R
import com.audframe.app.ui.components.AudFrameAmbientBackdrop
import com.audframe.app.ui.components.LiquidGlassCard
import com.audframe.app.ui.components.LocalBackdropHazeState
import com.audframe.app.ui.theme.AudFrameShapes
import com.audframe.app.ui.theme.AudFrameSpacing
import com.audframe.core.domain.model.ChannelMode
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

/**
 * Shared Layer 3 Atmospheric Glass modal sheet for creating or editing a scene preset template.
 * Used across Settings -> Scene Presets, the Record tab quick "+ Custom" chip, and the Session
 * Detail regenerate-template picker.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SceneEditorBottomSheet(
    editor: SceneEditorState,
    onChange: (SceneEditorState) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sheetBackdropHazeState = remember { HazeState() }
    var visionExpanded by remember(editor.id) { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .imePadding()
                        .padding(horizontal = AudFrameSpacing.screenHorizontal)
                        .padding(bottom = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    BottomSheetDefaults.DragHandle()

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = stringResource(
                                if (editor.id.isEmpty()) R.string.settings_new_scene else R.string.settings_edit_scene,
                            ),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = stringResource(
                                if (editor.isBuiltIn) {
                                    R.string.scene_editor_subtitle_builtin
                                } else {
                                    R.string.scene_editor_subtitle_custom
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 460.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(AudFrameSpacing.cardGap),
                    ) {
                        LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(AudFrameSpacing.cardPadding),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                OutlinedTextField(
                                    value = editor.name,
                                    onValueChange = { next ->
                                        onChange(editor.copy(name = next, showNameError = false))
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    isError = editor.showNameError && editor.name.isBlank(),
                                    label = { Text(stringResource(R.string.scene_editor_name_label)) },
                                    placeholder = { Text(stringResource(R.string.scene_editor_name_placeholder)) },
                                    supportingText = if (editor.showNameError && editor.name.isBlank()) {
                                        { Text(stringResource(R.string.scene_editor_name_required)) }
                                    } else {
                                        null
                                    },
                                )

                                OutlinedTextField(
                                    value = editor.description,
                                    onValueChange = { onChange(editor.copy(description = it)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    label = { Text(stringResource(R.string.scene_editor_description_label)) },
                                    placeholder = { Text(stringResource(R.string.scene_editor_description_placeholder)) },
                                )

                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = stringResource(R.string.scene_editor_channel_label),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    SceneChannelModeSegmentedBar(
                                        selectedMode = editor.channelMode,
                                        onSelect = { mode -> onChange(editor.copy(channelMode = mode)) },
                                    )
                                }

                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                                )

                                OutlinedTextField(
                                    value = editor.summaryPrompt,
                                    onValueChange = { onChange(editor.copy(summaryPrompt = it)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    label = { Text(stringResource(R.string.scene_editor_summary_prompt_label)) },
                                    placeholder = { Text(stringResource(R.string.scene_editor_summary_prompt_placeholder)) },
                                    supportingText = { Text(stringResource(R.string.scene_editor_summary_prompt_hint)) },
                                    minLines = 3,
                                    maxLines = 6,
                                )

                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                                )

                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable(
                                                interactionSource = remember { MutableInteractionSource() },
                                                indication = ripple(bounded = true),
                                                onClick = { visionExpanded = !visionExpanded },
                                            )
                                            .padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            Text(
                                                text = stringResource(R.string.scene_editor_vision_prompt_label),
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                            Text(
                                                text = stringResource(
                                                    if (editor.visionPrompt.isBlank()) {
                                                        R.string.scene_editor_vision_prompt_auto_hint
                                                    } else {
                                                        R.string.scene_editor_vision_prompt_custom_set
                                                    },
                                                ),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        Icon(
                                            imageVector = if (visionExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                    AnimatedVisibility(visible = visionExpanded) {
                                        OutlinedTextField(
                                            value = editor.visionPrompt,
                                            onValueChange = { onChange(editor.copy(visionPrompt = it)) },
                                            modifier = Modifier.fillMaxWidth(),
                                            label = { Text(stringResource(R.string.settings_vision_prompt)) },
                                            placeholder = { Text(stringResource(R.string.scene_editor_vision_prompt_placeholder)) },
                                            minLines = 3,
                                            maxLines = 6,
                                        )
                                    }
                                }

                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                                )

                                OutlinedTextField(
                                    value = editor.quickTags,
                                    onValueChange = { onChange(editor.copy(quickTags = it)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    label = { Text(stringResource(R.string.scene_editor_quick_tags_label)) },
                                    placeholder = { Text(stringResource(R.string.scene_editor_quick_tags_placeholder)) },
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = onDismiss,
                            shape = RoundedCornerShape(AudFrameShapes.capsule),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                        ) {
                            Text(stringResource(R.string.capture_cancel))
                        }
                        Button(
                            onClick = {
                                if (editor.name.trim().isEmpty()) {
                                    onChange(editor.copy(showNameError = true))
                                } else {
                                    onSave()
                                }
                            },
                            shape = RoundedCornerShape(AudFrameShapes.capsule),
                            modifier = Modifier
                                .weight(1.4f)
                                .height(48.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.scene_editor_save_cta),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SceneChannelModeSegmentedBar(
    selectedMode: ChannelMode,
    onSelect: (ChannelMode) -> Unit,
) {
    val isMono = selectedMode == ChannelMode.MONO
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(AudFrameShapes.capsule))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SceneChannelSegmentItem(
            label = stringResource(R.string.channel_mono),
            selected = isMono,
            onClick = { onSelect(ChannelMode.MONO) },
            modifier = Modifier.weight(1f),
        )
        SceneChannelSegmentItem(
            label = stringResource(R.string.channel_stereo),
            selected = !isMono,
            onClick = { onSelect(ChannelMode.STEREO_ENERGY_DIARIZATION) },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun SceneChannelSegmentItem(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val capsuleShape = RoundedCornerShape(AudFrameShapes.capsule)
    Box(
        modifier = modifier
            .clip(capsuleShape)
            .background(
                if (selected) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                } else {
                    Color.Transparent
                },
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = true),
                role = Role.Tab,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
