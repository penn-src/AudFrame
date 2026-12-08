package com.audframe.app.pipeline

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.audframe.app.AudFrameApplication
import com.audframe.app.MainActivity
import com.audframe.app.R
import com.audframe.app.feature.settings.slot
import com.audframe.app.feature.settings.toConfig
import com.audframe.core.ai.config.EndpointRole
import com.audframe.core.ai.config.AiMode
import com.audframe.core.domain.model.PipelineStage
import com.audframe.core.ai.http.RetryPolicy
import com.audframe.core.ai.openai.OpenAiAsrClient
import com.audframe.core.ai.openai.OpenAiLlmClient
import com.audframe.core.ai.openai.OpenAiVisionClient
import com.audframe.core.ai.fake.FixtureAiClients
import com.audframe.core.data.crypto.ApiKeyReadResult
import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.settings.StoredAiSettings
import com.audframe.core.domain.model.SessionStatus
import com.audframe.core.domain.pipeline.PipelineProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * WorkManager shell around [SessionPipelineRunner]. Resolves Fixture vs live BYOK clients from the
 * current settings at run time (API keys are decrypted into memory for the duration of the run and
 * never persisted or logged), shows a low-interruption `dataSync` foreground notification and
 * publishes stage progress through `setProgress`.
 */
class ProcessSessionWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val sessionId = inputData.getString(SessionPipelineWork.KEY_SESSION_ID)
            ?: return Result.failure(workDataOf(SessionPipelineWork.KEY_ERROR to "missing session id"))
        val summaryOnly = inputData.getBoolean(SessionPipelineWork.KEY_SUMMARY_ONLY, false)
        val presetOverride = inputData.getString(SessionPipelineWork.KEY_PRESET_OVERRIDE)
        val container = (applicationContext as AudFrameApplication).container

        return try {
            // Android 14+ may refuse a foreground start in rare background states; the work still runs.
            try { setForeground(foregroundInfo(0, 0, null)) } catch (e: CancellationException) { throw e } catch (_: Exception) { }
            val clients = resolveClients()
            val runner = SessionPipelineRunner(
                database = container.database,
                searchIndexSynchronizer = container.searchIndexSynchronizer,
                clients = clients.clients,
                imagePreparer = container.visionImagePreparer,
                pricing = clients.pricing,
                modelNames = clients.modelNames,
                llmMaxContextTokens = clients.llmMaxContextTokens,
                transactionRunner = RoomTransactionRunner(container.database),
                sessionFileLayout = container.sessionFileLayout,
            )
            // `setProgress`/`setForeground` are suspend; bridge the runner's synchronous callback
            // through a channel consumed inside this worker's coroutine scope.
            val outcome = coroutineScope {
                val progressChannel = Channel<PipelineProgress>(Channel.UNLIMITED)
                val progressJob = launch {
                    for (progress in progressChannel) publish(progress)
                }
                runner.onProgress = { progress -> progressChannel.trySend(progress) }
                try {
                    if (summaryOnly) {
                        runner.runSummaryOnly(sessionId, presetIdOverride = presetOverride)
                    } else {
                        runner.runFullPipeline(sessionId)
                    }
                } finally {
                    runner.onProgress = null
                    progressChannel.close()
                    progressJob.join()
                }
            }
            when (outcome) {
                PipelineOutcome.Completed -> Result.success(workDataOf(SessionPipelineWork.KEY_OUTCOME to "completed"))
                is PipelineOutcome.Retryable -> when (
                    val decision = resolveAndApplyWorkerRetryable(
                        runAttemptCount = runAttemptCount,
                        reason = outcome.reason,
                        sessionId = sessionId,
                        database = container.database,
                    )
                ) {
                    WorkerRetryDecision.Retry -> Result.retry()
                    is WorkerRetryDecision.Fail -> Result.failure(
                        workDataOf(
                            SessionPipelineWork.KEY_OUTCOME to "failed",
                            SessionPipelineWork.KEY_ERROR to decision.reason,
                        ),
                    )
                }
                is PipelineOutcome.Failed -> Result.failure(
                    workDataOf(
                        SessionPipelineWork.KEY_OUTCOME to "failed",
                        SessionPipelineWork.KEY_ERROR to outcome.reason,
                    ),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(workDataOf(SessionPipelineWork.KEY_ERROR to com.audframe.core.ai.http.AiClientException.sanitize(e.message ?: "pipeline failed")))
        }
    }

    /** Fixture (zero cost) or live OpenAI-compatible clients built from the current BYOK settings. */
    private suspend fun resolveClients(): ResolvedClients {
        val container = (applicationContext as AudFrameApplication).container
        val settings = container.byokSettingsRepository.currentMode()
        if (settings == AiMode.OFFLINE_FIXTURE) {
            val fixtures = FixtureAiClients()
            return ResolvedClients(
                PipelineClients(fixtures, fixtures, fixtures),
                PipelinePricing(),
                PipelineModelNames(),
                llmMaxContextTokens = 128_000,
            )
        }
        val state = container.byokSettingsRepository.observeByokState().first()
        val useLocalSherpaAsr = state.asrEngine == StoredAiSettings.ASR_ENGINE_LOCAL_SHERPA
        val visionKey = readKey(container, EndpointRole.VISION)
        val llmKey = readKey(container, EndpointRole.LLM)
        val retry = RetryPolicy()
        val visionConfig = state.endpoint(EndpointRole.VISION).settings.toConfig()
        val llmConfig = state.endpoint(EndpointRole.LLM).settings.toConfig()

        val asrClient = if (useLocalSherpaAsr) {
            container.localSherpaAsrClient
        } else {
            val asrKey = readKey(container, EndpointRole.ASR)
            val asrConfig = state.endpoint(EndpointRole.ASR).settings.toConfig()
            OpenAiAsrClient(asrConfig, asrKey, retryPolicy = retry)
        }
        val asrConfig = state.endpoint(EndpointRole.ASR).settings.toConfig()
        val asrAudioUsdPerMinute = if (useLocalSherpaAsr) 0.0 else asrConfig.pricing.audioUsdPerMinute
        val asrModelName = if (useLocalSherpaAsr) LOCAL_SHERPA_ASR_MODEL else asrConfig.model
        val asrProviderName = if (useLocalSherpaAsr) LOCAL_SHERPA_ASR_PROVIDER else asrConfig.displayName

        return ResolvedClients(
            PipelineClients(
                vision = OpenAiVisionClient(visionConfig, visionKey, retryPolicy = retry),
                asr = asrClient,
                llm = OpenAiLlmClient(llmConfig, llmKey, retryPolicy = retry),
            ),
            pricing = PipelinePricing(
                visionInputUsdPerMillion = visionConfig.pricing.inputUsdPerMillionTokens,
                visionOutputUsdPerMillion = visionConfig.pricing.outputUsdPerMillionTokens,
                llmInputUsdPerMillion = llmConfig.pricing.inputUsdPerMillionTokens,
                llmOutputUsdPerMillion = llmConfig.pricing.outputUsdPerMillionTokens,
                asrAudioUsdPerMinute = asrAudioUsdPerMinute,
            ),
            modelNames = PipelineModelNames(
                vision = visionConfig.model, asr = asrModelName, llm = llmConfig.model,
                visionProvider = visionConfig.displayName, asrProvider = asrProviderName, llmProvider = llmConfig.displayName,
            ),
            llmMaxContextTokens = llmConfig.maxContextTokens,
        )
    }

    /** Decrypts one key for the duration of this run only; never stored in a field or logged. */
    private suspend fun readKey(container: com.audframe.app.di.AppContainer, role: EndpointRole): String =
        when (val result = container.secureApiKeyStore.getApiKey(role.slot())) {
            is ApiKeyReadResult.Found -> result.key
            else -> ""
        }

    @Volatile private var lastNotifiedStage: PipelineStage? = null

    private data class ResolvedClients(
        val clients: PipelineClients,
        val pricing: PipelinePricing,
        val modelNames: PipelineModelNames,
        val llmMaxContextTokens: Int,
    )

    // ------------------------------------------------------------------ progress + foreground

    private suspend fun publish(progress: PipelineProgress) {
        runCatching {
            setProgress(
                workDataOf(
                    SessionPipelineWork.KEY_PROGRESS_STAGE to progress.stage.name,
                    SessionPipelineWork.KEY_PROGRESS_COMPLETED to progress.completedUnits,
                    SessionPipelineWork.KEY_PROGRESS_TOTAL to progress.totalUnits,
                    SessionPipelineWork.KEY_PROGRESS_MESSAGE to progress.messageKey,
                ),
            )
            // Refresh the foreground notification only when the stage changes (avoids notification spam).
            if (progress.completedUnits == progress.totalUnits || lastNotifiedStage != progress.stage) {
                lastNotifiedStage = progress.stage
                setForeground(foregroundInfo(progress.completedUnits, progress.totalUnits, progress.stage))
            }
        }.onFailure { if (it is CancellationException) throw it }
    }

    private fun foregroundInfo(completed: Int, total: Int, stage: PipelineStage?): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, applicationContext.getString(R.string.pipeline_notification_channel), NotificationManager.IMPORTANCE_LOW).apply {
                description = applicationContext.getString(R.string.pipeline_notification_description)
                setShowBadge(false)
            },
        )
        val contentIntent = PendingIntent.getActivity(
            applicationContext, 0,
            android.content.Intent(applicationContext, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val title = applicationContext.getString(R.string.pipeline_notification_title)
        val text = if (total > 0) {
            applicationContext.getString(R.string.pipeline_notification_progress, completed, total) +
                (stage?.let { " · " + applicationContext.getString(stageLabel(it)) } ?: "")
        } else {
            applicationContext.getString(R.string.pipeline_notification_preparing)
        }
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setProgress(if (total > 0) total else 0, completed, total <= 0)
            .setContentIntent(contentIntent)
            .build()
        return if (Build.VERSION.SDK_INT >= 30) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun stageLabel(stage: PipelineStage): Int = when (stage) {
        PipelineStage.VISION -> R.string.pipeline_stage_vision
        PipelineStage.ASR -> R.string.pipeline_stage_asr
        PipelineStage.SUMMARY_MAP -> R.string.pipeline_stage_summary_map
        else -> R.string.pipeline_stage_summary
    }

    private companion object {
        const val CHANNEL_ID = "pipeline_data_sync"
        const val NOTIFICATION_ID = 4201
        const val LOCAL_SHERPA_ASR_MODEL = "sense-voice-int8"
        const val LOCAL_SHERPA_ASR_PROVIDER = "Sherpa-ONNX (本地离线)"
    }
}

private const val MAX_RETRYABLE_WORK_ATTEMPTS = 1
private const val DEFAULT_RETRY_EXHAUSTED_REASON = "Network or upstream service timed out after retries"

internal sealed interface WorkerRetryDecision {
    data object Retry : WorkerRetryDecision
    data class Fail(val reason: String) : WorkerRetryDecision
}

internal fun resolveWorkerRetryOrFail(
    runAttemptCount: Int,
    reason: String,
): WorkerRetryDecision {
    if (runAttemptCount < MAX_RETRYABLE_WORK_ATTEMPTS) {
        return WorkerRetryDecision.Retry
    }
    return WorkerRetryDecision.Fail(
        reason.trim().ifEmpty { DEFAULT_RETRY_EXHAUSTED_REASON },
    )
}

internal suspend fun resolveAndApplyWorkerRetryable(
    runAttemptCount: Int,
    reason: String,
    sessionId: String,
    database: AudFrameDatabase,
): WorkerRetryDecision {
    val decision = resolveWorkerRetryOrFail(runAttemptCount, reason)
    if (decision is WorkerRetryDecision.Fail) {
        database.sessionDao().updateStatus(sessionId, SessionStatus.FAILED.name)
    }
    return decision
}
