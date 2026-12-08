package com.audframe.app

import android.Manifest
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.annotation.StringRes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.audframe.app.asr.LocalSherpaAsrClient
import com.audframe.app.feature.detail.SessionDetailScreen
import com.audframe.app.feature.detail.SessionDetailUiEvent
import com.audframe.app.feature.detail.SessionDetailUiEffect
import com.audframe.app.feature.export.ExportSessionDialog
import com.audframe.app.feature.export.SafDocumentTreeSink
import com.audframe.app.feature.importing.ImportSessionSheet
import com.audframe.app.feature.importing.ImportSessionUiEffect
import com.audframe.app.feature.importing.ImportSessionUiEvent
import com.audframe.app.feature.importing.ImportSessionViewModel
import com.audframe.app.feature.importing.ImportSessionViewModelFactory
import com.audframe.app.feature.detail.SessionDetailViewModel
import com.audframe.app.feature.detail.SessionDetailViewModelFactory
import com.audframe.app.feature.capture.CameraCaptureOverlay
import com.audframe.app.feature.capture.CameraCaptureRequest
import com.audframe.app.feature.capture.RecordingAnchorUiEffect
import com.audframe.app.feature.capture.RecordingAnchorUiEvent
import com.audframe.app.feature.capture.RecordingAnchorViewModel
import com.audframe.app.feature.capture.RecordingAnchorViewModelFactory
import com.audframe.app.feature.recording.DefaultRecordingDebugDataSource
import com.audframe.app.feature.recording.DeleteAllSessionsConfirmDialog
import com.audframe.app.feature.recording.DeleteSessionConfirmDialog
import com.audframe.app.feature.recording.RecordingDebugScreen
import com.audframe.app.feature.recording.RecordingDebugUiEffect
import com.audframe.app.feature.recording.RecordingDebugUiEvent
import com.audframe.app.feature.recording.RecordingDebugUiState
import com.audframe.app.feature.recording.RecordingDebugViewModel
import com.audframe.app.feature.recording.RecordingDebugViewModelFactory
import com.audframe.app.feature.recording.RecordingLibraryDebugTab
import com.audframe.app.feature.recording.RenameSessionDialog
import com.audframe.app.feature.recording.SessionActionBottomSheet
import com.audframe.app.feature.recording.buildDeleteBlockedFeedback
import com.audframe.app.feature.recording.FloatingNavScrollLogic
import com.audframe.app.feature.recording.OledBlackoutShield
import com.audframe.app.feature.recording.OledShieldLogic
import com.audframe.app.feature.recording.floatingNavNestedScrollConnection
import com.audframe.app.feature.settings.SceneEditorBottomSheet
import com.audframe.app.feature.settings.SceneEditorState
import com.audframe.app.feature.settings.SettingsScreen
import com.audframe.app.feature.settings.SettingsSection
import com.audframe.app.feature.settings.SettingsUiEvent
import com.audframe.app.feature.settings.SettingsViewModel
import com.audframe.app.feature.settings.SettingsViewModelFactory
import com.audframe.app.feature.settings.buildScenePresetFromEditor
import com.audframe.app.feature.settings.labelRes
import com.audframe.core.ai.config.AiMode
import com.audframe.core.data.settings.StoredAiSettings
import com.audframe.app.feature.billing.BillingDashboardViewModel
import com.audframe.app.feature.billing.BillingDashboardViewModelFactory
import com.audframe.app.feature.storage.ArchiveAudioConfirmDialog
import com.audframe.app.feature.storage.DefaultStorageManagementDataSource
import com.audframe.app.feature.storage.StorageManagementUiEvent
import com.audframe.app.feature.storage.StorageManagementViewModel
import com.audframe.app.feature.storage.StorageManagementViewModelFactory
import com.audframe.app.feature.storage.buildArchiveBlockedFeedback
import com.audframe.app.feature.billing.PreFlightCostSheet
import com.audframe.app.feature.billing.PreFlightGate
import com.audframe.app.feature.billing.PreFlightPresentation
import com.audframe.app.playback.FloatingMiniPlayer
import com.audframe.app.playback.PlaybackUiEffect
import com.audframe.app.playback.PlaybackError
import com.audframe.app.recording.RecordingStatus
import com.audframe.app.recording.launchFirstSupportedIntent
import com.audframe.app.ui.theme.AudFrameTheme
import com.audframe.app.ui.components.AppFeedbackBottomSheet
import com.audframe.app.ui.components.AppFeedbackSheetState
import com.audframe.app.ui.components.EchoHaptics
import com.audframe.app.ui.components.AudFrameAmbientBackdrop
import com.audframe.app.ui.components.FeedbackAction
import com.audframe.app.ui.components.FeedbackSeverity
import com.audframe.app.ui.components.LocalBackdropHazeState
import com.audframe.app.ui.components.LocalGlassBlurEnabled
import com.audframe.app.ui.components.MiniPlayerHostSlot
import com.audframe.app.ui.chrome.LiquidGlassBottomNavBar
import com.audframe.app.ui.chrome.LiquidGlassTopBar
import com.audframe.app.feature.search.GlobalSearchViewModel
import com.audframe.app.feature.search.GlobalSearchViewModelFactory
import com.audframe.app.feature.search.GlobalSearchUiEvent
import com.audframe.app.feature.search.GlobalSearchUiEffect
import com.audframe.app.feature.search.GlobalSearchOverlay
import com.audframe.app.feature.search.GlobalSearchNavigation
import com.audframe.core.data.search.SearchSourceType
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first

class MainActivity : ComponentActivity() {
    private var volumeKeyCaptureHandler: (() -> Unit)? = null
    private val consumedVolumeKeys = mutableSetOf<Int>()

    fun setVolumeKeyCaptureHandler(handler: (() -> Unit)?) {
        volumeKeyCaptureHandler = handler
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_VOLUME_UP && event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return super.dispatchKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_UP && consumedVolumeKeys.remove(event.keyCode)) return true
        if (event.action == KeyEvent.ACTION_DOWN && consumedVolumeKeys.contains(event.keyCode)) return true
        val handler = volumeKeyCaptureHandler ?: return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            consumedVolumeKeys += event.keyCode
            handler()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val application = application as AudFrameApplication
            val storedSettings by application.container.aiSettingsStore.observeSettings()
                .collectAsStateWithLifecycle(initialValue = StoredAiSettings())
            val darkTheme = resolveDarkTheme(storedSettings.safeThemeMode, isSystemInDarkTheme())
            AudFrameTheme(darkTheme = darkTheme) {
                val debugViewModel: RecordingDebugViewModel = viewModel(
                    factory = RecordingDebugViewModelFactory(
                        dataSource = DefaultRecordingDebugDataSource(application.container),
                        preFlightGate = application.container.preFlightGate,
                    ),
                )
                val settingsViewModel: SettingsViewModel = viewModel(
                    factory = SettingsViewModelFactory(
                        byok = application.container.byokSettingsRepository,
                        scenes = application.container.scenePresetRepository,
                        localAsrModelManager = application.container.localAsrModelManager,
                        onReleaseLocalAsrEngine = application.container::closeLocalSherpaAsrClient,
                        localAsrDownloadScope = application.container.localAsrScope,
                    ),
                )
                val billingViewModel: BillingDashboardViewModel = viewModel(factory = BillingDashboardViewModelFactory(application.container.billingDataSource))
                val storageViewModel: StorageManagementViewModel = viewModel(
                    factory = StorageManagementViewModelFactory(
                        DefaultStorageManagementDataSource(application.container.audioArchiveUseCase),
                    ),
                )
                val anchorViewModel: RecordingAnchorViewModel = viewModel(
                    factory = RecordingAnchorViewModelFactory(application.container),
                )
                // Single Activity-scoped detail VM; retargeted via openSession() instead of piling up
                // one ViewModel per opened session in the Activity's ViewModelStore.
                val sessionDetailViewModel: com.audframe.app.feature.detail.SessionDetailViewModel = viewModel(
                    factory = com.audframe.app.feature.detail.SessionDetailViewModelFactory(application.container),
                )
                val searchViewModel: GlobalSearchViewModel = viewModel(factory = GlobalSearchViewModelFactory(application.container))
                val importViewModel: ImportSessionViewModel = viewModel(factory = ImportSessionViewModelFactory(application.container))
                AudFrameScaffoldShell(this, darkTheme, application.container, debugViewModel, settingsViewModel, billingViewModel, storageViewModel, anchorViewModel, sessionDetailViewModel, searchViewModel, importViewModel)
            }
        }
    }
}

