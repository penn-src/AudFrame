package com.audframe.app.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File

class AacToM4aRemuxerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun remux_validAdtsStream_stripsHeadersPassesMonotonicPtsCsd0AndDeletesSource() {
        val payloads = listOf(
            byteArrayOf(0x01, 0x02, 0x03, 0x04),
            byteArrayOf(0x11, 0x12, 0x13, 0x14, 0x15, 0x16),
            byteArrayOf(0x21, 0x22, 0x23),
        )
        val rawAac = writeAdtsFile("chunk_0000.aac", payloads, sampleRate = 16_000, channelCount = 1)
        val targetM4a = File(tempFolder.root, "chunk_0000.m4a")
        val sink = FakeMuxerSink()
        val remuxer = AacToM4aRemuxer(
            muxerSinkFactory = { outFile, config ->
                sink.open(outFile, config)
                sink
            },
            durationReader = { probedFile ->
                assertEquals(targetM4a.absolutePath, probedFile.absolutePath)
                assertTrue(probedFile.exists())
                192L
            },
        )

        val result = remuxer.remux(
            rawAacFile = rawAac,
            targetM4aFile = targetM4a,
            deleteSourceOnSuccess = true,
        )

        assertTrue("Expected Success, got $result", result is RemuxResult.Success)
        val success = result as RemuxResult.Success
        assertEquals(targetM4a, success.m4aFile)
        assertEquals(192L, success.actualDurationMs)
        assertEquals(3, success.frameCount)
        assertEquals(0L, success.truncatedTailBytes)
        assertTrue(success.sourceDeleted)

        assertTrue(targetM4a.exists())
        assertFalse("Source .aac should be deleted after verified remux", rawAac.exists())
        assertFalse("Temp file should not remain", File(tempFolder.root, "chunk_0000.m4a.tmp").exists())

        val trackConfig = requireNotNull(sink.openedConfig)
        assertEquals(16_000, trackConfig.sampleRate)
        assertEquals(1, trackConfig.channelCount)
        assertArrayEquals(byteArrayOf(0x14, 0x08), trackConfig.csd0)

