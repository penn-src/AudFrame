package com.audframe.app.audio

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream

/**
 * Parsed ISO/IEC 13818-7 ADTS frame header metadata.
 */
data class AdtsFrameHeader(
    val audioObjectType: Int,
    val sampleRate: Int,
    val samplingFrequencyIndex: Int,
    val channelCount: Int,
    val headerLength: Int,
    val frameLength: Int,
    val payloadLength: Int,
)

/**
 * Byte offsets and header metadata for a single validated ADTS frame within a stream or file.
 */
data class AdtsFrameSpan(
    val frameOffset: Long,
    val payloadOffset: Long,
    val header: AdtsFrameHeader,
)

/**
 * Result of fault-tolerant ADTS scanning over a byte array or file.
 */
data class AdtsScanResult(
    val frames: List<AdtsFrameSpan>,
    val firstHeader: AdtsFrameHeader?,
    val truncatedTailBytes: Long,
    val skippedGarbageBytes: Long,
) {
    val validFrameCount: Int
        get() = frames.size
}

/**
 * Pure-JVM ISO/IEC 13818-7 (ADTS) and ISO/IEC 14496-3 (AudioSpecificConfig) codec utilities.
 *
 * Designed for real-time ADTS header generation during hardware AAC encoding and fault-tolerant
 * frame scanning during chunk rollover or post-crash recovery without loading entire files into RAM.
 */
object AdtsHeaderCodec {

    const val AAC_MAIN_OBJECT_TYPE: Int = 1
    const val AAC_LC_OBJECT_TYPE: Int = 2
    const val AAC_SSR_OBJECT_TYPE: Int = 3
    const val AAC_LTP_OBJECT_TYPE: Int = 4

    const val ADTS_HEADER_SIZE_NO_CRC: Int = 7
    const val ADTS_HEADER_SIZE_WITH_CRC: Int = 9
    const val MAX_ADTS_FRAME_LENGTH: Int = 8_191
    const val AAC_LC_SAMPLES_PER_FRAME: Long = 1_024L

    private const val STREAM_WINDOW_SIZE_BYTES: Int = 64 * 1024
    private const val MIN_LOOKAHEAD_BYTES: Int = MAX_ADTS_FRAME_LENGTH * 2

    /**
     * Standard MPEG-4 sampling frequency index table (ISO/IEC 14496-3 Table 1.18).
     * Indices 13 and 14 are reserved; index 15 is explicit escape (unsupported in ADTS).
     */
    private val SAMPLE_RATES_BY_INDEX: IntArray = intArrayOf(
        96_000, // 0
        88_200, // 1
        64_000, // 2
        48_000, // 3
        44_100, // 4
        32_000, // 5
        24_000, // 6
        22_050, // 7
        16_000, // 8
        12_000, // 9
        11_025, // 10
        8_000,  // 11
        7_350,  // 12
    )

    private val INDEX_BY_SAMPLE_RATE: Map<Int, Int> = buildMap(SAMPLE_RATES_BY_INDEX.size) {
        SAMPLE_RATES_BY_INDEX.forEachIndexed { index, rate ->
            put(rate, index)
        }
    }

    /**
     * Maps a standard MPEG-4 sampling rate in Hz to its 4-bit ADTS sampling_frequency_index.
     */
    fun samplingFrequencyIndexFor(sampleRate: Int): Int {
        val index = INDEX_BY_SAMPLE_RATE[sampleRate]
        require(index != null) {
            "Unsupported MPEG-4 AAC sampleRate: $sampleRate Hz"
        }
        return index
    }

    /**
     * Maps a 4-bit ADTS sampling_frequency_index to Hz, or returns null for reserved/invalid indices.
     */
    fun sampleRateForIndex(samplingFrequencyIndex: Int): Int? {
        if (samplingFrequencyIndex !in SAMPLE_RATES_BY_INDEX.indices) {
            return null
        }
        return SAMPLE_RATES_BY_INDEX[samplingFrequencyIndex]
    }

