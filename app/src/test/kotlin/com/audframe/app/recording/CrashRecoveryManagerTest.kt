package com.audframe.app.recording

import com.audframe.app.audio.RemuxResult
import com.audframe.core.data.storage.SessionFileLayout
import com.audframe.core.domain.model.AudioChunk
import com.audframe.core.domain.model.RecordingSession
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.ConcurrentHashMap

class CrashRecoveryManagerTest {
    @get:Rule val temp = TemporaryFolder()
    private val sessions = ConcurrentHashMap<String, RecordingSession>()
    private val chunks = ConcurrentHashMap<String, List<AudioChunk>>()
    private val store = object : RecordingSessionStore {
        override suspend fun upsertSession(session: RecordingSession) { sessions[session.id] = session }
        override suspend fun getSession(sessionId: String) = sessions[sessionId]
        override suspend fun saveChunk(chunk: AudioChunk) { chunks[chunk.sessionId] = chunks[chunk.sessionId].orEmpty() + chunk }
        override suspend fun replaceSessionChunks(sessionId: String, chunks: List<AudioChunk>) { this@CrashRecoveryManagerTest.chunks[sessionId] = chunks }
        override suspend fun getSessionChunks(sessionId: String) = chunks[sessionId].orEmpty()
    }
    private val adapter = object : RecordingRecoveryAdapter {
        override fun remux(source: File, target: File): RemuxResult {
            if (source.readText() == "bad") return RemuxResult.NoValidFrames(source, 0, 3)
            val duration = source.readText().toLong()
            target.writeText("m4a")
            source.delete()
            return RemuxResult.Success(target, duration, 10, 7, true)
        }
        override fun readDurationMs(m4a: File): Long? = when (m4a.name) {
            "chunk_0000.m4a" -> 1_000L
            "chunk_0001.m4a" -> 2_000L
            else -> null
        }
    }

    private fun manager(): CrashRecoveryManager {
        val layout = SessionFileLayout(temp.root)
        return CrashRecoveryManager(temp.root, layout, RecordingCheckpointStore(layout), store, adapter)
    }
    private fun checkpoint(id: String, index: Int) = RecordingCheckpoint(id, "title", "scene",
        com.audframe.core.domain.model.ChannelMode.MONO, 16_000, 1, index,
        RecordingFormat.chunkRelativePath(index, "aac"), null, 0, 123, 456, index)

    @Test fun `m4a and truncated aac recover continuous authoritative timeline`() = runTest {
        val layout = SessionFileLayout(temp.root)
        layout.m4aChunkFile("s", 0).writeText("m4a")
        layout.rawAacChunkFile("s", 1).writeText("2000")
        layout.energyProfileFile("s", 1).writeBytes(byteArrayOf(0, 1, 2, 3, 4))
        RecordingCheckpointStore(layout).write(checkpoint("s", 1))
        val report = manager().recoverAll()
        assertEquals(1, report.recoveredSessions); assertEquals(2, report.recoveredChunkCount)
        assertEquals(3_000L, report.totalRecoveredDurationMs); assertEquals(8L, report.discardedTruncatedBytes)
        assertEquals(listOf(0L, 1_000L), chunks["s"]?.map { it.startSessionMs })
        assertEquals(3_000L, sessions["s"]?.totalDurationMs)
        assertFalse(layout.rawAacChunkFile("s", 1).exists()); assertFalse(layout.checkpointFile("s").exists())
    }

    @Test fun `orphan aac is recovered without checkpoint`() = runTest {
        val layout = SessionFileLayout(temp.root)
        layout.rawAacChunkFile("orphan", 0).writeText("1000")
        val report = manager().recoverAll()
        assertEquals(1, report.recoveredSessions); assertEquals(1_000L, sessions["orphan"]?.totalDurationMs)
    }

    @Test fun `invalid aac is retained and reported without crash`() = runTest {
        val layout = SessionFileLayout(temp.root)
        layout.rawAacChunkFile("bad", 0).writeText("bad")
        RecordingCheckpointStore(layout).write(checkpoint("bad", 0))
        val report = manager().recoverAll()
        assertEquals(1, report.failures.size); assertEquals(0, report.recoveredSessions)
        assertTrue(layout.rawAacChunkFile("bad", 0).exists())
        assertEquals(com.audframe.core.domain.model.SessionStatus.FAILED, sessions["bad"]?.status)
    }

    @Test fun `partially recoverable session preserves failure and checkpoint for retry`() = runTest {
        val layout = SessionFileLayout(temp.root)
        layout.m4aChunkFile("partial", 0).writeText("m4a")
        layout.rawAacChunkFile("partial", 1).writeText("bad")
        RecordingCheckpointStore(layout).write(checkpoint("partial", 1))
        val report = manager().recoverAll()
        assertEquals(1, report.recoveredSessions)
        assertEquals(1, report.recoveredChunkCount)
        assertEquals(1_000L, report.totalRecoveredDurationMs)
        assertEquals(1, report.failures.size)
        assertEquals(com.audframe.core.domain.model.SessionStatus.RECORDED, sessions["partial"]?.status)
        assertTrue(layout.rawAacChunkFile("partial", 1).exists())
        assertTrue(layout.checkpointFile("partial").exists())
    }

    @Test fun `corrupt checkpoint still recovers existing valid m4a`() = runTest {
        val layout = SessionFileLayout(temp.root)
        layout.m4aChunkFile("corrupt", 0).writeText("m4a")
        layout.checkpointFile("corrupt").writeText("not-json")
        val report = manager().recoverAll()
        assertEquals(1, report.recoveredSessions)
        assertEquals(1_000L, report.totalRecoveredDurationMs)
        assertTrue(report.failures.isEmpty())
        assertFalse(layout.checkpointFile("corrupt").exists())
    }

    @Test fun `remuxed m4a removes leftover aac so next startup skips the session`() = runTest {
        val layout = SessionFileLayout(temp.root)
        layout.m4aChunkFile("leftover", 0).writeText("m4a")
        layout.rawAacChunkFile("leftover", 0).writeText("orphaned source")
        RecordingCheckpointStore(layout).write(checkpoint("leftover", 0))

        val recovery = manager()
        val first = recovery.recoverAll()
        val second = recovery.recoverAll()

        assertEquals(1, first.recoveredSessions)
        assertFalse(layout.rawAacChunkFile("leftover", 0).exists())
        assertEquals(0, second.recoveredSessions)
    }

    @Test fun `concurrent calls recover the same session once`() = runTest {
        val layout = SessionFileLayout(temp.root)
        layout.rawAacChunkFile("once", 0).writeText("1000")
        RecordingCheckpointStore(layout).write(checkpoint("once", 0))
        val recovery = manager()
        val reports = listOf(async { recovery.recoverAll() }, async { recovery.recoverAll() }).awaitAll()
        assertEquals(listOf(0, 1), reports.map { it.recoveredSessions }.sorted())
        assertEquals(1, chunks["once"]?.size)
    }
}
