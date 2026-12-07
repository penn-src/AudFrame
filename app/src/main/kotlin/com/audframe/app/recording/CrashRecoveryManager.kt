package com.audframe.app.recording

import com.audframe.app.audio.AacToM4aRemuxer
import com.audframe.app.audio.ChannelEnergyProfileCodec
import com.audframe.app.audio.M4aDurationReader
import com.audframe.app.audio.RemuxResult
import com.audframe.core.data.storage.SessionFileLayout
import com.audframe.core.domain.model.AudioChunk
import com.audframe.core.domain.model.ChannelMode
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.SessionStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

internal interface RecordingRecoveryAdapter {
    fun remux(source: File, target: File): RemuxResult
    fun readDurationMs(m4a: File): Long?
}

internal class DefaultRecordingRecoveryAdapter : RecordingRecoveryAdapter {
    private val remuxer = AacToM4aRemuxer()
    private val durationReader = M4aDurationReader { file ->
        // The public remuxer always returns the authoritative MediaExtractor duration.
        // Existing M4A files use the same platform reader through the remuxer's companion bridge.
        android.media.MediaExtractor().let { extractor ->
            try {
                extractor.setDataSource(file.absolutePath)
                (0 until extractor.trackCount).asSequence().map(extractor::getTrackFormat)
                    .firstOrNull { it.getString(android.media.MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                    ?.takeIf { it.containsKey(android.media.MediaFormat.KEY_DURATION) }
                    ?.getLong(android.media.MediaFormat.KEY_DURATION)?.div(1_000L)
            } finally { extractor.release() }
        }
    }
    override fun remux(source: File, target: File): RemuxResult =
        remuxer.remux(source, target, csd0Override = null, deleteSourceOnSuccess = true)
    override fun readDurationMs(m4a: File): Long? = durationReader.readDurationMs(m4a)
}

data class CrashRecoveryFailure(val sessionId: String, val chunkIndex: Int?, val reason: String)
data class CrashRecoveryReport(
    val recoveredSessions: Int = 0,
    val recoveredChunkCount: Int = 0,
    val totalRecoveredDurationMs: Long = 0L,
    val discardedTruncatedBytes: Long = 0L,
    val failures: List<CrashRecoveryFailure> = emptyList(),
)

class CrashRecoveryManager internal constructor(
    private val sessionsRootDir: File,
    private val fileLayout: SessionFileLayout,
    private val checkpointStore: RecordingCheckpointStore,
    private val sessionStore: RecordingSessionStore,
    private val adapter: RecordingRecoveryAdapter = DefaultRecordingRecoveryAdapter(),
    private val dispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutex = Mutex()
    private val _report = MutableStateFlow<CrashRecoveryReport?>(null)
    val report: StateFlow<CrashRecoveryReport?> = _report.asStateFlow()

    suspend fun recoverAll(): CrashRecoveryReport = withContext(dispatcher) {
        mutex.withLock {
            val dirs = sessionsRootDir.listFiles { it.isDirectory }?.sortedBy { it.name }.orEmpty()
            var sessions = 0; var chunks = 0; var duration = 0L; var discarded = 0L
            val failures = mutableListOf<CrashRecoveryFailure>()
            for (dir in dirs) {
                val checkpoint = checkpointStore.read(dir.name)
                val chunkDir = File(dir, "chunks")
                val hasAac = chunkDir.listFiles { f -> AAC_REGEX.matches(f.name) }?.isNotEmpty() == true
                val hasCheckpointFile = fileLayout.checkpointFile(dir.name).isFile
                if (!hasCheckpointFile && !hasAac) continue
                try {
                    val result = recoverSession(dir.name, checkpoint)
                    if (result.chunks.isNotEmpty()) {
                        sessions++; chunks += result.chunks.size; duration += result.durationMs
                    }
                    discarded += result.discardedBytes
                    failures += result.failures
                } catch (e: CancellationException) { throw e }
                catch (t: Throwable) {
                    failures += CrashRecoveryFailure(dir.name, null, t.message ?: t::class.simpleName.orEmpty())
                }
            }
            CrashRecoveryReport(sessions, chunks, duration, discarded, failures).also { _report.value = it }
        }
    }

    private data class SessionRecovery(val chunks: List<AudioChunk>, val durationMs: Long,
        val discardedBytes: Long, val failures: List<CrashRecoveryFailure>)

    private suspend fun recoverSession(sessionId: String, checkpoint: RecordingCheckpoint?): SessionRecovery {
        val chunkDir = fileLayout.chunksDir(sessionId)
        val indexes = (chunkDir.listFiles()?.mapNotNull { file ->
            CHUNK_REGEX.matchEntire(file.name)?.groupValues?.get(1)?.toIntOrNull()
        } ?: emptyList()).distinct().sorted()
        val recovered = mutableListOf<AudioChunk>()
        val failures = mutableListOf<CrashRecoveryFailure>()
        var discarded = 0L
        var offset = 0L
        for (index in indexes) {
            val m4a = fileLayout.m4aChunkFile(sessionId, index)
            val aac = fileLayout.rawAacChunkFile(sessionId, index)
            if (!m4a.isFile && aac.isFile) {
                when (val result = adapter.remux(aac, m4a)) {
                    is RemuxResult.Success -> discarded += result.truncatedTailBytes
                    is RemuxResult.NoValidFrames -> discarded += result.truncatedTailBytes
                    is RemuxResult.Failure -> Unit
                }
            }
            val durationMs = if (m4a.isFile) {
                try {
                    adapter.readDurationMs(m4a)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            } else null
            if (durationMs == null) {
                val reason = if (aac.isFile) "NoValidFramesOrUnreadableAudio" else "MissingOrUnreadableM4a"
                failures += CrashRecoveryFailure(sessionId, index, reason)
                continue
            }
            val energy = fileLayout.energyProfileFile(sessionId, index)
            if (energy.isFile) {
                try {
                    discarded += ChannelEnergyProfileCodec.readProfileWithStats(energy).truncatedTailBytes
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Energy truncation is diagnostic only and never blocks audio recovery.
                }
            }
            recovered += AudioChunk(
                id = "${sessionId}_chunk_%04d".format(index), sessionId = sessionId, chunkIndex = index,
                filePath = RecordingFormat.chunkRelativePath(index, "m4a"), startSessionMs = offset,
                actualDurationMs = durationMs, hasSpeech = true,
                channelEnergyProfilePath = if (energy.isFile) RecordingFormat.chunkRelativePath(index, "energy") else null,
            )
            if (aac.isFile && !aac.delete()) {
                failures += CrashRecoveryFailure(sessionId, index, "StaleAacCleanupFailed")
            }
            offset += durationMs
        }
        val existing = sessionStore.getSession(sessionId)
        val base = existing ?: RecordingSession(
            id = sessionId, title = checkpoint?.title ?: sessionId,
            scenePresetId = checkpoint?.scenePresetId ?: "", channelMode = checkpoint?.channelMode ?: ChannelMode.MONO,
            status = SessionStatus.RECORDING, createdAtEpochMs = checkpoint?.sessionCreatedAtEpochMs
                ?: dirModifiedTime(sessionId),
        )
        val status = if (recovered.isEmpty()) SessionStatus.FAILED else SessionStatus.RECORDED
        sessionStore.replaceSessionChunks(sessionId, recovered)
        sessionStore.upsertSession(base.copy(status = status, totalDurationMs = offset,
            speechDurationMs = existing?.speechDurationMs ?: 0L))
        // A partial failure is retryable: keep the checkpoint until all readable chunks succeed.
        if (recovered.isNotEmpty() && failures.isEmpty()) checkpointStore.delete(sessionId)
        return SessionRecovery(recovered, offset, discarded, failures)
    }

    private fun dirModifiedTime(sessionId: String): Long = fileLayout.sessionDir(sessionId).lastModified()

    private companion object {
        val AAC_REGEX = Regex("chunk_\\d{4}\\.aac")
        val CHUNK_REGEX = Regex("chunk_(\\d{4})\\.(?:aac|m4a)")
    }
}
