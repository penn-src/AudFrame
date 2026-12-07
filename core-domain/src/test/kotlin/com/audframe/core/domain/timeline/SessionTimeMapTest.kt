package com.audframe.core.domain.timeline

import com.audframe.core.domain.model.AudioChunk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class SessionTimeMapTest {

    @Test
    fun `maps session offsets across more than 40 non-uniform chunks without drift`() {
        var cursor = 0L
        val chunks = (0 until 45).map { index ->
            val duration = 240_000L + (index % 7) * 64L
            chunk(index, cursor, duration).also { cursor += duration }
        }
        val map = SessionTimeMap(chunks.reversed())

        assertEquals(cursor, map.totalDurationMs)
        chunks.forEach { chunk ->
            val localOffset = chunk.actualDurationMs / 2
            val sessionOffset = chunk.startSessionMs + localOffset
            assertEquals(ChunkPosition(chunk.chunkIndex, localOffset), map.toChunkPosition(sessionOffset))
            assertEquals(sessionOffset, map.toSessionOffset(chunk.chunkIndex, localOffset))
            assertEquals(sessionOffset, map.toSessionOffsetOrNull(chunk.chunkIndex, localOffset))
        }
    }

    @Test
    fun `keeps pure silence chunks on the continuous session timeline`() {
        val chunks = listOf(
            chunk(0, 0L, 100L, hasSpeech = true),
            chunk(1, 100L, 250L, hasSpeech = false),
            chunk(2, 350L, 50L, hasSpeech = true),
        )
        val map = SessionTimeMap(chunks)

        assertEquals(3, map.chunkCount)
        assertEquals(225L, map.toSessionOffset(1, 125L))
        assertEquals(ChunkPosition(1, 125L), map.toChunkPosition(225L))
        assertEquals(400L, map.totalDurationMs)
    }

    @Test
    fun `clamps out of range offsets and rewind buffer safely`() {
        val map = SessionTimeMap(listOf(chunk(0, 0L, 60_000L), chunk(1, 60_000L, 60_000L)))

        assertEquals(ChunkPosition(0, 0L), map.toChunkPosition(-500L))
        assertEquals(ChunkPosition(1, 60_000L), map.toChunkPosition(Long.MAX_VALUE))
        assertEquals(0L, map.toSessionOffset(0, Long.MIN_VALUE))
        assertEquals(60_000L, map.toSessionOffset(0, Long.MAX_VALUE))
        assertEquals(0L, map.applyRewindBuffer(2_000L, 3_000L))
        assertEquals(57_000L, map.applyRewindBuffer(60_000L, 3_000L))
        assertEquals(119_000L, map.applyRewindBuffer(122_000L, 3_000L))
        assertEquals(60_000L, map.applyRewindBuffer(60_000L, -3_000L))
        assertEquals(0L, map.applyRewindBuffer(Long.MIN_VALUE, Long.MAX_VALUE))
        assertEquals(120_000L, map.applyRewindBuffer(Long.MAX_VALUE, 0L))
    }

    @Test
    fun `snaps pre start offsets to the first chunk and gap offsets to the next chunk`() {
        val map = SessionTimeMap(listOf(chunk(0, 100L, 10L), chunk(1, 120L, 20L)))

        assertEquals(ChunkPosition(0, 0L), map.toChunkPosition(-1L))
        assertEquals(ChunkPosition(0, 0L), map.toChunkPosition(99L))
        assertEquals(ChunkPosition(1, 0L), map.toChunkPosition(110L))
        assertEquals(ChunkPosition(1, 0L), map.toChunkPosition(115L))
        assertEquals(ChunkPosition(1, 0L), map.toChunkPosition(120L))
        assertEquals(ChunkPosition(1, 20L), map.toChunkPosition(140L))
    }

    @Test
    fun `filters zero and negative duration chunks and safely handles an empty map`() {
        val map = SessionTimeMap(listOf(
            chunk(0, 0L, 0L),
            chunk(1, 0L, -1L),
            chunk(2, 0L, 25L),
        ))
        val empty = SessionTimeMap(listOf(chunk(0, 0L, 0L), chunk(1, 0L, -5L)))

        assertEquals(1, map.chunkCount)
        assertEquals(25L, map.totalDurationMs)
        assertEquals(ChunkPosition(2, 25L), map.toChunkPosition(100L))
        assertEquals(0, empty.chunkCount)
        assertEquals(0L, empty.totalDurationMs)
        assertNull(empty.toChunkPosition(1_000L))
    }

    @Test
    fun `rejects duplicate indices and negative chunk starts`() {
        assertThrows(IllegalArgumentException::class.java) {
            SessionTimeMap(listOf(chunk(2, 0L, 10L), chunk(2, 10L, 10L)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SessionTimeMap(listOf(chunk(0, -1L, 10L)))
        }
    }

    @Test
    fun `returns null for an unknown chunk index while preserving legacy zero fallback`() {
        val map = SessionTimeMap(listOf(chunk(0, 0L, 10L)))

        assertNull(map.toSessionOffsetOrNull(99, 5L))
        assertEquals(0L, map.toSessionOffset(99, 5L))
    }

    @Test
    fun `returns null for an empty chunk list`() {
        val map = SessionTimeMap(emptyList())

        assertNull(map.toChunkPosition(1_000L))
        assertEquals(0L, map.totalDurationMs)
    }

    private fun chunk(
        index: Int,
        startMs: Long,
        durationMs: Long,
        hasSpeech: Boolean = true,
    ) = AudioChunk(
        id = "c$index",
        sessionId = "s1",
        chunkIndex = index,
        filePath = "chunks/chunk_$index.m4a",
        startSessionMs = startMs,
        actualDurationMs = durationMs,
        hasSpeech = hasSpeech,
    )
}
