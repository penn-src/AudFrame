package com.audframe.core.domain.timeline

import com.audframe.core.domain.model.AudioChunk

data class ChunkPosition(
    val chunkIndex: Int,
    val localOffsetMs: Long,
)

/**
 * Maps between continuous session time (`sessionOffsetMs`) and measured audio chunks.
 *
 * Chunks are ordered by index and their measured `actualDurationMs` is authoritative.
 * Values before the first chunk snap to its start. A value in a gap snaps forward to
 * the next chunk's start; values at or after the final end snap to the final chunk's end.
 * A shared boundary belongs to the chunk starting at that boundary.
 */
class SessionTimeMap(chunks: List<AudioChunk>) {

    private val sortedChunks: List<AudioChunk>

    init {
        require(chunks.map { it.chunkIndex }.distinct().size == chunks.size) {
            "chunkIndex values must be unique"
        }
        require(chunks.all { it.startSessionMs >= 0L }) {
            "startSessionMs must not be negative"
        }
        require(chunks.all { it.actualDurationMs <= Long.MAX_VALUE - it.startSessionMs }) {
            "chunk end time must fit in a Long"
        }

        sortedChunks = chunks
            .filter { it.actualDurationMs > 0L }
            .sortedBy { it.chunkIndex }

        require(sortedChunks.zipWithNext().all { (left, right) ->
            left.startSessionMs <= right.startSessionMs
        }) {
            "chunk start times must be ordered by chunkIndex"
        }
    }

    val totalDurationMs: Long = sortedChunks.lastOrNull()?.endSessionMs ?: 0L

    val chunkCount: Int
        get() = sortedChunks.size

    fun toChunkPosition(sessionOffsetMs: Long): ChunkPosition? {
        if (sortedChunks.isEmpty()) return null

        val first = sortedChunks.first()
        if (sessionOffsetMs <= first.startSessionMs) {
            return ChunkPosition(first.chunkIndex, 0L)
        }

        val last = sortedChunks.last()
        if (sessionOffsetMs >= last.endSessionMs) {
            return ChunkPosition(last.chunkIndex, last.actualDurationMs)
        }

        // Find the chunk with the greatest startSessionMs not after the target.
        var low = 0
        var high = sortedChunks.lastIndex
        var candidateIndex = 0
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (sortedChunks[mid].startSessionMs <= sessionOffsetMs) {
                candidateIndex = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }

        val candidate = sortedChunks[candidateIndex]
        if (sessionOffsetMs < candidate.endSessionMs) {
            return ChunkPosition(candidate.chunkIndex, sessionOffsetMs - candidate.startSessionMs)
        }

        val next = sortedChunks.getOrNull(candidateIndex + 1)
        return if (next != null) {
            ChunkPosition(next.chunkIndex, 0L)
        } else {
            ChunkPosition(candidate.chunkIndex, candidate.actualDurationMs)
        }
    }

    /** Returns null for an unknown chunk index; lookup and conversion are O(log N). */
    fun toSessionOffsetOrNull(chunkIndex: Int, localOffsetMs: Long): Long? {
        val chunk = findChunk(chunkIndex) ?: return null
        val clampedLocal = localOffsetMs.coerceIn(0L, chunk.actualDurationMs)
        return chunk.startSessionMs + clampedLocal
    }

    /** Keeps the legacy zero fallback for unknown chunk indices. */
    fun toSessionOffset(chunkIndex: Int, localOffsetMs: Long): Long =
        toSessionOffsetOrNull(chunkIndex, localOffsetMs) ?: 0L

    fun applyRewindBuffer(targetSessionMs: Long, rewindMs: Long): Long {
        val safeRewind = rewindMs.coerceAtLeast(0L)
        if (safeRewind > 0L && targetSessionMs < Long.MIN_VALUE + safeRewind) return 0L
        return (targetSessionMs - safeRewind).coerceIn(0L, totalDurationMs)
    }

    private fun findChunk(chunkIndex: Int): AudioChunk? {
        var low = 0
        var high = sortedChunks.lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            val chunk = sortedChunks[mid]
            when {
                chunk.chunkIndex < chunkIndex -> low = mid + 1
                chunk.chunkIndex > chunkIndex -> high = mid - 1
                else -> return chunk
            }
        }
        return null
    }
}
