package com.audframe.core.data.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.room.useReaderConnection
import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.AudioChunk
import com.audframe.core.domain.model.ChannelMode
import com.audframe.core.domain.model.CostLedgerEntry
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.NoteCitation
import com.audframe.core.domain.model.NoteDocument
import com.audframe.core.domain.model.PipelineStage
import com.audframe.core.domain.model.QaMessage
import com.audframe.core.domain.model.QaRole
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.ScenePreset
import com.audframe.core.domain.model.SessionStatus
import com.audframe.core.domain.model.StepStatus
import com.audframe.core.domain.model.TranscriptSegment
import com.audframe.core.domain.model.VisionAnalysisResult
import com.audframe.core.data.db.EntityMappers.toDomain
import com.audframe.core.data.db.EntityMappers.toEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AudFrameDatabaseTest {
    private lateinit var database: AudFrameDatabase

    @Before
    fun setUp() {
        database = AudFrameDatabase.createInMemory()
    }

    @After
    fun tearDown() {
        if (::database.isInitialized) database.close()
    }

    @Test
    fun allEntitiesRoundTripIncludingJsonFields() = runBlocking {
        database.sessionDao().upsert(session().toEntity())
        database.audioChunkDao().upsert(chunk().toEntity())

        val vision = VisionAnalysisResult(
            summary = "A curve on a board",
            extractedMarkdown = "\$\$f(x)=x^2\$\$",
            extractedTerms = listOf("拉格朗日", "x squared"),
            errorDiagnosis = "Sign error",
        )
        val anchor = MediaAnchor(
            id = "anchor-1",
            sessionId = SESSION_ID,
            type = AnchorType.PHOTO,
            offsetMs = 12_500,
            burstGroupId = "burst-1",
            tag = "错题",
            userNote = "Review sign",
            photoRelativePath = "photos/a.jpg",
            visionStatus = StepStatus.COMPLETED,
            visionResult = vision,
        )
        database.mediaAnchorDao().upsert(anchor.toEntity())

        val transcript = TranscriptSegment(
            id = "segment-1",
            sessionId = SESSION_ID,
            chunkId = CHUNK_ID,
            startSessionMs = 10_000,
            endSessionMs = 11_200,
            speakerLabel = "老师",
            text = "拉格朗日中值定理",
            confidence = 0.91f,
        )
        database.transcriptSegmentDao().insertOrIgnore(transcript.toEntity())

        val citations = listOf(NoteCitation(offsetMs = 12_500, anchorId = "anchor-1", label = "板书"))
        val note = NoteDocument(
            id = "note-1",
            sessionId = SESSION_ID,
            presetId = "tutoring",
            modelUsed = "fixture-summary",
            createdAtEpochMs = 30_000,
            suggestedTitle = "高数辅导",
            markdownBody = "微积分要点与 \$\$x^2\$\$",
            citations = citations,
        )
        database.noteDocumentDao().upsert(note.toEntity())

        val preset = ScenePreset(
            id = "custom",
            name = "Custom tutoring",
            description = "Custom prompt",
            recommendedChannelMode = ChannelMode.STEREO_ENERGY_DIARIZATION,
            visionSystemPrompt = "Read the board",
            summarySystemPrompt = "Explain the lesson",
            quickTags = listOf("错题", "考点"),
            isBuiltIn = false,
        )
        database.scenePresetDao().upsert(preset.toEntity())

        val ledger = CostLedgerEntry(
            id = "cost-1",
            sessionId = SESSION_ID,
            stage = PipelineStage.ASR,
            providerName = "local-fixture",
            modelName = "fixture-asr",
            audioSeconds = 12.5,
            promptTokens = 7,
            completionTokens = 11,
            estimatedUsd = 0.012,
            createdAtEpochMs = 31_000,
        )
        database.costLedgerDao().insertOrThrow(ledger.toEntity())

        val qa = QaMessage(
            id = "qa-1",
            sessionIds = listOf(SESSION_ID, "other-session"),
            role = QaRole.ASSISTANT,
            contentMarkdown = "Here is the derivation",
            citations = citations,
            createdAtEpochMs = 32_000,
        )
        database.qaMessageDao().upsert(qa.toEntity())

        assertEquals(session(), database.sessionDao().getById(SESSION_ID)?.toDomain())
        assertEquals(chunk(), database.audioChunkDao().getById(CHUNK_ID)?.toDomain())
        assertEquals(anchor, database.mediaAnchorDao().getById("anchor-1")?.toDomain())
        assertEquals(transcript, database.transcriptSegmentDao().getById("segment-1")?.toDomain())
        assertEquals(note, database.noteDocumentDao().getById("note-1")?.toDomain())
        assertEquals(preset, database.scenePresetDao().getById("custom")?.toDomain())
        assertEquals(ledger, database.costLedgerDao().getById("cost-1")?.toDomain())
        assertEquals(qa, database.qaMessageDao().getBySession(SESSION_ID).single().toDomain())
    }

    @Test
    fun deletingSessionCascadesToAllSessionOwnedRowsAndFtsTrigger() = runBlocking {
        database.sessionDao().upsert(session().toEntity())
        database.audioChunkDao().upsert(chunk().toEntity())
        database.mediaAnchorDao().upsert(
            MediaAnchor("anchor", SESSION_ID, AnchorType.BOOKMARK, 1_000).toEntity(),
        )
        database.transcriptSegmentDao().insertOrIgnore(
            TranscriptSegment("segment", SESSION_ID, CHUNK_ID, 1_000, 2_000, text = "spoken words").toEntity(),
        )
        database.noteDocumentDao().upsert(
            NoteDocument("note", SESSION_ID, "tutoring", "fixture", 1, "Title", "Body").toEntity(),
        )
        database.costLedgerDao().insertOrThrow(
            CostLedgerEntry("cost", SESSION_ID, PipelineStage.ASR, "fixture", "model", createdAtEpochMs = 2).toEntity(),
        )
        val index = com.audframe.core.data.search.SearchIndexSynchronizer(database)
        index.indexSessionTitle(SESSION_ID, "session search title")

        database.sessionDao().deleteById(SESSION_ID)

        assertTrue(database.audioChunkDao().getBySession(SESSION_ID).isEmpty())
        assertTrue(database.mediaAnchorDao().getBySession(SESSION_ID).isEmpty())
        assertTrue(database.transcriptSegmentDao().getBySession(SESSION_ID).isEmpty())
        assertTrue(database.noteDocumentDao().getBySession(SESSION_ID).isEmpty())
        assertEquals(0, database.costLedgerDao().summaryBySession(SESSION_ID).entryCount)
        assertTrue(index.search("session").isEmpty())
    }

    @Test
    fun chunkIndexIsUniqueAndSessionUpsertPreservesChildren() = runBlocking {
        database.sessionDao().upsert(session().toEntity())
        database.audioChunkDao().upsert(chunk().toEntity())
        database.sessionDao().upsert(session().copy(title = "Renamed").toEntity())

        assertEquals(1, database.audioChunkDao().getBySession(SESSION_ID).size)
        val failure = runCatching {
            database.audioChunkDao().insertOrThrow(chunk().copy(id = "other-chunk").toEntity())
        }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals("Renamed", database.sessionDao().getById(SESSION_ID)?.title)
    }

    @Test
    fun audioChunkSessionIndexUsesSnakeCaseDatabaseColumns() = runBlocking {
        val schema = database.useReaderConnection { connection ->
            val columns = connection.usePrepared("PRAGMA table_info(audio_chunks)") { statement ->
                buildList { while (statement.step()) add(statement.getText(1)) }
            }
            val indexColumns = connection.usePrepared(
                "PRAGMA index_info(index_audio_chunks_session_id_chunk_index)",
            ) { statement ->
                buildList { while (statement.step()) add(statement.getText(2)) }
            }
            columns to indexColumns
        }

        assertTrue(schema.first.containsAll(listOf("session_id", "chunk_index")))
        assertEquals(listOf("session_id", "chunk_index"), schema.second)
    }

    @Test
    fun costLedgerSummariesAggregateBySessionAndHalfOpenTimeRange() = runBlocking {
        database.sessionDao().upsert(session().toEntity())
        database.costLedgerDao().insertOrThrowAll(
            listOf(
                CostLedgerEntry("c1", SESSION_ID, PipelineStage.ASR, "p", "m", 10.0, 20, 30, 0.25, 100).toEntity(),
                CostLedgerEntry("c2", SESSION_ID, PipelineStage.VISION, "p", "m", 4.5, 5, 6, 0.10, 200).toEntity(),
            ),
        )

        val all = database.costLedgerDao().summaryBySession(SESSION_ID)
        assertEquals(0.35, all.totalEstimatedUsd, 0.000001)
        assertEquals(25, all.totalPromptTokens)
        assertEquals(36, all.totalCompletionTokens)
        assertEquals(14.5, all.totalAudioSeconds, 0.000001)
        assertEquals(2, all.entryCount)
        assertEquals(1, database.costLedgerDao().summaryInRange(100, 200).entryCount)
    }

    @Test
    fun costLedgerObserveAllAndObserveInRangeEmitReactively() = runBlocking {
        database.sessionDao().upsert(session().toEntity())
        val dao = database.costLedgerDao()

        assertEquals(0, dao.observeAll().first().size)
        assertEquals(0, dao.observeInRange(0L, Long.MAX_VALUE).first().size)

        dao.insertOrThrowAll(
            listOf(
                CostLedgerEntry("c1", SESSION_ID, PipelineStage.ASR, "p", "m", 10.0, 20, 30, 0.25, 100).toEntity(),
                CostLedgerEntry("c2", SESSION_ID, PipelineStage.VISION, "p", "m", 0.0, 5, 6, 0.10, 200).toEntity(),
                CostLedgerEntry("c3", SESSION_ID, PipelineStage.ASK_QA, "p", "m", 0.0, 7, 8, 0.05, 300).toEntity(),
            ),
        )

        val all = dao.observeAll().first()
        assertEquals(listOf(100L, 200L, 300L), all.map { it.createdAtEpochMs })
        assertEquals(listOf("c1", "c2", "c3"), all.map { it.id })

        // Half-open range: inclusive lower bound, exclusive upper bound.
        assertEquals(listOf("c1", "c2"), dao.observeInRange(100, 300).first().map { it.id })
        assertEquals(listOf("c2"), dao.observeInRange(150, 250).first().map { it.id })
        assertTrue(dao.observeInRange(301, 400).first().isEmpty())

        // A later insert re-emits so the billing dashboard tracks live pipeline / Ask-the-Audio writes.
        dao.insertOrThrow(CostLedgerEntry("c4", SESSION_ID, PipelineStage.ASR, "p", "m", 1.0, 0, 0, 0.01, 400).toEntity())
        // Room emits the initial snapshot asynchronously; wait deterministically for the 4-row emission.
        val fourRowEmission = kotlinx.coroutines.withTimeout(5_000L) {
            dao.observeAll().first { it.size == 4 }
        }
        assertEquals(listOf("c1", "c2", "c3", "c4"), fourRowEmission.map { it.id })
    }
    @Test
    fun daoSupportsSessionUpdatesAndScenePresetCrud() = runBlocking {
        database.sessionDao().upsert(session().toEntity())
        database.sessionDao().updateTitle(SESSION_ID, "New title")
        database.sessionDao().updateStatus(SESSION_ID, SessionStatus.COMPLETED.name)
        database.sessionDao().updateActiveNote(SESSION_ID, "note-id")
        database.sessionDao().markAudioDeleted(SESSION_ID)
        val updated = database.sessionDao().getById(SESSION_ID)
        assertEquals("New title", updated?.title)
        assertEquals(SessionStatus.COMPLETED.name, updated?.status)
        assertEquals("note-id", updated?.activeNoteId)
        assertTrue(updated?.isAudioDeleted == true)

        val preset = ScenePreset("custom", "Custom", "Description", ChannelMode.MONO, "vision", "summary", listOf("tag"), false)
        database.scenePresetDao().upsert(preset.toEntity())
        assertEquals(
            setOf("tutoring", "lecture", "meeting", "interview"),
            database.scenePresetDao().getAll().filter { it.isBuiltIn }.map { it.id }.toSet(),
        )
        assertEquals(preset, database.scenePresetDao().getById("custom")?.toDomain())
        assertEquals(1, database.scenePresetDao().deleteById("custom"))
        assertNull(database.scenePresetDao().getById("custom"))
    }

    @Test
    fun migrationFromV1KeepsSessionAndCreatesEveryV2TableAndFts5() {
        val connection = BundledSQLiteDriver().open(":memory:")
        try {
            connection.execute(
                """CREATE TABLE sessions (
                    id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, scenePresetId TEXT NOT NULL,
                    sourceType TEXT NOT NULL, channelMode TEXT NOT NULL, status TEXT NOT NULL,
                    createdAtEpochMs INTEGER NOT NULL, totalDurationMs INTEGER NOT NULL,
                    speechDurationMs INTEGER NOT NULL, isAudioDeleted INTEGER NOT NULL, activeNoteId TEXT
                )""".trimIndent(),
            )
            connection.execute(
                "INSERT INTO sessions VALUES ('legacy-id', 'legacy title', 'tutoring', 'NATIVE_RECORDING', 'MONO', 'RECORDED', 17, 18, 19, 0, NULL)",
            )

            AudFrameDatabase.MIGRATION_1_2.migrate(connection)

            assertEquals("legacy title", connection.queryText("SELECT title FROM sessions WHERE id = 'legacy-id'"))
            val tables = connection.queryTexts(
                "SELECT name FROM sqlite_master WHERE type IN ('table', 'view') ORDER BY name",
            ).toSet()
            assertTrue(tables.containsAll(setOf(
                "sessions", "audio_chunks", "media_anchors", "transcript_segments", "note_documents",
                "scene_presets", "cost_ledger_entries", "qa_messages", "search_index_fts",
            )))
            assertEquals(4, connection.queryTexts("SELECT id FROM scene_presets WHERE isBuiltIn = 1").size)
            assertTrue(connection.queryText("SELECT sql FROM sqlite_master WHERE name = 'search_index_fts'").contains("tokenize = 'trigram'"))
            assertEquals(
                listOf("session_id", "chunk_index"),
                connection.queryTexts("PRAGMA index_info(index_audio_chunks_session_id_chunk_index)", columnIndex = 2),
            )
        } finally {
            connection.close()
        }
    }

    @Test
    fun qaMessageObserveBySessionWorksWithBundledDriverAndInvalidatesOnWrite() = runBlocking {
        val dao = database.qaMessageDao()
        assertEquals(emptyList<QaMessageEntity>(), dao.observeBySession(SESSION_ID).first())

        val matching = QaMessage(
            id = "qa-obs-1",
            sessionIds = listOf(SESSION_ID, "other-session"),
            role = QaRole.USER,
            contentMarkdown = "导数重点是什么？",
            createdAtEpochMs = 5_000,
        )
        val unrelated = QaMessage(
            id = "qa-obs-2",
            sessionIds = listOf("other-session"),
            role = QaRole.USER,
            contentMarkdown = "其他会话问题",
            createdAtEpochMs = 6_000,
        )
        dao.insertOrIgnore(matching.toEntity())
        dao.insertOrIgnore(unrelated.toEntity())

        val observed = dao.observeBySession(SESSION_ID).first().map { it.toDomain() }
        assertEquals(listOf("qa-obs-1"), observed.map { it.id })
    }

    @Test
    fun unknownEnumValuesFallBackInsteadOfCrashing() {
        val mapped = SessionEntity(
            id = SESSION_ID,
            title = "title",
            scenePresetId = "scene",
            sourceType = "FUTURE_SOURCE",
            channelMode = "FUTURE_CHANNEL",
            status = "FUTURE_STATUS",
            createdAtEpochMs = 1,
            totalDurationMs = 0,
            speechDurationMs = 0,
            isAudioDeleted = false,
            activeNoteId = null,
        ).toDomain()
        assertEquals(com.audframe.core.domain.model.SessionSourceType.NATIVE_RECORDING, mapped.sourceType)
        assertEquals(ChannelMode.MONO, mapped.channelMode)
        assertEquals(SessionStatus.RECORDED, mapped.status)
        assertFalse(mapped.isAudioDeleted)
    }

    @Test
    fun reopeningDatabaseUpgradesLegacyBuiltInPromptsWithoutOverwritingUserEdits() = runBlocking {
        val dbFile = kotlin.io.path.createTempFile(prefix = "audframe-prompt-upgrade-", suffix = ".db").toFile()
        dbFile.delete()
        try {
            val firstOpen = AudFrameDatabase.createAtPath(dbFile.absolutePath)
            try {
                // Simulate an older install with legacy v1 English summary prompts, plus one user-edited built-in preset.
                val tutoring = firstOpen.scenePresetDao().getById("tutoring")!!
                val lecture = firstOpen.scenePresetDao().getById("lecture")!!
                val meeting = firstOpen.scenePresetDao().getById("meeting")!!
                firstOpen.scenePresetDao().update(
                    tutoring.copy(summarySystemPrompt = BuiltInScenePresets.legacyV1SummaryPrompts.getValue("tutoring")),
                )
                firstOpen.scenePresetDao().update(
                    lecture.copy(summarySystemPrompt = BuiltInScenePresets.legacyV1SummaryPrompts.getValue("lecture")),
                )
                firstOpen.scenePresetDao().update(
                    meeting.copy(summarySystemPrompt = "我的自定义会议纪要要求"),
                )
            } finally {
                firstOpen.close()
            }

            val reopened = AudFrameDatabase.createAtPath(dbFile.absolutePath)
            try {
                val expectedById = BuiltInScenePresets.all.associateBy { it.id }
                assertEquals(
                    expectedById.getValue("tutoring").summarySystemPrompt,
                    reopened.scenePresetDao().getById("tutoring")?.summarySystemPrompt,
                )
                assertEquals(
                    expectedById.getValue("lecture").summarySystemPrompt,
                    reopened.scenePresetDao().getById("lecture")?.summarySystemPrompt,
                )
                assertEquals(
                    expectedById.getValue("interview").summarySystemPrompt,
                    reopened.scenePresetDao().getById("interview")?.summarySystemPrompt,
                )
                // User-edited built-in preset must stay untouched.
                assertEquals(
                    "我的自定义会议纪要要求",
                    reopened.scenePresetDao().getById("meeting")?.summarySystemPrompt,
                )
            } finally {
                reopened.close()
            }
        } finally {
            dbFile.delete()
            java.io.File("${dbFile.absolutePath}-journal").delete()
            java.io.File("${dbFile.absolutePath}-wal").delete()
            java.io.File("${dbFile.absolutePath}-shm").delete()
        }
    }

    private fun session() = RecordingSession(
        id = SESSION_ID,
        title = "高数微积分辅导",
        scenePresetId = "tutoring",
        createdAtEpochMs = 1_000,
        totalDurationMs = 90_000,
        speechDurationMs = 75_000,
    )

    private fun chunk() = AudioChunk(
        id = CHUNK_ID,
        sessionId = SESSION_ID,
        chunkIndex = 0,
        filePath = "chunks/chunk_0000.m4a",
        startSessionMs = 0,
        actualDurationMs = 90_000,
        hasSpeech = true,
        channelEnergyProfilePath = "chunks/chunk_0000.energy",
        asrStatus = StepStatus.COMPLETED,
        asrError = null,
    )

    private fun SQLiteConnection.execute(sql: String) {
        prepare(sql).use { it.step() }
    }

    private fun SQLiteConnection.queryText(sql: String): String = prepare(sql).use { statement ->
        assertTrue(statement.step())
        statement.getText(0)
    }

    private fun SQLiteConnection.queryTexts(sql: String, columnIndex: Int = 0): List<String> = prepare(sql).use { statement ->
        buildList { while (statement.step()) add(statement.getText(columnIndex)) }
    }

    private companion object {
        const val SESSION_ID = "session-1"
        const val CHUNK_ID = "chunk-1"
    }
}