@Composable
private fun AudFrameScaffoldShell(
    activity: ComponentActivity,
    darkTheme: Boolean,
    container: com.audframe.app.di.AppContainer,
    viewModel: RecordingDebugViewModel,
    settingsViewModel: SettingsViewModel,
    billingViewModel: BillingDashboardViewModel,
    storageViewModel: StorageManagementViewModel,
    anchorViewModel: RecordingAnchorViewModel,
    sessionDetailViewModel: com.audframe.app.feature.detail.SessionDetailViewModel,
    searchViewModel: GlobalSearchViewModel,
    importViewModel: ImportSessionViewModel,
) {
    val chromeHazeState = remember { HazeState() }
    val backdropHazeState = remember { HazeState() }
    // Detail page owns its own haze source so its chrome blurs the detail content, not the shell.
    val detailHazeState = remember { HazeState() }
    val oledShieldLogic = remember { OledShieldLogic() }
    var oledShieldActive by remember { mutableStateOf(false) }
    val navScrollLogic = remember { FloatingNavScrollLogic() }
    var navCompact by remember { mutableStateOf(false) }
    val navScrollConnection = remember { floatingNavNestedScrollConnection(navScrollLogic) { navCompact = it } }
    var selectedTab by rememberSaveable { mutableIntStateOf(1) }
    var settingsSection by rememberSaveable { mutableStateOf<SettingsSection?>(null) }
    var providerPickerOpen by rememberSaveable { mutableStateOf(false) }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val settingsState by settingsViewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(state.live.status) {
        oledShieldLogic.onRecordingStatusChanged(state.live.status)
        oledShieldActive = oledShieldLogic.isActive
        if (oledShieldActive) { navScrollLogic.reset(); navCompact = false }
    }
    val snackbarHostState = remember { SnackbarHostState() }
    var feedbackSheet by remember { mutableStateOf<AppFeedbackSheetState?>(null) }
    var quickSceneEditor by remember { mutableStateOf<SceneEditorState?>(null) }
    var quickSceneSelectInRecording by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val anchorState by anchorViewModel.uiState.collectAsStateWithLifecycle()
    val playbackState by container.sessionPlaybackController.state.collectAsStateWithLifecycle()
    var cameraOpen by rememberSaveable { mutableStateOf(false) }
    var cameraSessionId by rememberSaveable { mutableStateOf<String?>(null) }
    var blindCaptureEnabled by rememberSaveable { mutableStateOf(false) }
    var cameraPermissionRequestPending by remember { mutableStateOf(false) }
    var openedSessionId by rememberSaveable { mutableStateOf<String?>(null) }
    var exportPickerRequestId by rememberSaveable { mutableStateOf<String?>(null) }
    val exportTreePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val requestId = exportPickerRequestId
        exportPickerRequestId = null
        if (requestId != null) {
            sessionDetailViewModel.onEvent(
                SessionDetailUiEvent.ExportDirectoryPicked(requestId, uri?.let { SafDocumentTreeSink(context, it) }),
            )
        }
    }
    var libraryExportPickerRequestId by rememberSaveable { mutableStateOf<String?>(null) }
    val libraryExportTreePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val requestId = libraryExportPickerRequestId
        libraryExportPickerRequestId = null
        if (requestId != null) {
            viewModel.onEvent(
                RecordingDebugUiEvent.LibraryExportDirectoryPicked(
                    requestId,
                    uri?.let { SafDocumentTreeSink(context, it) },
                ),
            )
        }
    }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    val searchState by searchViewModel.uiState.collectAsStateWithLifecycle()
    val importState by importViewModel.uiState.collectAsStateWithLifecycle()
    val captureRequests = remember { Channel<CameraCaptureRequest>(Channel.UNLIMITED) }
    val closeCamera = {
        cameraOpen = false
        cameraSessionId = null
        while (captureRequests.tryReceive().isSuccess) Unit
    }
    val batteryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        viewModel.onEvent(RecordingDebugUiEvent.RefreshReliability)
    }
    val permissionSettingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        viewModel.onEvent(RecordingDebugUiEvent.RefreshReliability)
    }
    val openAppPermissionSettings: () -> Unit = {
        permissionSettingsLauncher.launch(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
        )
    }
    val navigateToApiSettings: () -> Unit = {
        closeCamera()
        openedSessionId = null
        searchOpen = false
        searchViewModel.onEvent(GlobalSearchUiEvent.Close)
        providerPickerOpen = false
        selectedTab = 2
        settingsSection = SettingsSection.API_CONNECTION
        navScrollLogic.reset()
        navCompact = false
    }
    val navigateToLocalAsrDownload: () -> Unit = {
        navigateToApiSettings()
        settingsViewModel.onEvent(SettingsUiEvent.RequestDownloadLocalAsrModel)
    }
    val navigateToRecordingTab: () -> Unit = {
        openedSessionId = null
        searchOpen = false
        searchViewModel.onEvent(GlobalSearchUiEvent.Close)
        settingsSection = null
        providerPickerOpen = false
        selectedTab = 1
        navScrollLogic.reset()
        navCompact = false
    }
    val showCaptureRequiresRecordingFeedback: () -> Unit = {
        feedbackSheet = AppFeedbackSheetState(
            severity = FeedbackSeverity.INFO,
            title = context.getString(R.string.feedback_capture_requires_recording_title),
            summary = context.getString(R.string.feedback_capture_requires_recording_summary),
            dismissLabel = context.getString(R.string.feedback_action_got_it),
        )
    }
    val showRecordingErrorFeedback: (String) -> Unit = { message ->
        feedbackSheet = AppFeedbackSheetState(
            severity = FeedbackSeverity.ERROR,
            title = context.getString(R.string.feedback_recording_error_title),
            summary = message,
            details = listOf(context.getString(R.string.feedback_recording_error_hint)),
            dismissLabel = context.getString(R.string.feedback_action_got_it),
        )
    }
    val showImportErrorFeedback: (Int, String?) -> Unit = { messageRes, detail ->
        feedbackSheet = AppFeedbackSheetState(
            severity = FeedbackSeverity.ERROR,
            title = context.getString(R.string.feedback_import_error_title),
            summary = context.getString(messageRes),
            details = listOfNotNull(detail?.takeIf(String::isNotBlank)),
            dismissLabel = context.getString(R.string.feedback_action_got_it),
        )
    }
    val importAudioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        importViewModel.onEvent(ImportSessionUiEvent.AudioPicked(uri?.toString()))
    }
    val importPhotosPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            importViewModel.onEvent(ImportSessionUiEvent.PhotosPicked(uris.map { it.toString() }))
        }
    }
    LaunchedEffect(importViewModel) {
        importViewModel.effects.collect { effect ->
            when (effect) {
                ImportSessionUiEffect.LaunchAudioPicker -> {
                    runCatching { importAudioPicker.launch(arrayOf("audio/*", "application/ogg")) }
                        .onFailure {
                            feedbackSheet = AppFeedbackSheetState(
                                severity = FeedbackSeverity.ERROR,
                                title = context.getString(R.string.feedback_import_picker_error_title),
                                summary = context.getString(R.string.feedback_import_picker_error_summary),
                                dismissLabel = context.getString(R.string.feedback_action_got_it),
                            )
                        }
                }
                ImportSessionUiEffect.LaunchPhotoPicker -> {
                    runCatching { importPhotosPicker.launch(arrayOf("image/*")) }
                        .onFailure {
                            feedbackSheet = AppFeedbackSheetState(
                                severity = FeedbackSeverity.ERROR,
                                title = context.getString(R.string.feedback_import_picker_error_title),
                                summary = context.getString(R.string.feedback_import_picker_error_summary),
                                dismissLabel = context.getString(R.string.feedback_action_got_it),
                            )
                        }
                }
                is ImportSessionUiEffect.ImportCompleted -> {
                    viewModel.onEvent(RecordingDebugUiEvent.RefreshRecordedSessions)
                    scope.launch {
                        snackbarHostState.showSnackbar(context.getString(R.string.import_success_message, effect.title))
                    }
                }
                is ImportSessionUiEffect.ShowMessage -> {
                    showImportErrorFeedback(effect.messageRes, effect.detail)
                }
            }
        }
    }
    var previousOpenedSessionId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(openedSessionId) {
        if (sessionDetailViewModel.currentSessionId != openedSessionId) sessionDetailViewModel.openSession(openedSessionId)
        if (previousOpenedSessionId != null && openedSessionId == null) {
            viewModel.onEvent(RecordingDebugUiEvent.RefreshRecordedSessions)
        }
        previousOpenedSessionId = openedSessionId
    }
    LaunchedEffect(selectedTab) {
        if (selectedTab == 0) {
            viewModel.onEvent(RecordingDebugUiEvent.RefreshRecordedSessions)
        }
    }
    LaunchedEffect(Unit) {
        searchViewModel.effects.collect { effect ->
            when (effect) {
                GlobalSearchUiEffect.Close -> searchOpen = false
                is GlobalSearchUiEffect.OpenSearchHit -> {
                    val hit = effect.hit
                    searchOpen = false
                    openedSessionId = hit.sessionId
                    sessionDetailViewModel.openSession(hit.sessionId, GlobalSearchNavigation.targetTab(hit.sourceType),
                        seekMs = hit.offsetMs.takeIf { hit.sourceType == SearchSourceType.TRANSCRIPT || hit.sourceType == SearchSourceType.ANCHOR_NOTE },
                        photoAnchorId = hit.targetId.takeIf { hit.sourceType == SearchSourceType.VISION })
                }
            }
        }
    }
    LaunchedEffect(Unit) {
        container.sessionPlaybackController.effects.collect { effect ->
            when (effect) {
                is PlaybackUiEffect.ShowMessage -> {
                    feedbackSheet = buildPlaybackErrorFeedback(context, effect.error)
                }
            }
        }
    }
    BackHandler(enabled = cameraOpen && !oledShieldActive) { closeCamera() }
    BackHandler(enabled = searchOpen && !cameraOpen && !oledShieldActive) {
        searchOpen = false
        searchViewModel.onEvent(GlobalSearchUiEvent.Close)
    }
    // Single host-owned BackHandler for the detail page; camera and OLED shields always win.
    BackHandler(enabled = openedSessionId != null && !cameraOpen && !searchOpen && !oledShieldActive) { openedSessionId = null }
    BackHandler(
        enabled = selectedTab == 2 && settingsSection == SettingsSection.API_CONNECTION && providerPickerOpen && openedSessionId == null && !cameraOpen && !searchOpen && !oledShieldActive,
    ) {
        providerPickerOpen = false
    }
    BackHandler(
        enabled = selectedTab == 2 && settingsSection != null && !providerPickerOpen && openedSessionId == null && !cameraOpen && !searchOpen && !oledShieldActive,
    ) {
        settingsSection = null
    }
    LaunchedEffect(settingsSection, providerPickerOpen) {
        if (settingsSection != SettingsSection.API_CONNECTION) {
            providerPickerOpen = false
        }
        navScrollLogic.reset()
        navCompact = false
    }

    val displayedSession = if (state.live.status.isActive) {
        state.recordedSessions.firstOrNull { it.session.id == state.live.sessionId }?.session
    } else {
        state.recordedSessions.firstOrNull()?.session
    }
    val displayedSessionId = state.live.sessionId.takeIf { state.live.status.isActive } ?: displayedSession?.id
    val displayedSceneId = state.live.scenePresetId.takeIf { state.live.status.isActive } ?: displayedSession?.scenePresetId ?: state.selectedSceneId
    val hasCameraPermission = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val micGranted = grants[Manifest.permission.RECORD_AUDIO] == true
        if (micGranted) {
            viewModel.startWithPermissions(activity)
            if (Build.VERSION.SDK_INT >= 33 && grants[Manifest.permission.POST_NOTIFICATIONS] != true) {
                feedbackSheet = AppFeedbackSheetState(
                    severity = FeedbackSeverity.WARNING,
                    title = context.getString(R.string.feedback_permission_notification_title),
                    summary = context.getString(R.string.feedback_permission_notification_summary),
                    primaryAction = FeedbackAction(
                        label = context.getString(R.string.feedback_action_open_permission_settings),
                        onClick = openAppPermissionSettings,
                    ),
                    dismissLabel = context.getString(R.string.feedback_action_later),
                )
            }
        } else {
            feedbackSheet = AppFeedbackSheetState(
                severity = FeedbackSeverity.WARNING,
                title = context.getString(R.string.feedback_permission_mic_title),
                summary = context.getString(R.string.feedback_permission_mic_summary),
                primaryAction = FeedbackAction(
                    label = context.getString(R.string.feedback_action_open_permission_settings),
                    onClick = openAppPermissionSettings,
                ),
                dismissLabel = context.getString(R.string.feedback_action_later),
            )
        }
        viewModel.onEvent(RecordingDebugUiEvent.RefreshReliability)
    }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val live = viewModel.uiState.value.live
        val sessionStillActive = live.sessionId == cameraSessionId &&
            (live.status == RecordingStatus.RECORDING || live.status == RecordingStatus.PAUSED)
        cameraPermissionRequestPending = false
        if (granted && cameraSessionId != null && sessionStillActive) {
            cameraOpen = true
        } else if (!granted) {
            while (captureRequests.tryReceive().isSuccess) Unit
            feedbackSheet = AppFeedbackSheetState(
                severity = FeedbackSeverity.WARNING,
                title = context.getString(R.string.feedback_permission_camera_title),
                summary = context.getString(R.string.feedback_permission_camera_summary),
                primaryAction = FeedbackAction(
                    label = context.getString(R.string.feedback_action_open_permission_settings),
                    onClick = openAppPermissionSettings,
                ),
                dismissLabel = context.getString(R.string.feedback_action_later),
            )
        } else {
            while (captureRequests.tryReceive().isSuccess) Unit
            showCaptureRequiresRecordingFeedback()
        }
    }

    val requestCamera: () -> Unit = {
        val live = viewModel.uiState.value.live
        val sessionId = live.sessionId.takeIf {
            live.status == RecordingStatus.RECORDING || live.status == RecordingStatus.PAUSED
        }
        if (sessionId == null) {
            closeCamera()
            showCaptureRequiresRecordingFeedback()
        } else {
            cameraSessionId = sessionId
            if (hasCameraPermission) {
                cameraOpen = true
            } else if (!cameraPermissionRequestPending) {
                cameraPermissionRequestPending = true
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }
    }

    LaunchedEffect(displayedSessionId, displayedSceneId) {
        anchorViewModel.onEvent(RecordingAnchorUiEvent.ObserveTarget(displayedSessionId, displayedSceneId))
    }
    LaunchedEffect(cameraOpen, state.live.status, state.live.sessionId, cameraSessionId) {
        val cameraSessionIsActive = state.live.sessionId == cameraSessionId &&
            (state.live.status == RecordingStatus.RECORDING || state.live.status == RecordingStatus.PAUSED)
        if (cameraOpen && !cameraSessionIsActive) closeCamera()
    }
    LaunchedEffect(anchorViewModel) {
        anchorViewModel.effects.collect { effect ->
            when (effect) {
                is RecordingAnchorUiEffect.ShowMessage -> {
                    feedbackSheet = AppFeedbackSheetState(
                        severity = FeedbackSeverity.ERROR,
                        title = context.getString(R.string.feedback_capture_error_title),
                        summary = context.getString(effect.messageRes),
                        dismissLabel = context.getString(R.string.feedback_action_got_it),
                    )
                }
            }
        }
    }
    val captureVolumeAction by rememberUpdatedState {
        val live = viewModel.uiState.value.live
        val targetSessionId = if (cameraOpen) cameraSessionId else displayedSessionId.takeIf { blindCaptureEnabled }
        if (targetSessionId != null) {
            captureRequests.trySend(CameraCaptureRequest(targetSessionId, live.elapsedMs))
            if (!cameraOpen) requestCamera()
        }
    }
    val captureVolumeKeysEnabled = selectedTab == 1 && oledShieldLogic.canBlindCapture(state.live.status, cameraOpen || blindCaptureEnabled) && !oledShieldActive
    DisposableEffect(activity, captureVolumeKeysEnabled) {
        val host = activity as? MainActivity
        host?.setVolumeKeyCaptureHandler(if (captureVolumeKeysEnabled) ({ captureVolumeAction() }) else null)
        onDispose { host?.setVolumeKeyCaptureHandler(null) }
    }
    DisposableEffect(captureRequests) {
        onDispose { captureRequests.close() }
    }

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                RecordingDebugUiEffect.RequestPermissionsAndStart -> permissionLauncher.launch(REQUIRED_PERMISSIONS)
                RecordingDebugUiEffect.OpenBatteryOptimizationSettings -> {
                    val launched = launchFirstSupportedIntent(
                        container.recordingReliabilityChecker.batteryOptimizationIntents(),
                    ) { intent ->
                        batteryLauncher.launch(intent)
                    }
                    if (!launched) {
                        feedbackSheet = AppFeedbackSheetState(
                            severity = FeedbackSeverity.WARNING,
                            title = context.getString(R.string.feedback_battery_settings_title),
                            summary = context.getString(R.string.recording_toast_battery_settings_unavailable),
                            primaryAction = FeedbackAction(
                                label = context.getString(R.string.feedback_action_open_permission_settings),
                                onClick = openAppPermissionSettings,
                            ),
                            dismissLabel = context.getString(R.string.feedback_action_got_it),
                        )
                    }
                }
                RecordingDebugUiEffect.OpenAppPermissionSettings -> openAppPermissionSettings()
                is RecordingDebugUiEffect.ShowToast -> {
                    feedbackSheet = AppFeedbackSheetState(
                        severity = FeedbackSeverity.ERROR,
                        title = context.getString(R.string.feedback_recording_start_failed_title),
                        summary = context.getString(effect.messageRes),
                        details = listOf(
                            context.getString(R.string.feedback_recording_start_failed_hint_permission),
                            context.getString(R.string.feedback_recording_start_failed_hint_foreground),
                        ),
                        primaryAction = FeedbackAction(
                            label = context.getString(R.string.feedback_action_open_permission_settings),
                            onClick = openAppPermissionSettings,
                        ),
                        dismissLabel = context.getString(R.string.feedback_action_got_it),
                    )
                }
                is RecordingDebugUiEffect.ShowPipelineError -> {
                    feedbackSheet = buildPipelineErrorFeedback(
                        context = context,
                        message = effect.message,
                        onGoApiSettings = navigateToApiSettings,
                        onGoDownloadLocalAsr = navigateToLocalAsrDownload,
                    )
                }
                is RecordingDebugUiEffect.ShowSnackbar -> {
                    val message = if (effect.arg != null) {
                        context.getString(effect.messageRes, effect.arg)
                    } else {
                        context.getString(effect.messageRes)
                    }
                    scope.launch { snackbarHostState.showSnackbar(message) }
                }
                is RecordingDebugUiEffect.ShowActionError -> {
                    feedbackSheet = AppFeedbackSheetState(
                        severity = FeedbackSeverity.ERROR,
                        title = context.getString(effect.titleRes),
                        summary = context.getString(effect.messageRes),
                        dismissLabel = context.getString(R.string.feedback_action_got_it),
                    )
                }
                is RecordingDebugUiEffect.OpenLibraryExportDirectoryPicker -> {
                    if (viewModel.uiState.value.libraryExportDialog?.pickerRequestId == effect.requestId) {
                        try {
                            check(libraryExportPickerRequestId == null)
                            libraryExportPickerRequestId = effect.requestId
                            libraryExportTreePicker.launch(null)
                        } catch (_: RuntimeException) {
                            if (libraryExportPickerRequestId == effect.requestId) libraryExportPickerRequestId = null
                            viewModel.onEvent(RecordingDebugUiEvent.LibraryExportDirectoryPicked(effect.requestId, null))
                            feedbackSheet = AppFeedbackSheetState(
                                severity = FeedbackSeverity.ERROR,
                                title = context.getString(R.string.feedback_export_picker_error_title),
                                summary = context.getString(R.string.detail_export_picker_failed),
                                dismissLabel = context.getString(R.string.feedback_action_got_it),
                            )
                        }
                    }
                }
                is RecordingDebugUiEffect.LibraryExportSucceeded -> {
                    handleExportSucceeded(
                        context = context,
                        folderName = effect.folderName,
                        assetCount = effect.assetCount,
                        missingAssetCount = effect.missingAssetCount,
                        zipFile = effect.zipFile,
                        onFeedback = { feedbackSheet = it },
                        onSnackbar = { message -> scope.launch { snackbarHostState.showSnackbar(message) } },
                    )
                }
                is RecordingDebugUiEffect.ArchiveBlocked -> {
                    feedbackSheet = buildArchiveBlockedFeedback(context, effect.reason, navigateToRecordingTab)
                }
                is RecordingDebugUiEffect.ArchiveSucceeded -> {
                    storageViewModel.onEvent(StorageManagementUiEvent.Refresh)
                    scope.launch {
                        snackbarHostState.showSnackbar(
                            context.getString(R.string.archive_success_message, effect.freedSizeFormatted),
                        )
                    }
                }
                is RecordingDebugUiEffect.DeleteBlocked -> {
                    feedbackSheet = buildDeleteBlockedFeedback(context, effect.reason, navigateToRecordingTab)
                }
                is RecordingDebugUiEffect.SessionDeleted -> {
                    if (openedSessionId == effect.sessionId) {
                        openedSessionId = null
                    }
                    storageViewModel.onEvent(StorageManagementUiEvent.Refresh)
                    scope.launch {
                        snackbarHostState.showSnackbar(context.getString(R.string.session_delete_success))
                    }
                }
                is RecordingDebugUiEffect.AllSessionsDeleted -> {
                    val outcome = effect.outcome
                    if (outcome.deletedCount > 0) {
                        storageViewModel.onEvent(StorageManagementUiEvent.Refresh)
                    }
                    val message = when {
                        outcome.deletedCount > 0 && outcome.skippedActiveCount == 0 && outcome.failedCount == 0 ->
                            context.getString(R.string.library_delete_all_success, outcome.deletedCount)
                        outcome.deletedCount > 0 && outcome.skippedActiveCount > 0 && outcome.failedCount == 0 ->
                            context.getString(
                                R.string.library_delete_all_success_with_skipped,
                                outcome.deletedCount,
                                outcome.skippedActiveCount,
                            )
                        outcome.deletedCount > 0 && outcome.skippedActiveCount == 0 && outcome.failedCount > 0 ->
                            context.getString(
                                R.string.library_delete_all_partial_failed,
                                outcome.deletedCount,
                                outcome.failedCount,
                            )
                        outcome.deletedCount > 0 ->
                            context.getString(
                                R.string.library_delete_all_partial_failed_with_skipped,
                                outcome.deletedCount,
                                outcome.skippedActiveCount,
                                outcome.failedCount,
                            )
                        outcome.failedCount > 0 ->
                            context.getString(R.string.library_delete_all_failed)
                        outcome.skippedActiveCount > 0 ->
                            context.getString(R.string.library_delete_all_all_active)
                        else ->
                            context.getString(R.string.library_delete_all_empty)
                    }
                    scope.launch { snackbarHostState.showSnackbar(message) }
                }
            }
        }
    }
    LaunchedEffect(state.recoveryReport) {
        if (state.recoveryReport != null) viewModel.onEvent(RecordingDebugUiEvent.RefreshRecordedSessions)
    }
    LaunchedEffect(state.live.status, state.live.errorMessage) {
        val message = state.live.errorMessage
        if (state.live.status == RecordingStatus.ERROR && !message.isNullOrBlank()) {
            showRecordingErrorFeedback(message)
        }
    }
    LifecycleResumeEffect(Unit) {
        viewModel.onEvent(RecordingDebugUiEvent.RefreshReliability)
        onPauseOrDispose { /* The controller/service owns the input-route monitor lifecycle. */ }
    }
    LaunchedEffect(Unit) {
        runCatching { container.audioInputRouteMonitor.start() }
        viewModel.onEvent(RecordingDebugUiEvent.RefreshRecordedSessions)
    }

    LaunchedEffect(darkTheme, oledShieldActive, cameraOpen) {
        activity.enableEdgeToEdge(
            statusBarStyle = if (darkTheme || oledShieldActive || cameraOpen) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT) else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = if (darkTheme || oledShieldActive || cameraOpen) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT) else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
    }
    val topBarClearance = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 92.dp
    val density = LocalDensity.current
    var measuredShellMiniPlayerHeight by remember { mutableStateOf<Dp?>(null) }
    var measuredDetailMiniPlayerHeight by remember { mutableStateOf<Dp?>(null) }
    Box(modifier = Modifier.fillMaxSize().nestedScroll(navScrollConnection)) {
        val miniPlayerVisible = playbackState.sessionId != null && !oledShieldActive
        val miniPlayerExtraPadding by animateDpAsState(
            targetValue = if (miniPlayerVisible) {
                measuredShellMiniPlayerHeight ?: MiniPlayerContentPadding
            } else {
                0.dp
            },
            animationSpec = tween(200),
            label = "mini-player-padding",
        )
        val detailMiniPlayerPadding by animateDpAsState(
            targetValue = if (miniPlayerVisible) {
                measuredDetailMiniPlayerHeight ?: MiniPlayerContentPadding
            } else {
                0.dp
            },
            animationSpec = tween(200),
            label = "detail-mini-player-padding",
        )

        if (oledShieldActive) {
            OledShieldHost(
                activity = activity,
                state = state,
                logic = oledShieldLogic,
                onExit = { oledShieldActive = false },
            )
        } else {
            // Layer 0: ambient aurora canvas sampled by both card blur (z=0) and floating chrome (z=0).
            AudFrameAmbientBackdrop(
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(backdropHazeState, zIndex = 0f)
                    .hazeSource(chromeHazeState, zIndex = 0f),
            )
            // Layer 1: scrollable tab content (z=1); cards sample sibling backdropHazeState (z=0 < 1).
            Box(
                Modifier
                    .fillMaxSize()
                    .hazeSource(chromeHazeState, zIndex = 1f),
            ) {
                CompositionLocalProvider(
                    LocalBackdropHazeState provides backdropHazeState,
                    LocalGlassBlurEnabled provides !oledShieldActive,
                    LocalContentColor provides MaterialTheme.colorScheme.onBackground,
                ) {
                    AnimatedContent(targetState = selectedTab, transitionSpec = { (fadeIn(tween(200)) + slideInVertically(tween(200)) { it / 30 }).togetherWith(fadeOut(tween(200))) }, label = "main-tabs") { tab ->
                        when (tab) {
                            0 -> RecordingLibraryDebugTab(
                                state = state,
                                topContentPadding = topBarClearance,
                                bottomContentPadding = miniPlayerExtraPadding,
                                onPlaySession = { id -> scope.launch { container.sessionPlaybackController.loadAndPlaySession(id) } },
                                onOpenSession = { id -> openedSessionId = id },
                                onImportAudio = { importViewModel.onEvent(ImportSessionUiEvent.OpenSheet) },
                            ) { event -> viewModel.onEvent(event, activity) }
                            1 -> RecordingDebugScreen(
                                activity, viewModel, state, displayedSessionId, anchorState, container.photoFileStore, !cameraOpen,
                                blindCaptureEnabled, { blindCaptureEnabled = it }, requestCamera,
                                {
                                    val live = viewModel.uiState.value.live
                                    val sessionId = live.sessionId
                                    if (sessionId != null && (live.status == RecordingStatus.RECORDING || live.status == RecordingStatus.PAUSED)) {
                                        anchorViewModel.onEvent(RecordingAnchorUiEvent.BookmarkAt(sessionId, live.elapsedMs))
                                    } else {
                                        showCaptureRequiresRecordingFeedback()
                                    }
                                },
                                anchorViewModel::onEvent, oledShieldActive,
                                {
                                    if (oledShieldLogic.activate(viewModel.uiState.value.live.status)) {
                                        EchoHaptics.shieldLock(haptics)
                                        closeCamera()
                                        oledShieldActive = true
                                    }
                                },
                                topBarClearance,
                                bottomContentPadding = miniPlayerExtraPadding,
                                onShowErrorDetail = showRecordingErrorFeedback,
                                onCreateCustomScene = {
                                    quickSceneSelectInRecording = true
                                    quickSceneEditor = SceneEditorState()
                                },
                            )
                            else -> SettingsScreen(
                                viewModel = settingsViewModel,
                                billingViewModel = billingViewModel,
                                storageViewModel = storageViewModel,
                                recordingState = state,
                                onRecordingEvent = { event -> viewModel.onEvent(event, activity) },
                                activeSection = settingsSection,
                                onSelectSection = { settingsSection = it },
                                providerPickerOpen = providerPickerOpen,
                                onOpenProviderPicker = { providerPickerOpen = true },
                                onCloseProviderPicker = { providerPickerOpen = false },
                                topContentPadding = topBarClearance,
                                bottomContentPadding = miniPlayerExtraPadding,
                                onMessage = { messageRes ->
                                    scope.launch { snackbarHostState.showSnackbar(context.getString(messageRes)) }
                                },
                                onTextMessage = { message ->
                                    scope.launch { snackbarHostState.showSnackbar(message) }
                                },
                                onFeedback = { feedbackSheet = it },
                                onNavigateToRecording = navigateToRecordingTab,
                            )
                        }
                    }
                }
            }
            // Layer 2: floating chrome (top bar, bottom capsule nav, mini player) sampling chromeHazeState.
            val activeSettingsSection = if (selectedTab == 2) settingsSection else null
            val isProviderPickerVisible = activeSettingsSection == SettingsSection.API_CONNECTION && providerPickerOpen
            if (openedSessionId == null) {
                LiquidGlassTopBar(
                    title = if (isProviderPickerVisible) {
                        stringResource(R.string.provider_picker_title)
                    } else {
                        stringResource(
                            activeSettingsSection?.titleRes ?: when (selectedTab) {
                                0 -> R.string.tab_library
                                1 -> R.string.tab_record
                                else -> R.string.tab_settings
                            },
                        )
                    },
                    subtitle = if (isProviderPickerVisible) {
                        if (settingsState.useUnifiedConfig) {
                            stringResource(R.string.provider_picker_subtitle_unified)
                        } else {
                            stringResource(
                                R.string.provider_picker_subtitle,
                                stringResource(settingsState.selectedRole.labelRes()),
                            )
                        }
                    } else {
                        stringResource(
                            activeSettingsSection?.subtitleRes ?: when (selectedTab) {
                                0 -> R.string.chrome_library_subtitle
                                1 -> R.string.chrome_record_subtitle
                                else -> R.string.chrome_settings_subtitle
                            },
                        )
                    },
                    hazeState = chromeHazeState,
                    aiMode = settingsState.aiMode,
                    modifier = Modifier.align(Alignment.TopCenter),
                    onBackClick = when {
                        isProviderPickerVisible -> ({ providerPickerOpen = false })
                        activeSettingsSection != null -> ({ settingsSection = null })
                        else -> null
                    },
                    onSearchClick = if (activeSettingsSection != null) null else ({ searchOpen = true }),
                    showModeBadge = !isProviderPickerVisible,
                    trailingAction = if (isProviderPickerVisible) {
                        {
                            IconButton(
                                onClick = {
                                    settingsViewModel.onEvent(SettingsUiEvent.ApplyProvider("custom"))
                                    providerPickerOpen = false
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = stringResource(R.string.provider_picker_quick_custom),
                                )
                            }
                        }
                    } else {
                        null
                    },
                )
            }
            // Session detail (M3.3) slides over the shell; the bottom glass bar and its mini player stay
            // composed underneath so playback remains available while reading. One Activity-scoped VM is
            // retargeted via openSession(); `visible` drives the enter/exit transition.
            val detailState by sessionDetailViewModel.uiState.collectAsStateWithLifecycle()
            val shownDetailPipelineErrors = remember { mutableMapOf<String, String>() }
            LaunchedEffect(openedSessionId, detailState.pipelineState) {
                val activeId = openedSessionId ?: return@LaunchedEffect
                val pipeline = detailState.pipelineState
                when (pipeline?.state) {
                    "RUNNING", "ENQUEUED", "SUCCEEDED", "CANCELLED" -> {
                        shownDetailPipelineErrors.remove(activeId)
                    }
                    "FAILED" -> {
                        val errorKey = pipeline.error?.takeIf(String::isNotBlank) ?: UNKNOWN_PIPELINE_ERROR_KEY
                        if (shownDetailPipelineErrors[activeId] != errorKey) {
                            shownDetailPipelineErrors[activeId] = errorKey
                            feedbackSheet = buildPipelineErrorFeedback(
                                context = context,
                                message = pipeline.error,
                                onGoApiSettings = navigateToApiSettings,
                                onGoDownloadLocalAsr = navigateToLocalAsrDownload,
                            )
                        }
                    }
                }
            }
            LaunchedEffect(sessionDetailViewModel) {
                sessionDetailViewModel.effects.collect { effect ->
                    when (effect) {
                        is SessionDetailUiEffect.ShowMessage -> {
                            feedbackSheet = buildSessionDetailErrorFeedback(context, effect.messageRes, effect.detail)
                        }
                        is SessionDetailUiEffect.ArchiveBlocked -> {
                            feedbackSheet = buildArchiveBlockedFeedback(context, effect.reason, navigateToRecordingTab)
                        }
                        SessionDetailUiEffect.NavigateBack -> openedSessionId = null
                        is SessionDetailUiEffect.OpenExportDirectoryPicker -> {
                            if (sessionDetailViewModel.uiState.value.exportPickerRequestId == effect.requestId) {
                                try {
                                    check(exportPickerRequestId == null)
                                    exportPickerRequestId = effect.requestId
                                    exportTreePicker.launch(null)
                                } catch (_: RuntimeException) {
                                    if (exportPickerRequestId == effect.requestId) exportPickerRequestId = null
                                    sessionDetailViewModel.onEvent(SessionDetailUiEvent.ExportDirectoryPicked(effect.requestId, null))
                                    feedbackSheet = AppFeedbackSheetState(
                                        severity = FeedbackSeverity.ERROR,
                                        title = context.getString(R.string.feedback_export_picker_error_title),
                                        summary = context.getString(R.string.detail_export_picker_failed),
                                        dismissLabel = context.getString(R.string.feedback_action_got_it),
                                    )
                                }
                            }
                        }
                        is SessionDetailUiEffect.ExportSucceeded -> if (effect.sessionId == openedSessionId) {
                            handleExportSucceeded(
                                context = context,
                                folderName = effect.folderName,
                                assetCount = effect.assetCount,
                                missingAssetCount = effect.missingAssetCount,
                                zipFile = effect.zipFile,
                                onFeedback = { feedbackSheet = it },
                                onSnackbar = { message -> scope.launch { snackbarHostState.showSnackbar(message) } },
                            )
                        }
                        is SessionDetailUiEffect.ArchiveSucceeded -> {
                            storageViewModel.onEvent(StorageManagementUiEvent.Refresh)
                            scope.launch {
                                snackbarHostState.showSnackbar(
                                    context.getString(R.string.archive_success_message, effect.freedSizeFormatted),
                                )
                            }
                        }
                    }
                }
            }
            AnimatedVisibility(
                visible = openedSessionId != null,
                enter = fadeIn(tween(220)) + slideInVertically(tween(220)) { it / 24 },
                exit = fadeOut(tween(180)) + slideOutVertically(tween(180)) { it / 24 },
                modifier = Modifier.fillMaxSize(),
            ) {
                SessionDetailScreen(
                    state = detailState,
                    hazeState = detailHazeState,
                    aiMode = settingsState.aiMode,
                    photoFileStore = container.photoFileStore,
                    topContentPadding = 0.dp,
                    bottomContentPadding = detailMiniPlayerPadding,
                    onEvent = sessionDetailViewModel::onEvent,
                    onBack = { openedSessionId = null },
                    onMessage = { messageRes -> scope.launch { snackbarHostState.showSnackbar(context.getString(messageRes)) } },
                    onCreateCustomScene = {
                        quickSceneSelectInRecording = false
                        quickSceneEditor = SceneEditorState()
                    },
                )
            }
            val miniPlayerContent: (@Composable () -> Unit)? = if (miniPlayerVisible) {
                {
                    FloatingMiniPlayer(
                        state = playbackState,
                        modifier = Modifier.onSizeChanged { size ->
                            if (size.height > 0) {
                                // MiniPlayerHostSlot appends an 8.dp Spacer below the player card.
                                measuredShellMiniPlayerHeight = with(density) { size.height.toDp() } + 8.dp
                            }
                        },
                        onPlayPause = { scope.launch { container.sessionPlaybackController.togglePlayPause() } },
                        onClose = { scope.launch { container.sessionPlaybackController.closePlayer() } },
                        onSeekTo = { ms -> scope.launch { container.sessionPlaybackController.seekToSessionMs(ms) } },
                        onCycleSpeed = { scope.launch { container.sessionPlaybackController.cyclePlaybackSpeed() } },
                        onToggleSkipSilence = { scope.launch { container.sessionPlaybackController.setSkipSilenceEnabled(!playbackState.skipSilenceEnabled) } },
                    )
                }
            } else {
                null
            }
            if (openedSessionId == null) {
                LiquidGlassBottomNavBar(
                    selectedTab = selectedTab,
                    compact = navCompact,
                    hazeState = chromeHazeState,
                    onSelect = {
                        selectedTab = it
                        settingsSection = null
                        providerPickerOpen = false
                        searchOpen = false
                        searchViewModel.onEvent(GlobalSearchUiEvent.Close)
                        openedSessionId = null
                        navScrollLogic.reset()
                        navCompact = false
                    },
                    modifier = Modifier.align(Alignment.BottomCenter),
                    miniPlayer = miniPlayerContent,
                )
            } else {
                MiniPlayerHostSlot(
                    hazeState = detailHazeState,
                    hazeEnabled = !oledShieldActive,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .onSizeChanged { size ->
                            if (miniPlayerVisible && size.height > 0) {
                                val measured = with(density) { size.height.toDp() }
                                // Skip collapsed empty-slot margin frames (vertical = 10.dp * 2).
                                if (measured > 24.dp) {
                                    measuredDetailMiniPlayerHeight = measured
                                }
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    content = miniPlayerContent,
                )
            }
        }
        AnimatedVisibility(visible = searchOpen && !oledShieldActive, enter = fadeIn(), exit = fadeOut()) {
            GlobalSearchOverlay(searchState, searchViewModel::onEvent)
        }
        // Stage 0 pre-flight gate: keep missing-local-ASR guidance, but bypass cost estimation sheet
        // and confirm directly into the background pipeline.
        val preFlightRequest by container.preFlightGate.pending.collectAsStateWithLifecycle()
        preFlightRequest?.let { request ->
            LaunchedEffect(request) {
                val currentSettings = try {
                    container.aiSettingsStore.observeSettings().first()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    StoredAiSettings()
                }
                if (shouldInterceptMissingLocalAsrModel(
                        summaryOnly = request.summaryOnly,
                        aiMode = container.aiMode,
                        asrEngine = currentSettings.safeAsrEngine,
                        isModelReady = container.localAsrModelManager.isModelReady(),
                    )
                ) {
                    container.preFlightGate.cancel()
                    feedbackSheet = buildLocalAsrModelMissingFeedback(context, navigateToLocalAsrDownload)
                    return@LaunchedEffect
                }
                container.preFlightGate.confirm()
            }
        }
        AnimatedVisibility(visible = cameraOpen && cameraSessionId != null && !oledShieldActive, enter = fadeIn(tween(200)) + slideInVertically(tween(200)) { it / 12 }, exit = fadeOut(tween(180)) + slideOutVertically(tween(180)) { it / 12 }) {
            CameraCaptureOverlay(
                sessionId = cameraSessionId.orEmpty(), live = state.live, cameraPermissionGranted = hasCameraPermission,
                captureRequests = captureRequests, anchorState = anchorState, onAnchorEvent = anchorViewModel::onEvent,
                readCurrentOffsetMs = { viewModel.uiState.value.live.elapsedMs },
                onPhotoCaptured = { sessionId, offsetMs, rotationDegrees, jpegBytes -> anchorViewModel.onEvent(RecordingAnchorUiEvent.PhotoCaptured(sessionId, offsetMs, jpegBytes, rotationDegrees)) },
                onCaptureFailed = {
                    feedbackSheet = AppFeedbackSheetState(
                        severity = FeedbackSeverity.ERROR,
                        title = context.getString(R.string.feedback_capture_error_title),
                        summary = context.getString(R.string.capture_toast_capture_failed),
                        dismissLabel = context.getString(R.string.feedback_action_got_it),
                    )
                }, onClose = closeCamera,
            )
        }
        if (importState.isVisible && !oledShieldActive) {
            ImportSessionSheet(
                state = importState,
                onEvent = importViewModel::onEvent,
                onShowErrorDetail = showImportErrorFeedback,
            )
        }
        val actionSummary = state.actionSheetSummary
        if (actionSummary != null && !oledShieldActive) {
            SessionActionBottomSheet(
                summary = actionSummary,
                scenes = state.scenes,
                onShareExport = { viewModel.onEvent(RecordingDebugUiEvent.OpenLibraryExport(actionSummary.session.id)) },
                onRename = { viewModel.onEvent(RecordingDebugUiEvent.OpenRenameDialog(actionSummary.session.id)) },
                onArchiveAudio = { viewModel.onEvent(RecordingDebugUiEvent.RequestArchiveSessionAudio(actionSummary.session.id)) },
                onDeleteSession = { viewModel.onEvent(RecordingDebugUiEvent.RequestDeleteSession(actionSummary.session.id)) },
                onDismiss = { viewModel.onEvent(RecordingDebugUiEvent.DismissSessionActions) },
            )
        }
        val libraryExport = state.libraryExportDialog
        if (libraryExport != null && !oledShieldActive) {
            ExportSessionDialog(
                includeTranscript = libraryExport.includeTranscript,
                isExporting = libraryExport.isExporting,
                isPicking = libraryExport.pickerRequestId != null,
                onIncludeTranscriptChange = {
                    viewModel.onEvent(RecordingDebugUiEvent.SetLibraryExportIncludeTranscript(it))
                },
                onPickDirectory = { viewModel.onEvent(RecordingDebugUiEvent.PickLibraryExportDirectory) },
                onShareZip = { viewModel.onEvent(RecordingDebugUiEvent.ExportLibraryZip) },
                onDismiss = { viewModel.onEvent(RecordingDebugUiEvent.DismissLibraryExport) },
            )
        }
        val renameDialog = state.renameDialog
        if (renameDialog != null && !oledShieldActive) {
            RenameSessionDialog(
                state = renameDialog,
                onInputChange = { viewModel.onEvent(RecordingDebugUiEvent.UpdateRenameInput(it)) },
                onConfirm = { viewModel.onEvent(RecordingDebugUiEvent.ConfirmRenameSession) },
                onDismiss = { viewModel.onEvent(RecordingDebugUiEvent.DismissRenameDialog) },
            )
        }
        val libraryArchiveConfirm = state.archiveConfirm
        if (libraryArchiveConfirm != null && !oledShieldActive) {
            ArchiveAudioConfirmDialog(
                state = libraryArchiveConfirm,
                isArchiving = state.isArchivingAudio,
                onConfirm = { viewModel.onEvent(RecordingDebugUiEvent.ConfirmArchiveSessionAudio) },
                onDismiss = { viewModel.onEvent(RecordingDebugUiEvent.DismissArchiveDialog) },
            )
        }
        val deleteConfirm = state.deleteConfirm
        if (deleteConfirm != null && !oledShieldActive) {
            DeleteSessionConfirmDialog(
                state = deleteConfirm,
                isDeleting = state.isDeletingSession,
                onConfirm = { viewModel.onEvent(RecordingDebugUiEvent.ConfirmDeleteSession) },
                onDismiss = { viewModel.onEvent(RecordingDebugUiEvent.DismissDeleteDialog) },
            )
        }
        val deleteAllDialog = state.deleteAllDialogState
        if (deleteAllDialog != null && !oledShieldActive) {
            DeleteAllSessionsConfirmDialog(
                state = deleteAllDialog,
                isDeleting = state.isDeletingAllSessions,
                onConfirm = { viewModel.onEvent(RecordingDebugUiEvent.ConfirmDeleteAllSessions) },
                onDismiss = { viewModel.onEvent(RecordingDebugUiEvent.DismissDeleteAllDialog) },
            )
        }
        val activeQuickSceneEditor = quickSceneEditor
        if (activeQuickSceneEditor != null && !oledShieldActive) {
            SceneEditorBottomSheet(
                editor = activeQuickSceneEditor,
                onChange = { quickSceneEditor = it },
                onSave = {
                    val trimmedName = activeQuickSceneEditor.name.trim()
                    if (trimmedName.isEmpty()) {
                        quickSceneEditor = activeQuickSceneEditor.copy(showNameError = true)
                    } else {
                        val selectInRecording = quickSceneSelectInRecording
                        quickSceneEditor = null
                        scope.launch {
                            val saved = container.scenePresetRepository.saveCustomOrEdit(
                                buildScenePresetFromEditor(activeQuickSceneEditor),
                            )
                            if (selectInRecording) {
                                viewModel.onEvent(RecordingDebugUiEvent.SelectScene(saved.id), activity)
                            }
                            snackbarHostState.showSnackbar(context.getString(R.string.settings_scene_saved))
                        }
                    }
                },
                onDismiss = { quickSceneEditor = null },
            )
        }
        val activeFeedback = feedbackSheet
        if (activeFeedback != null && !oledShieldActive) {
            AppFeedbackBottomSheet(
                state = activeFeedback,
                onDismiss = { feedbackSheet = null },
            )
        }
        val activeMiniPlayerPadding = if (openedSessionId == null) {
            miniPlayerExtraPadding
        } else {
            detailMiniPlayerPadding
        }
        val snackbarBottomPadding by animateDpAsState(
            targetValue = (if (openedSessionId == null) 104.dp else 20.dp) + activeMiniPlayerPadding,
            animationSpec = tween(200),
            label = "snackbar-bottom-padding",
        )
        if (!oledShieldActive) {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = snackbarBottomPadding),
            )
        }
    }
}

