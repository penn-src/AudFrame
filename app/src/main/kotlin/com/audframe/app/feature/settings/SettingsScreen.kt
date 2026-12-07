package com.audframe.app.feature.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BrightnessAuto
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.audframe.app.BuildConfig
import com.audframe.app.R
import com.audframe.app.asr.LocalAsrModelManager
import com.audframe.app.asr.LocalAsrModelState
import com.audframe.app.feature.billing.BillingDashboardViewModel
import com.audframe.app.feature.billing.BillingUiState
import com.audframe.app.feature.billing.billingDashboardSection
import com.audframe.app.feature.recording.RecordingDebugUiEvent
import com.audframe.app.feature.recording.RecordingDebugUiState
import com.audframe.app.feature.recording.RecordingReliabilitySection
import com.audframe.app.feature.storage.ArchiveAudioConfirmDialog
import com.audframe.app.feature.storage.StorageManagementUiEffect
import com.audframe.app.feature.storage.StorageManagementUiEvent
import com.audframe.app.feature.storage.StorageManagementUiState
import com.audframe.app.feature.storage.StorageManagementViewModel
import com.audframe.app.feature.storage.buildArchiveBlockedFeedback
import com.audframe.app.feature.storage.buildArchiveFailedFeedback
import com.audframe.app.feature.storage.storageManagementSection
import com.audframe.app.ui.components.AppFeedbackSheetState
import com.audframe.app.ui.components.EchoHaptics
import com.audframe.app.ui.components.FeedbackSeverity
import com.audframe.app.ui.components.LiquidGlassCard
import com.audframe.app.ui.theme.AudFrameShapes
import com.audframe.app.ui.theme.AudFrameSpacing
import com.audframe.app.ui.theme.AudFrameTabularStyle
import com.audframe.app.ui.theme.LocalAudFrameExtendedColors
import com.audframe.core.ai.config.AiMode
import com.audframe.core.ai.config.EndpointRole
import com.audframe.core.ai.config.ProviderPresets
import com.audframe.core.ai.connectivity.ConnectivityTestResult
import com.audframe.core.data.settings.StoredAiSettings
import com.audframe.core.data.settings.StoredEndpointSettings
import com.audframe.core.domain.model.ChannelMode
import com.audframe.core.domain.model.ScenePreset
import com.audframe.core.domain.storage.AudioArchivePolicy
import java.net.URI

enum class SettingsSection(
    @StringRes val titleRes: Int,
    @StringRes val subtitleRes: Int,
) {
    API_CONNECTION(
        titleRes = R.string.settings_section_api_title,
        subtitleRes = R.string.settings_section_api_subtitle,
    ),
    SCENE_PRESETS(
        titleRes = R.string.settings_section_scenes_title,
        subtitleRes = R.string.settings_section_scenes_subtitle,
    ),
    BILLING(
        titleRes = R.string.settings_section_billing_title,
        subtitleRes = R.string.settings_section_billing_subtitle,
    ),
    STORAGE(
        titleRes = R.string.settings_section_storage_title,
        subtitleRes = R.string.settings_section_storage_subtitle,
    ),
    RELIABILITY(
        titleRes = R.string.settings_section_reliability_title,
        subtitleRes = R.string.settings_section_reliability_subtitle,
    ),
    DISPLAY(
        titleRes = R.string.settings_section_display_title,
        subtitleRes = R.string.settings_section_display_subtitle,
    ),
    ABOUT_UPDATES(
        titleRes = R.string.settings_section_about_title,
        subtitleRes = R.string.settings_section_about_subtitle,
    ),
}

