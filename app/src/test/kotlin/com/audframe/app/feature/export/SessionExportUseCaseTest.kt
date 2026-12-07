package com.audframe.app.feature.export

import com.audframe.app.feature.capture.PhotoFileStore
import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toEntity
import com.audframe.core.data.storage.SessionFileLayout
import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.AudioChunk
import com.audframe.core.domain.model.CostLedgerEntry
import com.audframe.core.domain.model.MediaAnchor
import com.audframe.core.domain.model.NoteDocument
import com.audframe.core.domain.model.PipelineStage
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.TranscriptSegment
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipInputStream

class SessionExportUseCaseTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var database: AudFrameDatabase
    private lateinit var layout: SessionFileLayout
    private lateinit var photoFileStore: PhotoFileStore
    private lateinit var useCase: SessionExportUseCase
    private lateinit var exportDir: File

    private val sessionId = "session-1"
    private val photoBytes = ByteArray(20_000) { (it % 251).toByte() }

    @Before
    fun setUp() {
        database = AudFrameDatabase.createInMemory()
        layout = SessionFileLayout(temporaryFolder.newFolder("sessions"))
        photoFileStore = PhotoFileStore(layout, shortIdFactory = { "a1b2" })
        exportDir = temporaryFolder.newFolder("exports")
        useCase = SessionExportUseCase(
            database = database,
            photoFileStore = photoFileStore,
            settingsStore = null,
            ioDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
            zoneProvider = { java.time.ZoneId.of("Asia/Shanghai") },
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    // ------------------------------------------------------------------ fixtures

    private suspend fun seedSession(withNote: Boolean = true, withLedger: Boolean = true) {
        database.sessionDao().upsert(
            RecordingSession(
                id = sessionId,
                title = "高数微积分错题辅导",
                scenePresetId = "tutoring",
                createdAtEpochMs = 1_796_383_800_000L, // 2026-12-04T19:30:00+08:00
                totalDurationMs = 8_075_000L,
                speechDurationMs = 6_492_000L,
                activeNoteId = if (withNote) "note-1" else null,
            ).toEntity(),
        )
        if (withNote) {
            database.noteDocumentDao().upsert(
                NoteDocument(
                    id = "note-1",
                    sessionId = sessionId,
                    presetId = "tutoring",
                    modelUsed = "gpt-4.1",
                    createdAtEpochMs = 1_796_383_860_000L,
                    suggestedTitle = "高数微积分错题辅导",
                    markdownBody = "## 课堂概览\n\n本次辅导围绕泰勒展开展开 [00:00](audframe://seek?ms=0)。\n\n![照片#1](audframe://photo/p1)",
                ).toEntity(),
            )
        }
        database.audioChunkDao().upsert(
            AudioChunk("chunk-0", sessionId, 0, "chunks/chunk_0000.m4a", 0L, 8_075_000L).toEntity(),
        )
        database.transcriptSegmentDao().insertOrIgnoreAll(
            listOf(
                TranscriptSegment("t1", sessionId, "chunk-0", 0L, 4_000L, "老师", "第一句"),
                TranscriptSegment("t2", sessionId, "chunk-0", 5_000L, 9_000L, null, "第二句"),
            ).map { it.toEntity() },
        )
        database.mediaAnchorDao().upsertAll(
            listOf(
                MediaAnchor(
                    id = "p1", sessionId = sessionId, type = AnchorType.PHOTO, offsetMs = 1_420_000L,
                    photoRelativePath = "photos/photo_001420_a1b2.jpg",
                ),
                MediaAnchor(
                    id = "p2", sessionId = sessionId, type = AnchorType.PHOTO, offsetMs = 3_215_000L,
                    photoRelativePath = "photos/photo_003215_c3d4.jpg",
                ),
            ).map { it.toEntity() },
        )
        if (withLedger) {
            database.costLedgerDao().insertOrThrowAll(
                listOf(
                    ledger("v1", PipelineStage.VISION, "gpt-4o-mini", 0.01),
                    ledger("a1", PipelineStage.ASR, "whisper-1", 0.06),
                    ledger("l1", PipelineStage.SUMMARY_REDUCE, "gpt-4.1", 0.17),
                ).map { it.toEntity() },
            )
        }
        writePhoto("photo_001420_a1b2.jpg")
        writePhoto("photo_003215_c3d4.jpg")
    }

    private fun ledger(id: String, stage: PipelineStage, model: String, usd: Double) = CostLedgerEntry(
        id = id, sessionId = sessionId, stage = stage, providerName = "openai", modelName = model,
        promptTokens = 100, completionTokens = 50, estimatedUsd = usd, createdAtEpochMs = 1_796_383_900_000L,
    )

    private fun writePhoto(name: String) {
        val file = File(layout.photosDir(sessionId), name)
        file.parentFile?.mkdirs()
        file.writeBytes(photoBytes)
    }

    // ------------------------------------------------------------------ directory export

    @Test
    fun `directory export writes note transcript and byte-identical photos`(): Unit = runBlocking {
        seedSession()
        val sink = FileExportDirectorySink(exportDir)

        val result = useCase.exportToDirectory(sessionId, includeTranscript = true, sink = sink)

        val outcome = result.getOrThrow()
        assertEquals("AudFrame_2026-12-04_高数微积分错题辅导", outcome.folderName)
        assertEquals(2, outcome.assetCount)
        assertEquals(0, outcome.missingAssetCount)
        assertTrue(outcome.includeTranscript)

        val root = File(exportDir, outcome.folderName)
        val note = File(root, "note.md").readText()
        assertTrue(note.startsWith("---\ntitle: \"高数微积分错题辅导\"\n"))
        assertTrue(note.contains("cost_usd: 0.24"))
        assertTrue(note.contains("![照片#1](assets/photo_001420.jpg)"))
        assertTrue(note.contains("[00:00]"))
        assertFalse(note.contains("audframe://"))
        val transcript = File(root, "transcript.md").readText()
        assertTrue(transcript.contains("[00:00] **老师**：第一句"))
        assertTrue(transcript.contains("[00:05] 第二句"))
        assertTrue(transcript.contains("![照片 @ 23:40](assets/photo_001420.jpg)"))
        // Exported photos must be byte-identical to the originals on disk.
        assertTrue(photoBytes.contentEquals(File(root, "assets/photo_001420.jpg").readBytes()))
        assertTrue(photoBytes.contentEquals(File(root, "assets/photo_003215.jpg").readBytes()))
        assertFalse(File(root, "assets").listFiles().orEmpty().any { it.name.endsWith("_thumb.jpg") })
    }

    @Test
    fun `directory export into an existing folder name gets a suffix and never overwrites`(): Unit = runBlocking {
        seedSession()
        val first = useCase.exportToDirectory(sessionId, includeTranscript = true, sink = FileExportDirectorySink(exportDir)).getOrThrow()
        val second = useCase.exportToDirectory(sessionId, includeTranscript = true, sink = FileExportDirectorySink(exportDir)).getOrThrow()

        assertEquals("AudFrame_2026-12-04_高数微积分错题辅导", first.folderName)
        assertEquals("AudFrame_2026-12-04_高数微积分错题辅导_2", second.folderName)
        assertTrue(File(File(exportDir, first.folderName), "note.md").isFile)
        assertTrue(File(File(exportDir, second.folderName), "note.md").isFile)
    }

    @Test
    fun `includeTranscript false skips transcript md but still writes photos and note`() = runBlocking {
        seedSession()

        val outcome = useCase.exportToDirectory(sessionId, includeTranscript = false, sink = FileExportDirectorySink(exportDir)).getOrThrow()

        val root = File(exportDir, outcome.folderName)
        assertFalse(File(root, "transcript.md").exists())
        assertTrue(File(root, "note.md").isFile)
        assertEquals(2, outcome.assetCount)
        assertFalse(outcome.includeTranscript)
    }

    @Test
    fun `missing photo file is skipped gracefully and counted`() = runBlocking {
        seedSession()
        assertTrue(File(layout.photosDir(sessionId), "photo_003215_c3d4.jpg").delete())

        val outcome = useCase.exportToDirectory(sessionId, includeTranscript = true, sink = FileExportDirectorySink(exportDir)).getOrThrow()

        assertEquals(1, outcome.missingAssetCount)
        assertEquals(1, outcome.assetCount)
        val assets = File(File(exportDir, outcome.folderName), "assets")
        assertTrue(File(assets, "photo_001420.jpg").isFile)
        assertFalse(File(assets, "photo_003215.jpg").exists())
        assertTrue(File(File(exportDir, outcome.folderName), "note.md").isFile)
        assertFalse(File(assets.parentFile, "transcript.md").readText().contains("assets/photo_003215.jpg"))
    }

    @Test
    fun `sink cancellation is propagated unchanged`() = runBlocking {
        seedSession()
        val cancellation = CancellationException("Test cancellation")
        val sink = object : ExportDirectorySink by FileExportDirectorySink(exportDir) {
            override fun createRootFolder(folderName: String): String = throw cancellation
        }
        val thrown = try {
            useCase.exportToDirectory(sessionId, true, sink)
            null
        } catch (error: CancellationException) {
            error
        }
        // Coroutine stack-trace recovery may copy the exception across withContext.
        assertSame(cancellation, thrown?.cause ?: thrown)
    }

    @Test
    fun `unknown session returns failure with SessionMissing`() = runBlocking {
        val result = useCase.exportToDirectory("no-such-session", includeTranscript = true, sink = FileExportDirectorySink(exportDir))

        val error = result.exceptionOrNull()
        assertTrue(error is ExportException)
        assertEquals(ExportError.SessionMissing, (error as ExportException).error)
        // Nothing was written for the failed export.
        assertEquals(0, exportDir.listFiles().orEmpty().size)
    }

    @Test
    fun `session without note exports placeholder and no ledger falls back to fixture models`() = runBlocking {
        seedSession(withNote = false, withLedger = false)

        val outcome = useCase.exportToDirectory(sessionId, includeTranscript = true, sink = FileExportDirectorySink(exportDir)).getOrThrow()

        val note = File(File(exportDir, outcome.folderName), "note.md").readText()
        assertTrue(note.contains("cost_usd: 0.00"))
        assertTrue(note.contains("vision: \"offline-fixture\""))
        assertTrue(note.contains("asr: \"offline-fixture\""))
        assertTrue(note.contains("llm: \"offline-fixture\""))
        assertTrue(note.contains("这场录音还没有生成 AI 纪要"))
        assertTrue(note.contains("![照片 @ 23:40](assets/photo_001420.jpg)"))
    }

    @Test
    fun `model names come from the cost ledger`() = runBlocking {
        seedSession()

        val outcome = useCase.exportToDirectory(sessionId, includeTranscript = true, sink = FileExportDirectorySink(exportDir)).getOrThrow()

        val note = File(File(exportDir, outcome.folderName), "note.md").readText()
        assertTrue(note.contains("vision: \"gpt-4o-mini\""))
        assertTrue(note.contains("asr: \"whisper-1\""))
        assertTrue(note.contains("llm: \"gpt-4.1\""))
    }

    // ------------------------------------------------------------------ ZIP export

    @Test
    fun `active note and its LLM take precedence over newer notes and QA calls`() = runBlocking {
        seedSession()
        database.noteDocumentDao().upsert(
            NoteDocument("newer", sessionId, "tutoring", "other-llm", Long.MAX_VALUE,
                "newer", "Newer note").toEntity(),
        )
        database.costLedgerDao().insertOrThrow(
            ledger("qa", PipelineStage.ASK_QA, "qa-llm", 0.02).copy(createdAtEpochMs = Long.MAX_VALUE).toEntity(),
        )

        val outcome = useCase.exportToDirectory(sessionId, true, FileExportDirectorySink(exportDir)).getOrThrow()
        val note = File(File(exportDir, outcome.folderName), "note.md").readText()
        assertFalse(note.contains("Newer note"))
        assertFalse(note.contains("qa-llm"))
        assertTrue(note.contains("llm: \"gpt-4.1\""))
        assertTrue(note.contains("cost_usd: 0.26"))
    }

    @Test
    fun `configured secret is redacted from folder name note and transcript`() = runBlocking {
        seedSession()
        val syntheticSecret = listOf("custom", "opaque", "synthetic", "credential").joinToString("_")
        database.sessionDao().updateTitle(sessionId, "Session $syntheticSecret")
        database.transcriptSegmentDao().insertOrIgnore(
            TranscriptSegment("t3", sessionId, "chunk-0", 9_000, 10_000, null, "内容 $syntheticSecret").toEntity(),
        )
        val redacting = SessionExportUseCase(database, photoFileStore, knownSecrets = { listOf(syntheticSecret) })

        val outcome = redacting.exportToDirectory(sessionId, true, FileExportDirectorySink(exportDir)).getOrThrow()
        val directory = File(exportDir, outcome.folderName)
        assertFalse(outcome.folderName.contains(syntheticSecret))
        assertFalse(File(directory, "note.md").readText().contains(syntheticSecret))
        val transcript = File(directory, "transcript.md").readText()
        assertFalse(transcript.contains(syntheticSecret))
        assertTrue(transcript.contains("内容 REDACTED"))
    }

    @Test
    fun `zip export is fully readable by ZipInputStream with every entry intact`() = runBlocking {
        seedSession()

        val artifact = useCase.exportToZip(sessionId, includeTranscript = true, outputDir = exportDir).getOrThrow()

        assertEquals("AudFrame_2026-12-04_高数微积分错题辅导.zip", artifact.zipFile.name)
        assertEquals("AudFrame_2026-12-04_高数微积分错题辅导", artifact.folderName)
        assertEquals(2, artifact.assetCount)
        assertEquals(0, artifact.missingAssetCount)
        assertTrue(artifact.includeTranscript)
        assertTrue(artifact.zipFile.length() > 0)

        val entries = LinkedHashMap<String, ByteArray>()
        ZipInputStream(artifact.zipFile.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.isDirectory) entries[entry.name] = zip.readBytes()
            }
        }
        val prefix = "AudFrame_2026-12-04_高数微积分错题辅导/"
        assertEquals(
            setOf("${prefix}note.md", "${prefix}transcript.md", "${prefix}assets/photo_001420.jpg", "${prefix}assets/photo_003215.jpg"),
            entries.keys,
        )
        assertTrue(entries.getValue("${prefix}note.md").toString(Charsets.UTF_8).startsWith("---\n"))
        assertTrue(entries.getValue("${prefix}transcript.md").toString(Charsets.UTF_8).contains("[00:00] **老师**：第一句"))
        assertTrue(photoBytes.contentEquals(entries.getValue("${prefix}assets/photo_001420.jpg")))
        assertTrue(photoBytes.contentEquals(entries.getValue("${prefix}assets/photo_003215.jpg")))
    }

    @Test
    fun `zip export honors includeTranscript false`() = runBlocking {
        seedSession()

        val artifact = useCase.exportToZip(sessionId, includeTranscript = false, outputDir = exportDir).getOrThrow()

        assertFalse(artifact.includeTranscript)
        val names = entryNames(artifact.zipFile)
        assertFalse(names.any { it.endsWith("transcript.md") })
        assertTrue(names.any { it.endsWith("note.md") })
    }

    @Test
    fun `zip export skips a missing photo and reports it`() = runBlocking {
        seedSession()
        assertTrue(File(layout.photosDir(sessionId), "photo_003215_c3d4.jpg").delete())

        val artifact = useCase.exportToZip(sessionId, includeTranscript = true, outputDir = exportDir).getOrThrow()

        assertEquals(1, artifact.missingAssetCount)
        assertEquals(1, artifact.assetCount)
        val names = entryNames(artifact.zipFile)
        assertFalse(names.any { it.endsWith("photo_003215.jpg") })
        assertTrue(names.any { it.endsWith("photo_001420.jpg") })
        ZipInputStream(artifact.zipFile.inputStream()).use { zip ->
            val transcript = generateSequence { zip.nextEntry }.first { it.name.endsWith("/transcript.md") }
            assertFalse(transcript.isDirectory)
            assertFalse(zip.readBytes().toString(Charsets.UTF_8).contains("assets/photo_003215.jpg"))
        }
    }

    @Test
    fun `zip export for unknown session fails with SessionMissing`() = runBlocking {
        val result = useCase.exportToZip("no-such-session", includeTranscript = true, outputDir = exportDir)

        val error = result.exceptionOrNull()
        assertTrue(error is ExportException)
        assertEquals(ExportError.SessionMissing, (error as ExportException).error)
        assertEquals(0, exportDir.listFiles().orEmpty().size)
    }

    // ------------------------------------------------------------------ housekeeping

    @Test
    fun `old zips are pruned by count and age`() {
        val now = 1_800_000_000_000L
        val old = File(exportDir, "AudFrame_old.zip").apply { writeText("old"); setLastModified(now - 48L * 60 * 60 * 1_000) }
        val keepA = File(exportDir, "AudFrame_keepA.zip").apply { writeText("a"); setLastModified(now - 1_000) }
        val keepB = File(exportDir, "AudFrame_keepB.zip").apply { writeText("b"); setLastModified(now - 2_000) }

        // Budget of 3 archives: old.zip is stale anyway, keepA + keepB + the new one fit.
        ZipExportBuilder.pruneOldZips(exportDir, now, maxStaleZips = 3, maxAgeMs = ZipExportBuilder.MAX_AGE_MS)

        assertFalse(old.exists())
        assertTrue(keepA.exists())
        assertTrue(keepB.exists())
    }

    @Test
    fun `prune keeps only the newest archives within the budget`() {
        val now = 1_800_000_000_000L
        val files = (1..6).map { index ->
            File(exportDir, "AudFrame_zip$index.zip").apply { writeText("$index"); setLastModified(now - index * 1_000L) }
        }

        ZipExportBuilder.pruneOldZips(exportDir, now, maxStaleZips = 3, maxAgeMs = Long.MAX_VALUE)

        // zip1..zip2 stay (index 0 and 1 within budget 3, index 2 is the slot for the new zip).
        assertTrue(files[0].exists())
        assertTrue(files[1].exists())
        assertFalse(files[2].exists())
        assertFalse(files[5].exists())
    }

    private fun entryNames(file: File): List<String> =
        ZipInputStream(file.inputStream().buffered()).use { zip ->
            generateSequence { zip.nextEntry }.map { it.name }.toList()
        }
}