/** Reserve space so an expanded mini player never covers the last list row or QA composer. */
val MiniPlayerContentPadding: Dp = 144.dp

/** Expanded floating navigation bar height including its vertical margins. */
val BottomNavContentPadding: Dp = 100.dp

internal fun resolveDarkTheme(themeMode: String, systemDarkTheme: Boolean): Boolean = when (themeMode) {
    StoredAiSettings.THEME_LIGHT -> false
    StoredAiSettings.THEME_DARK -> true
    else -> systemDarkTheme
}

internal fun shouldInterceptMissingLocalAsrModel(
    summaryOnly: Boolean,
    aiMode: AiMode,
    asrEngine: String,
    isModelReady: Boolean,
): Boolean =
    !summaryOnly &&
        aiMode == AiMode.LIVE_BYOK &&
        asrEngine == StoredAiSettings.ASR_ENGINE_LOCAL_SHERPA &&
        !isModelReady

private fun buildPipelineErrorFeedback(
    context: Context,
    message: String?,
    onGoApiSettings: () -> Unit,
    onGoDownloadLocalAsr: () -> Unit,
): AppFeedbackSheetState {
    if (message != null && message.contains(LocalSherpaAsrClient.ERROR_MODEL_MISSING)) {
        return buildLocalAsrModelMissingFeedback(context, onGoDownloadLocalAsr)
    }
    return AppFeedbackSheetState(
        severity = FeedbackSeverity.ERROR,
        title = context.getString(R.string.feedback_pipeline_error_title),
        summary = context.getString(R.string.feedback_pipeline_error_summary),
        details = listOfNotNull(
            message?.takeIf(String::isNotBlank),
            context.getString(R.string.feedback_pipeline_error_hint),
        ),
        primaryAction = FeedbackAction(
            label = context.getString(R.string.feedback_action_go_api_settings),
            onClick = onGoApiSettings,
        ),
        dismissLabel = context.getString(R.string.feedback_action_later),
    )
}

