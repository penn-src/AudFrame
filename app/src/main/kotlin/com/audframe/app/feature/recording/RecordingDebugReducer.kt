package com.audframe.app.feature.recording

import com.audframe.app.recording.RecordingLiveState
import com.audframe.app.recording.RecordingStatus
import com.audframe.core.domain.model.ChannelMode
import com.audframe.core.domain.model.SessionTitlePolicy
import java.io.File
import java.util.Calendar
import java.util.TimeZone

/**
 * Pure-JVM state machine for the debug recording screen. Kept free of Android and coroutine
 * dependencies so the reduction logic is deterministically unit-testable.
 */
object RecordingDebugReducer {
    /** Fixed number of waveform bars retained for the live canvas. */
    const val WAVEFORM_HISTORY_SIZE: Int = 64

    fun initial(): RecordingDebugUiState = RecordingDebugUiState(
        selectedSceneId = SceneOption.DEFAULT.presetId,
        selectedChannelMode = SceneOption.DEFAULT.recommendedChannelMode,
    )

    /** Scene switching is only accepted while no session is active; recommended channel mode follows. */
    fun selectScene(state: RecordingDebugUiState, sceneId: String): RecordingDebugUiState {
        if (state.isSessionActive) return state
        val scene = state.scenes.firstOrNull { it.id == sceneId } ?: return state
        return state.copy(selectedSceneId = scene.id, selectedChannelMode = scene.recommendedChannelMode)
    }

    fun selectChannelMode(state: RecordingDebugUiState, mode: ChannelMode): RecordingDebugUiState {
        if (state.isSessionActive) return state
        return state.copy(selectedChannelMode = mode)
    }

    /**
     * Folds a new [RecordingLiveState] into the UI state. While RECORDING every amplitude update
     * appends one bar (clamped, trimmed to [WAVEFORM_HISTORY_SIZE]); on a new STARTING session or
     * once STOPPED / ERROR the waveform history is cleared.
     */
    fun reduceLive(state: RecordingDebugUiState, live: RecordingLiveState): RecordingDebugUiState {
        val previous = state.live
        val newSessionStarted = live.status == RecordingStatus.STARTING &&
            (live.sessionId != previous.sessionId || !previous.status.isActive)
        if (newSessionStarted) return state.copy(live = live, waveform = emptyList())
        if (live.status == RecordingStatus.STOPPED || live.status == RecordingStatus.ERROR) {
            return if (state.waveform.isEmpty()) state.copy(live = live) else state.copy(live = live, waveform = emptyList())
        }
        if (live.status != RecordingStatus.RECORDING) return state.copy(live = live)
        if (!live.hasNewAmplitudeSample(previous)) return state.copy(live = live)
        val next = ArrayList<WaveformSample>(state.waveform.size + 1).apply {
            addAll(state.waveform)
            add(WaveformSample(live.leftAmplitude, live.rightAmplitude))
        }
        val start = (next.size - WAVEFORM_HISTORY_SIZE).coerceAtLeast(0)
        return state.copy(live = live, waveform = next.subList(start, next.size).toList())
    }

    fun setRecoveryBanner(state: RecordingDebugUiState, visible: Boolean): RecordingDebugUiState =
        state.copy(recoveryBannerVisible = visible)

    fun setRecoveryReport(state: RecordingDebugUiState, report: com.audframe.app.recording.CrashRecoveryReport?): RecordingDebugUiState =
        state.copy(recoveryReport = report)

    fun setReliability(state: RecordingDebugUiState, report: com.audframe.app.recording.RecordingReliabilityReport?): RecordingDebugUiState =
        state.copy(reliability = report)

    fun setScenes(state: RecordingDebugUiState, scenes: List<com.audframe.core.domain.model.ScenePreset>): RecordingDebugUiState {
        if (scenes.isEmpty()) return state
        val selected = scenes.firstOrNull { it.id == state.selectedSceneId }
        if (selected != null) return state.copy(scenes = scenes)
        return state.copy(
            scenes = scenes,
            selectedSceneId = scenes.first().id,
            selectedChannelMode = if (state.isSessionActive) state.selectedChannelMode else scenes.first().recommendedChannelMode,
        )
    }

    fun setRecordedSessions(state: RecordingDebugUiState, summaries: List<RecordedSessionSummary>): RecordingDebugUiState =
        state.copy(recordedSessions = summaries)

    private fun RecordingLiveState.hasNewAmplitudeSample(previous: RecordingLiveState): Boolean =
        leftAmplitude != previous.leftAmplitude || rightAmplitude != previous.rightAmplitude ||
            elapsedMs != previous.elapsedMs

    /** Compact date-time recording title in Asia/Shanghai timezone, e.g. `12-07 14:23 录音`. */
    @Suppress("UNUSED_PARAMETER")
    fun defaultTitle(sceneLabel: String, epochMs: Long): String {
        val calendar = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai")).apply {
            timeInMillis = epochMs
        }
        return SessionTitlePolicy.formatDefaultRecordingTitle(
            month = calendar.get(Calendar.MONTH) + 1,
            day = calendar.get(Calendar.DAY_OF_MONTH),
            hour = calendar.get(Calendar.HOUR_OF_DAY),
            minute = calendar.get(Calendar.MINUTE),
        )
    }
}

/**
 * Read-only scanner for `sessions/{id}/finalized M4A chunk files`. Only finalized `.m4a` chunk files are
 * reported; in-flight `.aac` payloads and `.tmp` muxer temporaries are intentionally filtered so
 * the verification card shows what has actually been safely sealed to disk.
 */
object RecordedChunkScanner {
    private val M4A_PATTERN = Regex("chunk_\\d{4}\\.m4a")

    fun scanChunksDir(chunksDir: File): Pair<List<String>, Long> {
        val files = chunksDir.listFiles() ?: return emptyList<String>() to 0L
        return files.asSequence()
            .filter { it.isFile && M4A_PATTERN.matches(it.name) }
            .sortedBy { it.name }
            .map { it.name to it.length() }
            .toList()
            .let { pairs -> pairs.map { it.first } to pairs.sumOf { it.second } }
    }

    fun summarize(sessions: List<com.audframe.core.domain.model.RecordingSession>, chunksDirOf: (String) -> File): List<RecordedSessionSummary> =
        sessions.map { session ->
            val (names, bytes) = scanChunksDir(chunksDirOf(session.id))
            RecordedSessionSummary(session, names, bytes)
        }
}
