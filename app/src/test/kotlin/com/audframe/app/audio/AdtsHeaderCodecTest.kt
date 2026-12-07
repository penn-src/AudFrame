package com.audframe.app.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream

class AdtsHeaderCodecTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun createAndParseHeader_mono16kHz_roundTripsAccurately() {
        val payloadLength = 128
        val headerBytes = AdtsHeaderCodec.createHeader(
            payloadLength = payloadLength,
            sampleRate = 16_000,
            channelCount = 1,
        )

        assertEquals(7, headerBytes.size)
        val frameBytes = headerBytes + ByteArray(payloadLength)
        val parsed = AdtsHeaderCodec.parseHeader(frameBytes, offset = 0, limit = frameBytes.size)
        assertNotNull(parsed)
        val header = requireNotNull(parsed)
        assertEquals(AdtsHeaderCodec.AAC_LC_OBJECT_TYPE, header.audioObjectType)
        assertEquals(16_000, header.sampleRate)
        assertEquals(8, header.samplingFrequencyIndex)
        assertEquals(1, header.channelCount)
        assertEquals(7, header.headerLength)
        assertEquals(135, header.frameLength)
        assertEquals(128, header.payloadLength)
    }

    @Test
    fun createAndParseHeader_stereo48kHzAnd44100Hz_roundTripsAccurately() {
        val cases = listOf(
            Triple(48_000, 3, 2),
            Triple(44_100, 4, 2),
            Triple(8_000, 11, 1),
            Triple(16_000, 8, 2),
        )

        for ((sampleRate, expectedIdx, channelCount) in cases) {
            val payloadLength = 321
            val frame = buildAdtsFrame(
                payload = ByteArray(payloadLength) { (it and 0xFF).toByte() },
                sampleRate = sampleRate,
                channelCount = channelCount,
            )
            val parsed = AdtsHeaderCodec.parseHeader(frame)
            assertNotNull("Expected valid header for sampleRate=$sampleRate ch=$channelCount", parsed)
            val header = requireNotNull(parsed)
            assertEquals(sampleRate, header.sampleRate)
            assertEquals(expectedIdx, header.samplingFrequencyIndex)
            assertEquals(channelCount, header.channelCount)
            assertEquals(7, header.headerLength)
            assertEquals(payloadLength + 7, header.frameLength)
            assertEquals(payloadLength, header.payloadLength)
        }
    }

    @Test
    fun buildAudioSpecificConfig_producesExactCsd0Bytes() {
        val mono16k = AdtsHeaderCodec.buildAudioSpecificConfig(
            audioObjectType = AdtsHeaderCodec.AAC_LC_OBJECT_TYPE,
            sampleRate = 16_000,
            channelCount = 1,
        )
        assertArrayEquals(byteArrayOf(0x14, 0x08), mono16k)

        val stereo16k = AdtsHeaderCodec.buildAudioSpecificConfig(
            audioObjectType = AdtsHeaderCodec.AAC_LC_OBJECT_TYPE,
            sampleRate = 16_000,
            channelCount = 2,
        )
        assertArrayEquals(byteArrayOf(0x14, 0x10), stereo16k)

        val header = requireNotNull(
            AdtsHeaderCodec.parseHeader(
                buildAdtsFrame(ByteArray(24), sampleRate = 16_000, channelCount = 2),
            ),
        )
        assertArrayEquals(byteArrayOf(0x14, 0x10), AdtsHeaderCodec.buildAudioSpecificConfig(header))
    }

    @Test
    fun parseHeader_supports9ByteHeaderWithCrc() {
        val payloadLength = 40
        val frameLength = 9 + payloadLength
        val base = AdtsHeaderCodec.createHeader(
            payloadLength = payloadLength + 2, // same total frameLength (49)
            sampleRate = 16_000,
            channelCount = 1,
        )
        // Clear protection_absent bit (bit 0 of byte[1]) to indicate 9-byte header with 16-bit CRC.
        val withCrc = ByteArray(frameLength)
        System.arraycopy(base, 0, withCrc, 0, 7)
        withCrc[1] = (withCrc[1].toInt() and 0xFE).toByte()
        withCrc[7] = 0xAB.toByte()
        withCrc[8] = 0xCD.toByte()

        val parsed = AdtsHeaderCodec.parseHeader(withCrc)
        assertNotNull(parsed)
        val header = requireNotNull(parsed)
        assertEquals(9, header.headerLength)
        assertEquals(frameLength, header.frameLength)
        assertEquals(payloadLength, header.payloadLength)
        assertEquals(16_000, header.sampleRate)
        assertEquals(1, header.channelCount)
    }

    @Test
    fun parseHeader_rejectsInvalidSyncLayerFreqChannelAndLength() {
        val valid = buildAdtsFrame(ByteArray(32), sampleRate = 16_000, channelCount = 1)

        // Bad syncword
        val badSync = valid.copyOf().apply { this[0] = 0xFE.toByte() }
        assertNull(AdtsHeaderCodec.parseHeader(badSync))

        // Non-zero layer (bits 1..2 of byte[1])
        val badLayer = valid.copyOf().apply { this[1] = (this[1].toInt() or 0x02).toByte() }
        assertNull(AdtsHeaderCodec.parseHeader(badLayer))

        // Invalid sampling_frequency_index = 15 (0b1111)
        val badFreq = valid.copyOf().apply { this[2] = (this[2].toInt() or 0x3C).toByte() }
        assertNull(AdtsHeaderCodec.parseHeader(badFreq))

        // Invalid channel_configuration = 0
        val badChannel = valid.copyOf().apply {
            this[2] = (this[2].toInt() and 0xFE).toByte()
            this[3] = (this[3].toInt() and 0x3F).toByte()
        }
        assertNull(AdtsHeaderCodec.parseHeader(badChannel))

        // Truncated limit < frameLength
        assertNull(AdtsHeaderCodec.parseHeader(valid, offset = 0, limit = valid.size - 1))
    }

    @Test
    fun scanFrames_singleCompleteFrame_recognizedWithoutMisclassification() {
        val payload = byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55)
        val singleFrame = buildAdtsFrame(payload, sampleRate = 16_000, channelCount = 1)

        val result = AdtsHeaderCodec.scanFrames(singleFrame)
        assertEquals(1, result.validFrameCount)
        assertNotNull(result.firstHeader)
        assertEquals(0L, result.truncatedTailBytes)
        assertEquals(0L, result.skippedGarbageBytes)
        assertEquals(0L, result.frames[0].frameOffset)
        assertEquals(7L, result.frames[0].payloadOffset)
        assertEquals(payload.size, result.frames[0].header.payloadLength)
    }

    @Test
    fun scanFrames_multipleFramesAndFileScan_matchExactly() {
        val stream = ByteArrayOutputStream()
        val expectedPayloads = List(250) { index ->
            ByteArray(40 + (index % 37)) { b -> ((index + b) and 0xFF).toByte() }
        }
        for (payload in expectedPayloads) {
            stream.write(buildAdtsFrame(payload, sampleRate = 16_000, channelCount = 2))
        }
        val bytes = stream.toByteArray()

        val memoryResult = AdtsHeaderCodec.scanFrames(bytes)
        assertEquals(expectedPayloads.size, memoryResult.validFrameCount)
        assertEquals(0L, memoryResult.truncatedTailBytes)
        assertEquals(0L, memoryResult.skippedGarbageBytes)

        val file = tempFolder.newFile("multi_frame.aac").apply { writeBytes(bytes) }
        val fileResult = AdtsHeaderCodec.scanFile(file)
        assertEquals(memoryResult, fileResult)
    }

    @Test
    fun scanFrames_recoversFromTruncatedTail_1To6BytesAndHalfFrame() {
        val f1 = buildAdtsFrame(ByteArray(30) { 0x1A }, sampleRate = 16_000, channelCount = 1)
        val f2 = buildAdtsFrame(ByteArray(45) { 0x2B }, sampleRate = 16_000, channelCount = 1)
        val f3 = buildAdtsFrame(ByteArray(60) { 0x3C }, sampleRate = 16_000, channelCount = 1)

        // Tail truncated at 1..6 bytes (inside next header)
        for (tailSize in 1..6) {
            val corrupted = concat(f1, f2, f3.copyOf(tailSize))
            val result = AdtsHeaderCodec.scanFrames(corrupted)
            assertEquals("tailSize=$tailSize should keep 2 valid frames", 2, result.validFrameCount)
            assertEquals(tailSize.toLong(), result.truncatedTailBytes)
            assertEquals(0L, result.skippedGarbageBytes)
        }

        // Tail truncated mid-payload (header intact, payload cut in half)
        val halfFrameLength = 7 + 25
        val halfCorrupted = concat(f1, f2, f3.copyOf(halfFrameLength))
        val halfResult = AdtsHeaderCodec.scanFrames(halfCorrupted)
        assertEquals(2, halfResult.validFrameCount)
        assertEquals(halfFrameLength.toLong(), halfResult.truncatedTailBytes)
        assertEquals(0L, halfResult.skippedGarbageBytes)

        // Verify streaming file scan handles large file (> 64 KiB) with truncated tail identically
        val largeStream = ByteArrayOutputStream()
        repeat(1_500) { idx ->
            largeStream.write(buildAdtsFrame(ByteArray(64) { idx.toByte() }, sampleRate = 16_000, channelCount = 1))
        }
        largeStream.write(f3.copyOf(halfFrameLength))
        val largeFile = tempFolder.newFile("large_truncated.aac").apply {
            writeBytes(largeStream.toByteArray())
        }
        val largeResult = AdtsHeaderCodec.scanFile(largeFile)
        assertEquals(1_500, largeResult.validFrameCount)
        assertEquals(halfFrameLength.toLong(), largeResult.truncatedTailBytes)
        assertEquals(0L, largeResult.skippedGarbageBytes)
    }

    @Test
    fun scanFrames_resynchronizesPastLeadingAndMiddleGarbageBytes() {
        val leadingGarbage = byteArrayOf(0x00, 0x13, 0xFF.toByte(), 0xF1.toByte(), 0x55, 0x22, 0x99.toByte())
        val middleGarbage = byteArrayOf(0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte(), 0x42)
        val f1 = buildAdtsFrame(ByteArray(28) { 0x11 }, sampleRate = 16_000, channelCount = 1)
        val f2 = buildAdtsFrame(ByteArray(32) { 0x22 }, sampleRate = 16_000, channelCount = 1)
        val f3 = buildAdtsFrame(ByteArray(36) { 0x33 }, sampleRate = 16_000, channelCount = 1)
        val f4 = buildAdtsFrame(ByteArray(40) { 0x44 }, sampleRate = 16_000, channelCount = 1)

        val corrupted = concat(leadingGarbage, f1, f2, middleGarbage, f3, f4)
        val result = AdtsHeaderCodec.scanFrames(corrupted)

        assertEquals(4, result.validFrameCount)
        assertEquals((leadingGarbage.size + middleGarbage.size).toLong(), result.skippedGarbageBytes)
        assertEquals(0L, result.truncatedTailBytes)
        assertEquals(leadingGarbage.size.toLong(), result.frames[0].frameOffset)
    }

    @Test
    fun framePresentationTimeUs_isExactWithoutCumulativeDriftOverLongRecording() {
        // 16kHz: 1 frame = 1024 samples = exactly 64,000 us
        assertEquals(0L, AdtsHeaderCodec.framePresentationTimeUs(0L, 16_000))
        assertEquals(64_000L, AdtsHeaderCodec.framePresentationTimeUs(1L, 16_000))
        // 4 hours at 16kHz: 4 * 3600 * 16000 / 1024 = 225,000 frames -> exactly 14,400,000,000 us
        assertEquals(14_400_000_000L, AdtsHeaderCodec.framePresentationTimeUs(225_000L, 16_000))

        // 44.1kHz: non-integer ms per frame; verify exact integer arithmetic without rounding drift
        // 44,100 frames * 1024 samples / 44,100 Hz = exactly 1,024 seconds = 1,024,000,000 us
        assertEquals(1_024_000_000L, AdtsHeaderCodec.framePresentationTimeUs(44_100L, 44_100))
    }

    @Test(expected = IllegalArgumentException::class)
    fun createHeader_rejectsUnsupportedSampleRate() {
        AdtsHeaderCodec.createHeader(payloadLength = 32, sampleRate = 19_200, channelCount = 1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun createHeader_rejectsInvalidChannelCount() {
        AdtsHeaderCodec.createHeader(payloadLength = 32, sampleRate = 16_000, channelCount = 0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun createHeader_rejectsOversizedPayload() {
        // Max frameLength is 8191, so max payloadLength for 7-byte header is 8184.
        AdtsHeaderCodec.createHeader(payloadLength = 8_185, sampleRate = 16_000, channelCount = 1)
    }

    @Test
    fun scanFrames_emptyAndSingleTruncatedHalfFrame_handledGracefully() {
        val emptyResult = AdtsHeaderCodec.scanFrames(ByteArray(0))
        assertEquals(0, emptyResult.validFrameCount)
        assertNull(emptyResult.firstHeader)
        assertEquals(0L, emptyResult.truncatedTailBytes)
        assertEquals(0L, emptyResult.skippedGarbageBytes)

        val fullFrame = buildAdtsFrame(ByteArray(40) { 0x5A }, sampleRate = 16_000, channelCount = 1)
        val truncatedOnly = fullFrame.copyOf(20)
        val truncatedResult = AdtsHeaderCodec.scanFrames(truncatedOnly)
        assertEquals(0, truncatedResult.validFrameCount)
        assertNull(truncatedResult.firstHeader)
        assertEquals(20L, truncatedResult.truncatedTailBytes)
        assertEquals(0L, truncatedResult.skippedGarbageBytes)
    }

    @Test
    fun parseHeader_rejectsOutOfBoundsSlice() {
        val headerOnly = AdtsHeaderCodec.createHeader(payloadLength = 32, sampleRate = 16_000, channelCount = 1)
        assertNull(AdtsHeaderCodec.parseHeader(headerOnly, offset = 0, limit = headerOnly.size + 32))
        assertNull(AdtsHeaderCodec.parseHeader(headerOnly, offset = -1, limit = headerOnly.size))
    }

    @Test
    fun aacEncoderConfig_defaultsBitRateForMonoAndStereo() {
        val mono = AacEncoderConfig()
        assertEquals(16_000, mono.sampleRate)
        assertEquals(1, mono.channelCount)
        assertEquals(64_000, mono.bitRate)
        assertEquals(32, mono.flushIntervalFrames)
        assertEquals(false, mono.syncToDiskOnFlush)

        val stereo = AacEncoderConfig(channelCount = 2)
        assertEquals(96_000, stereo.bitRate)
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
        return concat(header, payload)
    }

    private fun concat(vararg arrays: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (array in arrays) {
            out.write(array)
        }
        return out.toByteArray()
    }
}
