package com.audframe.core.domain.audio

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavPcmParserTest {

    @Test
    fun `parses standard 16-bit PCM wav and streams all samples`() {
        val samples = shortArrayOf(0, 1000, -1000, 32_767, -32_768, 512)
        val wavBytes = buildWav(
            audioFormat = 1,
            channelCount = 1,
            sampleRate = 16_000,
            bitsPerSample = 16,
            dataBytes = shortsToLeBytes(samples),
        )

        val stream = ByteArrayInputStream(wavBytes)
        val header = WavPcmParser.parseHeader(stream)
        assertEquals(1, header.audioFormat)
        assertEquals(1, header.channelCount)
        assertEquals(16_000, header.sampleRate)
        assertEquals(16, header.bitsPerSample)
        assertEquals(samples.size * 2L, header.dataSizeBytes)

        val read = mutableListOf<Short>()
        WavPcmParser.streamSamples(stream, header, bufferSampleFrames = 2) { chunk, count ->
            for (i in 0 until count) read += chunk[i]
        }
        assertArrayEquals(samples, read.toShortArray())
    }

    @Test
    fun `skips JUNK and LIST chunks with odd padding before fmt and data`() {
        val samples = shortArrayOf(123, -456, 789, -1011)
        val wavBytes = buildWav(
            audioFormat = 1,
            channelCount = 2,
            sampleRate = 44_100,
            bitsPerSample = 16,
            dataBytes = shortsToLeBytes(samples),
            extraChunksBeforeFmt = listOf("JUNK" to byteArrayOf(1, 2, 3)), // odd length 3 -> padded to 4
            extraChunksBetweenFmtAndData = listOf("LIST" to byteArrayOf(9, 8, 7, 6, 5)), // odd length 5 -> padded to 6
            trailingChunk = "id3 " to byteArrayOf(42, 43, 44, 45),
        )

        val stream = ByteArrayInputStream(wavBytes)
        val header = WavPcmParser.parseHeader(stream)
        assertEquals(2, header.channelCount)
        assertEquals(44_100, header.sampleRate)

        val read = mutableListOf<Short>()
        WavPcmParser.streamSamples(stream, header) { chunk, count ->
            for (i in 0 until count) read += chunk[i]
        }
        assertArrayEquals(samples, read.toShortArray())
    }

    @Test
    fun `supports 8-bit 24-bit 32-bit PCM and 32-bit IEEE float conversion`() {
        // 8-bit unsigned: 0 -> -32768, 128 -> 0, 255 -> 32512
        val wav8 = buildWav(1, 1, 16_000, 8, byteArrayOf(0, 128.toByte(), 255.toByte()))
        val out8 = readAllWavSamples(wav8)
        assertArrayEquals(shortArrayOf(-32768, 0, 32512), out8)

        // 24-bit signed little-endian: 0x001000 (00, 10, 00) -> 0x0010 = 16; 0x7FFFFF (FF, FF, 7F) -> 32767
        val data24 = byteArrayOf(
            0x00, 0x10, 0x00,
            0xFF.toByte(), 0xFF.toByte(), 0x7F,
            0x00, 0x00, 0x80.toByte(),
        )
        val wav24 = buildWav(1, 1, 16_000, 24, data24)
        val out24 = readAllWavSamples(wav24)
        assertArrayEquals(shortArrayOf(16, 32_767, -32_768), out24)

        // 32-bit signed integer little-endian
        val bb32 = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0x7FFF_0000)
            .putInt(Int.MIN_VALUE)
            .putInt(100 shl 16)
        val wav32 = buildWav(1, 1, 16_000, 32, bb32.array())
        val out32 = readAllWavSamples(wav32)
        assertArrayEquals(shortArrayOf(32_767, -32_768, 100), out32)

        // 32-bit IEEE float
        val bbFloat = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(0.0f)
            .putFloat(1.0f)
            .putFloat(-1.0f)
            .putFloat(1.5f) // clamped
        val wavFloat = buildWav(3, 1, 16_000, 32, bbFloat.array())
        val outFloat = readAllWavSamples(wavFloat)
        assertArrayEquals(shortArrayOf(0, 32_767, -32_768, 32_767), outFloat)
    }

    @Test
    fun `rejects non-riff or unsupported wav encoding`() {
        assertThrows<WavParseException> {
            WavPcmParser.parseHeader(ByteArrayInputStream("NOT_A_WAV_FILE_12345".toByteArray()))
        }
        val adpcmWav = buildWav(audioFormat = 2, channelCount = 1, sampleRate = 16_000, bitsPerSample = 4, dataBytes = byteArrayOf(0, 0))
        assertThrows<WavParseException> {
            WavPcmParser.parseHeader(ByteArrayInputStream(adpcmWav))
        }
    }

    private fun readAllWavSamples(wavBytes: ByteArray): ShortArray {
        val stream = ByteArrayInputStream(wavBytes)
        val header = WavPcmParser.parseHeader(stream)
        val out = mutableListOf<Short>()
        WavPcmParser.streamSamples(stream, header) { chunk, count ->
            for (i in 0 until count) out += chunk[i]
        }
        return out.toShortArray()
    }

    private fun shortsToLeBytes(samples: ShortArray): ByteArray {
        val bb = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { bb.putShort(it) }
        return bb.array()
    }

    private fun buildWav(
        audioFormat: Int,
        channelCount: Int,
        sampleRate: Int,
        bitsPerSample: Int,
        dataBytes: ByteArray,
        extraChunksBeforeFmt: List<Pair<String, ByteArray>> = emptyList(),
        extraChunksBetweenFmtAndData: List<Pair<String, ByteArray>> = emptyList(),
        trailingChunk: Pair<String, ByteArray>? = null,
    ): ByteArray {
        val body = ByteArrayOutputStream()
        fun writeChunk(id: String, payload: ByteArray) {
            body.write(id.toByteArray(Charsets.US_ASCII))
            val lenBuf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(payload.size).array()
            body.write(lenBuf)
            body.write(payload)
            if (payload.size % 2 != 0) body.write(0)
        }

        extraChunksBeforeFmt.forEach { (id, payload) -> writeChunk(id, payload) }

        val blockAlign = channelCount * (bitsPerSample / 8)
        val byteRate = sampleRate * blockAlign
        val fmtPayload = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(audioFormat.toShort())
            .putShort(channelCount.toShort())
            .putInt(sampleRate)
            .putInt(byteRate)
            .putShort(blockAlign.toShort())
            .putShort(bitsPerSample.toShort())
            .array()
        writeChunk("fmt ", fmtPayload)

        extraChunksBetweenFmtAndData.forEach { (id, payload) -> writeChunk(id, payload) }
        writeChunk("data", dataBytes)
        trailingChunk?.let { (id, payload) -> writeChunk(id, payload) }

        val bodyBytes = body.toByteArray()
        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(4 + bodyBytes.size).array())
        out.write("WAVE".toByteArray(Charsets.US_ASCII))
        out.write(bodyBytes)
        return out.toByteArray()
    }
}
