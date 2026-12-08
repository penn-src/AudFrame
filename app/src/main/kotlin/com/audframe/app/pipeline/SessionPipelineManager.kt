package com.audframe.app.pipeline

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import java.util.concurrent.TimeUnit

/** Progress/identity keys shared by the Worker, the manager and the UI. */
object SessionPipelineWork {
    const val UNIQUE_PREFIX = "audframe_process_session:"
    const val KEY_SESSION_ID = "session_id"
    const val KEY_SUMMARY_ONLY = "summary_only"
    const val KEY_PRESET_OVERRIDE = "preset_override"
    const val KEY_PROGRESS_STAGE = "progress_stage"
    const val KEY_PROGRESS_COMPLETED = "progress_completed"
    const val KEY_PROGRESS_TOTAL = "progress_total"
    const val KEY_PROGRESS_MESSAGE = "progress_message"
    const val KEY_OUTCOME = "outcome"
    const val KEY_ERROR = "error"

    fun uniqueName(sessionId: String): String = UNIQUE_PREFIX + sessionId

    /** Snapshot of `WorkInfo.progress` for the UI. */
    data class Progress(val stage: String?, val completed: Int, val total: Int, val messageKey: String?)

    fun WorkInfo.pipelineProgress(): Progress = Progress(
        stage = progress.getString(KEY_PROGRESS_STAGE),
        completed = progress.getInt(KEY_PROGRESS_COMPLETED, 0),
        total = progress.getInt(KEY_PROGRESS_TOTAL, 0),
        messageKey = progress.getString(KEY_PROGRESS_MESSAGE),
    )

    fun Data.pipelineProgress(): Progress = Progress(
        stage = getString(KEY_PROGRESS_STAGE),
        completed = getInt(KEY_PROGRESS_COMPLETED, 0),
        total = getInt(KEY_PROGRESS_TOTAL, 0),
        messageKey = getString(KEY_PROGRESS_MESSAGE),
    )
}

/**
 * WorkManager façade: one unique work per session (REPLACE ensures a manual re-run cancels any
 * stale/backed-off retry work and starts immediately). Offline Fixture mode needs no network;
 * live BYOK requests it.
 */
class SessionPipelineManager(private val workManager: WorkManager) {

    fun enqueueFullPipeline(sessionId: String, requiresNetwork: Boolean): androidx.work.Operation {
        val request = OneTimeWorkRequestBuilder<ProcessSessionWorker>()
            .setInputData(
                workDataOf(
                    SessionPipelineWork.KEY_SESSION_ID to sessionId,
                    SessionPipelineWork.KEY_SUMMARY_ONLY to false,
                ),
            )
            .setConstraints(constraints(requiresNetwork))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(SessionPipelineWork.uniqueName(sessionId))
            .build()
        return workManager.enqueueUniqueWork(SessionPipelineWork.uniqueName(sessionId), ExistingWorkPolicy.REPLACE, request)
    }

    fun enqueueSummaryRegeneration(sessionId: String, presetId: String, requiresNetwork: Boolean): androidx.work.Operation {
        val request = OneTimeWorkRequestBuilder<ProcessSessionWorker>()
            .setInputData(
                workDataOf(
                    SessionPipelineWork.KEY_SESSION_ID to sessionId,
                    SessionPipelineWork.KEY_SUMMARY_ONLY to true,
                    SessionPipelineWork.KEY_PRESET_OVERRIDE to presetId,
                ),
            )
            .setConstraints(constraints(requiresNetwork))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(SessionPipelineWork.uniqueName(sessionId))
            .build()
        return workManager.enqueueUniqueWork(SessionPipelineWork.uniqueName(sessionId), ExistingWorkPolicy.REPLACE, request)
    }

    fun cancel(sessionId: String) {
        workManager.cancelUniqueWork(SessionPipelineWork.uniqueName(sessionId))
    }

    /** Emits the latest WorkInfo for this session, or `null` when no WorkManager record exists. */
    fun observeWorkStateOrNull(sessionId: String): Flow<WorkInfo?> =
        workManager.getWorkInfosForUniqueWorkFlow(SessionPipelineWork.uniqueName(sessionId))
            .map { infos -> infos.firstOrNull { !it.state.isFinished } ?: infos.firstOrNull() }

    /** Emits the latest WorkInfo of this session's unique work, skipping while none exists. */
    fun observeWorkState(sessionId: String): Flow<WorkInfo> =
        observeWorkStateOrNull(sessionId).filterNotNull()

    private fun constraints(requiresNetwork: Boolean) = Constraints.Builder()
        .setRequiredNetworkType(if (requiresNetwork) NetworkType.CONNECTED else NetworkType.NOT_REQUIRED)
        .build()
}