    /**
     * Builds a standard 7-byte MPEG-4 ADTS header without CRC (`protection_absent = 1`).
     */
    fun createHeader(
        payloadLength: Int,
        sampleRate: Int,
        channelCount: Int,
        audioObjectType: Int = AAC_LC_OBJECT_TYPE,
    ): ByteArray {
        require(audioObjectType in AAC_MAIN_OBJECT_TYPE..AAC_LTP_OBJECT_TYPE) {
            "Unsupported ADTS audioObjectType: $audioObjectType (expected 1..4)"
        }
        val freqIndex = samplingFrequencyIndexFor(sampleRate)
        require(channelCount in 1..7) {
            "Unsupported ADTS channelCount: $channelCount (expected 1..7)"
        }
        require(payloadLength >= 0) {
            "payloadLength must be non-negative, got $payloadLength"
        }
        val frameLength = payloadLength + ADTS_HEADER_SIZE_NO_CRC
        require(frameLength in ADTS_HEADER_SIZE_NO_CRC..MAX_ADTS_FRAME_LENGTH) {
            "ADTS frameLength out of range ($ADTS_HEADER_SIZE_NO_CRC..$MAX_ADTS_FRAME_LENGTH): $frameLength"
        }

        val profile = audioObjectType - 1
        val header = ByteArray(ADTS_HEADER_SIZE_NO_CRC)
        // Byte 0: syncword bits 11..4 (0xFF)
        header[0] = 0xFF.toByte()
        // Byte 1: syncword bits 3..0 (0xF) | ID=0 (MPEG-4) | layer=00 | protection_absent=1
        header[1] = 0xF1.toByte()
        // Byte 2: profile (2b) | sampling_frequency_index (4b) | private_bit=0 (1b) | channel_cfg bit 2 (1b)
        header[2] = (((profile and 0x03) shl 6) or
            ((freqIndex and 0x0F) shl 2) or
            ((channelCount ushr 2) and 0x01)).toByte()
        // Byte 3: channel_cfg bits 1..0 (2b) | orig/home/copyright (4b = 0) | frame_length bits 12..11 (2b)
        header[3] = (((channelCount and 0x03) shl 6) or
            ((frameLength ushr 11) and 0x03)).toByte()
        // Byte 4: frame_length bits 10..3 (8b)
        header[4] = ((frameLength ushr 3) and 0xFF).toByte()
        // Byte 5: frame_length bits 2..0 (3b) | adts_buffer_fullness bits 10..6 (5b of 0x7FF -> 0x1F)
        header[5] = (((frameLength and 0x07) shl 5) or 0x1F).toByte()
        // Byte 6: adts_buffer_fullness bits 5..0 (6b of 0x7FF -> 0x3F) | num_raw_data_blocks=0 (2b)
        header[6] = 0xFC.toByte()
        return header
    }

    /**
     * Parses and validates an ADTS frame header at [offset] within `[offset, limit)`.
     *
     * Supports both 7-byte (`protection_absent = 1`) and 9-byte (`protection_absent = 0`) headers
     * and verifies that the complete frame (`offset + frameLength <= limit`) is present.
     */
    fun parseHeader(
        bytes: ByteArray,
        offset: Int = 0,
        limit: Int = bytes.size,
    ): AdtsFrameHeader? {
        if (offset < 0 || limit > bytes.size || offset > limit) {
            return null
        }
        val header = parseHeaderIgnoringTotalLimit(bytes, offset, limit) ?: return null
        if (offset + header.frameLength > limit) {
            return null
        }
        return header
    }

    /**
     * Reconstructs the 2-byte ISO/IEC 14496-3 AudioSpecificConfig (`csd-0`) for MediaFormat/MediaMuxer.
     *
     * Example: AAC-LC (2) + 16 kHz (8) + mono (1) -> `[0x14, 0x08]`; stereo (2) -> `[0x14, 0x10]`.
     */
    fun buildAudioSpecificConfig(
        audioObjectType: Int,
        sampleRate: Int,
        channelCount: Int,
    ): ByteArray {
        require(audioObjectType in 1..31) {
            "Unsupported audioObjectType: $audioObjectType (expected 1..31)"
        }
        val freqIndex = samplingFrequencyIndexFor(sampleRate)
        require(channelCount in 1..7) {
            "Unsupported channelCount: $channelCount (expected 1..7)"
        }
        val byte0 = ((audioObjectType and 0x1F) shl 3) or ((freqIndex ushr 1) and 0x07)
        val byte1 = ((freqIndex and 0x01) shl 7) or ((channelCount and 0x0F) shl 3)
        return byteArrayOf(byte0.toByte(), byte1.toByte())
    }

