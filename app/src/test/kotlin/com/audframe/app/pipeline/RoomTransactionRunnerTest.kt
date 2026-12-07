package com.audframe.app.pipeline

import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toEntity
import com.audframe.core.domain.model.AudioChunk
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.SessionSourceType
import com.audframe.core.domain.model.SessionStatus
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class RoomTransactionRunnerTest {

    private lateinit var database: AudFrameDatabase
    private lateinit var runner: RoomTransactionRunner

    @Before
    fun setUp() {
        database = AudFrameDatabase.createInMemory()
        runner = RoomTransactionRunner(database)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `commits multiple DAO writes atomically under BundledSQLiteDriver`() = runBlocking {
        val session = RecordingSession(
            id = "tx-ok",
            title = "Bundled SQLite TX",
            scenePresetId = "tutoring",
            sourceType = SessionSourceType.IMPORTED_AUDIO,
            status = SessionStatus.RECORDED,
            createdAtEpochMs = 1_000L,
            totalDurationMs = 5_000L,
        )
        val chunk = AudioChunk(
            id = "tx-ok-c0",
            sessionId = "tx-ok",
            chunkIndex = 0,
            filePath = "chunks/chunk_0000.m4a",
            startSessionMs = 0L,
            actualDurationMs = 5_000L,
        )

        runner.inTransaction {
            database.sessionDao().insert(session.toEntity())
            database.audioChunkDao().upsertAll(listOf(chunk.toEntity()))
        }

        assertNotNull(database.sessionDao().getById("tx-ok"))
        assertEquals(1, database.audioChunkDao().getBySession("tx-ok").size)
    }

    @Test
    fun `rolls back earlier writes when transaction block throws`() = runBlocking {
        val session = RecordingSession(
            id = "tx-fail",
            title = "Should Rollback",
            scenePresetId = "lecture",
            status = SessionStatus.RECORDED,
            createdAtEpochMs = 2_000L,
        )

        val thrown = runCatching {
            runner.inTransaction {
                database.sessionDao().insert(session.toEntity())
                throw IllegalStateException("simulated failure")
            }
        }

        assertEquals(true, thrown.isFailure)
        assertNull(database.sessionDao().getById("tx-fail"))
    }
}