private const val UNKNOWN_PIPELINE_ERROR_KEY = "__unknown_pipeline_error__"

private fun buildLocalAsrModelMissingFeedback(
    context: Context,
    onGoDownload: () -> Unit,
): AppFeedbackSheetState = AppFeedbackSheetState(
    severity = FeedbackSeverity.WARNING,
    title = context.getString(R.string.feedback_local_asr_missing_title),
    summary = context.getString(R.string.feedback_local_asr_missing_summary),
    primaryAction = FeedbackAction(
        label = context.getString(R.string.feedback_action_go_download_local_asr),
        onClick = onGoDownload,
    ),
    dismissLabel = context.getString(R.string.feedback_action_later),
)

private fun handleExportSucceeded(
    context: Context,
    folderName: String,
    assetCount: Int,
    missingAssetCount: Int,
    zipFile: java.io.File?,
    onFeedback: (AppFeedbackSheetState) -> Unit,
    onSnackbar: (String) -> Unit,
) {
    val shared = if (zipFile != null) {
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", zipFile)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri(zipFile.name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(send, context.getString(R.string.detail_export_zip)))
            true
        } catch (_: RuntimeException) {
            false
        }
    } else {
        true
    }
    val missing = if (missingAssetCount > 0) {
        context.getString(R.string.detail_export_missing_photos, missingAssetCount)
    } else {
        ""
    }
    if (zipFile != null && !shared) {
        onFeedback(
            AppFeedbackSheetState(
                severity = FeedbackSeverity.WARNING,
                title = context.getString(R.string.feedback_export_share_error_title),
                summary = context.getString(
                    R.string.detail_export_share_failed,
                    zipFile.name,
                    assetCount,
                ),
                details = listOfNotNull(missing.takeIf(String::isNotBlank)),
                dismissLabel = context.getString(R.string.feedback_action_got_it),
            ),
        )
    } else {
        val message = context.getString(
            if (zipFile == null) R.string.detail_export_directory_done else R.string.detail_export_zip_done,
            zipFile?.name ?: folderName,
            assetCount,
        )
        val fullMessage = if (missing.isNotEmpty()) "$message $missing" else message
        onSnackbar(fullMessage)
    }
}