    /**
     * Overload reconstructing 2-byte `csd-0` directly from a parsed [AdtsFrameHeader].
     */
    fun buildAudioSpecificConfig(header: AdtsFrameHeader): ByteArray =
        buildAudioSpecificConfig(
            audioObjectType = header.audioObjectType,
            sampleRate = header.sampleRate,
            channelCount = header.channelCount,
        )

    /**
     * Computes deterministic frame presentation timestamp in microseconds without floating-point
     * or per-frame rounding drift.
     */
    fun framePresentationTimeUs(frameIndex: Long, sampleRate: Int): Long {
        require(frameIndex >= 0L) { "frameIndex must be non-negative, got $frameIndex" }
        require(sampleRate > 0) { "sampleRate must be positive, got $sampleRate" }
        return frameIndex * AAC_LC_SAMPLES_PER_FRAME * 1_000_000L / sampleRate
    }

    /**
     * Scans an in-memory ADTS byte buffer with fault tolerance for corrupted middle bytes and
     * crash-truncated trailing frames.
     */
    fun scanFrames(data: ByteArray): AdtsScanResult {
        val state = ScanState()
        scanWindow(
            buffer = data,
            limit = data.size,
            windowFileOffset = 0L,
            eofReached = true,
            state = state,
        )
        return state.toResult(totalBytes = data.size.toLong())
    }

    /**
     * Streams an `.aac` file through a fixed 64 KiB sliding window so long chunks can be scanned
     * and recovered without loading the entire file into memory.
     */
    fun scanFile(file: File): AdtsScanResult {
        FileInputStream(file).use { fis ->
            BufferedInputStream(fis, STREAM_WINDOW_SIZE_BYTES).use { input ->
                return scanStream(input)
            }
        }
    }

    internal fun scanStream(input: InputStream): AdtsScanResult {
        val window = ByteArray(STREAM_WINDOW_SIZE_BYTES)
        var validBytes = 0
        var windowFileOffset = 0L
        var eofReached = false
        val state = ScanState()

        while (true) {
            if (!eofReached && validBytes < window.size) {
                val filled = fillBuffer(input, window, validBytes)
                validBytes = filled.first
                eofReached = filled.second
            }

            val consumed = scanWindow(
                buffer = window,
                limit = validBytes,
                windowFileOffset = windowFileOffset,
                eofReached = eofReached,
                state = state,
            )

            if (state.stoppedAtTruncatedTail || (eofReached && consumed >= validBytes)) {
                val totalBytes = windowFileOffset + validBytes
                return state.toResult(totalBytes = totalBytes)
            }

            if (consumed > 0) {
                val remaining = validBytes - consumed
                if (remaining > 0) {
                    System.arraycopy(window, consumed, window, 0, remaining)
                }
                windowFileOffset += consumed
                validBytes = remaining
            } else if (eofReached) {
                val totalBytes = windowFileOffset + validBytes
                return state.toResult(totalBytes = totalBytes)
            }
        }
    }

