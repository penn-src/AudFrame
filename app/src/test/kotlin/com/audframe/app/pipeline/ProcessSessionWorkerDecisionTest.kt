package com.audframe.app.pipeline

import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toDomain
import com.audframe.core.data.db.EntityMappers.toEntity
import com.audframe.core.domain.model.ChannelMode
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.SessionStatus
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ProcessSessionWorkerDecisionTest {

    private lateinit var database: AudFrameDatabase

    @Before
    fun setUp() {
        database = AudFrameDatabase.createInMemory()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun firstAttemptRetryableReturnsRetryDecision() {
        val decision = resolveWorkerRetryOrFail(
            runAttemptCount = 0,
            reason = "Network failure: SocketTimeoutException",
        )
        assertTrue(decision is WorkerRetryDecision.Retry)
    }

    @Test
    fun exhaustedAttemptReturnsFailDecisionWithReasonAndFallback() {
        val withReason = resolveWorkerRetryOrFail(
            runAttemptCount = 1,
            reason = "HTTP 502: Bad Gateway",
        )
        assertEquals(WorkerRetryDecision.Fail("HTTP 502: Bad Gateway"), withReason)

        val blankReason = resolveWorkerRetryOrFail(
            runAttemptCount = 2,
            reason = "   ",
        )
        assertEquals(
            WorkerRetryDecision.Fail("Network or upstream service timed out after retries"),
            blankReason,
        )
    }

    @Test
    fun circuitBreakerMarksSessionFailedWhenAttemptLimitReached() = runBlocking {
        database.sessionDao().upsert(
            RecordingSession(
                id = "s-retry",
                title = "Retry Test",
                scenePresetId = "meeting",
                channelMode = ChannelMode.MONO,
                status = SessionStatus.RECORDED,
                createdAtEpochMs = 1L,
            ).toEntity(),
        )

        val retryOutcome = resolveAndApplyWorkerRetryable(
            runAttemptCount = 0,
            reason = "Network failure: SocketTimeoutException",
            sessionId = "s-retry",
            database = database,
        )
        assertTrue(retryOutcome is WorkerRetryDecision.Retry)
        assertEquals(SessionStatus.RECORDED, database.sessionDao().getById("s-retry")!!.toDomain().status)

        val failOutcome = resolveAndApplyWorkerRetryable(
            runAttemptCount = 1,
            reason = "Network failure: SocketTimeoutException",
            sessionId = "s-retry",
            database = database,
        )
        assertEquals(
            WorkerRetryDecision.Fail("Network failure: SocketTimeoutException"),
            failOutcome,
        )
        assertEquals(SessionStatus.FAILED, database.sessionDao().getById("s-retry")!!.toDomain().status)
    }
}