private fun buildPlaybackErrorFeedback(
    context: Context,
    error: PlaybackError,
): AppFeedbackSheetState = when (error) {
    PlaybackError.AudioDeletedArchived -> AppFeedbackSheetState(
        severity = FeedbackSeverity.INFO,
        title = context.getString(R.string.feedback_playback_archived_title),
        summary = context.getString(R.string.feedback_playback_archived_summary),
        dismissLabel = context.getString(R.string.feedback_action_got_it),
    )
    PlaybackError.NoPlayableChunks -> AppFeedbackSheetState(
        severity = FeedbackSeverity.WARNING,
        title = context.getString(R.string.feedback_playback_no_chunks_title),
        summary = context.getString(R.string.feedback_playback_no_chunks_summary),
        dismissLabel = context.getString(R.string.feedback_action_got_it),
    )
    is PlaybackError.PlaybackEngineError -> AppFeedbackSheetState(
        severity = FeedbackSeverity.ERROR,
        title = context.getString(R.string.feedback_playback_engine_title),
        summary = context.getString(R.string.feedback_playback_engine_summary),
        details = listOfNotNull(
            error.detail.takeIf(String::isNotBlank)?.let { detail ->
                context.getString(R.string.playback_error_engine, detail)
            },
        ),
        dismissLabel = context.getString(R.string.feedback_action_got_it),
    )
}

