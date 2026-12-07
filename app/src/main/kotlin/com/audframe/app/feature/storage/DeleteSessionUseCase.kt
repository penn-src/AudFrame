package com.audframe.app.feature.storage

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toDomain
import com.audframe.core.data.search.SearchIndexSynchronizer
import com.audframe.core.data.storage.SessionFileLayout
import com.audframe.core.domain.storage.SessionDeleteBlockReason
import com.audframe.core.domain.storage.SessionDeleteEligibility
import com.audframe.core.domain.storage.SessionDeletionPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

class SessionDeleteBlockedException(
    val reason: SessionDeleteBlockReason,
) : IllegalStateException("Session delete blocked: $reason")

data class DeleteSessionOutcome(
    val sessionId: String,
    val sessionTitle: String,
)

data class DeleteAllSessionsOutcome(
    val deletedCount: Int,
    val skippedActiveCount: Int,
    val failedCount: Int,
)

/**
 * Permanently deletes a recording session (all Room rows, QA history, FTS5 search index, and
 * on-disk session directory) or renames its title while keeping the FTS5 index synchronized.
 */
class DeleteSessionUseCase(
    private val database: AudFrameDatabase,
    private val searchIndexSynchronizer: SearchIndexSynchronizer,
    private val sessionFileLayout: SessionFileLayout,
    private val isWorkActive: suspend (sessionId: String) -> Boolean = { false },
    private val onBeforeDelete: suspend (sessionId: String) -> Unit = {},
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    /** Read-only pre-check against the latest Room row and WorkManager state. */
    suspend fun inspectDeleteEligibility(sessionId: String): Result<SessionDeleteEligibility> = try {
        withContext(ioDispatcher) {
            val session = database.sessionDao().getById(sessionId)?.toDomain()
                ?: return@withContext Result.failure(NoSuchElementException("Session not found: $sessionId"))
            val active = isWorkActive(sessionId)
            Result.success(SessionDeletionPolicy.evaluate(session, active))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    suspend fun deleteSession(sessionId: String): Result<DeleteSessionOutcome> {
        return try {
            val initialCheck = withContext(ioDispatcher) {
                val session = database.sessionDao().getById(sessionId)?.toDomain()
                    ?: return@withContext Result.failure<Unit>(NoSuchElementException("Session not found: $sessionId"))
                when (val eligibility = SessionDeletionPolicy.evaluate(session, isWorkActive(sessionId))) {
                    is SessionDeleteEligibility.Blocked ->
                        Result.failure(SessionDeleteBlockedException(eligibility.reason))
                    SessionDeleteEligibility.Eligible -> Result.success(Unit)
                }
            }
            if (initialCheck.isFailure) {
                return Result.failure(initialCheck.exceptionOrNull()!!)
            }

            onBeforeDelete(sessionId)

            withContext(ioDispatcher) {
                val session = database.sessionDao().getById(sessionId)?.toDomain()
                    ?: return@withContext Result.failure(NoSuchElementException("Session not found: $sessionId"))
                val rechecked = SessionDeletionPolicy.evaluate(session, isWorkActive(sessionId))
                if (rechecked is SessionDeleteEligibility.Blocked) {
                    return@withContext Result.failure(SessionDeleteBlockedException(rechecked.reason))
                }

                database.useWriterConnection { transactor ->
                    transactor.immediateTransaction {
                        database.qaMessageDao().deleteBySession(sessionId)
                        searchIndexSynchronizer.deleteSessionIndex(sessionId)
                        database.sessionDao().deleteById(sessionId)
                    }
                }

                val dirRemoved = sessionFileLayout.deleteSessionDir(sessionId)
                if (!dirRemoved) {
                    return@withContext Result.failure(IOException("Failed to delete session directory for $sessionId"))
                }

                Result.success(
                    DeleteSessionOutcome(
                        sessionId = sessionId,
                        sessionTitle = session.title,
                    ),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Atomically deletes every eligible recording session while safely skipping active sessions
     * (recording, paused, recovering, or running AI pipeline work).
     */
    suspend fun deleteAllDeletableSessions(): Result<DeleteAllSessionsOutcome> = try {
        val sessions = withContext(ioDispatcher) {
            database.sessionDao().getAll()
        }
        var deletedCount = 0
        var skippedActiveCount = 0
        var failedCount = 0
        for (session in sessions) {
            val result = deleteSession(session.id)
            result.fold(
                onSuccess = { deletedCount++ },
                onFailure = { error ->
                    when (error) {
                        is CancellationException -> throw error
                        is SessionDeleteBlockedException -> skippedActiveCount++
                        else -> failedCount++
                    }
                },
            )
        }
        Result.success(
            DeleteAllSessionsOutcome(
                deletedCount = deletedCount,
                skippedActiveCount = skippedActiveCount,
                failedCount = failedCount,
            ),
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    suspend fun renameSession(sessionId: String, newTitle: String): Result<String> {
        val trimmed = newTitle.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Session title must not be blank"))
        }
        return try {
            withContext(ioDispatcher) {
                database.sessionDao().getById(sessionId)
                    ?: return@withContext Result.failure(NoSuchElementException("Session not found: $sessionId"))
                database.useWriterConnection { transactor ->
                    transactor.immediateTransaction {
                        database.sessionDao().updateTitle(sessionId, trimmed)
                        searchIndexSynchronizer.indexSessionTitle(sessionId, trimmed)
                    }
                }
                Result.success(trimmed)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
