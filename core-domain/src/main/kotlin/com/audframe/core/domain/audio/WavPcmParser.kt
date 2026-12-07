package com.audframe.core.domain.audio

import java.io.EOFException
import java.io.InputStream
import kotlin.math.roundToInt

class WavParseException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

data class WavHeader(
    val audioFormat: Int,
    val channelCount: Int,
    val sampleRate: Int,
    val bitsPerSample: Int,
    val blockAlign: Int,
    val dataSizeBytes: Long,
) {
    val isIeeeFloat: Boolean get() = audioFormat == FORMAT_IEEE_FLOAT
}

private const val FORMAT_PCM = 1
private const val FORMAT_IEEE_FLOAT = 3
private const val FORMAT_EXTENSIBLE = 0xFFFE

/**
 * Pure-JVM streaming RIFF/WAVE parser used as a fallback when Android `MediaExtractor` /
 * `MediaCodec` lacks an `audio/raw` decoder on certain vendor devices.
 *
 * Scans non-fixed-order chunks (`JUNK`, `LIST`, `fact`, `fmt `, `data`), handles RIFF odd-byte
 * chunk padding, and converts PCM 8/16/24/32-bit and IEEE 32-bit float into 16-bit signed PCM.
 */
object WavPcmParser {

    fun parseHeader(input: InputStream): WavHeader {
        val riffHeader = ByteArray(12)
        if (!readExact(input, riffHeader, 12)) {
            throw WavParseException("File too short to be a valid RIFF/WAVE file")
        }
        val riffId = ascii(riffHeader, 0, 4)
        val waveId = ascii(riffHeader, 8, 4)
        if (riffId != "RIFF" || waveId != "WAVE") {
            throw WavParseException("Invalid RIFF/WAVE header: $riffId / $waveId")
        }

        var fmtFound = false
        var audioFormat = 0
        var channelCount = 0
        var sampleRate = 0
        var blockAlign = 0
        var bitsPerSample = 0

        val chunkHeader = ByteArray(8)
        while (readExact(input, chunkHeader, 8)) {
            val chunkId = ascii(chunkHeader, 0, 4)
            val chunkSize = uint32Le(chunkHeader, 4)

            when (chunkId) {
                "fmt " -> {
                    if (chunkSize < 16L || chunkSize > MAX_FMT_CHUNK_BYTES) {
                        throw WavParseException("Unsupported WAVE fmt chunk size: $chunkSize")
                    }
                    val fmtBytes = ByteArray(chunkSize.toInt())
                    if (!readExact(input, fmtBytes, fmtBytes.size)) {
                        throw WavParseException("Truncated WAVE fmt chunk")
                    }
                    val rawFormat = uint16Le(fmtBytes, 0)
                    channelCount = uint16Le(fmtBytes, 2)
                    sampleRate = uint32Le(fmtBytes, 4).toInt()
                    blockAlign = uint16Le(fmtBytes, 12)
                    bitsPerSample = uint16Le(fmtBytes, 14)

                    audioFormat = if (rawFormat == FORMAT_EXTENSIBLE && fmtBytes.size >= 40) {
                        val validBits = uint16Le(fmtBytes, 18)
                        if (validBits > 0) bitsPerSample = validBits
                        uint16Le(fmtBytes, 24)
                    } else {
                        rawFormat
                    }
                    validateFormat(audioFormat, channelCount, sampleRate, bitsPerSample, blockAlign)
                    if (chunkSize % 2L != 0L) skipBytes(input, 1L)
                    fmtFound = true
                }

                "data" -> {
                    if (!fmtFound) {
                        throw WavParseException("WAVE data chunk appeared before fmt chunk")
                    }
                    return WavHeader(
                        audioFormat = audioFormat,
                        channelCount = channelCount,
                        sampleRate = sampleRate,
                        bitsPerSample = bitsPerSample,
                        blockAlign = blockAlign,
                        dataSizeBytes = chunkSize,
                    )
                }

                else -> {
                    val toSkip = chunkSize + (chunkSize % 2L)
                    skipBytes(input, toSkip)
                }
            }
        }

        throw WavParseException("Missing WAVE data chunk")
    }

    /**
     * Streams samples out of the `data` chunk right after [parseHeader] returns, invoking
     * [onSamples] with a reusable [ShortArray] and the valid sample count in each batch.
     */
    fun streamSamples(
        input: InputStream,
        header: WavHeader,
        bufferSampleFrames: Int = DEFAULT_BUFFER_FRAMES,
        onSamples: (samples: ShortArray, sampleCount: Int) -> Unit,
    ) {
        require(bufferSampleFrames > 0) { "bufferSampleFrames must be positive" }
        val bytesPerSample = header.bitsPerSample / 8
        val frameBytes = bytesPerSample * header.channelCount
        val readBuffer = ByteArray(bufferSampleFrames * frameBytes)
        val outSamples = ShortArray(bufferSampleFrames * header.channelCount)

        var remainingDataBytes = if (header.dataSizeBytes == 0xFFFF_FFFFL) Long.MAX_VALUE else header.dataSizeBytes
        var carryBytes = 0

        while (remainingDataBytes > 0L) {
            val maxToRead = minOf((readBuffer.size - carryBytes).toLong(), remainingDataBytes).toInt()
            if (maxToRead <= 0) break
            val read = input.read(readBuffer, carryBytes, maxToRead)
            if (read <= 0) break

            remainingDataBytes -= read.toLong()
            val totalBuffered = carryBytes + read
            val completeFrames = totalBuffered / frameBytes
            val consumedBytes = completeFrames * frameBytes

            if (completeFrames > 0) {
                val totalSamples = completeFrames * header.channelCount
                decodeSamples(
                    src = readBuffer,
                    sampleCount = totalSamples,
                    header = header,
                    dest = outSamples,
                )
                onSamples(outSamples, totalSamples)
            }

            carryBytes = totalBuffered - consumedBytes
            if (carryBytes > 0) {
                System.arraycopy(readBuffer, consumedBytes, readBuffer, 0, carryBytes)
            }
        }
    }