        assertEquals(3, sink.samples.size)
        for (index in payloads.indices) {
            assertArrayEquals(payloads[index], sink.samples[index].bytes)
            assertEquals(
                AdtsHeaderCodec.framePresentationTimeUs(index.toLong(), 16_000),
                sink.samples[index].presentationTimeUs,
            )
        }
        assertTrue(sink.finished)
        assertTrue(sink.closed)
    }

    @Test
    fun remux_usesValidCsd0OverrideAndFallsBackToFrameDurationWhenMetadataMissing() {
        val payloads = List(5) { idx -> ByteArray(20) { idx.toByte() } }
        val rawAac = writeAdtsFile("chunk_override.aac", payloads, sampleRate = 16_000, channelCount = 2)
        val targetM4a = File(tempFolder.root, "chunk_override.m4a")
        val sink = FakeMuxerSink()
        val customCsd0 = byteArrayOf(0x14, 0x10)

        val remuxer = AacToM4aRemuxer(
            muxerSinkFactory = { outFile, config ->
                sink.open(outFile, config)
                sink
            },
            durationReader = { null },
        )

        val result = remuxer.remux(
            rawAacFile = rawAac,
            targetM4aFile = targetM4a,
            csd0Override = customCsd0,
            deleteSourceOnSuccess = false,
        )

        assertTrue(result is RemuxResult.Success)
        val success = result as RemuxResult.Success
        // 5 frames * 1024 * 1000 / 16000 = 320 ms
        assertEquals(320L, success.actualDurationMs)
        assertEquals(5, success.frameCount)
        assertFalse(success.sourceDeleted)
        assertTrue("Source .aac must be preserved when deleteSourceOnSuccess=false", rawAac.exists())
        assertArrayEquals(customCsd0, requireNotNull(sink.openedConfig).csd0)
    }

    @Test
    fun remux_crashTruncatedTail_dropsTruncatedFrameAndSucceeds() {
        val f1 = buildAdtsFrame(ByteArray(24) { 0x0A }, sampleRate = 16_000, channelCount = 1)
        val f2 = buildAdtsFrame(ByteArray(28) { 0x0B }, sampleRate = 16_000, channelCount = 1)
        val truncatedF3 = buildAdtsFrame(ByteArray(40) { 0x0C }, sampleRate = 16_000, channelCount = 1)
            .copyOf(19) // 7-byte header + 12 bytes of truncated payload

        val rawAac = tempFolder.newFile("crashed.aac").apply {
            writeBytes(f1 + f2 + truncatedF3)
        }
        val targetM4a = File(tempFolder.root, "crashed.m4a")
        val sink = FakeMuxerSink()

        val remuxer = AacToM4aRemuxer(
            muxerSinkFactory = { outFile, config ->
                sink.open(outFile, config)
                sink
            },
            durationReader = { 128L },
        )

        val result = remuxer.remux(rawAac, targetM4a, deleteSourceOnSuccess = true)
        assertTrue(result is RemuxResult.Success)
        val success = result as RemuxResult.Success
        assertEquals(2, success.frameCount)
        assertEquals(19L, success.truncatedTailBytes)
        assertEquals(128L, success.actualDurationMs)
        assertTrue(success.sourceDeleted)
        assertTrue(targetM4a.exists())
        assertFalse(rawAac.exists())
    }

    @Test
    fun remux_noValidFrames_returnsNoValidFramesPreservesSourceAndCreatesNoM4a() {
        val rawAac = tempFolder.newFile("corrupt.aac").apply {
            writeBytes(byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08))
        }
        val targetM4a = File(tempFolder.root, "corrupt.m4a")
        var muxerOpened = false

        val remuxer = AacToM4aRemuxer(
            muxerSinkFactory = { _, _ ->
                muxerOpened = true
                FakeMuxerSink()
            },
            durationReader = { 100L },
        )

        val result = remuxer.remux(rawAac, targetM4a, deleteSourceOnSuccess = true)
        assertTrue(result is RemuxResult.NoValidFrames)
        val noFrames = result as RemuxResult.NoValidFrames
        assertEquals(rawAac, noFrames.rawAacFile)
        assertEquals(8L, noFrames.skippedGarbageBytes)
        assertFalse(muxerOpened)
        assertTrue("Source .aac must not be deleted on NoValidFrames", rawAac.exists())
        assertFalse(targetM4a.exists())
    }

    @Test
    fun remux_muxerThrows_cleansTmpFileAndPreservesSourceAac() {
        val rawAac = writeAdtsFile(
            "fail_mux.aac",
            listOf(ByteArray(32) { 0x44 }, ByteArray(32) { 0x55 }),
            sampleRate = 16_000,
            channelCount = 1,
        )
        val targetM4a = File(tempFolder.root, "fail_mux.m4a")
        val tmpFile = File(tempFolder.root, "fail_mux.m4a.tmp")

        val remuxer = AacToM4aRemuxer(
            muxerSinkFactory = { outFile, _ ->
                outFile.writeBytes(byteArrayOf(0x00, 0x01, 0x02))
                object : M4aMuxerSink {
                    override fun writeSample(
                        data: ByteArray,
                        offset: Int,
                        length: Int,
                        presentationTimeUs: Long,
                    ) {
                        throw IllegalStateException("Simulated MediaMuxer write failure")
                    }

                    override fun finish() = Unit
                    override fun close() = Unit
                }
            },
            durationReader = { 128L },
        )

        val result = remuxer.remux(rawAac, targetM4a, deleteSourceOnSuccess = true)
        assertTrue(result is RemuxResult.Failure)
        assertFalse(".tmp file must be cleaned up on muxer failure", tmpFile.exists())
        assertFalse("Target .m4a should not exist on muxer failure", targetM4a.exists())
        assertTrue("Source .aac must be preserved on muxer failure", rawAac.exists())
    }

    @Test
    fun remux_zeroDurationProbed_returnsFailureCleansInvalidOutputAndPreservesSource() {
        val rawAac = writeAdtsFile(
            "zero_dur.aac",
            listOf(ByteArray(32) { 0x77 }),
            sampleRate = 16_000,
            channelCount = 1,
        )
        val targetM4a = File(tempFolder.root, "zero_dur.m4a")
        val tmpFile = File(tempFolder.root, "zero_dur.m4a.tmp")
        val sink = FakeMuxerSink()

        val remuxer = AacToM4aRemuxer(
            muxerSinkFactory = { outFile, config ->
                sink.open(outFile, config)
                sink
            },
            durationReader = { 0L },
        )

        val result = remuxer.remux(rawAac, targetM4a, deleteSourceOnSuccess = true)
        assertTrue(result is RemuxResult.Failure)
        assertFalse(".tmp file must be cleaned up", tmpFile.exists())
        assertFalse("Invalid zero-duration .m4a should not be kept", targetM4a.exists())
        assertTrue("Source .aac must be preserved when duration verification fails", rawAac.exists())
    }

    @Test
    fun remux_replacesExistingTargetM4aAtomically() {
        val rawAac = writeAdtsFile(
            "replace_target.aac",
            listOf(ByteArray(24) { 0x11 }, ByteArray(24) { 0x22 }),
            sampleRate = 16_000,
            channelCount = 1,
        )
        val targetM4a = tempFolder.newFile("replace_target.m4a").apply {
            writeText("stale-m4a-content")
        }
        val sink = FakeMuxerSink()

        val remuxer = AacToM4aRemuxer(
            muxerSinkFactory = { outFile, config ->
                sink.open(outFile, config)
                sink
            },
            durationReader = { 128L },
        )

        val result = remuxer.remux(rawAac, targetM4a, deleteSourceOnSuccess = true)
        assertTrue(result is RemuxResult.Success)
        assertTrue(targetM4a.exists())
        assertEquals("FAKE_M4A_2_SAMPLES", targetM4a.readText())
        assertFalse(rawAac.exists())
    }

    @Test
    fun remux_invalidCsd0Override_fallsBackToReconstructedCsd0AndHandlesMissingSource() {
        val rawAac = writeAdtsFile(
            "bad_csd0.aac",
            listOf(ByteArray(24) { 0x33 }),
            sampleRate = 16_000,
            channelCount = 1,
        )
        val targetM4a = File(tempFolder.root, "bad_csd0.m4a")
        val sink = FakeMuxerSink()
        val remuxer = AacToM4aRemuxer(
            muxerSinkFactory = { outFile, config ->
                sink.open(outFile, config)
                sink
            },
            durationReader = { 64L },
        )

        val result = remuxer.remux(
            rawAacFile = rawAac,
            targetM4aFile = targetM4a,
            csd0Override = byteArrayOf(0x01), // invalid 1-byte override
            deleteSourceOnSuccess = false,
        )
        assertTrue(result is RemuxResult.Success)
        assertArrayEquals(byteArrayOf(0x14, 0x08), requireNotNull(sink.openedConfig).csd0)

        val missingResult = remuxer.remux(
            rawAacFile = File(tempFolder.root, "does_not_exist.aac"),
            targetM4aFile = File(tempFolder.root, "does_not_exist.m4a"),
        )
        assertTrue(missingResult is RemuxResult.Failure)
    }

    private fun writeAdtsFile(
        name: String,
        payloads: List<ByteArray>,
        sampleRate: Int,
        channelCount: Int,
    ): File {
        val out = ByteArrayOutputStream()
        for (payload in payloads) {
            out.write(buildAdtsFrame(payload, sampleRate, channelCount))
        }
        return tempFolder.newFile(name).apply { writeBytes(out.toByteArray()) }
    }

    private fun buildAdtsFrame(
        payload: ByteArray,
        sampleRate: Int,
        channelCount: Int,
    ): ByteArray {
        val header = AdtsHeaderCodec.createHeader(
            payloadLength = payload.size,
            sampleRate = sampleRate,
            channelCount = channelCount,
        )
        return header + payload
    }

    private data class CapturedSample(
        val bytes: ByteArray,
        val presentationTimeUs: Long,
    )

    private class FakeMuxerSink : M4aMuxerSink {
        var openedFile: File? = null
        var openedConfig: M4aTrackConfig? = null
        val samples = mutableListOf<CapturedSample>()
        var finished = false
        var closed = false

        fun open(outputFile: File, config: M4aTrackConfig) {
            openedFile = outputFile
            openedConfig = config
        }

        override fun writeSample(
            data: ByteArray,
            offset: Int,
            length: Int,
            presentationTimeUs: Long,
        ) {
            samples += CapturedSample(
                bytes = data.copyOfRange(offset, offset + length),
                presentationTimeUs = presentationTimeUs,
            )
        }

        override fun finish() {
            finished = true
            openedFile?.writeText("FAKE_M4A_${samples.size}_SAMPLES")
        }

        override fun close() {
            closed = true
        }
    }
}