    private fun fillBuffer(
        input: InputStream,
        buffer: ByteArray,
        startOffset: Int,
    ): Pair<Int, Boolean> {
        var offset = startOffset
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read < 0) {
                return offset to true
            }
            if (read == 0) {
                break
            }
            offset += read
        }
        return offset to false
    }

    private class ScanState {
        val frames = ArrayList<AdtsFrameSpan>()
        var firstHeader: AdtsFrameHeader? = null
        var inSync: Boolean = false
        var truncatedTailBytes: Long = 0L
        var skippedGarbageBytes: Long = 0L
        var stoppedAtTruncatedTail: Boolean = false
        var firstTruncatedCandidateOffset: Long = -1L

        fun toResult(totalBytes: Long): AdtsScanResult {
            var finalTruncated = truncatedTailBytes
            var finalGarbage = skippedGarbageBytes

            // If no valid frame was ever found, check whether the file ended with a truncated ADTS frame
            // rather than pure garbage.
            if (frames.isEmpty() && !stoppedAtTruncatedTail && firstTruncatedCandidateOffset >= 0L) {
                val candidateTail = totalBytes - firstTruncatedCandidateOffset
                if (candidateTail > 0L) {
                    finalTruncated = candidateTail
                    finalGarbage = firstTruncatedCandidateOffset
                }
            }

            return AdtsScanResult(
                frames = frames,
                firstHeader = firstHeader,
                truncatedTailBytes = finalTruncated,
                skippedGarbageBytes = finalGarbage,
            )
        }
    }

    private fun scanWindow(
        buffer: ByteArray,
        limit: Int,
        windowFileOffset: Long,
        eofReached: Boolean,
        state: ScanState,
    ): Int {
        var pos = 0

        while (pos < limit) {
            val remaining = limit - pos
            if (!eofReached && remaining < MIN_LOOKAHEAD_BYTES) {
                return pos
            }

            val parsed = parseHeader(buffer, pos, limit)
            if (parsed != null && isHeaderCompatible(parsed, state.firstHeader)) {
                val nextPos = pos + parsed.frameLength
                val acceptFrame = if (state.inSync) {
                    // Already locked onto a valid frame boundary; accept this frame even if
                    // corrupted bytes follow it so we don't drop the last good frame before corruption.
                    true
                } else {
                    // Acquiring or re-acquiring sync: cross-verify boundary against EOF, next frame,
                    // or a crash-truncated trailing frame.
                    when {
                        nextPos == limit && eofReached -> true
                        nextPos < limit && hasCompatibleNextFrame(buffer, nextPos, limit, parsed) -> true
                        nextPos < limit && eofReached && isTruncatedFramePrefixAt(
                            bytes = buffer,
                            offset = nextPos,
                            limit = limit,
                            reference = parsed,
                        ) -> true
                        else -> false
                    }
                }

                if (acceptFrame) {
                    val absoluteFrameOffset = windowFileOffset + pos
                    state.frames.add(
                        AdtsFrameSpan(
                            frameOffset = absoluteFrameOffset,
                            payloadOffset = absoluteFrameOffset + parsed.headerLength,
                            header = parsed,
                        ),
                    )
                    if (state.firstHeader == null) {
                        state.firstHeader = parsed
                    }
                    state.inSync = true
                    state.firstTruncatedCandidateOffset = -1L
                    pos = nextPos
                    continue
                }
            }

            // Not a complete valid frame at pos.
            if (eofReached && state.inSync) {
                // Immediately after a valid frame: if fewer than 7 bytes remain, or a valid-looking
                // ADTS header is truncated by EOF, treat the rest of the file as crash-truncated tail.
                if (remaining < ADTS_HEADER_SIZE_NO_CRC ||
                    isTruncatedFramePrefixAt(buffer, pos, limit, state.firstHeader)
                ) {
                    state.truncatedTailBytes = remaining.toLong()
                    state.stoppedAtTruncatedTail = true
                    return limit
                }
            }

            if (eofReached && !state.inSync && state.frames.isEmpty() &&
                state.firstTruncatedCandidateOffset < 0L &&
                isTruncatedFramePrefixAt(buffer, pos, limit, reference = null)
            ) {
                state.firstTruncatedCandidateOffset = windowFileOffset + pos
            }

            state.inSync = false
            state.skippedGarbageBytes += 1L
            pos += 1
        }

        return pos
    }

    private fun hasCompatibleNextFrame(
        bytes: ByteArray,
        nextPos: Int,
        limit: Int,
        reference: AdtsFrameHeader,
    ): Boolean {
        val nextHeader = parseHeader(bytes, nextPos, limit) ?: return false
        return isHeaderCompatible(nextHeader, reference)
    }

    private fun isHeaderCompatible(
        candidate: AdtsFrameHeader,
        reference: AdtsFrameHeader?,
    ): Boolean {
        if (reference == null) {
            return true
        }
        return candidate.audioObjectType == reference.audioObjectType &&
            candidate.sampleRate == reference.sampleRate &&
            candidate.channelCount == reference.channelCount
    }

    /**
     * Checks whether the bytes starting at [offset] up to [limit] match a valid ADTS frame header
     * (or prefix thereof) that was cut off before its declared frame length by EOF.
     */
    private fun isTruncatedFramePrefixAt(
        bytes: ByteArray,
        offset: Int,
        limit: Int,
        reference: AdtsFrameHeader?,
    ): Boolean {
        val available = limit - offset
        if (available <= 0) {
            return false
        }

        val b0 = bytes[offset].toInt() and 0xFF
        if (b0 != 0xFF) {
            return false
        }
        if (available == 1) {
            return true
        }

        val b1 = bytes[offset + 1].toInt() and 0xFF
        if ((b1 and 0xF0) != 0xF0) {
            return false
        }
        val layer = (b1 ushr 1) and 0x03
        if (layer != 0) {
            return false
        }
        val protectionAbsent = (b1 and 0x01) == 1
        val headerLength = if (protectionAbsent) ADTS_HEADER_SIZE_NO_CRC else ADTS_HEADER_SIZE_WITH_CRC
        if (available == 2) {
            return true
        }

        val b2 = bytes[offset + 2].toInt() and 0xFF
        val audioObjectType = ((b2 ushr 6) and 0x03) + 1
        val freqIndex = (b2 ushr 2) and 0x0F
        val sampleRate = sampleRateForIndex(freqIndex) ?: return false
        if (reference != null &&
            (audioObjectType != reference.audioObjectType || sampleRate != reference.sampleRate)
        ) {
            return false
        }
        if (available == 3) {
            return true
        }

        val b3 = bytes[offset + 3].toInt() and 0xFF
        val channelConfig = ((b2 and 0x01) shl 2) or ((b3 ushr 6) and 0x03)
        if (channelConfig !in 1..7) {
            return false
        }
        if (reference != null && channelConfig != reference.channelCount) {
            return false
        }
        if (available < 6) {
            return true
        }

        val b4 = bytes[offset + 4].toInt() and 0xFF
        val b5 = bytes[offset + 5].toInt() and 0xFF
        val frameLength = ((b3 and 0x03) shl 11) or (b4 shl 3) or ((b5 ushr 5) and 0x07)
        if (frameLength < headerLength) {
            return false
        }
        return available < headerLength || offset + frameLength > limit
    }

    private fun parseHeaderIgnoringTotalLimit(
        bytes: ByteArray,
        offset: Int,
        limit: Int,
    ): AdtsFrameHeader? {
        val available = limit - offset
        if (available < ADTS_HEADER_SIZE_NO_CRC) {
            return null
        }

        val b0 = bytes[offset].toInt() and 0xFF
        val b1 = bytes[offset + 1].toInt() and 0xFF
        if (b0 != 0xFF || (b1 and 0xF0) != 0xF0) {
            return null
        }
        val layer = (b1 ushr 1) and 0x03
        if (layer != 0) {
            return null
        }

        val protectionAbsent = (b1 and 0x01) == 1
        val headerLength = if (protectionAbsent) ADTS_HEADER_SIZE_NO_CRC else ADTS_HEADER_SIZE_WITH_CRC
        if (available < headerLength) {
            return null
        }

        val b2 = bytes[offset + 2].toInt() and 0xFF
        val b3 = bytes[offset + 3].toInt() and 0xFF
        val b4 = bytes[offset + 4].toInt() and 0xFF
        val b5 = bytes[offset + 5].toInt() and 0xFF

        val profile = (b2 ushr 6) and 0x03
        val audioObjectType = profile + 1
        val freqIndex = (b2 ushr 2) and 0x0F
        val sampleRate = sampleRateForIndex(freqIndex) ?: return null
        val channelCount = ((b2 and 0x01) shl 2) or ((b3 ushr 6) and 0x03)
        if (channelCount !in 1..7) {
            return null
        }

        val frameLength = ((b3 and 0x03) shl 11) or (b4 shl 3) or ((b5 ushr 5) and 0x07)
        if (frameLength < headerLength) {
            return null
        }

        return AdtsFrameHeader(
            audioObjectType = audioObjectType,
            sampleRate = sampleRate,
            samplingFrequencyIndex = freqIndex,
            channelCount = channelCount,
            headerLength = headerLength,
            frameLength = frameLength,
            payloadLength = frameLength - headerLength,
        )
    }
}