    private fun decodeSamples(
        src: ByteArray,
        sampleCount: Int,
        header: WavHeader,
        dest: ShortArray,
    ) {
        when {
            header.isIeeeFloat && header.bitsPerSample == 32 -> {
                var offset = 0
                for (i in 0 until sampleCount) {
                    val bits = int32Le(src, offset)
                    val f = Float.fromBits(bits).let { if (it.isNaN()) 0f else it.coerceIn(-1f, 1f) }
                    val scaled = if (f >= 0f) {
                        (f * 32_767f).roundToInt()
                    } else {
                        (f * 32_768f).roundToInt()
                    }
                    dest[i] = scaled.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                    offset += 4
                }
            }

            header.bitsPerSample == 8 -> {
                for (i in 0 until sampleCount) {
                    val unsigned = src[i].toInt() and 0xFF
                    dest[i] = ((unsigned - 128) shl 8).toShort()
                }
            }

            header.bitsPerSample == 16 -> {
                var offset = 0
                for (i in 0 until sampleCount) {
                    val lo = src[offset].toInt() and 0xFF
                    val hi = src[offset + 1].toInt() shl 8
                    dest[i] = (lo or hi).toShort()
                    offset += 2
                }
            }

            header.bitsPerSample == 24 -> {
                var offset = 0
                for (i in 0 until sampleCount) {
                    // Take top 16 bits of signed 24-bit little-endian sample.
                    val mid = src[offset + 1].toInt() and 0xFF
                    val hi = src[offset + 2].toInt() shl 8
                    dest[i] = (mid or hi).toShort()
                    offset += 3
                }
            }

            header.bitsPerSample == 32 -> {
                var offset = 0
                for (i in 0 until sampleCount) {
                    val v32 = int32Le(src, offset)
                    dest[i] = (v32 shr 16).toShort()
                    offset += 4
                }
            }

            else -> throw WavParseException("Unsupported WAV sample bit depth: ${header.bitsPerSample}")
        }
    }

    private fun validateFormat(
        audioFormat: Int,
        channelCount: Int,
        sampleRate: Int,
        bitsPerSample: Int,
        blockAlign: Int,
    ) {
        if (audioFormat != FORMAT_PCM && audioFormat != FORMAT_IEEE_FLOAT) {
            throw WavParseException("Unsupported WAV audioFormat=$audioFormat (only PCM / IEEE Float supported)")
        }
        if (channelCount <= 0 || sampleRate <= 0) {
            throw WavParseException("Invalid WAV channelCount=$channelCount or sampleRate=$sampleRate")
        }
        val supportedBits = if (audioFormat == FORMAT_IEEE_FLOAT) {
            bitsPerSample == 32
        } else {
            bitsPerSample == 8 || bitsPerSample == 16 || bitsPerSample == 24 || bitsPerSample == 32
        }
        if (!supportedBits) {
            throw WavParseException("Unsupported WAV bitsPerSample=$bitsPerSample for format=$audioFormat")
        }
        val minBlockAlign = channelCount * (bitsPerSample / 8)
        if (blockAlign < minBlockAlign) {
            throw WavParseException("Invalid WAV blockAlign=$blockAlign (expected >= $minBlockAlign)")
        }
    }

    private fun readExact(input: InputStream, buffer: ByteArray, length: Int): Boolean {
        var total = 0
        while (total < length) {
            val read = input.read(buffer, total, length - total)
            if (read < 0) {
                if (total == 0) return false
                throw WavParseException("Unexpected EOF while reading WAVE header", EOFException())
            }
            total += read
        }
        return true
    }

    private fun skipBytes(input: InputStream, count: Long) {
        var remaining = count
        val scratch = ByteArray(1024)
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val read = input.read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
                if (read < 0) {
                    throw WavParseException("Unexpected EOF while skipping WAVE chunk", EOFException())
                }
                remaining -= read.toLong()
            }
        }
    }

    private fun ascii(bytes: ByteArray, offset: Int, length: Int): String =
        String(bytes, offset, length, Charsets.US_ASCII)

    private fun uint16Le(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun uint32Le(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)

    private fun int32Le(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            (bytes[offset + 3].toInt() shl 24)

    private const val DEFAULT_BUFFER_FRAMES = 4096
    private const val MAX_FMT_CHUNK_BYTES = 1024L
}
