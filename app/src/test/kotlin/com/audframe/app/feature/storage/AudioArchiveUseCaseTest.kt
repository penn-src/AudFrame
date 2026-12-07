package com.audframe.app.feature.storage

import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toEntity
import com.audframe.core.data.search.SearchIndexSynchronizer
import com.audframe.core.data.search.SearchSourceType
import com.audframe.core.data.storage.SessionFileLayout
import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.AudioChunk
import com.audframe.core.domain.model.CostLedgerEntry
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.NoteCitation
import com.audframe.core.domain.model.NoteDocument
import com.audframe.core.domain.model.PipelineStage
import com.audframe.core.domain.model.QaMessage
import com.audframe.core.domain.model.QaRole
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.SessionStatus
import com.audframe.core.domain.model.StepStatus
import com.audframe.core.domain.model.TranscriptSegment
import com.audframe.core.domain.model.VisionAnalysisResult
import com.audframe.core.domain.storage.ArchiveBlockReason
import com.audframe.core.domain.storage.ArchiveEligibility
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AudioArchiveUseCaseTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: AudFrameDatabase
    private lateinit var sessionsRoot: File
    private lateinit var layout: SessionFileLayout
    private lateinit var searchSynchronizer: SearchIndexSynchronizer
    private val releasedSessions = mutableListOf<String>()

    @Before
    fun setUp() {
        database = AudFrameDatabase.createInMemory()
        sessionsRoot = tempFolder.newFolder("sessions")
        layout = SessionFileLayout(sessionsRoot)
        searchSynchronizer = SearchIndexSynchronizer(database)
        releasedSessions.clear()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun useCase(
        onBeforeDeleteAudio: suspend (String) -> Unit = { releasedSessions += it },
    ) = AudioArchiveUseCase(
        database = database,
        sessionFileLayout = layout,
        onBeforeDeleteAudio = onBeforeDeleteAudio,
        ioDispatcher = Dispatchers.Unconfined,
    )

    private suspend fun seedFullSession(
        sessionId: String = "s-full",
        status: SessionStatus = SessionStatus.COMPLETED,
        isAudioDeleted: Boolean = false,
        withAudioFiles: Boolean = true,
        createdAtEpochMs: Long = 1_796_383_800_000L,
    ): SeededFiles {
        val session = RecordingSession(
            id = sessionId,
            title = "高数微积分复习",
            scenePresetId = "tutoring",
            status = status,
            createdAtEpochMs = createdAtEpochMs,
            totalDurationMs = 120_000L,
            speechDurationMs = 95_000L,
            isAudioDeleted = isAudioDeleted,
            activeNoteId = "note-$sessionId",
        )
        database.sessionDao().upsert(session.toEntity())

        val chunk = AudioChunk(
            id = "chunk-$sessionId-0",
            sessionId = sessionId,
            chunkIndex = 0,
            filePath = "chunks/chunk_0000.m4a",
            startSessionMs = 0L,
            actualDurationMs = 120_000L,
            hasSpeech = true,
            channelEnergyProfilePath = "chunks/chunk_0000.energy",
            asrStatus = StepStatus.COMPLETED,
        )
        database.audioChunkDao().upsert(chunk.toEntity())

        val anchor = MediaAnchor(
            id = "anchor-$sessionId-1",
            sessionId = sessionId,
            type = AnchorType.PHOTO,
            offsetMs = 30_000L,
            tag = "错题",
            userNote = "导数易错点",
            photoRelativePath = "photos/photo_000030_a1b2.jpg",
            visionStatus = StepStatus.COMPLETED,
            visionResult = VisionAnalysisResult(
                summary = "拉格朗日中值定理板书",
                extractedMarkdown = "导数公式推导",
                extractedTerms = listOf("微积分", "导数"),
                errorDiagnosis = "符号写反",
            ),
        )
        database.mediaAnchorDao().upsertAll(listOf(anchor.toEntity()))

        val segment = TranscriptSegment(
            id = "seg-$sessionId-1",
            sessionId = sessionId,
            chunkId = chunk.id,
            startSessionMs = 10_000L,
            endSessionMs = 20_000L,
            speakerLabel = "老师",
            text = "注意这里的公式推导和导数符号",
        )
        database.transcriptSegmentDao().insertOrIgnoreAll(listOf(segment.toEntity()))

        val note = NoteDocument(
            id = "note-$sessionId",
            sessionId = sessionId,
            presetId = "tutoring",
            modelUsed = "gpt-4.1",
            createdAtEpochMs = createdAtEpochMs + 10_000L,
            suggestedTitle = "高数微积分复习",
            markdownBody = "## 重点\n\n拉格朗日定理公式推导 [00:10](audframe://seek?ms=10000)",
            citations = listOf(NoteCitation(10_000L, anchor.id, "00:10")),
        )
        database.noteDocumentDao().upsert(note.toEntity())

        val qa = QaMessage(
            id = "qa-$sessionId-1",
            sessionIds = listOf(sessionId),
            role = QaRole.ASSISTANT,
            contentMarkdown = "导数计算时要注意负号",
            citations = listOf(NoteCitation(10_000L, anchor.id, "00:10")),
            createdAtEpochMs = createdAtEpochMs + 20_000L,
        )
        database.qaMessageDao().insertOrIgnore(qa.toEntity())

        val ledger = CostLedgerEntry(
            id = "ledger-$sessionId-1",
            sessionId = sessionId,
            stage = PipelineStage.ASR,
            providerName = "openai",
            modelName = "whisper-1",
            audioSeconds = 120.0,
            estimatedUsd = 0.012,
            createdAtEpochMs = createdAtEpochMs + 30_000L,
        )
        database.costLedgerDao().insertOrThrow(ledger.toEntity())

        searchSynchronizer.indexSessionTitle(sessionId, session.title)
        searchSynchronizer.indexTranscriptSegments(sessionId, listOf(segment))
        searchSynchronizer.indexMediaAnchor(anchor)
        searchSynchronizer.indexNoteDocument(note)

        val chunksDir = File(sessionsRoot, "$sessionId/chunks").apply { mkdirs() }
        val photosDir = File(sessionsRoot, "$sessionId/photos").apply { mkdirs() }

        val m4a = File(chunksDir, "chunk_0000.m4a")
        val aac = File(chunksDir, "chunk_0001.aac")
        val energy = File(chunksDir, "chunk_0000.energy")
        if (withAudioFiles) {
            m4a.writeBytes(ByteArray(4_096) { 1 })
            aac.writeBytes(ByteArray(1_024) { 2 })
            energy.writeBytes(ByteArray(512) { 3 })
        }
        val photoBytes = byteArrayOf(10, 20, 30, 40)
        val thumbBytes = byteArrayOf(11, 22, 33)
        val photoFile = File(photosDir, "photo_000030_a1b2.jpg").apply { writeBytes(photoBytes) }
        val thumbFile = File(photosDir, "photo_000030_a1b2_thumb.jpg").apply { writeBytes(thumbBytes) }

        return SeededFiles(
            m4a = m4a,
            aac = aac,
            energy = energy,
            photo = photoFile,
            thumb = thumbFile,
            photoBytes = photoBytes,
            thumbBytes = thumbBytes,
            expectedAudioBytes = if (withAudioFiles) 4_096L + 1_024L + 512L else 0L,
        )
    }

    private data class SeededFiles(
        val m4a: File,
        val aac: File,
        val energy: File,
        val photo: File,
        val thumb: File,
        val photoBytes: ByteArray,
        val thumbBytes: ByteArray,
        val expectedAudioBytes: Long,
    )

    @Test
    fun `archiveSessionAudio deletes chunks audio files keeps photos room data and fts5 search`() = runBlocking {
        val seeded = seedFullSession("s1")
        val uc = useCase()

        val inspection = uc.inspectSession("s1").getOrThrow()
        assertEquals(ArchiveEligibility.Eligible(seeded.expectedAudioBytes, 3), inspection.eligibility)
        assertEquals(seeded.expectedAudioBytes, inspection.reclaimableBytes)
        assertEquals(3, inspection.audioFileCount)

        val outcome = uc.archiveSessionAudio("s1").getOrThrow()

        assertEquals(listOf("s1"), releasedSessions)
        assertEquals("s1", outcome.sessionId)
        assertEquals(3, outcome.deletedFileCount)
        assertEquals(seeded.expectedAudioBytes, outcome.freedBytes)

        assertFalse(seeded.m4a.exists())
        assertFalse(seeded.aac.exists())
        assertFalse(seeded.energy.exists())
        assertTrue(seeded.photo.exists())
        assertTrue(seeded.thumb.exists())
        assertArrayEquals(seeded.photoBytes, seeded.photo.readBytes())
        assertArrayEquals(seeded.thumbBytes, seeded.thumb.readBytes())

        val updatedSession = database.sessionDao().getById("s1")!!
        assertTrue(updatedSession.isAudioDeleted)
        assertEquals(1, database.mediaAnchorDao().getBySession("s1").size)
        assertEquals(1, database.transcriptSegmentDao().getBySession("s1").size)
        assertEquals(1, database.noteDocumentDao().getBySession("s1").size)
        assertEquals(1, database.qaMessageDao().getBySession("s1").size)
        assertEquals(1, database.costLedgerDao().observeAll().first().size)

        // 2-char Chinese LIKE fallback + 3+-char Chinese FTS5 trigram remain intact across all sources.
        val twoCharTranscript = searchSynchronizer.search("导数")
        assertTrue(twoCharTranscript.any { it.sessionId == "s1" && it.sourceType == SearchSourceType.TRANSCRIPT })
        assertTrue(twoCharTranscript.any { it.sessionId == "s1" && it.sourceType == SearchSourceType.VISION })
        assertTrue(twoCharTranscript.any { it.sessionId == "s1" && it.sourceType == SearchSourceType.ANCHOR_NOTE })

        val twoCharFormula = searchSynchronizer.search("公式")
        assertTrue(twoCharFormula.any { it.sessionId == "s1" && it.sourceType == SearchSourceType.NOTE })

        val threeCharTitle = searchSynchronizer.search("微积分")
        assertTrue(threeCharTitle.any { it.sessionId == "s1" && it.sourceType == SearchSourceType.TITLE })
        val fourCharVision = searchSynchronizer.search("拉格朗日")
        assertTrue(fourCharVision.any { it.sessionId == "s1" && it.sourceType == SearchSourceType.VISION })
        assertTrue(fourCharVision.any { it.sessionId == "s1" && it.sourceType == SearchSourceType.NOTE })
    }

    @Test
    fun `archiveSessionAudio rejects active paused recovering processing archived and empty sessions without deleting files`() = runBlocking {
        val blockedCases = listOf(
            Triple("s-rec", SessionStatus.RECORDING, false) to ArchiveBlockReason.RECORDING_ACTIVE,
            Triple("s-pause", SessionStatus.PAUSED, false) to ArchiveBlockReason.RECORDING_ACTIVE,
            Triple("s-recov", SessionStatus.RECOVERING, false) to ArchiveBlockReason.RECORDING_ACTIVE,
            Triple("s-proc", SessionStatus.PROCESSING, false) to ArchiveBlockReason.PIPELINE_PROCESSING,
            Triple("s-arch", SessionStatus.COMPLETED, true) to ArchiveBlockReason.ALREADY_ARCHIVED,
        )
        val uc = useCase()

        for ((spec, expectedReason) in blockedCases) {
            val (id, status, archived) = spec
            val seeded = seedFullSession(id, status = status, isAudioDeleted = archived, withAudioFiles = true)
            val result = uc.archiveSessionAudio(id)
            assertTrue("Expected failure for $id", result.isFailure)
            val ex = result.exceptionOrNull() as AudioArchiveBlockedException
            assertEquals(expectedReason, ex.reason)
            assertTrue("Audio must not be deleted for $id", seeded.m4a.exists())
            assertTrue(seeded.aac.exists())
            assertTrue(seeded.energy.exists())
            assertEquals(archived, database.sessionDao().getById(id)!!.isAudioDeleted)
        }

        seedFullSession("s-empty", status = SessionStatus.COMPLETED, isAudioDeleted = false, withAudioFiles = false)
        val emptyResult = uc.archiveSessionAudio("s-empty")
        assertTrue(emptyResult.isFailure)
        assertEquals(ArchiveBlockReason.NO_AUDIO_FILES, (emptyResult.exceptionOrNull() as AudioArchiveBlockedException).reason)
        assertFalse(database.sessionDao().getById("s-empty")!!.isAudioDeleted)
        assertTrue("onBeforeDeleteAudio must not run for blocked sessions", releasedSessions.isEmpty())
    }

    @Test
    fun `inspectOverview summarizes all sessions and never creates missing directories`() = runBlocking {
        seedFullSession("s-a", status = SessionStatus.COMPLETED, isAudioDeleted = false, withAudioFiles = true, createdAtEpochMs = 100L)
        seedFullSession("s-b", status = SessionStatus.COMPLETED, isAudioDeleted = true, withAudioFiles = false, createdAtEpochMs = 200L)
        database.sessionDao().upsert(
            RecordingSession("s-no-dir", "No Dir", "tutoring", status = SessionStatus.RECORDED, createdAtEpochMs = 300L).toEntity(),
        )

        val overview = useCase().inspectOverview()

        assertEquals(5_632L, overview.totalAudioBytes)
        assertEquals(1, overview.archivableSessionCount)
        assertEquals(1, overview.archivedSessionCount)
        assertFalse(File(sessionsRoot, "s-no-dir").exists())
    }

    @Test
    fun `archiveSessionAudio rethrows CancellationException from onBeforeDeleteAudio`() = runBlocking {
        seedFullSession("s-cancel")
        val uc = useCase { throw CancellationException("cancelled") }
        var caught = false
        try {
            uc.archiveSessionAudio("s-cancel")
        } catch (_: CancellationException) {
            caught = true
        }
        assertTrue(caught)
        assertFalse(database.sessionDao().getById("s-cancel")!!.isAudioDeleted)
    }
}
