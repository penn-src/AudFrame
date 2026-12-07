package com.audframe.app.feature.storage

import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toDomain
import com.audframe.core.data.storage.SessionFileLayout
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.storage.ArchiveBlockReason
import com.audframe.core.domain.storage.ArchiveEligibility
import com.audframe.core.domain.storage.AudioArchivePolicy
import com.audframe.core.domain.storage.SessionAudioUsage
import com.audframe.core.domain.storage.StorageOverview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.IOException

class AudioArchiveBlockedException(
    val reason: ArchiveBlockReason,
) : IllegalStateException("Audio archive blocked: $reason")

data class SessionAudioInspection(
    val session: RecordingSession,
    val eligibility: ArchiveEligibility,
    val reclaimableBytes: Long,
    val audioFileCount: Int,
)

data class ArchiveAudioOutcome(
    val sessionId: String,
    val deletedFileCount: Int,
    val freedBytes: Long,
)

/**
 * Safe audio-only archival use case (M4.3).
 *
 * Deletes only `.m4a` / `.aac` / `.energy` files under `chunks/` (never `photos/`) after releasing
 * any active playback handle, then performs a partial Room update (`markAudioDeleted`) so photos,
 * transcripts, notes, QA history, billing ledger rows, and FTS5 index entries stay 100% intact.
 */
class AudioArchiveUseCase(
    private val database: AudFrameDatabase,
    private val sessionFileLayout: SessionFileLayout,
    private val onBeforeDeleteAudio: suspend (sessionId: String) -> Unit = {},
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    suspend fun inspectSession(sessionId: String): Result<SessionAudioInspection> = try {
        withContext(ioDispatcher) {
            val session = database.sessionDao().getById(sessionId)?.toDomain()
                ?: return@withContext Result.failure(NoSuchElementException("Session not found: $sessionId"))
            val files = sessionFileLayout.listArchivableAudioFiles(sessionId)
            val bytes = files.sumOf { it.length().coerceAtLeast(0L) }
            val eligibility = AudioArchivePolicy.evaluate(session, bytes, files.size)
            Result.success(
                SessionAudioInspection(
                    session = session,
                    eligibility = eligibility,
                    reclaimableBytes = bytes,
                    audioFileCount = files.size,
                ),
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    suspend fun inspectOverview(): StorageOverview = withContext(ioDispatcher) {
        val sessions = database.sessionDao().observeAll().first().map { it.toDomain() }
        val usages = sessions.map { session ->
            ensureActive()
            val files = sessionFileLayout.listArchivableAudioFiles(session.id)
            val bytes = files.sumOf { it.length().coerceAtLeast(0L) }
            SessionAudioUsage(
                session = session,
                audioBytes = bytes,
                audioFileCount = files.size,
            )
        }
        AudioArchivePolicy.summarizeStorage(usages)
    }

    suspend fun archiveSessionAudio(sessionId: String): Result<ArchiveAudioOutcome> {
        return try {
            val initialEligibility = withContext(ioDispatcher) {
                val session = database.sessionDao().getById(sessionId)?.toDomain()
                    ?: return@withContext Result.failure<ArchiveEligibility.Eligible>(
                        NoSuchElementException("Session not found: $sessionId"),
                    )
                val files = sessionFileLayout.listArchivableAudioFiles(sessionId)
                val bytes = files.sumOf { it.length().coerceAtLeast(0L) }
                when (val eligibility = AudioArchivePolicy.evaluate(session, bytes, files.size)) {
                    is ArchiveEligibility.Blocked -> Result.failure(AudioArchiveBlockedException(eligibility.reason))
                    is ArchiveEligibility.Eligible -> Result.success(eligibility)
                }
            }
            if (initialEligibility.isFailure) {
                return Result.failure(initialEligibility.exceptionOrNull()!!)
            }

            onBeforeDeleteAudio(sessionId)

            withContext(ioDispatcher) {
                val session = database.sessionDao().getById(sessionId)?.toDomain()
                    ?: return@withContext Result.failure(NoSuchElementException("Session not found: $sessionId"))
                val files = sessionFileLayout.listArchivableAudioFiles(sessionId)
                val bytes = files.sumOf { it.length().coerceAtLeast(0L) }
                val rechecked = AudioArchivePolicy.evaluate(session, bytes, files.size)
                if (rechecked is ArchiveEligibility.Blocked) {
                    return@withContext Result.failure(AudioArchiveBlockedException(rechecked.reason))
                }

                var deletedCount = 0
                var freedBytes = 0L
                var failedCount = 0
                for (file in files) {
                    ensureActive()
                    val size = file.length().coerceAtLeast(0L)
                    if (file.delete() || !file.exists()) {
                        deletedCount++
                        freedBytes += size
                    } else {
                        failedCount++
                    }
                }
                if (failedCount > 0) {
                    return@withContext Result.failure(IOException("Failed to delete $failedCount audio file(s)"))
                }
                database.sessionDao().markAudioDeleted(sessionId)
                Result.success(
                    ArchiveAudioOutcome(
                        sessionId = sessionId,
                        deletedFileCount = deletedCount,
                        freedBytes = freedBytes,
                    ),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
