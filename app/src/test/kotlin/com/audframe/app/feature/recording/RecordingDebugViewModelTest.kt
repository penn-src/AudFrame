package com.audframe.app.feature.recording

import com.audframe.app.R
import com.audframe.app.feature.storage.ArchiveAudioOutcome
import com.audframe.app.feature.storage.DeleteAllSessionsOutcome
import com.audframe.app.feature.storage.DeleteSessionOutcome
import com.audframe.app.feature.storage.SessionAudioInspection
import com.audframe.app.recording.CrashRecoveryReport
import com.audframe.app.recording.RecordingCaptureConfig
import com.audframe.app.recording.RecordingLiveState
import com.audframe.app.recording.RecordingReliabilityReport
import com.audframe.app.recording.RecordingStatus
import com.audframe.core.data.db.BuiltInScenePresets
import com.audframe.core.domain.model.ChannelMode
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.ScenePreset
import com.audframe.core.domain.model.SessionStatus
import com.audframe.core.domain.storage.ArchiveEligibility
import com.audframe.core.domain.storage.SessionDeleteBlockReason
import com.audframe.core.domain.storage.SessionDeleteEligibility
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RecordingDebugViewModelTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun sceneSelectionUsesRecommendedChannelsAndLocksWhileActive() {
        val initial = RecordingDebugReducer.initial()
        val lecture = RecordingDebugReducer.selectScene(initial, "lecture")
        val meeting = RecordingDebugReducer.selectScene(lecture, "meeting")
        val interview = RecordingDebugReducer.selectScene(meeting, "interview")
        val tutoring = RecordingDebugReducer.selectScene(interview, "tutoring")

        assertEquals(ChannelMode.MONO, lecture.selectedChannelMode)
        assertEquals(ChannelMode.MONO, meeting.selectedChannelMode)
        assertEquals(ChannelMode.STEREO_ENERGY_DIARIZATION, interview.selectedChannelMode)
        assertEquals(ChannelMode.STEREO_ENERGY_DIARIZATION, tutoring.selectedChannelMode)

        val active = RecordingDebugReducer.reduceLive(
            tutoring,
            RecordingLiveState(status = RecordingStatus.RECORDING, sessionId = "active"),
        )
        assertSame(active, RecordingDebugReducer.selectScene(active, "lecture"))
        assertSame(active, RecordingDebugReducer.selectChannelMode(active, ChannelMode.MONO))
        assertEquals("tutoring", active.selectedSceneId)
        assertEquals(ChannelMode.STEREO_ENERGY_DIARIZATION, active.selectedChannelMode)
    }


    @Test
    fun customSceneSelectionAndRoomRefreshKeepTheActiveSessionStable() {
        val custom = com.audframe.core.domain.model.ScenePreset(
            id = "custom_deadbeef",
            name = "Field notes",
            description = "Custom observations",
            recommendedChannelMode = ChannelMode.MONO,
            visionSystemPrompt = "Vision",
            summarySystemPrompt = "Summary",
            quickTags = listOf("Evidence", "Follow up"),
            isBuiltIn = false,
        )
        val withCustom = RecordingDebugReducer.setScenes(RecordingDebugReducer.initial(), listOf(custom))
        val selected = RecordingDebugReducer.selectScene(withCustom, custom.id)
        assertEquals(custom, selected.selectedScene)
        assertEquals(ChannelMode.MONO, selected.selectedChannelMode)
        assertEquals("01-01 08:00 录音", RecordingDebugReducer.defaultTitle(selected.selectedScene.name, 0L))

        val active = RecordingDebugReducer.reduceLive(selected, RecordingLiveState(status = RecordingStatus.RECORDING, sessionId = "active", scenePresetId = custom.id))
        val refreshed = RecordingDebugReducer.setScenes(active, com.audframe.core.data.db.BuiltInScenePresets.all + custom)
        assertEquals(ChannelMode.MONO, refreshed.selectedChannelMode)
        assertEquals(custom.id, refreshed.live.scenePresetId)
        assertSame(active, RecordingDebugReducer.selectScene(active, "tutoring"))
    }

    @Test
    fun sceneRefreshPreservesManualChannelUntilSelectedSceneDisappears() {
        val initial = RecordingDebugReducer.initial()
        val manual = RecordingDebugReducer.selectChannelMode(initial, ChannelMode.STEREO_SPLIT_DUAL_ASR)

        val refreshed = RecordingDebugReducer.setScenes(manual, com.audframe.core.data.db.BuiltInScenePresets.all)

        assertEquals("tutoring", refreshed.selectedSceneId)
        assertEquals(ChannelMode.STEREO_SPLIT_DUAL_ASR, refreshed.selectedChannelMode)

        val meetingOnly = listOf(com.audframe.core.data.db.BuiltInScenePresets.all.first { it.id == "meeting" })
        val fallback = RecordingDebugReducer.setScenes(refreshed, meetingOnly)
        assertEquals("meeting", fallback.selectedSceneId)
        assertEquals(ChannelMode.MONO, fallback.selectedChannelMode)

        val active = RecordingDebugReducer.selectChannelMode(initial, ChannelMode.STEREO_SPLIT_DUAL_ASR).let {
            it.copy(live = RecordingLiveState(status = RecordingStatus.RECORDING, sessionId = "active"))
        }
        val activeFallback = RecordingDebugReducer.setScenes(active, meetingOnly)
        assertEquals(ChannelMode.STEREO_SPLIT_DUAL_ASR, activeFallback.selectedChannelMode)
    }

    @Test
    fun waveformKeepsLatestSixtyFourSamplesAndClearsOnStopAndRestart() {
        var state = RecordingDebugReducer.reduceLive(
            RecordingDebugReducer.initial(),
            RecordingLiveState(status = RecordingStatus.STARTING, sessionId = "first"),
        )
        repeat(70) { index ->
            state = RecordingDebugReducer.reduceLive(
                state,
                RecordingLiveState(
                    status = RecordingStatus.RECORDING,
                    sessionId = "first",
                    elapsedMs = index.toLong(),
                    leftAmplitude = index / 70f,
                    rightAmplitude = index / 140f,
                ),
            )
        }
        assertEquals(64, state.waveform.size)
        assertEquals(6 / 70f, state.waveform.first().left)
        assertEquals(69 / 70f, state.waveform.last().left)

        state = RecordingDebugReducer.reduceLive(
            state,
            RecordingLiveState(status = RecordingStatus.STOPPED, sessionId = "first"),
        )
        assertTrue(state.waveform.isEmpty())

        state = RecordingDebugReducer.reduceLive(
            state,
            RecordingLiveState(status = RecordingStatus.STARTING, sessionId = "second"),
        )
        assertTrue(state.waveform.isEmpty())
    }

    @Test
    fun chunkScannerFiltersTemporaryFilesSortsNamesAndSumsBytes() {
        val chunks = temporaryFolder.newFolder("sessions", "session-1", "chunks")
        File(chunks, "chunk_0001.m4a").writeBytes(ByteArray(7))
        File(chunks, "chunk_0000.m4a").writeBytes(ByteArray(5))
        File(chunks, "chunk_0002.m4a.tmp").writeBytes(ByteArray(100))
        File(chunks, "chunk_0002.aac").writeBytes(ByteArray(100))
        File(chunks, "other.m4a").writeBytes(ByteArray(100))
        File(chunks, "chunk_0003.m4a").mkdir()

        val (names, bytes) = RecordedChunkScanner.scanChunksDir(chunks)

        assertEquals(listOf("chunk_0000.m4a", "chunk_0001.m4a"), names)
        assertEquals(12L, bytes)
        assertEquals(emptyList<String>() to 0L, RecordedChunkScanner.scanChunksDir(File(chunks, "missing")))
    }

    @Test
    fun defaultTitleUsesChinaLocaleAndMinutePrecision() {
        assertEquals("01-01 08:00 录音", RecordingDebugReducer.defaultTitle("家教 / 辅导", 0L))
        assertEquals("01-01 08:00 录音", RecordingDebugReducer.defaultTitle("Interview", 0L))
    }

    @Test
    fun emptyErrorsAndRecoveryBannerHaveSafeTransitions() {
        val initial = RecordingDebugReducer.initial()
        assertNull(initial.live.errorMessage)
        assertNull(initial.recoveryReport)
        assertFalse(initial.recoveryBannerVisible)

        val visible = RecordingDebugReducer.setRecoveryBanner(initial, true)
        assertTrue(visible.recoveryBannerVisible)
        assertNull(visible.recoveryReport)
        assertFalse(RecordingDebugReducer.setRecoveryBanner(visible, false).recoveryBannerVisible)

        val error = RecordingDebugReducer.reduceLive(
            initial,
            RecordingLiveState(status = RecordingStatus.ERROR, errorMessage = "microphone unavailable"),
        )
        assertEquals("microphone unavailable", error.live.errorMessage)
        assertTrue(error.waveform.isEmpty())
    }

    @Test
    fun resolvePipelineCardStatePreservesNoteCountWhenWorkManagerHasNoHistoryOrFails() = runTest {
        val noWorkHistory = resolvePipelineCardState(
            readNoteCount = { 3 },
            readPipelineState = { null },
        )
        assertEquals(3, noWorkHistory.first)
        assertNull(noWorkHistory.second)

        val workLookupFailed = resolvePipelineCardState(
            readNoteCount = { 2 },
            readPipelineState = { throw NoSuchElementException("no WorkInfo emitted") },
        )
        assertEquals(2, workLookupFailed.first)
        assertNull(workLookupFailed.second)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun viewModelPreservesNoteCountWhenPipelineIsNullAndRefreshesOnSessionUpdates() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val session = RecordingSession(
                id = "session-completed",
                title = "物理复习",
                scenePresetId = "tutoring",
                status = SessionStatus.COMPLETED,
                createdAtEpochMs = 1_000L,
                totalDurationMs = 95_000L,
            )
            val sessionsFlow = MutableStateFlow(listOf(session))
            var persistedNoteCount = 2
            val chunksRoot = temporaryFolder.newFolder("vm-sessions")
            val source = object : RecordingDebugDataSource {
                override val liveState = MutableStateFlow(RecordingLiveState())
                override val recoveryBannerVisible = MutableStateFlow(false)
                override val recoveryReport = MutableStateFlow<CrashRecoveryReport?>(null)
                override val sessions = sessionsFlow
                override val scenes = flowOf<List<ScenePreset>>(emptyList())
                override fun chunksDirOf(sessionId: String): File = File(chunksRoot, sessionId)
                override fun checkReliability(): RecordingReliabilityReport = throw UnsupportedOperationException()
                override fun openBatteryOptimizationSettings(): Boolean = false
                override fun dismissRecoveryBanner() = Unit
                override fun startRecording(activity: androidx.activity.ComponentActivity, config: RecordingCaptureConfig) = false
                override fun pauseRecording() = Unit
                override fun resumeRecording(activity: androidx.activity.ComponentActivity) = Unit
                override fun stopRecording() = Unit
                override fun runPipeline(sessionId: String) = Unit
                override fun regenerateSummaryWithLecture(sessionId: String) = Unit
                override fun cancelPipeline(sessionId: String) = Unit
                override suspend fun pipelineCardState(sessionId: String): Pair<Int, PipelineCardState?> =
                    persistedNoteCount to null
            }

            val vm = RecordingDebugViewModel(source, clock = { 0L }, ioDispatcher = dispatcher)
            val initialSummary = vm.uiState.value.recordedSessions.single()
            assertEquals(2, initialSummary.noteCount)
            assertNull(initialSummary.pipeline)

            persistedNoteCount = 3
            sessionsFlow.value = listOf(session.copy(activeNoteId = "note-3"))
            assertEquals(3, vm.uiState.value.recordedSessions.single().noteCount)

            persistedNoteCount = 4
            vm.onEvent(RecordingDebugUiEvent.RefreshRecordedSessions)
            assertEquals(4, vm.uiState.value.recordedSessions.single().noteCount)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun sessionStatusMapsEveryEnumValueToDistinctLocalizedResource() {
        val mapped = SessionStatus.entries.associateWith(::sessionStatusLabelRes)
        assertEquals(R.string.session_status_recording, mapped[SessionStatus.RECORDING])
        assertEquals(R.string.session_status_paused, mapped[SessionStatus.PAUSED])
        assertEquals(R.string.session_status_recovering, mapped[SessionStatus.RECOVERING])
        assertEquals(R.string.session_status_recorded, mapped[SessionStatus.RECORDED])
        assertEquals(R.string.session_status_processing, mapped[SessionStatus.PROCESSING])
        assertEquals(R.string.session_status_completed, mapped[SessionStatus.COMPLETED])
        assertEquals(R.string.session_status_failed, mapped[SessionStatus.FAILED])
        assertEquals(SessionStatus.entries.size, mapped.values.toSet().size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun libraryActionSheetFlowsHandleRenameArchiveDeleteAndBlockedGuard() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val completedSession = RecordingSession(
                id = "s-done",
                title = "微积分复习",
                scenePresetId = "tutoring",
                status = SessionStatus.COMPLETED,
                createdAtEpochMs = 2_000L,
                totalDurationMs = 60_000L,
            )
            val recordingSession = RecordingSession(
                id = "s-live",
                title = "正在录制中",
                scenePresetId = "lecture",
                status = SessionStatus.RECORDING,
                createdAtEpochMs = 3_000L,
                totalDurationMs = 15_000L,
            )
            val sessionsFlow = MutableStateFlow(listOf(recordingSession, completedSession))
            val chunksRoot = temporaryFolder.newFolder("vm-actions")
            val source = object : RecordingDebugDataSource {
                override val liveState = MutableStateFlow(RecordingLiveState())
                override val recoveryBannerVisible = MutableStateFlow(false)
                override val recoveryReport = MutableStateFlow<CrashRecoveryReport?>(null)
                override val sessions = sessionsFlow
                override val scenes = flowOf<List<ScenePreset>>(emptyList())
                override fun chunksDirOf(sessionId: String): File = File(chunksRoot, sessionId)
                override fun checkReliability(): RecordingReliabilityReport = throw UnsupportedOperationException()
                override fun openBatteryOptimizationSettings(): Boolean = false
                override fun dismissRecoveryBanner() = Unit
                override fun startRecording(activity: androidx.activity.ComponentActivity, config: RecordingCaptureConfig) = false
                override fun pauseRecording() = Unit
                override fun resumeRecording(activity: androidx.activity.ComponentActivity) = Unit
                override fun stopRecording() = Unit
                override fun runPipeline(sessionId: String) = Unit
                override fun regenerateSummaryWithLecture(sessionId: String) = Unit
                override fun cancelPipeline(sessionId: String) = Unit
                override suspend fun pipelineCardState(sessionId: String): Pair<Int, PipelineCardState?> = 1 to null
                override suspend fun renameSession(sessionId: String, newTitle: String): Result<String> {
                    sessionsFlow.value = sessionsFlow.value.map {
                        if (it.id == sessionId) it.copy(title = newTitle) else it
                    }
                    return Result.success(newTitle)
                }
                override suspend fun inspectArchiveAudio(sessionId: String): Result<SessionAudioInspection> =
                    Result.success(
                        SessionAudioInspection(
                            session = completedSession,
                            eligibility = ArchiveEligibility.Eligible(reclaimableBytes = 2_048L, audioFileCount = 2),
                            reclaimableBytes = 2_048L,
                            audioFileCount = 2,
                        ),
                    )
                override suspend fun archiveSessionAudio(sessionId: String): Result<ArchiveAudioOutcome> =
                    Result.success(ArchiveAudioOutcome(sessionId, deletedFileCount = 2, freedBytes = 2_048L))
                override suspend fun inspectDeleteSession(sessionId: String): Result<SessionDeleteEligibility> =
                    Result.success(SessionDeleteEligibility.Eligible)
                override suspend fun deleteSession(sessionId: String): Result<DeleteSessionOutcome> {
                    val target = sessionsFlow.value.first { it.id == sessionId }
                    sessionsFlow.value = sessionsFlow.value.filterNot { it.id == sessionId }
                    return Result.success(DeleteSessionOutcome(sessionId, target.title))
                }
            }

            val vm = RecordingDebugViewModel(source, clock = { 0L }, ioDispatcher = dispatcher)
            val effects = mutableListOf<RecordingDebugUiEffect>()
            val collector = launch(dispatcher) { vm.effects.collect { effects += it } }

            // 1. Open action sheet and validate blank rename rejected.
            vm.onEvent(RecordingDebugUiEvent.OpenSessionActions("s-done"))
            assertEquals("s-done", vm.uiState.value.actionSheetSessionId)
            vm.onEvent(RecordingDebugUiEvent.OpenRenameDialog("s-done"))
            assertNull(vm.uiState.value.actionSheetSessionId)
            assertEquals("微积分复习", vm.uiState.value.renameDialog?.input)

            vm.onEvent(RecordingDebugUiEvent.UpdateRenameInput("   "))
            vm.onEvent(RecordingDebugUiEvent.ConfirmRenameSession)
            assertTrue(vm.uiState.value.renameDialog?.showBlankError == true)

            vm.onEvent(RecordingDebugUiEvent.UpdateRenameInput("微积分期末冲刺"))
            vm.onEvent(RecordingDebugUiEvent.ConfirmRenameSession)
            assertNull(vm.uiState.value.renameDialog)
            assertEquals(
                "微积分期末冲刺",
                vm.uiState.value.recordedSessions.first { it.session.id == "s-done" }.session.title,
            )
            assertTrue(effects.any { it is RecordingDebugUiEffect.ShowSnackbar && it.messageRes == R.string.session_rename_success })

            // 2. Archive audio precheck + confirmation.
            vm.onEvent(RecordingDebugUiEvent.RequestArchiveSessionAudio("s-done"))
            assertEquals("s-done", vm.uiState.value.archiveConfirm?.sessionId)
            vm.onEvent(RecordingDebugUiEvent.ConfirmArchiveSessionAudio)
            assertNull(vm.uiState.value.archiveConfirm)
            assertTrue(effects.any { it is RecordingDebugUiEffect.ArchiveSucceeded })

            // 3. Delete blocked for active recording session without opening confirm dialog.
            vm.onEvent(RecordingDebugUiEvent.RequestDeleteSession("s-live"))
            assertNull(vm.uiState.value.deleteConfirm)
            assertTrue(
                effects.any {
                    it is RecordingDebugUiEffect.DeleteBlocked && it.reason == SessionDeleteBlockReason.RECORDING_ACTIVE
                },
            )

            // 4. Delete eligible completed session after confirmation.
            vm.onEvent(RecordingDebugUiEvent.RequestDeleteSession("s-done"))
            assertEquals("s-done", vm.uiState.value.deleteConfirm?.sessionId)
            vm.onEvent(RecordingDebugUiEvent.ConfirmDeleteSession)
            assertNull(vm.uiState.value.deleteConfirm)
            assertTrue(vm.uiState.value.recordedSessions.none { it.session.id == "s-done" })
            assertTrue(effects.any { it is RecordingDebugUiEffect.SessionDeleted && it.sessionId == "s-done" })

            collector.cancel()
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun resolvePipelineErrorPrefersOutputDataThenProgressThenChunkAsrErrorOnFailed() = runTest {
        // 1. outputData error wins over progress and DB fallback.
        var chunkReadCount = 0
        val fromOutput = resolvePipelineError(
            workState = "FAILED",
            outputError = "HTTP 400: unsupported model",
            progressError = "stale progress error",
            readChunkAsrError = { chunkReadCount++; "chunk error" },
        )
        assertEquals("HTTP 400: unsupported model", fromOutput)
        assertEquals(0, chunkReadCount)

        // 2. Falls back to progress error when outputData is blank/null.
        val fromProgress = resolvePipelineError(
            workState = "FAILED",
            outputError = "  ",
            progressError = "HTTP 401: invalid key",
            readChunkAsrError = { chunkReadCount++; "chunk error" },
        )
        assertEquals("HTTP 401: invalid key", fromProgress)
        assertEquals(0, chunkReadCount)

        // 3. Falls back to chunk asrError when FAILED and both WorkData fields are empty.
        val fromChunk = resolvePipelineError(
            workState = "FAILED",
            outputError = null,
            progressError = null,
            readChunkAsrError = { chunkReadCount++; "HTTP 404: audio endpoint not found" },
        )
        assertEquals("HTTP 404: audio endpoint not found", fromChunk)
        assertEquals(1, chunkReadCount)

        // 4. Non-FAILED states do not query chunk asrError.
        val whileRunning = resolvePipelineError(
            workState = "RUNNING",
            outputError = null,
            progressError = null,
            readChunkAsrError = { chunkReadCount++; "should not read" },
        )
        assertNull(whileRunning)
        assertEquals(1, chunkReadCount)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun viewModelEmitsShowPipelineErrorOncePerSessionAndErrorWhenTriggeredPipelineFails() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val existingFailed = RecordingSession(
                id = "s-old-failed",
                title = "历史失败会话",
                scenePresetId = "tutoring",
                status = SessionStatus.FAILED,
                createdAtEpochMs = 1_000L,
                totalDurationMs = 30_000L,
            )
            val activeSession = RecordingSession(
                id = "s-run",
                title = "本次转写会话",
                scenePresetId = "tutoring",
                status = SessionStatus.RECORDED,
                createdAtEpochMs = 2_000L,
                totalDurationMs = 45_000L,
            )
            val sessionsFlow = MutableStateFlow(listOf(activeSession, existingFailed))
            val pipelineStates = mutableMapOf<String, PipelineCardState?>(
                "s-old-failed" to PipelineCardState("FAILED", null, 0, 1, "历史失败原因"),
                "s-run" to null,
            )
            val chunksRoot = temporaryFolder.newFolder("vm-pipeline-err")
            val source = object : RecordingDebugDataSource {
                override val liveState = MutableStateFlow(RecordingLiveState())
                override val recoveryBannerVisible = MutableStateFlow(false)
                override val recoveryReport = MutableStateFlow<CrashRecoveryReport?>(null)
                override val sessions = sessionsFlow
                override val scenes = flowOf<List<ScenePreset>>(emptyList())
                override fun chunksDirOf(sessionId: String): File = File(chunksRoot, sessionId)
                override fun checkReliability(): RecordingReliabilityReport = throw UnsupportedOperationException()
                override fun openBatteryOptimizationSettings(): Boolean = false
                override fun dismissRecoveryBanner() = Unit
                override fun startRecording(activity: androidx.activity.ComponentActivity, config: RecordingCaptureConfig) = false
                override fun pauseRecording() = Unit
                override fun resumeRecording(activity: androidx.activity.ComponentActivity) = Unit
                override fun stopRecording() = Unit
                override fun runPipeline(sessionId: String) {
                    pipelineStates[sessionId] = PipelineCardState(
                        state = "FAILED",
                        stageLabelRes = R.string.pipeline_stage_asr,
                        completed = 0,
                        total = 1,
                        error = "HTTP 400: 当前模型不支持语音转文字（ASR）",
                    )
                }
                override fun regenerateSummaryWithLecture(sessionId: String) = Unit
                override fun cancelPipeline(sessionId: String) = Unit
                override suspend fun pipelineCardState(sessionId: String): Pair<Int, PipelineCardState?> =
                    0 to pipelineStates[sessionId]
            }

            val vm = RecordingDebugViewModel(source, clock = { 0L }, ioDispatcher = dispatcher)
            val effects = mutableListOf<RecordingDebugUiEffect>()
            val collector = launch(dispatcher) { vm.effects.collect { effects += it } }

            // Cold start must not pop an error drawer for an already-failed historical session.
            assertTrue(effects.none { it is RecordingDebugUiEffect.ShowPipelineError })

            // User triggers pipeline; WorkInfo reports FAILED with error -> emits ShowPipelineError once (deduped across refreshes & polling).
            vm.onEvent(RecordingDebugUiEvent.RunPipeline("s-run"))
            vm.onEvent(RecordingDebugUiEvent.RefreshRecordedSessions)
            vm.onEvent(RecordingDebugUiEvent.RefreshRecordedSessions)
            testScheduler.advanceUntilIdle()

            val pipelineErrors = effects.filterIsInstance<RecordingDebugUiEffect.ShowPipelineError>()
            assertEquals(1, pipelineErrors.size)
            assertEquals("HTTP 400: 当前模型不支持语音转文字（ASR）", pipelineErrors.single().message)

            collector.cancel()
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `selecting newly created custom scene auto-selects once Room scene list emits it`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val scenesFlow = MutableStateFlow(BuiltInScenePresets.all)
            val chunksRoot = temporaryFolder.newFolder("vm-custom-scene")
            val source = object : RecordingDebugDataSource {
                override val liveState = MutableStateFlow(RecordingLiveState())
                override val recoveryBannerVisible = MutableStateFlow(false)
                override val recoveryReport = MutableStateFlow<CrashRecoveryReport?>(null)
                override val sessions = MutableStateFlow<List<RecordingSession>>(emptyList())
                override val scenes = scenesFlow
                override fun chunksDirOf(sessionId: String): File = File(chunksRoot, sessionId)
                override fun checkReliability(): RecordingReliabilityReport = throw UnsupportedOperationException()
                override fun openBatteryOptimizationSettings(): Boolean = false
                override fun dismissRecoveryBanner() = Unit
                override fun startRecording(activity: androidx.activity.ComponentActivity, config: RecordingCaptureConfig) = false
                override fun pauseRecording() = Unit
                override fun resumeRecording(activity: androidx.activity.ComponentActivity) = Unit
                override fun stopRecording() = Unit
                override fun runPipeline(sessionId: String) = Unit
                override fun regenerateSummaryWithLecture(sessionId: String) = Unit
                override fun cancelPipeline(sessionId: String) = Unit
                override suspend fun pipelineCardState(sessionId: String): Pair<Int, PipelineCardState?> = 0 to null
            }

            val vm = RecordingDebugViewModel(source, clock = { 0L }, ioDispatcher = dispatcher)
            testScheduler.advanceUntilIdle()

            val custom = ScenePreset(
                id = "custom_weekly",
                name = "项目周会",
                description = "周会模板",
                recommendedChannelMode = ChannelMode.MONO,
                visionSystemPrompt = "",
                summarySystemPrompt = "按目标、阻塞与待办总结",
                quickTags = listOf("重点", "待办"),
                isBuiltIn = false,
            )
            // Event arrives slightly before Room Flow emits the new row.
            vm.onEvent(RecordingDebugUiEvent.SelectScene(custom.id))
            scenesFlow.value = BuiltInScenePresets.all + custom
            testScheduler.advanceUntilIdle()

            assertEquals("custom_weekly", vm.uiState.value.selectedSceneId)
            assertEquals("项目周会", vm.uiState.value.selectedScene.name)
            assertEquals(ChannelMode.MONO, vm.uiState.value.selectedChannelMode)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun displayStageHelpersResetStoppedToIdleAndZeroWhilePreservingActiveTiming() {
        assertEquals(RecordingStatus.IDLE, displayStageStatus(RecordingStatus.STOPPED))
        assertEquals(RecordingStatus.IDLE, displayStageStatus(RecordingStatus.IDLE))
        assertEquals(RecordingStatus.RECORDING, displayStageStatus(RecordingStatus.RECORDING))
        assertEquals(RecordingStatus.PAUSED, displayStageStatus(RecordingStatus.PAUSED))
        assertEquals(RecordingStatus.STARTING, displayStageStatus(RecordingStatus.STARTING))
        assertEquals(RecordingStatus.STOPPING, displayStageStatus(RecordingStatus.STOPPING))
        assertEquals(RecordingStatus.ERROR, displayStageStatus(RecordingStatus.ERROR))

        assertEquals(0L, displayStageElapsedMs(RecordingLiveState(status = RecordingStatus.STOPPED, elapsedMs = 12_000L)))
        assertEquals(0L, displayStageElapsedMs(RecordingLiveState(status = RecordingStatus.IDLE, elapsedMs = 9_500L)))
        assertEquals(12_000L, displayStageElapsedMs(RecordingLiveState(status = RecordingStatus.RECORDING, elapsedMs = 12_000L)))
        assertEquals(42_500L, displayStageElapsedMs(RecordingLiveState(status = RecordingStatus.PAUSED, elapsedMs = 42_500L)))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun deleteAllSessionsFlowGuardsActiveSessionsOpensConfirmDialogAndRefreshes() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val done1 = RecordingSession(
                id = "s-done-1",
                title = "物理课",
                scenePresetId = "tutoring",
                status = SessionStatus.COMPLETED,
                createdAtEpochMs = 1_000L,
                totalDurationMs = 30_000L,
            )
            val done2 = RecordingSession(
                id = "s-done-2",
                title = "化学课",
                scenePresetId = "lecture",
                status = SessionStatus.RECORDED,
                createdAtEpochMs = 2_000L,
                totalDurationMs = 40_000L,
            )
            val activeRec = RecordingSession(
                id = "s-active",
                title = "正在录制",
                scenePresetId = "tutoring",
                status = SessionStatus.RECORDING,
                createdAtEpochMs = 3_000L,
                totalDurationMs = 10_000L,
            )
            val sessionsFlow = MutableStateFlow(listOf(activeRec))
            val chunksRoot = temporaryFolder.newFolder("vm-delete-all")
            val source = object : RecordingDebugDataSource {
                override val liveState = MutableStateFlow(RecordingLiveState())
                override val recoveryBannerVisible = MutableStateFlow(false)
                override val recoveryReport = MutableStateFlow<CrashRecoveryReport?>(null)
                override val sessions = sessionsFlow
                override val scenes = flowOf<List<ScenePreset>>(emptyList())
                override fun chunksDirOf(sessionId: String): File = File(chunksRoot, sessionId)
                override fun checkReliability(): RecordingReliabilityReport = throw UnsupportedOperationException()
                override fun openBatteryOptimizationSettings(): Boolean = false
                override fun dismissRecoveryBanner() = Unit
                override fun startRecording(activity: androidx.activity.ComponentActivity, config: RecordingCaptureConfig) = false
                override fun pauseRecording() = Unit
                override fun resumeRecording(activity: androidx.activity.ComponentActivity) = Unit
                override fun stopRecording() = Unit
                override fun runPipeline(sessionId: String) = Unit
                override fun regenerateSummaryWithLecture(sessionId: String) = Unit
                override fun cancelPipeline(sessionId: String) = Unit
                override suspend fun pipelineCardState(sessionId: String): Pair<Int, PipelineCardState?> = 0 to null
                override suspend fun deleteAllDeletableSessions(): Result<DeleteAllSessionsOutcome> {
                    sessionsFlow.value = sessionsFlow.value.filter { it.status == SessionStatus.RECORDING }
                    return Result.success(
                        DeleteAllSessionsOutcome(
                            deletedCount = 2,
                            skippedActiveCount = 1,
                            failedCount = 0,
                        ),
                    )
                }
            }

            val vm = RecordingDebugViewModel(source, clock = { 0L }, ioDispatcher = dispatcher)
            val effects = mutableListOf<RecordingDebugUiEffect>()
            val collector = launch(dispatcher) { vm.effects.collect { effects += it } }

            // 1. Only active session exists -> no empty confirm dialog, emits friendly snackbar.
            vm.onEvent(RecordingDebugUiEvent.RequestDeleteAllSessions)
            assertNull(vm.uiState.value.deleteAllDialogState)
            assertTrue(effects.any { it is RecordingDebugUiEffect.ShowSnackbar })

            // 2. Mix of deletable + active sessions -> opens confirm dialog with exact counts.
            sessionsFlow.value = listOf(activeRec, done1, done2)
            vm.onEvent(RecordingDebugUiEvent.RequestDeleteAllSessions)
            assertEquals(
                DeleteAllConfirmState(deletableCount = 2, activeSkippedCount = 1),
                vm.uiState.value.deleteAllDialogState,
            )

            // 3. Dismiss closes dialog cleanly.
            vm.onEvent(RecordingDebugUiEvent.DismissDeleteAllDialog)
            assertNull(vm.uiState.value.deleteAllDialogState)

            // 4. Confirm deletes all deletable sessions, closes dialog, refreshes list, emits outcome.
            vm.onEvent(RecordingDebugUiEvent.RequestDeleteAllSessions)
            vm.onEvent(RecordingDebugUiEvent.ConfirmDeleteAllSessions)
            assertNull(vm.uiState.value.deleteAllDialogState)
            assertFalse(vm.uiState.value.isDeletingAllSessions)
            assertEquals(listOf("s-active"), vm.uiState.value.recordedSessions.map { it.session.id })
            val deletedEffect = effects.filterIsInstance<RecordingDebugUiEffect.AllSessionsDeleted>().single()
            assertEquals(2, deletedEffect.outcome.deletedCount)
            assertEquals(1, deletedEffect.outcome.skippedActiveCount)
            assertEquals(0, deletedEffect.outcome.failedCount)

            collector.cancel()
        } finally {
            Dispatchers.resetMain()
        }
    }
}