private fun buildSessionDetailErrorFeedback(
    context: Context,
    @StringRes messageRes: Int,
    detail: String? = null,
): AppFeedbackSheetState {
    val (severity, titleRes) = when (messageRes) {
        R.string.detail_message_blank_segment ->
            FeedbackSeverity.WARNING to R.string.feedback_detail_validation_title
        R.string.detail_export_failed ->
            FeedbackSeverity.ERROR to R.string.feedback_export_error_title
        R.string.archive_inspect_failed, R.string.archive_failed ->
            FeedbackSeverity.ERROR to R.string.feedback_archive_error_title
        R.string.playback_error_engine_generic ->
            FeedbackSeverity.ERROR to R.string.feedback_playback_engine_title
        else ->
            FeedbackSeverity.ERROR to R.string.feedback_detail_action_failed_title
    }
    return AppFeedbackSheetState(
        severity = severity,
        title = context.getString(titleRes),
        summary = context.getString(messageRes),
        details = listOfNotNull(detail?.takeIf(String::isNotBlank)),
        dismissLabel = context.getString(R.string.feedback_action_got_it),
    )
}
private val REQUIRED_PERMISSIONS: Array<String> =
    if (Build.VERSION.SDK_INT >= 33) {
        arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
    } else {
        arrayOf(Manifest.permission.RECORD_AUDIO)
    }

@Composable
private fun OledShieldHost(
    activity: ComponentActivity,
    state: RecordingDebugUiState,
    logic: OledShieldLogic,
    onExit: () -> Unit,
) {
    val elapsedSeconds = state.live.elapsedMs / 1_000L
    OledBlackoutShield(activity, elapsedSeconds, state.live.status) {
        logic.unlock()
        onExit()
    }
}
