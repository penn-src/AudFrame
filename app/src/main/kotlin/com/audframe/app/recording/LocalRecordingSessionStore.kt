package com.audframe.app.recording

import com.audframe.core.data.db.SessionDao
import com.audframe.core.data.db.SessionEntity
import com.audframe.core.data.storage.SessionFileLayout
import com.audframe.core.domain.model.AudioChunk
import com.audframe.core.domain.model.ChannelMode
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.SessionSourceType
import com.audframe.core.domain.model.SessionStatus
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Default [RecordingSessionStore]: sessions go to the existing Room `sessions` table, while chunk
 * metadata is atomically persisted in `sessions/{sessionId}/chunks/chunks_manifest.json`.
 *
 * The manifest is the M1.x stand-in for the M2.1 Room `AudioChunkDao`; it is crash-safe, cheap to
 * rewrite (a 4-hour session has at most ~150 chunks) and readable by the M1.5 debug screen.
 */
class LocalRecordingSessionStore(
    private val sessionDao: SessionDao,
    private val fileLayout: SessionFileLayout,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val json: Json = RecordingJson.json,
) : RecordingSessionStore {

    private val manifestLocks = ConcurrentHashMap<String, Mutex>()

    @Serializable
    private data class ChunksManifest(
        val chunks: List<AudioChunk> = emptyList(),
    )

    override suspend fun upsertSession(session: RecordingSession) {
        withContext(ioDispatcher) {
            sessionDao.upsert(session.toEntity())
        }
    }

    override suspend fun getSession(sessionId: String): RecordingSession? {
        return withContext(ioDispatcher) {
            // `SessionDao` only exposes observeAll(); taking `first()` yields a one-shot read
            // without touching :core-data (M2.1 will replace this with a keyed query).
            sessionDao.observeAll().first().firstOrNull { it.id == sessionId }?.toDomain()
        }
    }

    override suspend fun saveChunk(chunk: AudioChunk) {
        withContext(ioDispatcher) {
            manifestLock(chunk.sessionId).withLock {
                val existing = readManifest(chunk.sessionId).chunks
                val merged = existing.filter { it.chunkIndex != chunk.chunkIndex } + chunk
                writeManifest(chunk.sessionId, merged.sortedBy { it.chunkIndex })
            }
        }
    }

    override suspend fun replaceSessionChunks(sessionId: String, chunks: List<AudioChunk>) {
        withContext(ioDispatcher) {
            manifestLock(sessionId).withLock {
                writeManifest(sessionId, chunks.sortedBy { it.chunkIndex })
            }
        }
    }

    override suspend fun getSessionChunks(sessionId: String): List<AudioChunk> {
        return withContext(ioDispatcher) {
            manifestLock(sessionId).withLock {
                readManifest(sessionId).chunks
            }
        }
    }

    private fun manifestLock(sessionId: String): Mutex = manifestLocks.getOrPut(sessionId) { Mutex() }

    private fun manifestFile(sessionId: String): File =
        File(fileLayout.chunksDir(sessionId), MANIFEST_FILE_NAME)

    private fun readManifest(sessionId: String): ChunksManifest {
        val file = manifestFile(sessionId)
        if (!file.isFile) return ChunksManifest()
        return try {
            json.decodeFromString<ChunksManifest>(file.readText(Charsets.UTF_8))
        } catch (e: IOException) {
            ChunksManifest()
        } catch (e: IllegalArgumentException) {
            ChunksManifest()
        } catch (e: kotlinx.serialization.SerializationException) {
            ChunksManifest()
        }
    }

    private fun writeManifest(sessionId: String, chunks: List<AudioChunk>) {
        val file = manifestFile(sessionId)
        AtomicFileWriter.writeBytesAtomically(
            file,
            json.encodeToString(ChunksManifest(chunks)).toByteArray(Charsets.UTF_8),
        )
    }

    private fun RecordingSession.toEntity(): SessionEntity = SessionEntity(
        id = id,
        title = title,
        scenePresetId = scenePresetId,
        sourceType = sourceType.name,
        channelMode = channelMode.name,
        status = status.name,
        createdAtEpochMs = createdAtEpochMs,
        totalDurationMs = totalDurationMs,
        speechDurationMs = speechDurationMs,
        isAudioDeleted = isAudioDeleted,
        activeNoteId = activeNoteId,
    )

    private fun SessionEntity.toDomain(): RecordingSession = RecordingSession(
        id = id,
        title = title,
        scenePresetId = scenePresetId,
        sourceType = parseEnumOrDefault(sourceType, SessionSourceType.NATIVE_RECORDING),
        channelMode = parseEnumOrDefault(channelMode, ChannelMode.MONO),
        status = parseEnumOrDefault(status, SessionStatus.RECORDED),
        createdAtEpochMs = createdAtEpochMs,
        totalDurationMs = totalDurationMs,
        speechDurationMs = speechDurationMs,
        isAudioDeleted = isAudioDeleted,
        activeNoteId = activeNoteId,
    )

    private inline fun <reified T : Enum<T>> parseEnumOrDefault(raw: String, default: T): T =
        try {
            enumValueOf<T>(raw)
        } catch (_: IllegalArgumentException) {
            default
        }

    private companion object {
        const val MANIFEST_FILE_NAME: String = "chunks_manifest.json"
    }
}
