package com.audframe.app.di

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import com.audframe.app.asr.LocalAsrModelManager
import com.audframe.app.asr.LocalSherpaAsrClient
import com.audframe.app.recording.AudioCaptureEngine
import com.audframe.app.recording.AudioInputRouteMonitor
import com.audframe.app.recording.CrashRecoveryManager
import com.audframe.app.recording.RoomRecordingSessionStore
import com.audframe.app.recording.RecordingCheckpointStore
import com.audframe.app.recording.RecordingController
import com.audframe.app.recording.RecordingReliabilityChecker
import com.audframe.app.recording.RecordingSessionStore
import com.audframe.app.feature.capture.PhotoFileStore
import com.audframe.app.feature.capture.RecordingAnchorRepository
import com.audframe.app.pipeline.BitmapVisionImagePreparer
import com.audframe.app.pipeline.SessionPipelineManager
import com.audframe.app.pipeline.SessionPipelineRunner
import com.audframe.app.playback.ExoPlayerPlaybackEngine
import com.audframe.app.playback.PlaybackPlayerFactory
import com.audframe.app.playback.SessionPlaybackController
import com.audframe.app.playback.PlaybackRecordingGuard
import androidx.media3.exoplayer.ExoPlayer
import androidx.work.WorkManager
import com.audframe.core.ai.config.AiMode
import com.audframe.core.ai.config.EndpointRole
import com.audframe.core.ai.openai.OpenAiVisionClient
import com.audframe.core.ai.openai.OpenAiLlmClient
import com.audframe.core.ai.http.RetryPolicy
import com.audframe.core.data.crypto.ApiKeyReadResult
import com.audframe.app.feature.detail.PhotoFileStoreSink
import com.audframe.app.feature.qa.AskAudioUseCase
import com.audframe.app.feature.qa.LlmRuntime
import com.audframe.app.feature.search.GlobalSearchRepository
import com.audframe.app.feature.detail.SessionDetailRepository
import com.audframe.app.feature.export.SessionExportUseCase
import com.audframe.app.feature.importing.AndroidSafContentSource
import com.audframe.app.feature.importing.ExternalAudioImporter
import com.audframe.app.feature.importing.ImportContentSource
import com.audframe.app.feature.importing.ImportSessionUseCase
import com.audframe.app.feature.storage.AudioArchiveUseCase
import com.audframe.app.feature.storage.DeleteSessionUseCase
import com.audframe.app.feature.detail.defaultPhotoPathResolver
import com.audframe.app.feature.settings.slot
import com.audframe.app.feature.billing.AppPreFlightGate
import com.audframe.app.feature.billing.BillingDataSource
import com.audframe.app.feature.billing.DefaultBillingDataSource
import com.audframe.app.feature.billing.PreFlightEstimateUseCase
import com.audframe.app.feature.settings.toConfig
import com.audframe.core.ai.contract.AsrClient
import com.audframe.core.ai.contract.LlmClient
import com.audframe.core.ai.contract.VisionClient
import com.audframe.core.ai.fake.FixtureAiClients
import com.audframe.app.feature.settings.ByokSettingsRepository
import com.audframe.app.feature.settings.ScenePresetRepository
import com.audframe.core.ai.connectivity.EndpointConnectivityTester
import com.audframe.core.data.settings.AiSettingsStore
import com.audframe.core.data.crypto.KeystoreCipher
import com.audframe.core.data.crypto.SecureApiKeyStore
import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.search.SearchIndexSynchronizer
import com.audframe.core.data.storage.SessionFileLayout
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Lightweight manual dependency injection container (zero Hilt/Dagger overhead).
 * Defaults to [AiMode.OFFLINE_FIXTURE] so development and tests never consume paid API quota.
 */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext

    val database: AudFrameDatabase by lazy { AudFrameDatabase.create(appContext) }

    val keystoreCipher: KeystoreCipher by lazy { KeystoreCipher() }

    private val apiKeyDataStore by lazy {
        PreferenceDataStoreFactory.create(
            produceFile = { appContext.preferencesDataStoreFile(API_KEYS_FILE_NAME) },
        )
    }

    val secureApiKeyStore: SecureApiKeyStore by lazy {
        SecureApiKeyStore(apiKeyDataStore, keystoreCipher)
    }

    val aiSettingsStore: AiSettingsStore by lazy {
        AiSettingsStore(PreferenceDataStoreFactory.create(produceFile = { appContext.preferencesDataStoreFile(AI_SETTINGS_FILE_NAME) }))
    }
    val endpointConnectivityTester: EndpointConnectivityTester by lazy { EndpointConnectivityTester() }
    val scenePresetRepository: ScenePresetRepository by lazy { ScenePresetRepository(database.scenePresetDao()) }
    val byokSettingsRepository: ByokSettingsRepository by lazy {
        ByokSettingsRepository(aiSettingsStore, secureApiKeyStore, endpointConnectivityTester) { aiMode = it }
    }

    /** Process-scoped scope for on-demand local ASR model downloads so switching tabs never cancels them. */
    val localAsrScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val localAsrModelManager: LocalAsrModelManager by lazy {
        LocalAsrModelManager(appContext)
    }

    @Volatile
    private var localSherpaAsrClientInitialized: Boolean = false

    val localSherpaAsrClient: LocalSherpaAsrClient by lazy {
        localSherpaAsrClientInitialized = true
        LocalSherpaAsrClient(appContext, localAsrModelManager)
    }

    /** Safely closes cached native recognizer resources before deleting model files or tearing down. */
    fun closeLocalSherpaAsrClient() {
        if (localSherpaAsrClientInitialized) {
            runCatching { localSherpaAsrClient.close() }
        }
    }

    val searchIndexSynchronizer: SearchIndexSynchronizer by lazy {
        SearchIndexSynchronizer(database)
    }

    private val sessionsRootDir: File by lazy {
        appContext.getExternalFilesDir("sessions") ?: File(appContext.filesDir, "sessions")
    }

    val sessionFileLayout: SessionFileLayout by lazy {
        SessionFileLayout(sessionsRootDir)
    }

    val photoFileStore: PhotoFileStore by lazy { PhotoFileStore(sessionFileLayout) }

    val recordingAnchorRepository: RecordingAnchorRepository by lazy {
        RecordingAnchorRepository(database, searchIndexSynchronizer, photoFileStore)
    }

    val recordingCheckpointStore: RecordingCheckpointStore by lazy { RecordingCheckpointStore(sessionFileLayout) }

    val recordingSessionStore: RecordingSessionStore by lazy {
        RoomRecordingSessionStore(
            database = database,
            fileLayout = sessionFileLayout,
            searchIndexSynchronizer = searchIndexSynchronizer,
        )
    }

    val audioInputRouteMonitor: AudioInputRouteMonitor by lazy { AudioInputRouteMonitor(appContext) }

    val audioCaptureEngine: AudioCaptureEngine by lazy {
        AudioCaptureEngine(appContext, sessionFileLayout, recordingCheckpointStore, recordingSessionStore)
    }

    val recordingController: RecordingController by lazy {
        RecordingController(appContext, audioCaptureEngine, audioInputRouteMonitor)
    }

    val crashRecoveryManager: CrashRecoveryManager by lazy {
        CrashRecoveryManager(sessionsRootDir, sessionFileLayout, recordingCheckpointStore, recordingSessionStore)
    }

    val recordingReliabilityChecker: RecordingReliabilityChecker by lazy { RecordingReliabilityChecker(appContext) }
    // ---------------------------------------------------------- Playback (M3.2)

    /**
     * Single process-wide ExoPlayer. Owned here, shared by the in-process playback engine and
     * [com.audframe.app.playback.AudFramePlaybackService]; released once in [releasePlayback].
     */
    val playbackPlayer: ExoPlayer by lazy { PlaybackPlayerFactory.create(appContext) }

    val playbackEngine: ExoPlayerPlaybackEngine by lazy { ExoPlayerPlaybackEngine(playbackPlayer, appContext) }

    val sessionPlaybackController: SessionPlaybackController by lazy {
        SessionPlaybackController(
            database = database,
            sessionFileLayout = sessionFileLayout,
            engine = playbackEngine,
        ).also { startRecordingPlaybackMutualExclusion(it) }
    }

    /** Recording and playback are mutually exclusive: STARTING / RECORDING auto-pauses playback. */
    private fun startRecordingPlaybackMutualExclusion(controller: SessionPlaybackController) {
        playbackScope.launch {
            recordingController.liveState.collect { live ->
                if (PlaybackRecordingGuard.shouldPausePlayback(live.status)) {
                    controller.pause()
                }
            }
        }
    }

    /** Main-immediate: every controller call must reach ExoPlayer on its own main thread. */
    private val playbackScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Call from Application teardown; releases MediaSession-owned resources and native ASR resources. */
    fun releasePlayback() {
        closeLocalSherpaAsrClient()
        sessionPlaybackController.release()
        playbackEngine.release()
        playbackPlayer.release()
    }

    val askAudioUseCase: AskAudioUseCase by lazy {
        AskAudioUseCase(
            database = database,
            llmRuntimeProvider = { resolveLlmRuntime() },
            transactionRunner = com.audframe.app.pipeline.RoomTransactionRunner(database),
        )
    }

    val globalSearchRepository: GlobalSearchRepository by lazy {
        GlobalSearchRepository(database, searchIndexSynchronizer)
    }

    /** LLM runtime is short-lived in LIVE mode; the key exists only inside this resolution call. */
    suspend fun resolveLlmRuntime(): LlmRuntime {
        if (aiMode == AiMode.OFFLINE_FIXTURE) return LlmRuntime(fixtureClients, "fixture-llm", "offline-fixture")
        val state = byokSettingsRepository.observeByokState().first()
        val config = state.endpoint(EndpointRole.LLM).settings.toConfig()
        val key = when (val result = secureApiKeyStore.getApiKey(EndpointRole.LLM.slot())) {
            is ApiKeyReadResult.Found -> result.key
            else -> throw IllegalStateException("LLM API key is not configured")
        }
        if (key.isBlank()) throw IllegalStateException("LLM API key is not configured")
        return LlmRuntime(
            client = OpenAiLlmClient(config, key, retryPolicy = RetryPolicy()),
            modelName = config.model, providerName = config.displayName,
            inputUsdPerMillion = config.pricing.inputUsdPerMillionTokens,
            outputUsdPerMillion = config.pricing.outputUsdPerMillionTokens,
        )
    }

    // ------------------------------------------------------------- billing (M4.1)

    /** Stage 0 pre-flight estimator; read-only over Room + settings, never touches the network. */
    val preFlightEstimateUseCase: PreFlightEstimateUseCase by lazy {
        PreFlightEstimateUseCase(
            database = database,
            modeProvider = { aiMode },
            settingsProvider = { aiSettingsStore.observeSettings() },
        )
    }

    val billingDataSource: BillingDataSource by lazy { DefaultBillingDataSource(database, aiSettingsStore) }

    /**
     * Single process-wide Stage 0 gate. Owned here (not by the Activity) so ViewModels and the UI
     * observe the same parked request across configuration changes; rotation or a theme switch can
     * never detach the sheet from the action it must run.
     */
    val preFlightGate: AppPreFlightGate by lazy { AppPreFlightGate() }
    // ------------------------------------------------------------- AI pipeline (M2.4)

    /** Long-running AI work is driven by WorkManager; one unique work per session. */
    val workManager: WorkManager by lazy { WorkManager.getInstance(appContext) }

    /**
     * Resolves the single-photo vision runtime for the current [AiMode]. OFFLINE_FIXTURE stays at
     * zero cost; LIVE_BYOK decrypts the vision key for this call only and never logs or stores it.
     */
    suspend fun resolveSinglePhotoVisionRuntime(): com.audframe.app.feature.detail.VisionRuntime {
        if (aiMode == AiMode.OFFLINE_FIXTURE) {
            return com.audframe.app.feature.detail.VisionRuntime(
                clients = com.audframe.app.pipeline.PipelineClients(fixtureClients, fixtureClients, fixtureClients),
                pricing = com.audframe.app.pipeline.PipelinePricing(),
                modelNames = com.audframe.app.pipeline.PipelineModelNames(),
            )
        }
        val state = byokSettingsRepository.observeByokState().first()
        val visionKey = when (val result = secureApiKeyStore.getApiKey(EndpointRole.VISION.slot())) {
            is ApiKeyReadResult.Found -> result.key
            else -> ""
        }
        val visionConfig = state.endpoint(EndpointRole.VISION).settings.toConfig()
        return com.audframe.app.feature.detail.VisionRuntime(
            clients = com.audframe.app.pipeline.PipelineClients(
                OpenAiVisionClient(visionConfig, visionKey, retryPolicy = RetryPolicy()),
                fixtureClients,
                fixtureClients,
            ),
            pricing = com.audframe.app.pipeline.PipelinePricing(
                visionInputUsdPerMillion = visionConfig.pricing.inputUsdPerMillionTokens,
                visionOutputUsdPerMillion = visionConfig.pricing.outputUsdPerMillionTokens,
            ),
            modelNames = com.audframe.app.pipeline.PipelineModelNames(
                vision = visionConfig.model,
                visionProvider = visionConfig.displayName,
            ),
        )
    }
    val sessionPipelineManager: SessionPipelineManager by lazy { SessionPipelineManager(workManager) }

    val sessionDetailRepository: SessionDetailRepository by lazy {
        SessionDetailRepository(
            database = database,
            searchIndexSynchronizer = searchIndexSynchronizer,
            recordingAnchorRepository = recordingAnchorRepository,
            photoSink = PhotoFileStoreSink(photoFileStore),
            originalPathResolver = defaultPhotoPathResolver(photoFileStore),
            imagePreparer = visionImagePreparer,
            visionRuntimeProvider = { resolveSinglePhotoVisionRuntime() },
            modeProvider = { aiMode },
            summaryEnqueuer = SessionDetailRepository.SummaryRegenerationEnqueuer { sessionId, presetId, requiresNetwork ->
                sessionPipelineManager.enqueueSummaryRegeneration(sessionId, presetId, requiresNetwork)
            },
            fullPipelineEnqueuer = SessionDetailRepository.FullPipelineEnqueuer { sessionId, requiresNetwork ->
                sessionPipelineManager.enqueueFullPipeline(sessionId, requiresNetwork)
            },
        )
    }

    val exportCacheDirectory: File get() = File(appContext.cacheDir, "exports")

    val sessionExportUseCase: SessionExportUseCase by lazy {
        SessionExportUseCase(
            database = database,
            photoFileStore = photoFileStore,
            settingsStore = aiSettingsStore,
            knownSecrets = {
                EndpointRole.entries.mapNotNull { role ->
                    (secureApiKeyStore.getApiKey(role.slot()) as? ApiKeyReadResult.Found)?.key
                }
            },
        )
    }

    val audioArchiveUseCase: AudioArchiveUseCase by lazy {
        AudioArchiveUseCase(
            database = database,
            sessionFileLayout = sessionFileLayout,
            onBeforeDeleteAudio = { sessionId ->
                if (sessionPlaybackController.state.value.sessionId == sessionId) {
                    sessionPlaybackController.closePlayer()
                }
            },
        )
    }

    val deleteSessionUseCase: DeleteSessionUseCase by lazy {
        DeleteSessionUseCase(
            database = database,
            searchIndexSynchronizer = searchIndexSynchronizer,
            sessionFileLayout = sessionFileLayout,
            isWorkActive = { sessionId ->
                val info = try {
                    sessionPipelineManager.observeWorkStateOrNull(sessionId).firstOrNull()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                info != null && !info.state.isFinished
            },
            onBeforeDelete = { sessionId ->
                if (sessionPlaybackController.state.value.sessionId == sessionId) {
                    sessionPlaybackController.closePlayer()
                }
                sessionPipelineManager.cancel(sessionId)
            },
        )
    }

    // ------------------------------------------------------------- external import (M4.4)

    val importContentSource: ImportContentSource by lazy {
        AndroidSafContentSource(appContext)
    }

    val externalAudioImporter: ExternalAudioImporter by lazy {
        ExternalAudioImporter(
            context = appContext,
            sessionFileLayout = sessionFileLayout,
            contentSource = importContentSource,
        )
    }

    val importSessionUseCase: ImportSessionUseCase by lazy {
        ImportSessionUseCase(
            database = database,
            searchIndexSynchronizer = searchIndexSynchronizer,
            sessionFileLayout = sessionFileLayout,
            audioImporter = externalAudioImporter,
            contentSource = importContentSource,
            photoSink = PhotoFileStoreSink(photoFileStore),
            transactionRunner = com.audframe.app.pipeline.RoomTransactionRunner(database),
        )
    }

    /** Upload-side JPEG compressor; originals on disk are never modified. */
    val visionImagePreparer: BitmapVisionImagePreparer by lazy { BitmapVisionImagePreparer(appContext.cacheDir) }

    /** Fixture-backed runner used by the debug UI in Offline mode (live BYOK goes through the Worker). */
    val sessionPipelineRunner: SessionPipelineRunner by lazy {
        SessionPipelineRunner(
            database = database,
            searchIndexSynchronizer = searchIndexSynchronizer,
            clients = com.audframe.app.pipeline.PipelineClients(fixtureClients, fixtureClients, fixtureClients),
            imagePreparer = visionImagePreparer,
            transactionRunner = com.audframe.app.pipeline.RoomTransactionRunner(database),
            sessionFileLayout = sessionFileLayout,
        )
    }

    /** Snapshot used by the debug library card; the Worker refreshes it via WorkInfo progress. */
    suspend fun pipelineRequiresNetwork(): Boolean = aiMode == AiMode.LIVE_BYOK

    @Volatile
    var aiMode: AiMode = AiMode.OFFLINE_FIXTURE

    private val fixtureClients: FixtureAiClients by lazy { FixtureAiClients() }

    val asrClient: AsrClient
        get() = fixtureClients

    val visionClient: VisionClient
        get() = fixtureClients

    val llmClient: LlmClient
        get() = fixtureClients

    private companion object {
        const val AI_SETTINGS_FILE_NAME = "ai_settings.preferences_pb"
        const val API_KEYS_FILE_NAME = "secure_api_keys.preferences_pb"
    }
}
