package com.audframe.app.recording

import com.audframe.core.data.db.AudioChunkDao
import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toDomain
import com.audframe.core.data.db.EntityMappers.toEntity
import com.audframe.core.data.search.SearchIndexSynchronizer
import com.audframe.core.data.storage.SessionFileLayout
import com.audframe.core.domain.model.AudioChunk
import com.audframe.core.domain.model.RecordingSession
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Room-backed recording metadata with a mirrored, crash-safe manifest for M1 recovery. */
class RoomRecordingSessionStore(
    private val database: AudFrameDatabase,
    private val fileLayout: SessionFileLayout,
    private val searchIndexSynchronizer: SearchIndexSynchronizer? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val json: Json = RecordingJson.json,
) : RecordingSessionStore {

    private val sessionDao get() = database.sessionDao()
    private val chunkDao: AudioChunkDao get() = database.audioChunkDao()
    private val sessionLocks = ConcurrentHashMap<String, Mutex>()

    @Serializable
    private data class ChunksManifest(val chunks: List<AudioChunk> = emptyList())

    override suspend fun upsertSession(session: RecordingSession): Unit = withContext(ioDispatcher) {
        sessionDao.upsert(session.toEntity())
        searchIndexSynchronizer?.indexSessionTitle(session.id, session.title)
    }

    override suspend fun getSession(sessionId: String): RecordingSession? = withContext(ioDispatcher) {
        sessionDao.getById(sessionId)?.toDomain()
    }

    override suspend fun saveChunk(chunk: AudioChunk) = withContext(ioDispatcher) {
        sessionLock(chunk.sessionId).withLock {
            val merged = currentChunks(chunk.sessionId).associateBy(AudioChunk::chunkIndex).toMutableMap()
            merged[chunk.chunkIndex] = chunk
            chunkDao.upsertAtSessionIndex(chunk.toEntity())
            writeManifest(chunk.sessionId, merged.values.sortedBy(AudioChunk::chunkIndex))
        }
    }

    override suspend fun replaceSessionChunks(sessionId: String, chunks: List<AudioChunk>) = withContext(ioDispatcher) {
        sessionLock(sessionId).withLock {
            val ordered = chunks.distinctBy(AudioChunk::chunkIndex).sortedBy(AudioChunk::chunkIndex)
            if (ordered.isEmpty()) writeManifest(sessionId, emptyList())
            chunkDao.replaceSession(sessionId, ordered.map { it.toEntity() })
            writeManifest(sessionId, ordered)
        }
    }

    override suspend fun getSessionChunks(sessionId: String): List<AudioChunk> = withContext(ioDispatcher) {
        sessionLock(sessionId).withLock { currentChunks(sessionId) }
    }

    /** Imports a v1 manifest once data is requested, then keeps both representations aligned. */
    private suspend fun currentChunks(sessionId: String): List<AudioChunk> {
        val persisted = chunkDao.getBySession(sessionId).map { it.toDomain() }
        if (persisted.isNotEmpty()) {
            if (readManifest(sessionId) != persisted) writeManifest(sessionId, persisted)
            return persisted
        }

        val imported = readManifest(sessionId)
            .filter { it.sessionId == sessionId }
            .associateBy(AudioChunk::chunkIndex)
            .values
            .sortedBy(AudioChunk::chunkIndex)
        if (imported.isNotEmpty()) {
            chunkDao.upsertAll(imported.map { it.toEntity() })
            if (readManifest(sessionId) != imported) writeManifest(sessionId, imported)
        }
        return imported
    }

    private fun sessionLock(sessionId: String): Mutex = sessionLocks.getOrPut(sessionId) { Mutex() }

    private fun manifestFile(sessionId: String): File =
        File(fileLayout.chunksDir(sessionId), MANIFEST_FILE_NAME)

    private fun readManifest(sessionId: String): List<AudioChunk> {
        val file = manifestFile(sessionId)
        if (!file.isFile) return emptyList()
        return try {
            json.decodeFromString<ChunksManifest>(file.readText(Charsets.UTF_8)).chunks
        } catch (_: IOException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        } catch (_: SerializationException) {
            emptyList()
        }
    }

    private fun writeManifest(sessionId: String, chunks: List<AudioChunk>) {
        AtomicFileWriter.writeBytesAtomically(
            manifestFile(sessionId),
            json.encodeToString(ChunksManifest(chunks)).toByteArray(Charsets.UTF_8),
        )
    }

    private companion object {
        const val MANIFEST_FILE_NAME = "chunks_manifest.json"
    }
}
