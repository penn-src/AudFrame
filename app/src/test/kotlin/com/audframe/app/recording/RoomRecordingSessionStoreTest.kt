package com.audframe.app.recording

import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toDomain
import com.audframe.core.data.storage.SessionFileLayout
import com.audframe.core.domain.model.AudioChunk
import com.audframe.core.domain.model.RecordingSession
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RoomRecordingSessionStoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private var database: AudFrameDatabase? = null

    @After
    fun tearDown() {
        database?.close()
    }

    @Test
    fun importsV1ManifestAndTreatsRoomAsAuthoritativeAfterReplacement() = runBlocking {
        val db = AudFrameDatabase.createInMemory().also { database = it }
        val layout = SessionFileLayout(temporaryFolder.newFolder("sessions"))
        val store = RoomRecordingSessionStore(db, layout)
        store.upsertSession(session())
        val legacyChunk = chunk(id = "legacy-chunk", path = "chunks/chunk_0000.m4a")
        val manifest = manifestFile(layout)
        manifest.writeText(RecordingJson.json.encodeToString(Manifest(listOf(legacyChunk))))

        assertEquals(listOf(legacyChunk), store.getSessionChunks(SESSION_ID))
        assertEquals(legacyChunk, db.audioChunkDao().getById(legacyChunk.id)?.toDomain())

        val replacement = chunk(id = "replacement-chunk", path = "chunks/replacement.m4a")
        store.replaceSessionChunks(SESSION_ID, listOf(replacement))
        manifest.writeText(RecordingJson.json.encodeToString(Manifest(listOf(legacyChunk))))

        assertEquals(listOf(replacement), store.getSessionChunks(SESSION_ID))
        assertEquals(
            listOf(replacement),
            RecordingJson.json.decodeFromString<Manifest>(manifest.readText()).chunks,
        )
    }

    @Test
    fun replacingChunkAtSameIndexRemovesConflictingIdAndMirrorsManifest() = runBlocking {
        val db = AudFrameDatabase.createInMemory().also { database = it }
        val layout = SessionFileLayout(temporaryFolder.newFolder("sessions"))
        val store = RoomRecordingSessionStore(db, layout)
        store.upsertSession(session())
        store.saveChunk(chunk(id = "old-id", path = "chunks/old.m4a"))
        val replacement = chunk(id = "new-id", path = "chunks/new.m4a")

        store.saveChunk(replacement)

        assertEquals(listOf(replacement), store.getSessionChunks(SESSION_ID))
        assertTrue(db.audioChunkDao().getById("old-id") == null)
        assertEquals(listOf(replacement), RecordingJson.json.decodeFromString<Manifest>(manifestFile(layout).readText()).chunks)
    }

    private fun manifestFile(layout: SessionFileLayout): File =
        File(layout.chunksDir(SESSION_ID), "chunks_manifest.json")

    private fun session() = RecordingSession(
        id = SESSION_ID,
        title = "Session title",
        scenePresetId = "tutoring",
        createdAtEpochMs = 1_000,
    )

    private fun chunk(id: String, path: String) = AudioChunk(
        id = id,
        sessionId = SESSION_ID,
        chunkIndex = 0,
        filePath = path,
        startSessionMs = 0,
        actualDurationMs = 1_000,
    )

    @Serializable
    private data class Manifest(val chunks: List<AudioChunk>)

    private companion object {
        const val SESSION_ID = "recording-session"
    }
}
