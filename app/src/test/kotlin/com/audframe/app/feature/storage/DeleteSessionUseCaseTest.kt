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
import com.audframe.core.domain.storage.SessionDeleteBlockReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DeleteSessionUseCaseTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: AudFrameDatabase
    private lateinit var sessionsRoot: File
    private lateinit var layout: SessionFileLayout
    private lateinit var searchSynchronizer: SearchIndexSynchronizer
    private val beforeDeleteCalls = mutableListOf<String>()

    @Before
    fun setUp() {
        database = AudFrameDatabase.createInMemory()
        sessionsRoot = tempFolder.newFolder("sessions")
        layout = SessionFileLayout(sessionsRoot)
        searchSynchronizer = SearchIndexSynchronizer(database)
        beforeDeleteCalls.clear()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun useCase(
        isWorkActive: suspend (String) -> Boolean = { false },
        onBeforeDelete: suspend (String) -> Unit = { beforeDeleteCalls += it },
    ) = DeleteSessionUseCase(
        database = database,
        searchIndexSynchronizer = searchSynchronizer,
        sessionFileLayout = layout,
        isWorkActive = isWorkActive,
        onBeforeDelete = onBeforeDelete,
        ioDispatcher = Dispatchers.Unconfined,
    )

    private suspend fun seedFullSession(
        sessionId: String = "s-delete",
        title: String = "高等数学微积分讲评",
        status: SessionStatus = SessionStatus.COMPLETED,
        isAudioDeleted: Boolean = false,
    ): File {
        val session = RecordingSession(
            id = sessionId,
            title = title,
            scenePresetId = "tutoring",
            status = status,
            createdAtEpochMs = 1_796_383_800_000L,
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
                summary = "泰勒展开公式推导",
                extractedMarkdown = "泰勒展开板书内容",
                extractedTerms = listOf("泰勒展开", "微积分"),
                errorDiagnosis = "余项漏写",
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
            text = "注意泰勒展开的高阶无穷小记号",
        )
        database.transcriptSegmentDao().insertOrIgnoreAll(listOf(segment.toEntity()))

        val note = NoteDocument(
            id = "note-$sessionId",
            sessionId = sessionId,
            presetId = "tutoring",
            modelUsed = "gpt-4.1",
            createdAtEpochMs = 1_796_383_810_000L,
            suggestedTitle = title,
            markdownBody = "## 核心要点\n\n泰勒展开公式 [00:10](audframe://seek?ms=10000)",
            citations = listOf(NoteCitation(10_000L, anchor.id, "00:10")),
        )
        database.noteDocumentDao().upsert(note.toEntity())

        val qa = QaMessage(
            id = "qa-$sessionId-1",
            sessionIds = listOf(sessionId),
            role = QaRole.ASSISTANT,
            contentMarkdown = "泰勒展开需要展开到三阶",
            citations = listOf(NoteCitation(10_000L, anchor.id, "00:10")),
            createdAtEpochMs = 1_796_383_820_000L,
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
            createdAtEpochMs = 1_796_383_830_000L,
        )
        database.costLedgerDao().insertOrThrow(ledger.toEntity())

        searchSynchronizer.indexSessionTitle(sessionId, session.title)
        searchSynchronizer.indexTranscriptSegments(sessionId, listOf(segment))
        searchSynchronizer.indexMediaAnchor(anchor)
        searchSynchronizer.indexNoteDocument(note)

        val sessionDir = File(sessionsRoot, sessionId)
        val chunksDir = File(sessionDir, "chunks").apply { mkdirs() }
        val photosDir = File(sessionDir, "photos").apply { mkdirs() }
        File(chunksDir, "chunk_0000.m4a").writeBytes(ByteArray(1_024) { 1 })
        File(chunksDir, "chunk_0000.energy").writeBytes(ByteArray(256) { 2 })
        File(photosDir, "photo_000030_a1b2.jpg").writeBytes(ByteArray(512) { 3 })
        File(sessionDir, "checkpoint.json").writeText("{\"sessionId\":\"$sessionId\"}")
        return sessionDir
    }

    @Test
    fun `deleteSession removes session all child tables qa messages fts5 index and disk directory`() = runBlocking {
        val targetDir = seedFullSession("s-target", title = "高等数学微积分讲评")
        val siblingDir = seedFullSession("s-keep", title = "线性代数矩阵复习")

        val outcome = useCase().deleteSession("s-target").getOrThrow()

        assertEquals("s-target", outcome.sessionId)
        assertEquals("高等数学微积分讲评", outcome.sessionTitle)
        assertEquals(listOf("s-target"), beforeDeleteCalls)

        assertNull(database.sessionDao().getById("s-target"))
        assertTrue(database.audioChunkDao().getBySession("s-target").isEmpty())
        assertTrue(database.mediaAnchorDao().getBySession("s-target").isEmpty())
        assertTrue(database.transcriptSegmentDao().getBySession("s-target").isEmpty())
        assertTrue(database.noteDocumentDao().getBySession("s-target").isEmpty())
        assertTrue(database.costLedgerDao().getBySession("s-target").isEmpty())
        assertTrue(database.qaMessageDao().getBySession("s-target").isEmpty())

        assertTrue(searchSynchronizer.search("微积分").none { it.sessionId == "s-target" })
        assertTrue(searchSynchronizer.search("泰勒展开").none { it.sessionId == "s-target" })
        assertTrue(searchSynchronizer.search("导数").none { it.sessionId == "s-target" })
        assertFalse(targetDir.exists())

        // Sibling session remains completely intact.
        assertNotNull(database.sessionDao().getById("s-keep"))
        assertEquals(1, database.qaMessageDao().getBySession("s-keep").size)
        assertEquals(1, database.costLedgerDao().observeAll().first().size)
        assertTrue(searchSynchronizer.search("线性代数").any { it.sessionId == "s-keep" })
        assertTrue(siblingDir.exists())
    }

    @Test
    fun `deleteSession blocks active recording paused recovering processing and active work without deleting data`() = runBlocking {
        val blockedCases = listOf(
            Triple("s-rec", SessionStatus.RECORDING, false) to SessionDeleteBlockReason.RECORDING_ACTIVE,
            Triple("s-pause", SessionStatus.PAUSED, false) to SessionDeleteBlockReason.RECORDING_ACTIVE,
            Triple("s-recov", SessionStatus.RECOVERING, false) to SessionDeleteBlockReason.RECOVERING,
            Triple("s-proc", SessionStatus.PROCESSING, false) to SessionDeleteBlockReason.PROCESSING,
            Triple("s-work", SessionStatus.COMPLETED, true) to SessionDeleteBlockReason.PROCESSING,
        )

        for ((spec, expectedReason) in blockedCases) {
            val (id, status, workActive) = spec
            val dir = seedFullSession(id, title = "受保护会话-$id", status = status)
            val result = useCase(isWorkActive = { workActive }).deleteSession(id)

            assertTrue("Expected failure for $id", result.isFailure)
            val ex = result.exceptionOrNull() as SessionDeleteBlockedException
            assertEquals(expectedReason, ex.reason)
            assertNotNull("Session row must stay for $id", database.sessionDao().getById(id))
            assertEquals(1, database.qaMessageDao().getBySession(id).size)
            assertTrue("Disk dir must stay for $id", dir.exists())
        }
        assertTrue("onBeforeDelete must not be called for blocked sessions", beforeDeleteCalls.isEmpty())
    }

    @Test
    fun `deleteSession rechecks state after onBeforeDelete to prevent concurrent race`() = runBlocking {
        val dir = seedFullSession("s-race", status = SessionStatus.RECORDED)
        val uc = useCase(
            onBeforeDelete = { sessionId ->
                beforeDeleteCalls += sessionId
                database.sessionDao().updateStatus(sessionId, SessionStatus.PROCESSING.name)
            },
        )

        val result = uc.deleteSession("s-race")
        assertTrue(result.isFailure)
        assertEquals(SessionDeleteBlockReason.PROCESSING, (result.exceptionOrNull() as SessionDeleteBlockedException).reason)
        assertNotNull(database.sessionDao().getById("s-race"))
        assertTrue(dir.exists())
    }

    @Test
    fun `deleteSession rethrows CancellationException from onBeforeDelete`() = runBlocking {
        val dir = seedFullSession("s-cancel")
        val uc = useCase(onBeforeDelete = { throw CancellationException("cancelled") })

        var caught = false
        try {
            uc.deleteSession("s-cancel")
        } catch (_: CancellationException) {
            caught = true
        }
        assertTrue(caught)
        assertNotNull(database.sessionDao().getById("s-cancel"))
        assertTrue(dir.exists())
    }

    @Test
    fun `renameSession trims updates room title and synchronizes FTS5 search index`() = runBlocking {
        seedFullSession("s-rename", title = "旧课标题微积分")
        val uc = useCase()

        val renamed = uc.renameSession("s-rename", "  新标题概率论与统计  ").getOrThrow()
        assertEquals("新标题概率论与统计", renamed)
        assertEquals("新标题概率论与统计", database.sessionDao().getById("s-rename")!!.title)

        val newTitleHits = searchSynchronizer.search("概率论")
        assertTrue(newTitleHits.any { it.sessionId == "s-rename" && it.sourceType == SearchSourceType.TITLE })
        val oldTitleHits = searchSynchronizer.search("旧课标题")
        assertTrue(oldTitleHits.none { it.sessionId == "s-rename" && it.sourceType == SearchSourceType.TITLE })
    }

    @Test
    fun `renameSession rejects blank title and missing session`() = runBlocking {
        seedFullSession("s-blank", title = "原标题")
        val uc = useCase()

        assertTrue(uc.renameSession("s-blank", "   ").isFailure)
        assertTrue(uc.renameSession("s-blank", "").isFailure)
        assertEquals("原标题", database.sessionDao().getById("s-blank")!!.title)

        assertTrue(uc.renameSession("non-existent", "合法标题").isFailure)
    }

    @Test
    fun `deleteAllDeletableSessions deletes every completed and recorded session`() = runBlocking {
        val dir1 = seedFullSession("s-all-1", title = "高等数学", status = SessionStatus.COMPLETED)
        val dir2 = seedFullSession("s-all-2", title = "线性代数", status = SessionStatus.RECORDED)
        val dir3 = seedFullSession("s-all-3", title = "失败重录", status = SessionStatus.FAILED)

        val outcome = useCase().deleteAllDeletableSessions().getOrThrow()

        assertEquals(DeleteAllSessionsOutcome(deletedCount = 3, skippedActiveCount = 0, failedCount = 0), outcome)
        assertTrue(database.sessionDao().getAll().isEmpty())
        assertFalse(dir1.exists())
        assertFalse(dir2.exists())
        assertFalse(dir3.exists())
        assertTrue(searchSynchronizer.search("高等数学").isEmpty())
        assertTrue(searchSynchronizer.search("线性代数").isEmpty())
    }

    @Test
    fun `deleteAllDeletableSessions skips recording paused recovering and processing sessions`() = runBlocking {
        val deletableDir = seedFullSession("s-done", title = "已完成课", status = SessionStatus.COMPLETED)
        val recordingDir = seedFullSession("s-rec", title = "录制中", status = SessionStatus.RECORDING)
        val pausedDir = seedFullSession("s-pause", title = "暂停中", status = SessionStatus.PAUSED)
        val recoveringDir = seedFullSession("s-recov", title = "恢复中", status = SessionStatus.RECOVERING)
        val processingDir = seedFullSession("s-proc", title = "处理中", status = SessionStatus.PROCESSING)
        val activeWorkDir = seedFullSession("s-work", title = "后台任务中", status = SessionStatus.RECORDED)

        val outcome = useCase(isWorkActive = { it == "s-work" }).deleteAllDeletableSessions().getOrThrow()

        assertEquals(DeleteAllSessionsOutcome(deletedCount = 1, skippedActiveCount = 5, failedCount = 0), outcome)
        assertNull(database.sessionDao().getById("s-done"))
        assertFalse(deletableDir.exists())

        listOf(
            "s-rec" to recordingDir,
            "s-pause" to pausedDir,
            "s-recov" to recoveringDir,
            "s-proc" to processingDir,
            "s-work" to activeWorkDir,
        ).forEach { (id, dir) ->
            assertNotNull("Active session $id must remain", database.sessionDao().getById(id))
            assertTrue("Active session dir $id must remain", dir.exists())
        }
    }

    @Test
    fun `deleteAllDeletableSessions succeeds with zeros on empty library`() = runBlocking {
        val outcome = useCase().deleteAllDeletableSessions().getOrThrow()

        assertEquals(DeleteAllSessionsOutcome(deletedCount = 0, skippedActiveCount = 0, failedCount = 0), outcome)
        assertTrue(beforeDeleteCalls.isEmpty())
    }

    @Test
    fun `deleteAllDeletableSessions rethrows CancellationException`() = runBlocking {
        seedFullSession("s-cancel-all", status = SessionStatus.COMPLETED)
        val uc = useCase(onBeforeDelete = { throw CancellationException("cancelled") })

        var caught = false
        try {
            uc.deleteAllDeletableSessions()
        } catch (_: CancellationException) {
            caught = true
        }
        assertTrue(caught)
        assertNotNull(database.sessionDao().getById("s-cancel-all"))
    }
}
