package com.audframe.app.feature.importing

import com.audframe.app.R
import com.audframe.core.data.db.BuiltInScenePresets
import com.audframe.core.domain.model.AudioChunk
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.ScenePreset
import com.audframe.core.domain.model.SessionSourceType
import com.audframe.core.domain.model.SessionStatus
import com.audframe.core.domain.timeline.AudioTimeWindow
import com.audframe.core.domain.timeline.ExifTimelineAligner
import com.audframe.core.domain.timeline.ExifTimestampMetadata
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class ImportSessionViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = UnconfinedTestDispatcher()

    private class FakeImportDataSource(
        private val tempFolder: TemporaryFolder,
    ) : ImportSessionDataSource {
        override val scenes: Flow<List<ScenePreset>> = flowOf(BuiltInScenePresets.all)

        var nextAudioResult: AudioImportResult? = null
        var nextCommitFailure: Throwable? = null
        var discardCalls = 0
        var lastCommittedTitle: String? = null
        var lastCommittedScene: String? = null
        var lastCommittedPhotos: List<StagedImportPhoto> = emptyList()

        override suspend fun stageAudio(
            uriString: String,
            onProgress: (ImportAudioProgress) -> Unit,
        ): AudioImportResult {
            onProgress(ImportAudioProgress(0.5f, 150_000L, 1))
            return nextAudioResult ?: AudioImportResult.Success(
                StagedAudioImport(
                    sessionId = "imp-1",
                    chunks = listOf(
                        AudioChunk("c0", "imp-1", 0, "chunks/chunk_0000.m4a", 0L, 240_000L, true),
                        AudioChunk("c1", "imp-1", 1, "chunks/chunk_0001.m4a", 240_000L, 60_000L, true),
                    ),
                    totalDurationMs = 300_000L,
                    speechDurationMs = 280_000L,
                    sourceMetadata = ImportSourceMetadata(
                        displayName = "physics_lecture.m4a",
                        format = SupportedAudioFormat.M4A,
                        mimeType = "audio/mp4",
                        sizeBytes = 10_000L,
                        lastModifiedEpochMs = 1_796_400_300_000L,
                        referenceTimeKnown = true,
                    ),
                    stagingImportDir = tempFolder.newFolder("staging-imp-1"),
                ),
            )
        }

        override suspend fun stagePhotos(
            stagedAudio: StagedAudioImport,
            photoUris: List<String>,
            audioEndEpochMsOverride: Long?,
        ): List<StagedImportPhoto> {
            val window = AudioTimeWindow.fromEndEpochMs(
                endEpochMs = audioEndEpochMsOverride ?: stagedAudio.sourceMetadata.lastModifiedEpochMs!!,
                totalDurationMs = stagedAudio.totalDurationMs,
            )
            return photoUris.mapIndexed { idx, uri ->
                val isExif = uri.contains("matched")
                val meta = if (isExif) {
                    ExifTimestampMetadata("2026:12:04 20:02:00", offsetTimeOriginal = "+08:00")
                } else {
                    ExifTimestampMetadata()
                }
                val aligned = if (isExif) {
                    ExifTimelineAligner.alignEpochMs(window.startEpochMs + 120_000L, window)
                } else {
                    ExifTimelineAligner.alignEpochMs(null, window)
                }
                StagedImportPhoto(
                    id = "photo-$idx",
                    displayName = "img_$idx.jpg",
                    stagedSourceFile = File(stagedAudio.stagingImportDir, "img_$idx.jpg"),
                    previewThumbFile = null,
                    exifMetadata = meta,
                    photoEpochMs = aligned.photoEpochMs,
                    offsetMs = aligned.offsetMs,
                    matchedByExif = aligned.matchedByExif,
                )
            }
        }

        override fun realignPhotosWithWindow(
            stagedAudio: StagedAudioImport,
            photos: List<StagedImportPhoto>,
            audioEndEpochMsOverride: Long?,
        ): List<StagedImportPhoto> = photos

        override suspend fun commitImport(
            stagedAudio: StagedAudioImport,
            title: String,
            scenePresetId: String,
            photos: List<StagedImportPhoto>,
        ): Result<CommittedImportSession> {
            nextCommitFailure?.let { return Result.failure(it) }
            lastCommittedTitle = title
            lastCommittedScene = scenePresetId
            lastCommittedPhotos = photos
            return Result.success(
                CommittedImportSession(
                    session = RecordingSession(
                        id = stagedAudio.sessionId,
                        title = title,
                        scenePresetId = scenePresetId,
                        sourceType = SessionSourceType.IMPORTED_AUDIO,
                        status = SessionStatus.RECORDED,
                        createdAtEpochMs = 1_796_400_300_000L,
                        totalDurationMs = stagedAudio.totalDurationMs,
                    ),
                    chunks = stagedAudio.chunks,
                    anchors = emptyList(),
                ),
            )
        }

        override suspend fun discardStagedImport(stagedAudio: StagedAudioImport?) {
            discardCalls++
        }

        override suspend fun removeStagedPhotoFiles(photo: StagedImportPhoto) = Unit
    }

    private fun createVm(source: FakeImportDataSource): ImportSessionViewModel =
        ImportSessionViewModel(
            dataSource = source,
            externalScope = CoroutineScope(SupervisorJob() + dispatcher),
        )

    @Test
    fun `pick audio, add EXIF photos, scrub slider, and confirm import closes sheet and emits completion`() = runTest(dispatcher) {
        val source = FakeImportDataSource(tempFolder)
        val vm = createVm(source)
        val effects = mutableListOf<ImportSessionUiEffect>()
        backgroundScope.launch { vm.effects.collect { effects += it } }

        vm.onEvent(ImportSessionUiEvent.OpenSheet)
        assertTrue(vm.uiState.value.isVisible)

        vm.onEvent(ImportSessionUiEvent.PickAudioClicked)
        assertTrue(effects.last() is ImportSessionUiEffect.LaunchAudioPicker)

        vm.onEvent(ImportSessionUiEvent.AudioPicked("content://audio/physics"))
        dispatcher.scheduler.advanceUntilIdle()
        assertNotNull(vm.uiState.value.stagedAudio)
        assertEquals("physics_lecture", vm.uiState.value.title)
        assertTrue(vm.uiState.value.canConfirm)

        vm.onEvent(ImportSessionUiEvent.UpdateTitle("物理力学精讲"))
        vm.onEvent(ImportSessionUiEvent.SelectScene("lecture"))
        vm.onEvent(ImportSessionUiEvent.PhotosPicked(listOf("content://photo/matched", "content://photo/raw")))
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(2, vm.uiState.value.photos.size)
        assertTrue(vm.uiState.value.photos[0].matchedByExif)
        assertEquals(120_000L, vm.uiState.value.photos[0].offsetMs)
        assertFalse(vm.uiState.value.photos[1].matchedByExif)
        assertEquals(0L, vm.uiState.value.photos[1].offsetMs)

        // Scrub slider past max duration -> clamped to 300_000L.
        vm.onEvent(ImportSessionUiEvent.UpdatePhotoOffset("photo-1", 450_000L))
        assertEquals(300_000L, vm.uiState.value.photos[1].offsetMs)
        assertTrue(vm.uiState.value.photos[1].manuallyAdjusted)

        vm.onEvent(ImportSessionUiEvent.ConfirmImport)
        dispatcher.scheduler.advanceUntilIdle()

        assertFalse(vm.uiState.value.isVisible)
        assertNull(vm.uiState.value.stagedAudio)
        assertEquals("物理力学精讲", source.lastCommittedTitle)
        assertEquals("lecture", source.lastCommittedScene)
        assertEquals(listOf(120_000L, 300_000L), source.lastCommittedPhotos.map { it.offsetMs })
        assertTrue(effects.any { it is ImportSessionUiEffect.ImportCompleted && it.title == "物理力学精讲" })
    }

    @Test
    fun `dismissing cleans up staged audio and audio failure surfaces localized error`() = runTest(dispatcher) {
        val source = FakeImportDataSource(tempFolder)
        val vm = createVm(source)
        val effects = mutableListOf<ImportSessionUiEffect>()
        backgroundScope.launch { vm.effects.collect { effects += it } }

        vm.onEvent(ImportSessionUiEvent.OpenSheet)
        vm.onEvent(ImportSessionUiEvent.AudioPicked("content://audio/ok"))
        dispatcher.scheduler.advanceUntilIdle()
        assertNotNull(vm.uiState.value.stagedAudio)

        vm.onEvent(ImportSessionUiEvent.Dismiss)
        dispatcher.scheduler.advanceUntilIdle()
        assertFalse(vm.uiState.value.isVisible)
        assertNull(vm.uiState.value.stagedAudio)
        assertEquals(1, source.discardCalls)

        source.nextAudioResult = AudioImportResult.Failure(
            reason = ImportFailureReason.UNSUPPORTED_FORMAT,
            message = "bad format",
        )
        vm.onEvent(ImportSessionUiEvent.OpenSheet)
        vm.onEvent(ImportSessionUiEvent.AudioPicked("content://audio/bad"))
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(R.string.import_error_unsupported_format, vm.uiState.value.errorMessageRes)
        assertTrue(effects.any { it is ImportSessionUiEffect.ShowMessage && it.messageRes == R.string.import_error_unsupported_format })
    }
}