private data class SettingsNavTarget(
    val section: SettingsSection?,
    val providerPickerOpen: Boolean,
) {
    val depth: Int
        get() = when {
            section == null -> 0
            section == SettingsSection.API_CONNECTION && providerPickerOpen -> 2
            else -> 1
        }
}

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    billingViewModel: BillingDashboardViewModel,
    storageViewModel: StorageManagementViewModel,
    recordingState: RecordingDebugUiState,
    onRecordingEvent: (RecordingDebugUiEvent) -> Unit,
    activeSection: SettingsSection?,
    onSelectSection: (SettingsSection) -> Unit,
    providerPickerOpen: Boolean = false,
    onOpenProviderPicker: () -> Unit = {},
    onCloseProviderPicker: () -> Unit = {},
    topContentPadding: Dp = 0.dp,
    bottomContentPadding: Dp = 0.dp,
    onMessage: (Int) -> Unit,
    onTextMessage: (String) -> Unit,
    onFeedback: (AppFeedbackSheetState) -> Unit = {},
    onNavigateToRecording: () -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val billingState by billingViewModel.uiState.collectAsStateWithLifecycle()
    val storageState by storageViewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(Unit) { storageViewModel.onEvent(StorageManagementUiEvent.Refresh) }
    LaunchedEffect(activeSection) {
        if (activeSection == SettingsSection.STORAGE) {
            storageViewModel.onEvent(StorageManagementUiEvent.Refresh)
        } else if (activeSection == SettingsSection.API_CONNECTION) {
            viewModel.onEvent(SettingsUiEvent.RefreshLocalAsrNetworkState)
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is SettingsUiEffect.ShowMessage -> onMessage(effect.messageRes)
                is SettingsUiEffect.ShowFeedback -> onFeedback(buildSettingsFeedbackSheet(context, effect.feedback))
                is SettingsUiEffect.ProviderApplied -> {
                    val providerName = context.getString(providerBrandVisual(effect.catalogId).nameRes)
                    val roleName = context.getString(effect.role.labelRes())
                    val msgRes = if (effect.needsModelCheck) {
                        R.string.settings_provider_applied_check_model
                    } else {
                        R.string.settings_provider_applied
                    }
                    onTextMessage(context.getString(msgRes, providerName, roleName))
                }
                is SettingsUiEffect.UnifiedProviderApplied -> {
                    val providerName = context.getString(providerBrandVisual(effect.catalogId).nameRes)
                    val msgRes = if (effect.needsModelCheck) {
                        R.string.settings_provider_applied_unified_check_model
                    } else {
                        R.string.settings_provider_applied_unified
                    }
                    onTextMessage(context.getString(msgRes, providerName))
                }
                is SettingsUiEffect.ProviderAppliedAllRoles -> {
                    val providerName = context.getString(providerBrandVisual(effect.catalogId).nameRes)
                    onTextMessage(
                        context.getString(
                            R.string.settings_provider_applied_all,
                            providerName,
                            effect.appliedCount,
                        ),
                    )
                }
                is SettingsUiEffect.ApiKeySynced -> {
                    onTextMessage(
                        context.getString(R.string.settings_key_synced, effect.syncedCount),
                    )
                }
            }
        }
    }
    LaunchedEffect(storageViewModel) {
        storageViewModel.effects.collect { effect ->
            when (effect) {
                is StorageManagementUiEffect.ShowMessage -> onFeedback(
                    buildArchiveFailedFeedback(context, effect.messageRes),
                )
                is StorageManagementUiEffect.ArchiveBlocked -> onFeedback(
                    buildArchiveBlockedFeedback(context, effect.reason, onNavigateToRecording),
                )
                is StorageManagementUiEffect.ArchiveSucceeded -> onTextMessage(
                    context.getString(R.string.archive_success_message, effect.freedSizeFormatted),
                )
            }
        }
    }

    val listPadding = PaddingValues(
        start = 16.dp,
        end = 16.dp,
        top = topContentPadding + 8.dp,
        bottom = 112.dp + bottomContentPadding + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
    )

    val navTarget = SettingsNavTarget(
        section = activeSection,
        providerPickerOpen = activeSection == SettingsSection.API_CONNECTION && providerPickerOpen,
    )

    AnimatedContent(
        targetState = navTarget,
        transitionSpec = {
            if (targetState.depth > initialState.depth) {
                (fadeIn(tween(200)) + slideInHorizontally(tween(200)) { it / 16 })
                    .togetherWith(fadeOut(tween(160)) + slideOutHorizontally(tween(160)) { -it / 24 })
            } else if (targetState.depth < initialState.depth) {
                (fadeIn(tween(200)) + slideInHorizontally(tween(200)) { -it / 16 })
                    .togetherWith(fadeOut(tween(160)) + slideOutHorizontally(tween(160)) { it / 24 })
            } else {
                fadeIn(tween(180)).togetherWith(fadeOut(tween(160)))
            }
        },
        label = "settings-section",
    ) { target ->
        when {
            target.section == null -> SettingsDirectoryList(
                state = state,
                storageState = storageState,
                recordingState = recordingState,
                contentPadding = listPadding,
                onSelectSection = onSelectSection,
            )
            target.section == SettingsSection.API_CONNECTION && target.providerPickerOpen -> ProviderPickerSubPage(
                state = state,
                contentPadding = listPadding,
                onApplyToCurrentRole = { catalogId ->
                    viewModel.onEvent(SettingsUiEvent.ApplyProvider(catalogId))
                    onCloseProviderPicker()
                },
                onApplyToAllCompatibleRoles = { catalogId ->
                    viewModel.onEvent(SettingsUiEvent.ApplyProviderToAllCompatibleRoles(catalogId))
                    onCloseProviderPicker()
                },
            )
            target.section == SettingsSection.API_CONNECTION -> ApiConnectionSubPage(
                state = state,
                onEvent = viewModel::onEvent,
                onOpenProviderPicker = onOpenProviderPicker,
                contentPadding = listPadding,
            )
            target.section == SettingsSection.SCENE_PRESETS -> ScenePresetsSubPage(
                state = state,
                onEvent = viewModel::onEvent,
                contentPadding = listPadding,
            )
            target.section == SettingsSection.BILLING -> BillingSubPage(
                billingState = billingState,
                onEvent = billingViewModel::onEvent,
                contentPadding = listPadding,
            )
            target.section == SettingsSection.STORAGE -> StorageSubPage(
                storageState = storageState,
                onEvent = storageViewModel::onEvent,
                contentPadding = listPadding,
            )
            target.section == SettingsSection.RELIABILITY -> ReliabilitySubPage(
                recordingState = recordingState,
                onRecordingEvent = onRecordingEvent,
                contentPadding = listPadding,
            )
            target.section == SettingsSection.DISPLAY -> DisplayAppearanceSubPage(
                themeMode = state.themeMode,
                onSelectThemeMode = { viewModel.onEvent(SettingsUiEvent.SetThemeMode(it)) },
                contentPadding = listPadding,
            )
            else -> AboutUpdatesSubPage(
                contentPadding = listPadding,
                onCopyDiagnostics = {
                    val diagnostics = buildSettingsDiagnosticsText(
                        versionName = BuildConfig.VERSION_NAME,
                        versionCode = BuildConfig.VERSION_CODE,
                        applicationId = BuildConfig.APPLICATION_ID,
                        androidRelease = Build.VERSION.RELEASE ?: "unknown",
                        sdkInt = Build.VERSION.SDK_INT,
                        manufacturer = Build.MANUFACTURER ?: "unknown",
                        model = Build.MODEL ?: "unknown",
                    )
                    val label = context.getString(R.string.settings_about_diagnostics_label)
                    context.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText(label, diagnostics))
                    onMessage(R.string.settings_about_diagnostics_copied)
                },
            )
        }
    }

    state.modelPicker?.let { pickerState ->
        val activeModel = state.endpoints[state.activeEndpointRole()]?.settings?.model.orEmpty()
        ModelPickerBottomSheet(
            pickerState = pickerState,
            currentModelId = activeModel,
            savedModels = state.savedModelsByProvider[pickerState.providerKey].orEmpty(),
            onSearchChange = { viewModel.onEvent(SettingsUiEvent.UpdateModelPickerSearch(it)) },
            onSelectModel = { modelId ->
                viewModel.onEvent(SettingsUiEvent.SelectModel(modelId, saveToFavorites = true))
            },
            onToggleSaveModel = { modelId ->
                viewModel.onEvent(SettingsUiEvent.ToggleSavedModel(modelId))
            },
            onAddCustomModelFromQuery = { customId ->
                viewModel.onEvent(SettingsUiEvent.SelectModel(customId, saveToFavorites = true))
            },
            onDismiss = { viewModel.onEvent(SettingsUiEvent.DismissModelPicker) },
        )
    }
    if (state.showAddCustomModelDialog) {
        AddCustomModelDialog(
            onConfirm = { modelId ->
                viewModel.onEvent(SettingsUiEvent.AddCustomModel(modelId, selectImmediately = true))
            },
            onDismiss = { viewModel.onEvent(SettingsUiEvent.DismissAddCustomModelDialog) },
        )
    }
    state.editor?.let { editor ->
        SceneEditorBottomSheet(
            editor = editor,
            onChange = { viewModel.onEvent(SettingsUiEvent.UpdateEditor(it)) },
            onSave = { viewModel.onEvent(SettingsUiEvent.SaveEditor) },
            onDismiss = { viewModel.onEvent(SettingsUiEvent.DismissEditor) },
        )
    }
    state.deleteCandidate?.let { scene ->
        AlertDialog(
            onDismissRequest = { viewModel.onEvent(SettingsUiEvent.DismissDelete) },
            title = { Text(stringResource(R.string.settings_delete_title)) },
            text = { Text(stringResource(R.string.settings_delete_message, scene.name)) },
            confirmButton = {
                TextButton(onClick = { viewModel.onEvent(SettingsUiEvent.ConfirmDelete) }) {
                    Text(stringResource(R.string.capture_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.onEvent(SettingsUiEvent.DismissDelete) }) {
                    Text(stringResource(R.string.capture_cancel))
                }
            },
        )
    }
    storageState.pendingConfirmation?.let { confirm ->
        ArchiveAudioConfirmDialog(
            state = confirm,
            isArchiving = storageState.isArchiving,
            onConfirm = { storageViewModel.onEvent(StorageManagementUiEvent.ConfirmArchive) },
            onDismiss = { storageViewModel.onEvent(StorageManagementUiEvent.DismissConfirm) },
        )
    }
    if (state.showCellularDownloadConfirm) {
        AlertDialog(
            onDismissRequest = { viewModel.onEvent(SettingsUiEvent.DismissCellularDownloadConfirm) },
            title = { Text(stringResource(R.string.settings_asr_cellular_confirm_title)) },
            text = { Text(stringResource(R.string.settings_asr_cellular_confirm_body)) },
            confirmButton = {
                TextButton(onClick = { viewModel.onEvent(SettingsUiEvent.ConfirmCellularDownloadLocalAsrModel) }) {
                    Text(stringResource(R.string.settings_asr_cellular_confirm_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.onEvent(SettingsUiEvent.DismissCellularDownloadConfirm) }) {
                    Text(stringResource(R.string.capture_cancel))
                }
            },
        )
    }
    if (state.showDeleteLocalAsrModelConfirm) {
        val sizeBytes = (state.localAsrModelState as? LocalAsrModelState.Ready)?.totalBytes
            ?: (LocalAsrModelManager.EXPECTED_MODEL_BYTES + LocalAsrModelManager.EXPECTED_TOKENS_BYTES)
        AlertDialog(
            onDismissRequest = { viewModel.onEvent(SettingsUiEvent.DismissDeleteLocalAsrModelConfirm) },
            title = { Text(stringResource(R.string.settings_asr_delete_confirm_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.settings_asr_delete_confirm_body,
                        formatModelSizeMb(sizeBytes),
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = { viewModel.onEvent(SettingsUiEvent.ConfirmDeleteLocalAsrModel) }) {
                    Text(
                        text = stringResource(R.string.settings_asr_delete_confirm_action),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.onEvent(SettingsUiEvent.DismissDeleteLocalAsrModelConfirm) }) {
                    Text(stringResource(R.string.capture_cancel))
                }
            },
        )
    }
}

private data class SettingsDirectoryItem(
    val section: SettingsSection,
    val icon: ImageVector,
    val subtitle: String,
)

@Composable
private fun SettingsDirectoryList(
    state: SettingsUiState,
    storageState: StorageManagementUiState,
    recordingState: RecordingDebugUiState,
    contentPadding: PaddingValues,
    onSelectSection: (SettingsSection) -> Unit,
) {
    val configuredEndpoints = EndpointRole.entries.count { role ->
        val endpoint = state.endpoints[role]
        endpoint != null &&
            endpoint.hasApiKey &&
            endpoint.settings.baseUrl.isNotBlank() &&
            endpoint.settings.model.isNotBlank()
    }
    val apiSubtitle = when {
        state.aiMode == AiMode.OFFLINE_FIXTURE -> stringResource(R.string.settings_summary_api_offline)
        state.useUnifiedConfig -> {
            val unifiedSettings = state.endpoints[EndpointRole.LLM]?.settings
            if (unifiedSettings != null) {
                val activeCatalogEntry = ProviderPresets.resolveCatalogEntry(
                    unifiedSettings.providerId,
                    unifiedSettings.baseUrl,
                )
                val providerName = stringResource(providerBrandVisual(activeCatalogEntry.catalogId).nameRes)
                stringResource(R.string.settings_summary_api_live_unified, providerName)
            } else {
                stringResource(R.string.settings_summary_api_live_unified_unset)
            }
        }
        else -> stringResource(R.string.settings_summary_api_live, configuredEndpoints, EndpointRole.entries.size)
    }
    val scenesSubtitle = stringResource(R.string.settings_summary_scenes, state.scenes.size)
    val storageSubtitle = stringResource(
        R.string.settings_summary_storage,
        AudioArchivePolicy.formatReclaimableSize(storageState.overview.totalAudioBytes),
        storageState.overview.archivableSessionCount,
    )
    val reliabilitySubtitle = stringResource(
        if (recordingState.reliability?.isReadyForLongRecording == true) {
            R.string.settings_summary_reliability_ready
        } else {
            R.string.settings_summary_reliability_check
        },
    )
    val displaySubtitle = stringResource(themeModeLabelRes(state.themeMode))
    val aboutSubtitle = stringResource(R.string.settings_summary_about, BuildConfig.VERSION_NAME)

    val aiWorkflowItems = listOf(
        SettingsDirectoryItem(SettingsSection.API_CONNECTION, Icons.Rounded.CloudQueue, apiSubtitle),
        SettingsDirectoryItem(SettingsSection.SCENE_PRESETS, Icons.Rounded.AutoAwesome, scenesSubtitle),
    )
    val filesRecordingItems = listOf(
        SettingsDirectoryItem(SettingsSection.STORAGE, Icons.Rounded.Storage, storageSubtitle),
        SettingsDirectoryItem(SettingsSection.RELIABILITY, Icons.Rounded.Shield, reliabilitySubtitle),
    )
    val displaySystemItems = listOf(
        SettingsDirectoryItem(SettingsSection.DISPLAY, Icons.Rounded.Palette, displaySubtitle),
        SettingsDirectoryItem(SettingsSection.ABOUT_UPDATES, Icons.Rounded.Info, aboutSubtitle),
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize().imePadding(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "group-ai") {
            SettingsDirectoryGroup(
                title = stringResource(R.string.settings_group_ai_workflow),
                items = aiWorkflowItems,
                onSelectSection = onSelectSection,
            )
        }
        item(key = "group-files") {
            SettingsDirectoryGroup(
                title = stringResource(R.string.settings_group_files_recording),
                items = filesRecordingItems,
                onSelectSection = onSelectSection,
            )
        }
        item(key = "group-system") {
            SettingsDirectoryGroup(
                title = stringResource(R.string.settings_group_display_system),
                items = displaySystemItems,
                onSelectSection = onSelectSection,
            )
        }
    }
}

@Composable
private fun SettingsDirectoryGroup(
    title: String,
    items: List<SettingsDirectoryItem>,
    onSelectSection: (SettingsSection) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = LocalContentColor.current.copy(alpha = 0.82f),
            modifier = Modifier.padding(horizontal = 6.dp),
        )
        LiquidGlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth()) {
                items.forEachIndexed { index, item ->
                    SettingsDirectoryRow(
                        icon = item.icon,
                        title = stringResource(item.section.titleRes),
                        subtitle = item.subtitle,
                        onClick = { onSelectSection(item.section) },
                    )
                    if (index < items.lastIndex) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 70.dp, end = 16.dp),
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsDirectoryRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ApiConnectionSubPage(
    state: SettingsUiState,
    onEvent: (SettingsUiEvent) -> Unit,
    onOpenProviderPicker: () -> Unit,
    contentPadding: PaddingValues,
) {
    val activeRole = state.activeEndpointRole()
    val activeSettings = state.endpoints[activeRole]?.settings
    val activeCatalogId = activeSettings?.let {
        ProviderPresets.resolveCatalogEntry(it.providerId, it.baseUrl).catalogId
    }
    var advancedExpanded by remember { mutableStateOf(activeCatalogId == "custom") }
    LaunchedEffect(activeCatalogId) {
        if (activeCatalogId == "custom") {
            advancedExpanded = true
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().imePadding(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(AudFrameSpacing.cardGap),
    ) {
        item(key = "asr-engine") { AsrEngineCard(state, onEvent) }
        item(key = "api-endpoints") { EndpointCard(state, onEvent, onOpenProviderPicker) }
        item(key = "api-advanced") {
            AdvancedApiSettingsCard(
                state = state,
                expanded = advancedExpanded,
                onToggleExpanded = { advancedExpanded = !advancedExpanded },
                onEvent = onEvent,
            )
        }
    }
}

@Composable
private fun ScenePresetsSubPage(
    state: SettingsUiState,
    onEvent: (SettingsUiEvent) -> Unit,
    contentPadding: PaddingValues,
) {
    val customScenes = remember(state.scenes) { state.scenes.filter { !it.isBuiltIn } }
    val builtInScenes = remember(state.scenes) { state.scenes.filter { it.isBuiltIn } }

    LazyColumn(
        modifier = Modifier.fillMaxSize().imePadding(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(AudFrameSpacing.cardGap),
    ) {
        item(key = "new-scene-top-cta") {
            Button(
                onClick = { onEvent(SettingsUiEvent.NewScene) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = RoundedCornerShape(AudFrameShapes.capsule),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.settings_new_scene_cta),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }

        item(key = "header-custom-scenes") {
            Text(
                text = stringResource(R.string.settings_scenes_group_custom),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = LocalContentColor.current.copy(alpha = 0.82f),
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }

        if (customScenes.isEmpty()) {
            item(key = "empty-custom-scenes") {
                LiquidGlassCard(Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(AudFrameSpacing.cardPadding),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.settings_scenes_custom_empty_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = stringResource(R.string.settings_scenes_custom_empty_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else {
            items(customScenes, key = { it.id }) { scene ->
                ScenePresetCard(scene = scene, onEvent = onEvent)
            }
        }

        item(key = "header-builtin-scenes") {
            Text(
                text = stringResource(R.string.settings_scenes_group_builtin),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = LocalContentColor.current.copy(alpha = 0.82f),
                modifier = Modifier
                    .padding(top = AudFrameSpacing.unit)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }

        items(builtInScenes, key = { it.id }) { scene ->
            ScenePresetCard(scene = scene, onEvent = onEvent)
        }
    }
}

@Composable
private fun ScenePresetCard(
    scene: ScenePreset,
    onEvent: (SettingsUiEvent) -> Unit,
) {
    LiquidGlassCard(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AudFrameSpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = scene.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    shape = RoundedCornerShape(AudFrameShapes.capsule),
                    color = if (scene.isBuiltIn) {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
                    } else {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f)
                    },
                ) {
                    Text(
                        text = stringResource(
                            if (scene.isBuiltIn) R.string.settings_built_in else R.string.settings_scene_custom_badge,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (scene.isBuiltIn) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
            if (scene.description.isNotBlank()) {
                Text(
                    text = scene.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val metaText = buildString {
                append(stringResource(scene.recommendedChannelMode.labelRes()))
                if (scene.quickTags.isNotEmpty()) {
                    append(" · ")
                    append(scene.quickTags.joinToString(" / "))
                }
            }
            Text(
                text = metaText,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
            )
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TextButton(
                    onClick = { onEvent(SettingsUiEvent.EditScene(scene)) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(stringResource(R.string.settings_edit))
                }
                val copySuffix = stringResource(R.string.settings_scene_copy_suffix)
                TextButton(
                    onClick = { onEvent(SettingsUiEvent.DuplicateScene(scene, copySuffix)) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        stringResource(
                            if (scene.isBuiltIn) R.string.settings_duplicate_as_mine else R.string.settings_duplicate,
                        ),
                    )
                }
                if (!scene.isBuiltIn) {
                    TextButton(
                        onClick = { onEvent(SettingsUiEvent.RequestDelete(scene)) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.capture_delete),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BillingSubPage(
    billingState: BillingUiState,
    onEvent: (com.audframe.app.feature.billing.BillingUiEvent) -> Unit,
    contentPadding: PaddingValues,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().imePadding(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        billingDashboardSection(
            state = billingState,
            onEvent = onEvent,
            header = {
                Column {
                    Text(
                        stringResource(R.string.billing_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        stringResource(R.string.billing_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalContentColor.current.copy(alpha = 0.72f),
                    )
                }
            },
        )
    }
}

@Composable
private fun StorageSubPage(
    storageState: StorageManagementUiState,
    onEvent: (StorageManagementUiEvent) -> Unit,
    contentPadding: PaddingValues,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().imePadding(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        storageManagementSection(
            state = storageState,
            onEvent = onEvent,
        )
    }
}

@Composable
private fun ReliabilitySubPage(
    recordingState: RecordingDebugUiState,
    onRecordingEvent: (RecordingDebugUiEvent) -> Unit,
    contentPadding: PaddingValues,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().imePadding(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "reliability") {
            RecordingReliabilitySection(recordingState, onRecordingEvent)
        }
    }
}

@Composable
private fun DisplayAppearanceSubPage(
    themeMode: String,
    onSelectThemeMode: (String) -> Unit,
    contentPadding: PaddingValues,
) {
    val options = listOf(
        Triple(
            StoredAiSettings.THEME_SYSTEM,
            Icons.Rounded.BrightnessAuto,
            R.string.settings_theme_system to R.string.settings_theme_system_desc,
        ),
        Triple(
            StoredAiSettings.THEME_LIGHT,
            Icons.Rounded.LightMode,
            R.string.settings_theme_light to R.string.settings_theme_light_desc,
        ),
        Triple(
            StoredAiSettings.THEME_DARK,
            Icons.Rounded.DarkMode,
            R.string.settings_theme_dark to R.string.settings_theme_dark_desc,
        ),
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize().imePadding(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "theme-selector") {
            LiquidGlassCard(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.settings_theme_card_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = stringResource(R.string.settings_theme_card_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    options.forEachIndexed { index, (mode, icon, labels) ->
                        val selected = themeMode == mode
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(role = Role.RadioButton) { onSelectThemeMode(mode) }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (selected) {
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                                        },
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = if (selected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = stringResource(labels.first),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = stringResource(labels.second),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            RadioButton(
                                selected = selected,
                                onClick = null,
                            )
                        }
                        if (index < options.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 64.dp, end = 16.dp),
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                            )
                        }
                    }
                }
            }
        }
        item(key = "style-summary") {
            LiquidGlassCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = stringResource(R.string.settings_style_summary_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(R.string.settings_style_glass_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = stringResource(R.string.settings_style_glass_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(R.string.settings_style_oled_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = stringResource(R.string.settings_style_oled_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AboutUpdatesSubPage(
    contentPadding: PaddingValues,
    onCopyDiagnostics: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().imePadding(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "about-version") {
            LiquidGlassCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.settings_about_version_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = stringResource(
                                R.string.settings_about_version_value,
                                BuildConfig.VERSION_NAME,
                                BuildConfig.VERSION_CODE,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                    )
                    AboutMetaRow(
                        label = stringResource(R.string.settings_about_package_label),
                        value = BuildConfig.APPLICATION_ID,
                    )
                    AboutMetaRow(
                        label = stringResource(R.string.settings_about_license_label),
                        value = stringResource(R.string.settings_about_license_value),
                    )
                }
            }
        }
        item(key = "about-updates") {
            LiquidGlassCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.settings_about_update_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.settings_about_update_status),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    Text(
                        text = stringResource(R.string.settings_about_update_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = onCopyDiagnostics,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.settings_about_copy_diagnostics),
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AboutMetaRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
        )
    }
}

@StringRes
internal fun themeModeLabelRes(themeMode: String): Int = when (themeMode) {
    StoredAiSettings.THEME_LIGHT -> R.string.settings_theme_light
    StoredAiSettings.THEME_DARK -> R.string.settings_theme_dark
    else -> R.string.settings_theme_system
}

internal fun buildSettingsDiagnosticsText(
    versionName: String,
    versionCode: Int,
    applicationId: String,
    androidRelease: String,
    sdkInt: Int,
    manufacturer: String,
    model: String,
): String = buildString {
    appendLine("AudFrame v$versionName (Build $versionCode)")
    appendLine("Package: $applicationId")
    appendLine("Android: $androidRelease (API $sdkInt)")
    append("Device: $manufacturer $model")
}

@Composable
private fun AsrEngineCard(state: SettingsUiState, onEvent: (SettingsUiEvent) -> Unit) {
    val isLocalSherpa = state.asrEngine == StoredAiSettings.ASR_ENGINE_LOCAL_SHERPA
    val extendedColors = LocalAudFrameExtendedColors.current
    val (badgeTextRes, badgeContainer, badgeContent) = when {
        !isLocalSherpa -> Triple(
            R.string.settings_asr_badge_cloud,
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.primary,
        )
        state.localAsrModelState is LocalAsrModelState.Ready -> Triple(
            R.string.settings_asr_badge_ready,
            extendedColors.vadSpeechGreen.copy(alpha = 0.14f),
            extendedColors.vadSpeechGreen,
        )
        state.localAsrModelState is LocalAsrModelState.Downloading -> Triple(
            R.string.settings_asr_badge_downloading,
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.primary,
        )
        else -> Triple(
            R.string.settings_asr_badge_not_installed,
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    LiquidGlassCard(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AudFrameSpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_asr_card_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    shape = RoundedCornerShape(AudFrameShapes.capsule),
                    color = badgeContainer,
                ) {
                    Text(
                        text = stringResource(badgeTextRes),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = badgeContent,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
            AsrEngineSegmentedBar(
                isLocalSherpa = isLocalSherpa,
                onSelectEngine = { engine -> onEvent(SettingsUiEvent.SetAsrEngine(engine)) },
            )
            if (isLocalSherpa) {
                when (val modelState = state.localAsrModelState) {
                    LocalAsrModelState.NotInstalled -> {
                        Text(
                            text = stringResource(R.string.settings_asr_local_not_installed_short),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(
                            onClick = { onEvent(SettingsUiEvent.RequestDownloadLocalAsrModel) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(AudFrameShapes.capsule),
                        ) {
                            Text(
                                text = stringResource(R.string.settings_asr_local_download_cta),
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                    is LocalAsrModelState.Downloading -> {
                        val percent = computeDownloadPercent(modelState.downloadedBytes, modelState.totalBytes)
                        LinearProgressIndicator(
                            progress = { percent / 100f },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(AudFrameShapes.capsule)),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.settings_asr_local_downloading_progress,
                                    percent,
                                    formatModelSizeMb(modelState.downloadedBytes),
                                    formatModelSizeMb(modelState.totalBytes),
                                ),
                                style = AudFrameTabularStyle,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            TextButton(
                                onClick = { onEvent(SettingsUiEvent.CancelLocalAsrModelDownload) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_asr_local_cancel_download),
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                    is LocalAsrModelState.Ready -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.settings_asr_local_ready_meta,
                                    formatModelSizeMb(modelState.totalBytes),
                                ),
                                style = AudFrameTabularStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = { onEvent(SettingsUiEvent.RequestDeleteLocalAsrModel) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_asr_local_delete_short),
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                    is LocalAsrModelState.Error -> {
                        Text(
                            text = stringResource(R.string.settings_asr_local_error_prefix, modelState.message),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Button(
                            onClick = { onEvent(SettingsUiEvent.RequestDownloadLocalAsrModel) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(AudFrameShapes.capsule),
                        ) {
                            Text(
                                text = stringResource(R.string.settings_asr_local_retry_cta),
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            } else {
                Text(
                    text = stringResource(R.string.settings_asr_cloud_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun AsrEngineSegmentedBar(
    isLocalSherpa: Boolean,
    onSelectEngine: (String) -> Unit,
) {
    val capsuleShape = RoundedCornerShape(AudFrameShapes.capsule)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(capsuleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsrEngineSegmentItem(
            label = stringResource(R.string.settings_asr_engine_local),
            selected = isLocalSherpa,
            onClick = { onSelectEngine(StoredAiSettings.ASR_ENGINE_LOCAL_SHERPA) },
            modifier = Modifier.weight(1f),
        )
        AsrEngineSegmentItem(
            label = stringResource(R.string.settings_asr_engine_cloud),
            selected = !isLocalSherpa,
            onClick = { onSelectEngine(StoredAiSettings.ASR_ENGINE_CLOUD_BYOK) },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun AsrEngineSegmentItem(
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

@Composable
private fun EndpointCard(
    state: SettingsUiState,
    onEvent: (SettingsUiEvent) -> Unit,
    onOpenProviderPicker: () -> Unit,
) {
    val activeRole = state.activeEndpointRole()
    val endpoint = state.endpoints[activeRole] ?: return
    val settings = endpoint.settings
    val extendedColors = LocalAudFrameExtendedColors.current
    val activeCatalogEntry = ProviderPresets.resolveCatalogEntry(settings.providerId, settings.baseUrl)
    val activeProviderVisual = providerBrandVisual(activeCatalogEntry.catalogId)
    val capsuleShape = RoundedCornerShape(AudFrameShapes.capsule)
    val dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    val providerSubtitle = extractEndpointHost(settings.baseUrl)
        ?: stringResource(R.string.settings_custom_provider_host_hint)

    LiquidGlassCard(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AudFrameSpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = stringResource(
                    if (state.useUnifiedConfig) R.string.settings_cloud_ai_title else R.string.settings_cloud_ai_title_independent,
                ),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )

            if (state.aiMode == AiMode.OFFLINE_FIXTURE) {
                Text(
                    text = stringResource(R.string.settings_offline_banner_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary,
                )
            }

            if (!state.useUnifiedConfig) {
                val role = state.selectedRole
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    EndpointRole.entries.forEach { item ->
                        val itemHasKey = state.endpoints[item]?.hasApiKey == true
                        FilterChip(
                            selected = role == item,
                            onClick = { onEvent(SettingsUiEvent.SelectRole(item)) },
                            leadingIcon = if (itemHasKey) {
                                {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(extendedColors.vadSpeechGreen),
                                    )
                                }
                            } else {
                                null
                            },
                            label = { Text(stringResource(item.labelRes())) },
                        )
                    }
                }
            }

            // Section 1: Flat provider row (no nested grey box, no duplicate model name).
            CurrentProviderEntryRow(
                catalogId = activeCatalogEntry.catalogId,
                providerName = stringResource(activeProviderVisual.nameRes),
                subtitle = providerSubtitle,
                onClick = onOpenProviderPicker,
            )

            HorizontalDivider(thickness = 0.5.dp, color = dividerColor)

            // Section 2: Borderless rounded API Key input + inline status & clear action.
            val allKeysSaved = EndpointRole.entries.all { state.endpoints[it]?.hasApiKey == true }
            val anyKeySaved = EndpointRole.entries.any { state.endpoints[it]?.hasApiKey == true }
            val keyStatusTextRes = if (state.useUnifiedConfig) {
                when {
                    allKeysSaved -> R.string.settings_key_saved
                    anyKeySaved -> R.string.settings_key_partial_short
                    else -> R.string.settings_key_missing
                }
            } else {
                if (endpoint.hasApiKey) R.string.settings_key_saved else R.string.settings_key_missing
            }
            val keyStatusGreen = if (state.useUnifiedConfig) allKeysSaved else endpoint.hasApiKey
            val canClearKey = if (state.useUnifiedConfig) anyKeySaved else endpoint.hasApiKey

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.settings_api_key_label),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = stringResource(keyStatusTextRes),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (keyStatusGreen) {
                            extendedColors.vadSpeechGreen
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        softWrap = false,
                    )
                    if (canClearKey) {
                        Text(
                            text = stringResource(R.string.settings_clear_key_short),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .clip(capsuleShape)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = ripple(bounded = true),
                                    role = Role.Button,
                                    onClick = {
                                        onEvent(
                                            if (state.useUnifiedConfig) {
                                                SettingsUiEvent.ClearUnifiedApiKey
                                            } else {
                                                SettingsUiEvent.ClearApiKey
                                            },
                                        )
                                    },
                                )
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                SoftRoundedTextField(
                    value = state.apiKeyDraft,
                    onValueChange = { onEvent(SettingsUiEvent.UpdateApiKey(it)) },
                    placeholder = stringResource(R.string.settings_api_key_placeholder),
                    visualTransformation = if (state.showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { onEvent(SettingsUiEvent.ToggleApiKeyVisibility) }) {
                            Icon(
                                imageVector = if (state.showApiKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = stringResource(
                                    if (state.showApiKey) R.string.settings_hide_key else R.string.settings_show_key,
                                ),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    },
                )
                if (!state.useUnifiedConfig) {
                    val sameProviderTargets = findSameProviderTargetRoles(state.selectedRole, state.endpoints)
                    if (endpoint.hasApiKey && sameProviderTargets.isNotEmpty()) {
                        FilledTonalButton(
                            onClick = { onEvent(SettingsUiEvent.SyncApiKeyToSameProvider) },
                            shape = capsuleShape,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = MaterialTheme.colorScheme.onSurface,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Sync,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.settings_sync_key_same_provider),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 0.5.dp, color = dividerColor)

            // Section 3: Flat model selector row + deduplicated quick-switch chips.
            CloudModelSelectionSection(
                currentModelId = settings.model,
                savedModels = state.savedModelsForActiveProvider(),
                isFetchingModels = state.isFetchingModels,
                onFetchModels = { onEvent(SettingsUiEvent.FetchAvailableModels) },
                onSelectSavedModel = { modelId -> onEvent(SettingsUiEvent.SelectModel(modelId)) },
                onRemoveSavedModel = { modelId -> onEvent(SettingsUiEvent.RemoveSavedModel(modelId)) },
            )

            // Primary Save + soft tonal Connectivity Test row (zero outlined black borders).
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = {
                        onEvent(
                            if (state.useUnifiedConfig) SettingsUiEvent.SaveUnifiedEndpoint else SettingsUiEvent.SaveEndpoint,
                        )
                    },
                    shape = capsuleShape,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                ) {
                    Text(
                        text = stringResource(R.string.settings_save),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                FilledTonalButton(
                    onClick = {
                        onEvent(
                            if (state.useUnifiedConfig) SettingsUiEvent.TestUnifiedConnectivity else SettingsUiEvent.TestConnectivity,
                        )
                    },
                    enabled = !state.isTesting,
                    shape = capsuleShape,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                    modifier = Modifier.height(48.dp),
                ) {
                    if (state.isTesting) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text(
                            text = stringResource(R.string.settings_test),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }

            state.testResult?.let { result ->
                Text(
                    text = stringResource(result.messageRes()),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (result is ConnectivityTestResult.Failure) {
                        MaterialTheme.colorScheme.error
                    } else {
                        extendedColors.vadSpeechGreen
                    },
                )
            }

            if (state.useUnifiedConfig && shouldShowCloudAsrTextOnlyHint(state.asrEngine, settings)) {
                Text(
                    text = stringResource(R.string.settings_unified_cloud_asr_text_only_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary,
                )
            }
        }
    }
}

@Composable
private fun AdvancedApiSettingsCard(
    state: SettingsUiState,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onEvent: (SettingsUiEvent) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val activeRole = state.activeEndpointRole()
    val endpoint = state.endpoints[activeRole] ?: return
    val settings = endpoint.settings
    val arrowRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "advanced-settings-arrow",
    )

    LiquidGlassCard(Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(bounded = true),
                        role = Role.Button,
                        onClick = {
                            EchoHaptics.tabSelection(haptics)
                            onToggleExpanded()
                        },
                    )
                    .padding(horizontal = AudFrameSpacing.cardPadding, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Tune,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.settings_advanced_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(R.string.settings_advanced_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(22.dp)
                        .graphicsLayer { rotationZ = arrowRotation },
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn(tween(200)) + expandVertically(tween(200)),
                exit = fadeOut(tween(160)) + shrinkVertically(tween(160)),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = AudFrameSpacing.cardPadding)
                        .padding(bottom = AudFrameSpacing.cardPadding),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                    )
                    // 1) Custom Base URL.
                    EndpointField(
                        label = stringResource(R.string.settings_base_url),
                        value = settings.baseUrl,
                    ) { onEvent(SettingsUiEvent.UpdateEndpoint(settings.copy(baseUrl = it))) }

                    // 2) Manual model input + "+ Add custom model" button.
                    EndpointField(
                        label = stringResource(
                            if (state.useUnifiedConfig) R.string.settings_unified_model else R.string.settings_model,
                        ),
                        value = settings.model,
                    ) { onEvent(SettingsUiEvent.UpdateEndpoint(settings.copy(model = it))) }
                    FilledTonalButton(
                        onClick = { onEvent(SettingsUiEvent.OpenAddCustomModelDialog) },
                        shape = RoundedCornerShape(AudFrameShapes.capsule),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = stringResource(R.string.settings_add_custom_model_cta),
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }

                    // 3) Max Context Tokens.
                    EndpointField(
                        label = stringResource(R.string.settings_max_context),
                        value = state.numericDrafts["${activeRole.name}.maxContext"] ?: settings.maxContextTokens.toString(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    ) { onEvent(SettingsUiEvent.UpdateNumericField("${activeRole.name}.maxContext", it)) }

                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                    )

                    // 4) Unified vs Per-Endpoint configuration mode toggle.
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(R.string.settings_config_mode_label),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        ConfigModeSegmentedBar(
                            useUnifiedConfig = state.useUnifiedConfig,
                            onSelectUnified = { unified -> onEvent(SettingsUiEvent.SetUseUnifiedConfig(unified)) },
                        )
                        Text(
                            text = stringResource(R.string.settings_unified_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                    )

                    // 5) Developer zero-cost Offline Fixture mode toggle.
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.settings_mode_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = stringResource(
                                    if (state.aiMode == AiMode.OFFLINE_FIXTURE) {
                                        R.string.settings_mode_offline_description
                                    } else {
                                        R.string.settings_mode_live_description
                                    },
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = state.aiMode == AiMode.OFFLINE_FIXTURE,
                            onCheckedChange = { onEvent(SettingsUiEvent.SetMode(it)) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ConfigModeSegmentedBar(
    useUnifiedConfig: Boolean,
    onSelectUnified: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(999.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ConfigModeSegmentItem(
            label = stringResource(R.string.settings_config_mode_unified),
            selected = useUnifiedConfig,
            onClick = { onSelectUnified(true) },
            modifier = Modifier.weight(1f),
        )
        ConfigModeSegmentItem(
            label = stringResource(R.string.settings_config_mode_independent),
            selected = !useUnifiedConfig,
            onClick = { onSelectUnified(false) },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ConfigModeSegmentItem(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(
                if (selected) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                } else {
                    Color.Transparent
                },
            )
            .clickable(role = Role.Tab, onClick = onClick)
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

@Composable
private fun CurrentProviderEntryRow(
    catalogId: String,
    providerName: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = true),
                role = Role.Button,
                onClick = onClick,
            )
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ProviderBrandBadge(
            catalogId = catalogId,
            size = 40.dp,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = providerName,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_change_provider_short),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
            )
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun SoftRoundedTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    val containerColor = MaterialTheme.colorScheme.surfaceVariant
    TextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        placeholder = placeholder?.let { hint ->
            {
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        keyboardOptions = keyboardOptions,
        visualTransformation = visualTransformation,
        trailingIcon = trailingIcon,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = containerColor,
            unfocusedContainerColor = containerColor,
            disabledContainerColor = containerColor.copy(alpha = 0.55f),
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
            errorIndicatorColor = Color.Transparent,
        ),
    )
}

@Composable
private fun EndpointField(
    label: String,
    value: String,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailing: (@Composable () -> Unit)? = null,
    onChange: (String) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        SoftRoundedTextField(
            value = value,
            onValueChange = onChange,
            keyboardOptions = keyboardOptions,
            visualTransformation = visualTransformation,
            trailingIcon = trailing,
        )
    }
}

internal fun extractEndpointHost(baseUrl: String): String? {
    val trimmed = baseUrl.trim()
    if (trimmed.isEmpty()) return null
    val normalized = if ("://" in trimmed) trimmed else "https://$trimmed"
    return runCatching {
        val uri = URI(normalized)
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return@runCatching null
        if (uri.port > 0) "$host:${uri.port}" else host
    }.getOrNull()
}

internal fun shouldShowSavedModelQuickSwitch(
    savedModels: List<String>,
    currentModelId: String,
): Boolean {
    val trimmed = currentModelId.trim()
    return savedModels.any { !it.trim().equals(trimmed, ignoreCase = true) }
}

internal fun EndpointRole.labelRes() = when (this) {
    EndpointRole.ASR -> R.string.settings_asr
    EndpointRole.VISION -> R.string.settings_vision
    EndpointRole.LLM -> R.string.settings_llm
}

@Composable
private fun CloudModelSelectionSection(
    currentModelId: String,
    savedModels: List<String>,
    isFetchingModels: Boolean,
    onFetchModels: () -> Unit,
    onSelectSavedModel: (String) -> Unit,
    onRemoveSavedModel: (String) -> Unit,
) {
    val trimmedModel = currentModelId.trim()
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_current_model_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = trimmedModel.ifEmpty { stringResource(R.string.settings_model_not_selected_short) },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (trimmedModel.isNotEmpty()) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (trimmedModel.isNotEmpty()) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            FilledTonalButton(
                onClick = onFetchModels,
                enabled = !isFetchingModels,
                shape = RoundedCornerShape(AudFrameShapes.capsule),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.primary,
                ),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            ) {
                if (isFetchingModels) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.CloudDownload,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.settings_fetch_models_short),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }

        if (shouldShowSavedModelQuickSwitch(savedModels, trimmedModel)) {
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(savedModels, key = { it }) { modelId ->
                    val selected = modelId.equals(trimmedModel, ignoreCase = true)
                    SavedModelCapsuleChip(
                        modelId = modelId,
                        selected = selected,
                        onSelect = { onSelectSavedModel(modelId) },
                        onRemove = { onRemoveSavedModel(modelId) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SavedModelCapsuleChip(
    modelId: String,
    selected: Boolean,
    onSelect: () -> Unit,
    onRemove: () -> Unit,
) {
    val capsuleShape = RoundedCornerShape(AudFrameShapes.capsule)
    val containerColor = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = if (selected) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    Row(
        modifier = Modifier
            .clip(capsuleShape)
            .background(containerColor)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = true),
                onClick = onSelect,
            )
            .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = modelId,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = ripple(bounded = true),
                    onClick = onRemove,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = stringResource(R.string.settings_remove_saved_model_cd, modelId),
                tint = contentColor.copy(alpha = 0.78f),
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

@Composable
private fun AddCustomModelDialog(
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var input by remember { mutableStateOf("") }
    var showBlankError by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_add_custom_model_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.settings_add_custom_model_dialog_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = input,
                    onValueChange = {
                        input = it
                        if (it.isNotBlank()) showBlankError = false
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    isError = showBlankError && input.isBlank(),
                    label = { Text(stringResource(R.string.settings_model)) },
                    placeholder = { Text(stringResource(R.string.settings_add_custom_model_placeholder)) },
                    supportingText = if (showBlankError && input.isBlank()) {
                        { Text(stringResource(R.string.feedback_api_issue_empty_model)) }
                    } else {
                        null
                    },
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val trimmed = input.trim()
                    if (trimmed.isEmpty()) {
                        showBlankError = true
                    } else {
                        onConfirm(trimmed)
                    }
                },
            ) {
                Text(stringResource(R.string.settings_add_custom_model_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.capture_cancel))
            }
        },
    )
}

private fun ChannelMode.labelRes() = when (this) {
    ChannelMode.MONO -> R.string.channel_mono
    ChannelMode.STEREO_ENERGY_DIARIZATION -> R.string.channel_stereo
    ChannelMode.STEREO_SPLIT_DUAL_ASR -> R.string.channel_stereo_split
}

private fun buildSettingsFeedbackSheet(
    context: Context,
    feedback: SettingsFeedback,
): AppFeedbackSheetState = when (feedback) {
    is SettingsFeedback.ValidationFailed -> {
        val roleName = context.getString(feedback.role.labelRes())
        val title = context.getString(
            if (feedback.forConnectivityTest) {
                R.string.feedback_api_validation_test_title
            } else {
                R.string.feedback_api_validation_save_title
            },
        )
        val summary = when {
            feedback.forConnectivityTest && feedback.unified ->
                context.getString(R.string.feedback_api_validation_test_summary_unified)
            feedback.forConnectivityTest ->
                context.getString(R.string.feedback_api_validation_test_summary_role, roleName)
            feedback.unified ->
                context.getString(R.string.feedback_api_validation_save_summary_unified)
            else ->
                context.getString(R.string.feedback_api_validation_save_summary_role, roleName)
        }
        AppFeedbackSheetState(
            severity = FeedbackSeverity.WARNING,
            title = title,
            summary = summary,
            details = feedback.issues.map { issue -> context.getString(issue.messageRes()) },
            dismissLabel = context.getString(R.string.feedback_action_got_it),
        )
    }
    is SettingsFeedback.ConnectivityFailed -> {
        val roleName = context.getString(feedback.role.labelRes())
        val summary = if (feedback.unified) {
            context.getString(R.string.feedback_connectivity_failed_summary_unified)
        } else {
            context.getString(R.string.feedback_connectivity_failed_summary_role, roleName)
        }
        val details = buildList {
            add(context.getString(feedback.failure.messageRes()))
            feedback.failure.httpCode?.let { code ->
                add(context.getString(R.string.feedback_connectivity_http_code, code))
            }
            add(context.getString(feedback.failure.reason.troubleshootingHintRes()))
        }
        AppFeedbackSheetState(
            severity = FeedbackSeverity.ERROR,
            title = context.getString(R.string.feedback_connectivity_failed_title),
            summary = summary,
            details = details,
            dismissLabel = context.getString(R.string.feedback_action_got_it),
        )
    }
    is SettingsFeedback.ModelFetchValidationFailed -> {
        val roleName = context.getString(feedback.role.labelRes())
        val summary = if (feedback.unified) {
            context.getString(R.string.feedback_fetch_models_validation_summary_unified)
        } else {
            context.getString(R.string.feedback_fetch_models_validation_summary_role, roleName)
        }
        AppFeedbackSheetState(
            severity = FeedbackSeverity.WARNING,
            title = context.getString(R.string.feedback_fetch_models_validation_title),
            summary = summary,
            details = feedback.issues.map { issue -> context.getString(issue.messageRes()) },
            dismissLabel = context.getString(R.string.feedback_action_got_it),
        )
    }
    is SettingsFeedback.ModelFetchFailed -> {
        val roleName = context.getString(feedback.role.labelRes())
        val summary = if (feedback.unified) {
            context.getString(R.string.feedback_fetch_models_failed_summary_unified)
        } else {
            context.getString(R.string.feedback_fetch_models_failed_summary_role, roleName)
        }
        val details = buildList {
            add(context.getString(feedback.failure.reason.messageRes()))
            feedback.failure.httpCode?.let { code ->
                add(context.getString(R.string.feedback_connectivity_http_code, code))
            }
            add(context.getString(feedback.failure.reason.troubleshootingHintRes()))
        }
        AppFeedbackSheetState(
            severity = FeedbackSeverity.ERROR,
            title = context.getString(R.string.feedback_fetch_models_failed_title),
            summary = summary,
            details = details,
            dismissLabel = context.getString(R.string.feedback_action_got_it),
        )
    }
    SettingsFeedback.KeystoreRecoveryRequired -> AppFeedbackSheetState(
        severity = FeedbackSeverity.WARNING,
        title = context.getString(R.string.feedback_keystore_recovery_title),
        summary = context.getString(R.string.settings_key_recovery),
        details = listOf(context.getString(R.string.feedback_keystore_recovery_detail)),
        dismissLabel = context.getString(R.string.feedback_action_got_it),
    )
}
