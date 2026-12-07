package com.audframe.app.feature.importing

import com.audframe.app.feature.capture.PhotoFileStore
import com.audframe.app.feature.detail.PhotoSink
import com.audframe.app.feature.export.SessionExportUseCase
import com.audframe.app.pipeline.NoOpVisionImagePreparer
import com.audframe.app.pipeline.PipelineClients
import com.audframe.app.pipeline.PipelineOutcome
import com.audframe.app.pipeline.SequentialTransactionRunner
import com.audframe.app.pipeline.SessionPipelineRunner
import com.audframe.core.ai.fake.FixtureAiClients
import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toDomain
import com.audframe.core.data.search.SearchIndexSynchronizer
import com.audframe.core.data.search.SearchSourceType
import com.audframe.core.data.storage.SessionFileLayout
import com.audframe.core.domain.audio.PcmResampler
import com.audframe.core.domain.audio.VadSplitConfig
import com.audframe.core.domain.audio.WavPcmParser
import com.audframe.core.domain.model.AnchorType
import com.audframe.core.domain.model.ChannelMode
import com.audframe.core.domain.model.SessionSourceType
import com.audframe.core.domain.model.SessionStatus
import com.audframe.core.domain.model.StepStatus
import com.audframe.core.domain.timeline.ExifTimestampMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID
import java.util.zip.ZipFile
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class ImportAudioUseCaseTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: AudFrameDatabase
    private lateinit var sessionsRoot: File
    private lateinit var importCacheRoot: File
    private lateinit var layout: SessionFileLayout
    private lateinit var searchSynchronizer: SearchIndexSynchronizer
    private lateinit var photoFileStore: PhotoFileStore

    private val shanghai = ZoneId.of("Asia/Shanghai")

    @Before
    fun setUp() {
        database = AudFrameDatabase.createInMemory()
        sessionsRoot = tempFolder.newFolder("sessions")
        importCacheRoot = tempFolder.newFolder("imports")
        layout = SessionFileLayout(sessionsRoot)
        searchSynchronizer = SearchIndexSynchronizer(database)
        photoFileStore = PhotoFileStore(layout)
    }

    @After
    fun tearDown() {
        database.close()
    }

    private class FakeImportContentSource : ImportContentSource {
        val audioEntries = mutableMapOf<String, Pair<InspectedAudioMeta, File>>()
        val photoEntries = mutableMapOf<String, Pair<String, ExifTimestampMetadata>>()

        override suspend fun inspectAudio(uriString: String): InspectedAudioMeta {
            return audioEntries[uriString]?.first
                ?: throw IllegalArgumentException("Missing fake audio for $uriString")
        }

        override suspend fun copyAudioToFile(uriString: String, targetFile: File): Long {
            val sourceFile = audioEntries[uriString]?.second
                ?: throw IllegalArgumentException("Missing fake audio file for $uriString")
            targetFile.parentFile?.mkdirs()
            sourceFile.copyTo(targetFile, overwrite = true)
            return targetFile.length()
        }

        override suspend fun enrichAudioTimestampIfMissing(copiedFile: File, currentLastModifiedMs: Long?): Long? =
            currentLastModifiedMs

        override suspend fun copyPhotoAndReadExif(
            uriString: String,
            targetPhotoFile: File,
            targetThumbFile: File,
        ): InspectedPhotoCopy {
            val (name, exif) = photoEntries[uriString]
                ?: throw IllegalArgumentException("Missing fake photo for $uriString")
            targetPhotoFile.parentFile?.mkdirs()
            targetPhotoFile.writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()))
            targetThumbFile.parentFile?.mkdirs()
            targetThumbFile.writeBytes(byteArrayOf(1, 2, 3))
            return InspectedPhotoCopy(
                displayName = name,
                exifMetadata = exif,
                stagedSourceFile = targetPhotoFile,
                previewThumbFile = targetThumbFile,
            )
        }
    }

    private class EnergyThresholdVadDetector : Mono16kVadFrameDetector {
        override fun speechProbability(frame512: ShortArray): Float {
            var peak = 0
            for (sample in frame512) {
                val a = abs(sample.toInt())
                if (a > peak) peak = a
            }
            return if (peak > 1_000) 0.92f else 0.02f
        }

        override fun reset() = Unit
        override fun close() = Unit
    }

    private class TestChunkPcmEncoder : ChunkPcmEncoder {
        private var totalPcmBytes = 0L

        override fun writePcm16Le(pcmBytes: ByteArray, length: Int) {
            totalPcmBytes += length.toLong()
        }

        override fun finishAndRemux(targetM4aFile: File): ChunkEncodeOutcome {
            if (totalPcmBytes <= 0L) return ChunkEncodeOutcome.NoValidFrames
            val totalSamples = totalPcmBytes / 2L
            val durationMs = (totalSamples * 1_000L / PcmResampler.TARGET_SAMPLE_RATE).coerceAtLeast(1L)
            targetM4aFile.parentFile?.mkdirs()
            targetM4aFile.writeBytes(byteArrayOf(0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70))
            return ChunkEncodeOutcome.Success(durationMs)
        }

        override fun abort() = Unit
    }

    /** JVM test decoder that exercises the real WavPcmParser + PcmResampler pipeline. */
    private val wavStreamTestDecoder = AudioStreamDecoder { sourceFile, _, resampler, onProgress, onFrame ->
        BufferedInputStream(FileInputStream(sourceFile), 32 * 1024).use { input ->
            val header = WavPcmParser.parseHeader(input)
            val bytesPerFrame = header.channelCount * (header.bitsPerSample / 8)
            val totalFrames = (header.dataSizeBytes / bytesPerFrame).coerceAtLeast(1L)
            var processed = 0L
            WavPcmParser.streamSamples(input, header) { samples, sampleCount ->
                processed += sampleCount / header.channelCount
                resampler.push(samples, sampleCount, header.channelCount, header.sampleRate) { frame ->
                    onFrame(frame, PcmResampler.FRAME_SAMPLES)
                }
                onProgress(processed.toFloat() / totalFrames.toFloat(), processed * 1_000L / header.sampleRate)
            }
        }
        resampler.flushFinalFrame()?.let { tail -> onFrame(tail.frame, tail.validSampleCount) }
    }

    private fun testPhotoSink(): PhotoSink = PhotoSink { sessionId, offsetMs, jpegBytes, _ ->
        val relative = photoFileStore.photoRelativePath(offsetMs, UUID.randomUUID().toString().take(8))
        val target = photoFileStore.photoFileFor(sessionId, relative)
        target.parentFile?.mkdirs()
        target.writeBytes(jpegBytes)
        val thumb = photoFileStore.thumbnailFileFor(sessionId, relative)
        thumb.writeBytes(byteArrayOf(1, 2))
        relative
    }

    private fun buildUseCase(
        contentSource: FakeImportContentSource,
        photoSink: PhotoSink = testPhotoSink(),
        vadSplitConfig: VadSplitConfig = VadSplitConfig(),
        clockEpochMs: Long = 1_796_400_000_000L,
    ): ImportSessionUseCase {
        val importer = ExternalAudioImporter(
            contentSource = contentSource,
            sessionFileLayout = layout,
            importCacheRootDir = importCacheRoot,
            vadSplitConfig = vadSplitConfig,
            vadDetectorFactory = { EnergyThresholdVadDetector() },
            chunkEncoderFactory = { _ -> TestChunkPcmEncoder() },
            streamDecoder = wavStreamTestDecoder,
            ioDispatcher = Dispatchers.Unconfined,
        )
        return ImportSessionUseCase(
            database = database,
            searchIndexSynchronizer = searchSynchronizer,
            sessionFileLayout = layout,
            audioImporter = importer,
            contentSource = contentSource,
            photoSink = photoSink,
            transactionRunner = SequentialTransactionRunner(),
            clock = { clockEpochMs },
            zoneIdProvider = { shanghai },
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    @Test
    fun `imports 5-minute WAV with VAD split and EXIF-aligned photos then runs full Fixture pipeline and export`() = runBlocking {
        // 310 seconds @ 16 kHz mono: 0..241s tone -> 241..243s silence -> 243..310s tone
        val totalSeconds = 310
        val wavFile = File(tempFolder.root, "tutoring_5min.wav")
        writeMultiSegmentWav(
            file = wavFile,
            sampleRate = 16_000,
            segments = listOf(
                241 to true,  // > 240s soft limit
                2 to false,   // 2000ms silence >= 600ms -> triggers SPLIT_ON_SILENCE
                67 to true,   // second chunk ~67s
            ),
        )

        val audioEnd = ZonedDateTime.of(2026, 12, 4, 20, 5, 10, 0, shanghai).toInstant().toEpochMilli()
        val contentSource = FakeImportContentSource().apply {
            audioEntries["content://audio/tutoring"] = InspectedAudioMeta(
                displayName = "高数微积分导入课.wav",
                mimeType = "audio/wav",
                sizeBytes = wavFile.length(),
                lastModifiedEpochMs = audioEnd,
            ) to wavFile

            // Photo 1: 90s into the 310s recording -> EXIF auto-aligned to 90_000ms
            photoEntries["content://photo/1"] = "board1.jpg" to ExifTimestampMetadata(
                dateTimeOriginal = "2026:12:04 20:01:30",
                offsetTimeOriginal = "+08:00",
            )
            // Photo 2: no EXIF -> defaults to 0ms, then manually adjusted to 260_000ms
            photoEntries["content://photo/2"] = "board2.jpg" to ExifTimestampMetadata()
        }

        val useCase = buildUseCase(contentSource)
        val progressEvents = mutableListOf<ImportAudioProgress>()
        val audioResult = useCase.stageAudio("content://audio/tutoring") { progressEvents += it }
        assertTrue(audioResult is AudioImportResult.Success)
        val stagedAudio = (audioResult as AudioImportResult.Success).staged

        assertTrue("Expected at least 2 chunks across 5+ min audio", stagedAudio.chunks.size >= 2)
        assertTrue(progressEvents.isNotEmpty())
        assertEquals(1.0f, progressEvents.last().fraction)
        assertEquals(stagedAudio.chunks.sumOf { it.actualDurationMs }, stagedAudio.totalDurationMs)
        assertEquals(totalSeconds * 1_000L, stagedAudio.totalDurationMs)
        assertTrue(stagedAudio.speechDurationMs > 290_000L)
        // Temporary copied source audio is deleted immediately after chunk encoding.
        assertFalse(File(stagedAudio.stagingImportDir, "source.wav").exists())

        val stagedPhotos = useCase.stagePhotos(
            stagedAudio = stagedAudio,
            photoUris = listOf("content://photo/1", "content://photo/2"),
        )
        assertEquals(2, stagedPhotos.size)
        assertTrue(stagedPhotos[0].matchedByExif)
        assertEquals(90_000L, stagedPhotos[0].offsetMs)
        assertFalse(stagedPhotos[1].matchedByExif)
        assertEquals(0L, stagedPhotos[1].offsetMs)

        // User drags slider on Photo 2 to 260_000ms.
        val adjustedPhotos = listOf(
            stagedPhotos[0],
            stagedPhotos[1].copy(offsetMs = 260_000L, manuallyAdjusted = true),
        )

        val committed = useCase.commitImport(
            stagedAudio = stagedAudio,
            title = "高数微积分外部导入",
            scenePresetId = "tutoring",
            photos = adjustedPhotos,
        ).getOrThrow()

        assertEquals(SessionSourceType.IMPORTED_AUDIO, committed.session.sourceType)
        assertEquals(ChannelMode.MONO, committed.session.channelMode)
        assertEquals(SessionStatus.RECORDED, committed.session.status)
        assertEquals(stagedAudio.totalDurationMs, committed.session.totalDurationMs)
        assertFalse(stagedAudio.stagingImportDir.exists())

        val dbSession = database.sessionDao().getById(committed.session.id)!!.toDomain()
        assertEquals(SessionSourceType.IMPORTED_AUDIO, dbSession.sourceType)
        val dbChunks = database.audioChunkDao().getBySession(committed.session.id).map { it.toDomain() }
        assertEquals(stagedAudio.chunks.size, dbChunks.size)
        dbChunks.forEach { chunk ->
            assertTrue(File(layout.sessionDir(committed.session.id), chunk.filePath).isFile)
        }

        val dbAnchors = database.mediaAnchorDao().getBySession(committed.session.id).map { it.toDomain() }
        assertEquals(2, dbAnchors.size)
        assertEquals(listOf(90_000L, 260_000L), dbAnchors.map { it.offsetMs })
        dbAnchors.forEach { anchor ->
            assertEquals(AnchorType.PHOTO, anchor.type)
            assertNotNull(layout.originalPhotoForExport(committed.session.id, anchor.photoRelativePath!!))
        }

        // FTS5 search indexes title immediately.
        val titleHits = searchSynchronizer.search("外部导入")
        assertTrue(titleHits.any { it.sessionId == committed.session.id && it.sourceType == SearchSourceType.TITLE })

        // End-to-end Offline Fixture pipeline + Markdown ZIP export.
        val fixtures = FixtureAiClients()
        val runner = SessionPipelineRunner(
            database = database,
            searchIndexSynchronizer = searchSynchronizer,
            clients = PipelineClients(fixtures, fixtures, fixtures),
            imagePreparer = NoOpVisionImagePreparer(),
            transactionRunner = SequentialTransactionRunner(),
            sessionFileLayout = layout,
        )
        val outcome = runner.runFullPipeline(committed.session.id)
        assertEquals(PipelineOutcome.Completed, outcome)

        val completedSession = database.sessionDao().getById(committed.session.id)!!.toDomain()
        assertEquals(SessionStatus.COMPLETED, completedSession.status)
        assertNotNull(completedSession.activeNoteId)
        assertTrue(database.mediaAnchorDao().getBySession(committed.session.id).all { it.visionStatus == StepStatus.COMPLETED.name })
        assertTrue(database.audioChunkDao().getBySession(committed.session.id).all { it.asrStatus == StepStatus.COMPLETED.name })

        val exportOutDir = tempFolder.newFolder("exports")
        val exporter = SessionExportUseCase(database, photoFileStore, ioDispatcher = Dispatchers.Unconfined)
        val zipOutcome = exporter.exportToZip(committed.session.id, includeTranscript = true, outputDir = exportOutDir).getOrThrow()
        assertEquals(2, zipOutcome.assetCount)
        assertEquals(0, zipOutcome.missingAssetCount)

        ZipFile(zipOutcome.zipFile).use { zip ->
            val fileEntries = zip.entries().toList().filterNot { it.isDirectory }.map { it.name }
            assertTrue(fileEntries.any { it.endsWith("/note.md") })
            assertTrue(fileEntries.any { it.endsWith("/transcript.md") })
            assertEquals(2, fileEntries.count { "/assets/" in it && it.endsWith(".jpg") })
        }
    }

    @Test
    fun `resamples 44100hz stereo WAV and marks silent-only audio as hasSpeech false`() = runBlocking {
        val wavFile = File(tempFolder.root, "silent_44k_stereo.wav")
        writeMultiSegmentWav(
            file = wavFile,
            sampleRate = 44_100,
            channelCount = 2,
            segments = listOf(4 to false),
        )
        val contentSource = FakeImportContentSource().apply {
            audioEntries["content://audio/silent"] = InspectedAudioMeta(
                displayName = "silent.wav",
                mimeType = "audio/wav",
                sizeBytes = wavFile.length(),
                lastModifiedEpochMs = null,
            ) to wavFile
        }
        val useCase = buildUseCase(contentSource)
        val staged = (useCase.stageAudio("content://audio/silent") as AudioImportResult.Success).staged
        assertEquals(1, staged.chunks.size)
        assertFalse(staged.chunks[0].hasSpeech)
        assertEquals(0L, staged.speechDurationMs)
        assertTrue(staged.totalDurationMs in 3_950L..4_050L)

        // Reference time unknown -> photo defaults to 0ms.
        contentSource.photoEntries["content://photo/x"] = "p.jpg" to ExifTimestampMetadata("2026:12:04 10:00:00")
        val photos = useCase.stagePhotos(staged, listOf("content://photo/x"))
        assertFalse(photos[0].matchedByExif)
        assertEquals(0L, photos[0].offsetMs)
    }

    @Test
    fun `unsupported format and commit failure or cancellation roll back without orphan files or DB rows`() = runBlocking {
        val txtFile = File(tempFolder.root, "notes.txt").apply { writeText("hello") }
        val contentSource = FakeImportContentSource().apply {
            audioEntries["content://bad/txt"] = InspectedAudioMeta("notes.txt", "text/plain", 5L, null) to txtFile
        }
        val useCase = buildUseCase(contentSource)
        val unsupported = useCase.stageAudio("content://bad/txt")
        assertTrue(unsupported is AudioImportResult.Failure)
        assertEquals(ImportFailureReason.UNSUPPORTED_FORMAT, (unsupported as AudioImportResult.Failure).reason)
        assertTrue(sessionsRoot.listFiles().isNullOrEmpty())

        // Valid WAV followed by failing PhotoSink -> must clean up session dir, staging dir, and DB.
        val wavFile = File(tempFolder.root, "ok.wav")
        writeMultiSegmentWav(wavFile, sampleRate = 16_000, segments = listOf(3 to true))
        contentSource.audioEntries["content://audio/ok"] = InspectedAudioMeta("ok.wav", "audio/wav", wavFile.length(), null) to wavFile
        contentSource.photoEntries["content://photo/fail"] = "fail.jpg" to ExifTimestampMetadata()

        val failingUseCase = buildUseCase(
            contentSource = contentSource,
            photoSink = PhotoSink { _, _, _, _ -> throw IllegalStateException("disk full") },
        )
        val staged = (failingUseCase.stageAudio("content://audio/ok") as AudioImportResult.Success).staged
        val photos = failingUseCase.stagePhotos(staged, listOf("content://photo/fail"))
        val commitResult = failingUseCase.commitImport(staged, "Should Rollback", "meeting", photos)
        assertTrue(commitResult.isFailure)
        assertFalse(File(sessionsRoot, staged.sessionId).exists())
        assertFalse(staged.stagingImportDir.exists())
        assertEquals(null, database.sessionDao().getById(staged.sessionId))

        // CancellationException during commit must rethrow and still clean up.
        val cancellingUseCase = buildUseCase(
            contentSource = contentSource,
            photoSink = PhotoSink { _, _, _, _ -> throw CancellationException("user cancelled") },
        )
        val staged2 = (cancellingUseCase.stageAudio("content://audio/ok") as AudioImportResult.Success).staged
        val photos2 = cancellingUseCase.stagePhotos(staged2, listOf("content://photo/fail"))
        var cancelledCaught = false
        try {
            cancellingUseCase.commitImport(staged2, "Cancel", "meeting", photos2)
        } catch (_: CancellationException) {
            cancelledCaught = true
        }
        assertTrue(cancelledCaught)
        assertFalse(File(sessionsRoot, staged2.sessionId).exists())
        assertFalse(staged2.stagingImportDir.exists())
    }

    private fun writeMultiSegmentWav(
        file: File,
        sampleRate: Int,
        channelCount: Int = 1,
        segments: List<Pair<Int, Boolean>>,
    ) {
        val totalFrames = segments.sumOf { it.first * sampleRate }
        val dataBytesCount = totalFrames * channelCount * 2
        val header = ByteArrayOutputStream().apply {
            write("RIFF".toByteArray(Charsets.US_ASCII))
            write(int32Le(36 + dataBytesCount))
            write("WAVE".toByteArray(Charsets.US_ASCII))
            write("fmt ".toByteArray(Charsets.US_ASCII))
            write(int32Le(16))
            write(int16Le(1))
            write(int16Le(channelCount))
            write(int32Le(sampleRate))
            write(int32Le(sampleRate * channelCount * 2))
            write(int16Le(channelCount * 2))
            write(int16Le(16))
            write("data".toByteArray(Charsets.US_ASCII))
            write(int32Le(dataBytesCount))
        }.toByteArray()

        FileOutputStream(file).use { out ->
            out.write(header)
            val oneSecondBuf = ByteArray(sampleRate * channelCount * 2)
            for ((seconds, isSpeech) in segments) {
                for (s in 0 until seconds) {
                    if (!isSpeech) {
                        oneSecondBuf.fill(0)
                    } else {
                        var cursor = 0
                        for (i in 0 until sampleRate) {
                            val sample = (sin(2.0 * PI * 440.0 * i / sampleRate) * 12_000.0).toInt().toShort()
                            val lo = (sample.toInt() and 0xFF).toByte()
                            val hi = ((sample.toInt() ushr 8) and 0xFF).toByte()
                            for (ch in 0 until channelCount) {
                                oneSecondBuf[cursor++] = lo
                                oneSecondBuf[cursor++] = hi
                            }
                        }
                    }
                    out.write(oneSecondBuf)
                }
            }
        }
    }

    private fun int16Le(v: Int): ByteArray =
        ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(v.toShort()).array()

    private fun int32Le(v: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
}
