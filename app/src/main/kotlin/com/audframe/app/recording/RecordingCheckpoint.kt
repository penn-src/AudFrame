package com.audframe.app.recording

import com.audframe.core.data.storage.SessionFileLayout
import com.audframe.core.domain.model.ChannelMode
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Heartbeat describing the active (still open) chunk of a recording session.
 *
 * `chunkStartSessionMs` is resolved from preceding remuxed container durations before each
 * checkpoint is atomically written. Recovery still rebuilds the complete timeline from M4A files.
 */
@Serializable
data class RecordingCheckpoint(
    val sessionId: String,
    val title: String,
    val scenePresetId: String,
    val channelMode: ChannelMode,
    val sampleRate: Int,
    val channelCount: Int,
    val chunkIndex: Int,
    val rawAacRelativePath: String,
    val energyProfileRelativePath: String?,
    val chunkStartSessionMs: Long,
    val sessionCreatedAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val completedChunkCount: Int,
)

/** Shared lenient JSON configuration for all recording-side manifests and checkpoints. */
object RecordingJson {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }
}

/**
 * Crash-safe small-file writer: write `*.tmp` -> `flush()` + `fd.sync()` -> atomic rename.
 * Uses a same-directory atomic replacement and keeps the previous checkpoint if replacement fails.
 */
object AtomicFileWriter {
    const val TEMP_SUFFIX: String = ".tmp"

    @Throws(IOException::class)
    fun writeBytesAtomically(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val tmpFile = File(target.parentFile, target.name + TEMP_SUFFIX)
        try {
            FileOutputStream(tmpFile).use { fos ->
                fos.write(bytes)
                fos.flush()
                fos.fd.sync()
            }
            replaceAtomically(tmpFile, target)
        } catch (t: Throwable) {
            runCatching { tmpFile.delete() }
            throw t
        }
    }

    private fun replaceAtomically(tmpFile: File, target: File) {
        try {
            Files.move(tmpFile.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmpFile.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}

/**
 * Persists [RecordingCheckpoint] files under `sessions/{sessionId}/checkpoint.json`.
 *
 * Every write is atomic (`checkpoint.json.tmp` + fsync + rename), so a power loss at any
 * instant leaves either the previous or the new checkpoint, never a torn file.
 */
class RecordingCheckpointStore(
    private val fileLayout: SessionFileLayout,
    private val json: Json = RecordingJson.json,
) {
    fun write(checkpoint: RecordingCheckpoint) {
        val target = fileLayout.checkpointFile(checkpoint.sessionId)
        AtomicFileWriter.writeBytesAtomically(target, json.encodeToString(checkpoint).toByteArray(Charsets.UTF_8))
    }

        /* Returns null when absent or corrupt. */
    fun read(sessionId: String): RecordingCheckpoint? {
        val file = fileLayout.checkpointFile(sessionId)
        if (!file.isFile) {
            return null
        }
        return try {
            json.decodeFromString<RecordingCheckpoint>(file.readText(Charsets.UTF_8))
        } catch (e: IOException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        } catch (e: kotlinx.serialization.SerializationException) {
            null
        }
    }

    fun delete(sessionId: String): Boolean {
        val file = fileLayout.checkpointFile(sessionId)
        File(file.parentFile, file.name + AtomicFileWriter.TEMP_SUFFIX).delete()
        return !file.exists() || file.delete()
    }

    /**
     * Scans immediate session directories for checkpoint files and returns every parseable checkpoint.
     * Directories with missing or corrupted checkpoints are skipped silently.
     */
    fun scanAll(sessionsRootDir: File): List<RecordingCheckpoint> {
        val sessionDirs = sessionsRootDir.listFiles { file -> file.isDirectory } ?: return emptyList()
        val results = mutableListOf<RecordingCheckpoint>()
        for (dir in sessionDirs.sortedBy { it.name }) {
            val file = File(dir, CHECKPOINT_FILE_NAME)
            if (!file.isFile) continue
            val parsed = try {
                json.decodeFromString<RecordingCheckpoint>(file.readText(Charsets.UTF_8))
            } catch (e: IOException) {
                null
            } catch (e: IllegalArgumentException) {
                null
            } catch (e: kotlinx.serialization.SerializationException) {
                null
            }
            if (parsed != null && parsed.sessionId == dir.name) {
                results += parsed
            }
        }
        return results
    }

    companion object {
        const val CHECKPOINT_FILE_NAME: String = "checkpoint.json"
    }
}
