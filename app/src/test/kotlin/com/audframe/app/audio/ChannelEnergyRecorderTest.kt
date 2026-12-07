package com.audframe.app.audio

import com.audframe.core.domain.audio.ChannelEnergySample
import com.audframe.core.domain.audio.DualChannelSpeakerAssigner
import com.audframe.core.domain.audio.SpeakerChannel
import com.audframe.core.domain.audio.SpeakerLabelConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class ChannelEnergyRecorderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun exact100msSingleAndMultipleFrames_writesExact4BytesPerFrameAndDecodesLosslessly() {
        val outputFile = tempFolder.newFile("chunk_0000.energy")
        val recorder = ChannelEnergyRecorder(outputFile)

        val expectedFrames = listOf(
            ChannelEnergySample(leftRms = 1_200, rightRms = 300),
            ChannelEnergySample(leftRms = 400, rightRms = 2_500),
            ChannelEnergySample(leftRms = 0, rightRms = 0),
            ChannelEnergySample(leftRms = 12_345, rightRms = 6_789),
        )

        for (expected in expectedFrames) {
            val pcm = buildConstantStereoPcm16Le(
                sampleCount = 1_600,
                leftValue = expected.leftRms.toShort(),
                rightValue = expected.rightRms.toShort(),
            )
            recorder.writeStereoPcm16(pcm)
        }

        val result = recorder.finish()
        assertTrue(result is EnergyRecordResult.Success)
        val success = result as EnergyRecordResult.Success
        assertEquals(expectedFrames.size, success.frameCount)
        assertEquals(100L, success.windowDurationMs)
        assertEquals((expectedFrames.size * ChannelEnergyProfileCodec.FRAME_BYTES).toLong(), outputFile.length())

        // Idempotent finish returns same success summary.
        assertEquals(success, recorder.finish())

        val decoded = ChannelEnergyProfileCodec.readProfile(outputFile)
        assertEquals(expectedFrames, decoded)
    }

    @Test
    fun unaligned32msVadFrameFeeds_alignsStablyTo100msWindows() {
        val outputFile = tempFolder.newFile("chunk_0001.energy")
        val recorder = ChannelEnergyRecorder(outputFile)

        // 50 frames * 512 samples = 25,600 samples = exactly 16 windows of 1,600 samples (1.6 seconds).
        val leftVal: Short = 4_000
        val rightVal: Short = 1_000
        val vadFramePcm = buildConstantStereoPcm16Le(
            sampleCount = 512,
            leftValue = leftVal,
            rightValue = rightVal,
        )

        repeat(50) {
            recorder.writeStereoPcm16(vadFramePcm)
        }

        val result = recorder.finish() as EnergyRecordResult.Success
        assertEquals(16, result.frameCount)
        assertEquals(16L * 4L, outputFile.length())

        val decoded = ChannelEnergyProfileCodec.readProfile(outputFile)
        assertEquals(16, decoded.size)
        for (sample in decoded) {
            assertEquals(4_000, sample.leftRms)
            assertEquals(1_000, sample.rightRms)
        }
    }

    @Test
    fun fullScaleMinShortSamples_clampTo32767WithoutSignedOverflow() {
        val outputFile = tempFolder.newFile("chunk_fullscale.energy")
        val recorder = ChannelEnergyRecorder(outputFile)

        // All samples = -32768 -> mathematical RMS is 32768.0, which would overflow signed Short to -32768 if unclamped.
        val pcm = buildConstantStereoPcm16Le(
            sampleCount = 1_600,
            leftValue = Short.MIN_VALUE,
            rightValue = Short.MIN_VALUE,
        )
        recorder.writeStereoPcm16(pcm)

        val result = recorder.finish() as EnergyRecordResult.Success
        assertEquals(1, result.frameCount)

        val decoded = ChannelEnergyProfileCodec.readProfile(outputFile)
        assertEquals(1, decoded.size)
        assertEquals(Short.MAX_VALUE.toInt(), decoded[0].leftRms)
        assertEquals(Short.MAX_VALUE.toInt(), decoded[0].rightRms)
    }

    @Test
    fun trailingPartialWindowUnder100ms_flushesFinalFrameOnFinish() {
        val outputFile = tempFolder.newFile("chunk_tail.energy")
        val recorder = ChannelEnergyRecorder(outputFile)

        // 1 full window (1600 samples) + 500 trailing samples (~31.25ms).
        recorder.writeStereoPcm16(buildConstantStereoPcm16Le(1_600, leftValue = 2_000, rightValue = 500))
        recorder.writeStereoPcm16(buildConstantStereoPcm16Le(500, leftValue = 900, rightValue = 3_100))

        val result = recorder.finish() as EnergyRecordResult.Success
        assertEquals(2, result.frameCount)
        assertEquals(8L, outputFile.length())

        val decoded = ChannelEnergyProfileCodec.readProfile(outputFile)
        assertEquals(
            listOf(
                ChannelEnergySample(leftRms = 2_000, rightRms = 500),
                ChannelEnergySample(leftRms = 900, rightRms = 3_100),
            ),
            decoded,
        )
    }

    @Test
    fun codecReadProfile_handlesMissingFileSmallFileTruncatedTailAndCorruptedNegativeValues() {
        val missing = tempFolder.root.resolve("does_not_exist.energy")
        assertTrue(ChannelEnergyProfileCodec.readProfile(missing).isEmpty())

        val validFrames = listOf(
            ChannelEnergySample(1_500, 600),
            ChannelEnergySample(3_200, 900),
            ChannelEnergySample(800, 4_100),
        )
        val baseFile = tempFolder.newFile("base.energy")
        val recorder = ChannelEnergyRecorder(baseFile)
        for (frame in validFrames) {
            recorder.writeStereoPcm16(
                buildConstantStereoPcm16Le(1_600, frame.leftRms.toShort(), frame.rightRms.toShort()),
            )
        }
        recorder.finish()
        val validBytes = baseFile.readBytes()

        // Test crash-truncated tails of +1, +2, and +3 trailing bytes.
        for (tailLength in 1..3) {
            val corrupted = tempFolder.newFile("truncated_$tailLength.energy").apply {
                writeBytes(validBytes + ByteArray(tailLength) { 0x7F })
            }
            val decodeResult = ChannelEnergyProfileCodec.readProfileWithStats(corrupted)
            assertEquals(validFrames, decodeResult.samples)
            assertEquals(tailLength, decodeResult.truncatedTailBytes)
            assertEquals(validFrames, ChannelEnergyProfileCodec.readProfile(corrupted))
        }

        // File shorter than 4 bytes yields empty list without error.
        val tinyFile = tempFolder.newFile("tiny.energy").apply { writeBytes(byteArrayOf(0x01, 0x02)) }
        val tinyResult = ChannelEnergyProfileCodec.readProfileWithStats(tinyFile)
        assertTrue(tinyResult.samples.isEmpty())
        assertEquals(2, tinyResult.truncatedTailBytes)

        // Corrupted negative signed Short bytes (e.g., 0x8000 = -32768) are defensively clamped to 0.
        val negativeFile = tempFolder.newFile("negative.energy").apply {
            writeBytes(byteArrayOf(0x80.toByte(), 0x00, 0xFF.toByte(), 0xFF.toByte()))
        }
        val safeSamples = ChannelEnergyProfileCodec.readProfile(negativeFile)
        assertEquals(listOf(ChannelEnergySample(leftRms = 0, rightRms = 0)), safeSamples)
    }

    @Test
    fun endToEndIntegration_teacherLeftWithCrosstalkBleed_assignsTeacherLabel() {
        val energyFile = tempFolder.newFile("chunk_lecture.energy")
        val recorder = ChannelEnergyRecorder(energyFile)

        // Simulate 2 seconds (32,000 samples) of stereo audio:
        // Teacher speaks on Left channel (~6000 peak sine) with near-field crosstalk bleed (~1500 peak) on Right (~12 dB separation).
        val totalSamples = 32_000
        val stereoBytes = ByteArray(totalSamples * 4)
        for (i in 0 until totalSamples) {
            val wave = sin(2.0 * PI * 440.0 * i / 16_000.0)
            val leftSample = (wave * 6_000.0).roundToInt().coerceIn(-32768, 32767)
            val rightSample = (wave * 1_500.0).roundToInt().coerceIn(-32768, 32767)
            val base = i * 4
            stereoBytes[base] = (leftSample and 0xFF).toByte()
            stereoBytes[base + 1] = ((leftSample ushr 8) and 0xFF).toByte()
            stereoBytes[base + 2] = (rightSample and 0xFF).toByte()
            stereoBytes[base + 3] = ((rightSample ushr 8) and 0xFF).toByte()
        }

        // Feed in realistic 512-sample (32ms) chunks as AudioRecord + VAD would.
        val chunkBytes = 512 * 4
        var offset = 0
        while (offset < stereoBytes.size) {
            val length = minOf(chunkBytes, stereoBytes.size - offset)
            recorder.writeStereoPcm16(stereoBytes, offset = offset, length = length)
            offset += length
        }

        val recordResult = recorder.finish() as EnergyRecordResult.Success
        assertEquals(20, recordResult.frameCount)

        val profile = ChannelEnergyProfileCodec.readProfile(energyFile)
        assertEquals(20, profile.size)

        val assignment = DualChannelSpeakerAssigner.assignSpeaker(
            energyProfile = profile,
            localStartMs = 0L,
            localEndMs = 2_000L,
            frameStepMs = 100L,
            labels = SpeakerLabelConfig(leftLabel = "老师", rightLabel = "学生"),
        )

        assertEquals(SpeakerChannel.LEFT, assignment.channel)
        assertEquals("老师", assignment.label)
        assertEquals(20, assignment.activeFrameCount)
        assertTrue("Expected ~12 dB dominance, got ${assignment.energyDiffDb}", assignment.energyDiffDb > 10.0)
    }

    @Test
    fun nonFourByteAlignedWrites_reassembleStereoSamplesCleanly() {
        val outputFile = tempFolder.newFile("chunk_unaligned_bytes.energy")
        val recorder = ChannelEnergyRecorder(outputFile)

        // 2 full 100ms windows = 3,200 stereo samples = 12,800 bytes fed in awkward 1/3/5/7/13-byte slices.
        val allBytes = buildConstantStereoPcm16Le(
            sampleCount = 3_200,
            leftValue = 5_555,
            rightValue = 2_222,
        )
        val slicePattern = intArrayOf(1, 3, 5, 7, 13, 19, 37)
        var cursor = 0
        var idx = 0
        while (cursor < allBytes.size) {
            val len = minOf(slicePattern[idx % slicePattern.size], allBytes.size - cursor)
            recorder.writeStereoPcm16(allBytes, offset = cursor, length = len)
            cursor += len
            idx += 1
        }

        val result = recorder.finish() as EnergyRecordResult.Success
        assertEquals(2, result.frameCount)
        assertEquals(
            listOf(
                ChannelEnergySample(5_555, 2_222),
                ChannelEnergySample(5_555, 2_222),
            ),
            ChannelEnergyProfileCodec.readProfile(outputFile),
        )
    }

    @Test
    fun emptyFinishAndAbort_behaveIdempotentlyAndSafely() {
        val emptyFile = tempFolder.root.resolve("never_written.energy")
        val emptyRecorder = ChannelEnergyRecorder(emptyFile)
        val emptyResult = emptyRecorder.finish() as EnergyRecordResult.Success
        assertEquals(0, emptyResult.frameCount)
        assertEquals(emptyResult, emptyRecorder.finish())

        val abortedFile = tempFolder.newFile("aborted.energy")
        val abortedRecorder = ChannelEnergyRecorder(abortedFile)
        abortedRecorder.writeStereoPcm16(buildConstantStereoPcm16Le(800, 1_000, 500))
        abortedRecorder.abort()
        abortedRecorder.abort() // idempotent

        val afterAbortFinish = abortedRecorder.finish()
        assertTrue(afterAbortFinish is EnergyRecordResult.Failure)

        var threwOnWrite = false
        try {
            abortedRecorder.writeStereoPcm16(buildConstantStereoPcm16Le(16, 100, 100))
        } catch (_: IllegalStateException) {
            threwOnWrite = true
        }
        assertTrue("Expected write after abort() to throw IllegalStateException", threwOnWrite)
    }

    private fun buildConstantStereoPcm16Le(
        sampleCount: Int,
        leftValue: Short,
        rightValue: Short,
    ): ByteArray {
        val bytes = ByteArray(sampleCount * 4)
        val l = leftValue.toInt()
        val r = rightValue.toInt()
        for (i in 0 until sampleCount) {
            val base = i * 4
            bytes[base] = (l and 0xFF).toByte()
            bytes[base + 1] = ((l ushr 8) and 0xFF).toByte()
            bytes[base + 2] = (r and 0xFF).toByte()
            bytes[base + 3] = ((r ushr 8) and 0xFF).toByte()
        }
        return bytes
    }
}
