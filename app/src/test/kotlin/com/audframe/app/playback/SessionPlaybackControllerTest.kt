package com.audframe.app.playback

import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toEntity
import com.audframe.core.data.storage.SessionFileLayout
import com.audframe.core.domain.model.AudioChunk
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.model.SessionStatus
import com.audframe.app.recording.RecordingStatus
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
class SessionPlaybackControllerTest {
    @get:Rule val temporaryFolder = TemporaryFolder()
    private lateinit var database: AudFrameDatabase
    private lateinit var engine: FakePlaybackEngine
    private lateinit var layout: SessionFileLayout
    private lateinit var scope: TestScope
    private lateinit var controller: SessionPlaybackController

    @Before fun setUp() {
        database = AudFrameDatabase.createInMemory()
        engine = FakePlaybackEngine()
        layout = SessionFileLayout(temporaryFolder.newFolder("sessions"))
        scope = TestScope()
        controller = SessionPlaybackController(database, layout, engine, Dispatchers.Unconfined)
    }

    @After fun tearDown() {
        controller.release()
        database.close()
    }

    /**
     * Real ExoPlayer must only be touched from the thread that built it. Pin the engine
     * dispatcher to a dedicated single thread and assert every engine call lands on it, while
     * Room / disk work runs on the separate io dispatcher. `setListener` is excluded because the
     * constructor wires it on the creating thread and it is a plain field write in the real engine.
     */
    @Test fun `every engine call runs on the dedicated engine thread`() {
        val engineExecutor = Executors.newSingleThreadExecutor()
        val ioExecutor = Executors.newSingleThreadExecutor()
        val engineThread = AtomicReference<Thread>()
        val wrongThreadCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val engineCalls = java.util.concurrent.atomic.AtomicInteger(0)
        fun hit() {
            engineCalls.incrementAndGet()
            val current = Thread.currentThread()
            if (!engineThread.compareAndSet(null, current) && engineThread.get() !== current) {
                wrongThreadCalls.incrementAndGet()
            }
        }
        val threadedEngine = object : PlaybackEngine {
            override val currentMediaItemIndex: Int get() { hit(); return 0 }
            override val currentLocalPositionMs: Long get() { hit(); return 0L }
            override val isPlaying: Boolean get() { hit(); return false }
            override val isBuffering: Boolean get() { hit(); return false }
            override fun setListener(listener: PlaybackEngine.Listener?) { /* not an engine-thread concern */ }
            override fun setPlaylist(items: List<PlaybackMediaChunk>, startIndex: Int, startPositionMs: Long, playWhenReady: Boolean, sessionTitle: String) = hit()
            override fun play() = hit()
            override fun pause() = hit()
            override fun stopAndClear() = hit()
            override fun seekTo(mediaItemIndex: Int, localPositionMs: Long) = hit()
            override fun setPlaybackSpeed(speed: Float) = hit()
            override fun setSkipSilenceEnabled(enabled: Boolean) = hit()
        }
        val threadedController = SessionPlaybackController(
            database, layout, threadedEngine,
            engineDispatcher = engineExecutor.asCoroutineDispatcher(),
            ioDispatcher = ioExecutor.asCoroutineDispatcher(),
        )
        try {
            scope.runTest {
                seedThreeChunks()
                threadedController.loadAndPlaySession("s1")
                runCurrent()
                threadedController.seekToSessionMs(20_000L)
                threadedController.togglePlayPause()
                threadedController.pause()
                threadedController.setPlaybackSpeed(1.5f)
                threadedController.setSkipSilenceEnabled(true)
                threadedController.closePlayer()
                runCurrent()
            }
            assertTrue("engine was never touched", engineCalls.get() > 0)
            assertEquals("every engine call must land on the single engine thread", 0, wrongThreadCalls.get())
            assertEquals("test thread must never touch the engine", false, engineThread.get() === Thread.currentThread())
        } finally {
            threadedController.release()
            engineExecutor.shutdownNow()
            ioExecutor.shutdownNow()
        }
    }

    @Test fun `three chunks synchronize progress and seek exactly across sparse indices`() = scope.runTest {
        seedThreeChunks()
        controller.loadAndPlaySession("s1", startSessionMs = 11_000L)
        runCurrent()
        assertEquals(1, engine.playlistCalls)
        assertEquals(listOf(0, 2, 7), engine.playlist.map { it.chunkIndex })
        assertEquals(1 to 1_000L, engine.lastSeek)
        assertEquals(32_000L, controller.state.value.totalDurationMs)

        engine.emit(mediaItemIndex = 2, localPositionMs = 1_234L, playing = true)
        runCurrent()
        assertEquals(25_234L, controller.state.value.currentSessionMs)
        assertEquals(7, controller.state.value.activeChunkIndex)

        controller.seekToSessionMs(21_000L)
        assertEquals(1 to 11_000L, engine.lastSeek)
        assertEquals(21_000L, controller.state.value.currentSessionMs)
        controller.seekToSessionMs(23_000L) // Silence gap snaps to chunk 7 at 24 seconds.
        assertEquals(2 to 0L, engine.lastSeek)
        assertEquals(24_000L, controller.state.value.currentSessionMs)
        controller.closePlayer()
        runCurrent()
    }

    @Test fun `polling converts local chunk positions without accumulated drift`() = scope.runTest {
        seedThreeChunks()
        controller.loadAndPlaySession("s1")
        runCurrent()
        engine.emit(mediaItemIndex = 1, localPositionMs = 9_876L, playing = true)
        runCurrent()
        advanceTimeBy(150L)
        runCurrent()
        assertEquals(19_876L, controller.state.value.currentSessionMs)
        assertTrue(kotlin.math.abs(19_876L - controller.state.value.currentSessionMs) < 250L)
        controller.pause()
        runCurrent()
    }

    @Test fun `citation and photo anchors apply three and twelve second rewinds`() = scope.runTest {
        seedThreeChunks()
        controller.loadAndPlaySession("s1", autoPlay = false)
        controller.seekToCitation("s1", 15_000L)
        assertEquals(1 to 2_000L, engine.lastSeek)
        assertEquals(12_000L, controller.state.value.currentSessionMs)
        controller.seekToPhotoAnchor("s1", 30_000L)
        assertEquals(1 to 8_000L, engine.lastSeek)
        assertEquals(18_000L, controller.state.value.currentSessionMs)
        controller.seekToPhotoAnchor("s1", 5_000L)
        assertEquals(0 to 0L, engine.lastSeek)
        controller.closePlayer()
        runCurrent()
    }

    @Test fun `speed cycle and skip silence reach engine`() = scope.runTest {
        seedThreeChunks()
        controller.loadAndPlaySession("s1", autoPlay = false)
        val expected = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 2.5f, 0.75f)
        controller.setPlaybackSpeed(2.5f)
        expected.forEach { speed ->
            controller.cyclePlaybackSpeed()
            assertEquals(speed, controller.state.value.playbackSpeed)
            assertEquals(speed, engine.speed)
        }
        controller.setSkipSilenceEnabled(true)
        assertTrue(engine.skipSilence)
        assertTrue(controller.state.value.skipSilenceEnabled)
        controller.setSkipSilenceEnabled(false)
        assertEquals(false, engine.skipSilence)
        controller.closePlayer()
        runCurrent()
    }

    @Test fun `archived audio reports friendly error without touching engine`() = scope.runTest {
        seedSession(isAudioDeleted = true)
        val effect = async(start = CoroutineStart.UNDISPATCHED) { controller.effects.first() }
        controller.loadAndPlaySession("s1")
        assertEquals(PlaybackError.AudioDeletedArchived, controller.state.value.error)
        assertEquals(PlaybackUiEffect.ShowMessage(PlaybackError.AudioDeletedArchived), effect.await())
        engine.assertUntouched()
    }

    @Test fun `missing m4a files report no playable chunks without crash`() = scope.runTest {
        seedSession()
        database.audioChunkDao().upsert(chunk(0, 0L, 10_000L).toEntity())
        val effect = async(start = CoroutineStart.UNDISPATCHED) { controller.effects.first() }
        controller.loadAndPlaySession("s1")
        assertEquals(PlaybackError.NoPlayableChunks, controller.state.value.error)
        assertEquals(PlaybackUiEffect.ShowMessage(PlaybackError.NoPlayableChunks), effect.await())
        engine.assertUntouched()
    }

    @Test fun `same session seeks reuse playlist and citation works before initial load`() = scope.runTest {
        seedThreeChunks()
        controller.seekToCitation("s1", 15_000L)
        assertEquals(1, engine.playlistCalls)
        assertEquals(1 to 2_000L, engine.lastSeek)
        controller.seekToPhotoAnchor("s1", 30_000L)
        controller.loadAndPlaySession("s1", 1_000L)
        assertEquals(1, engine.playlistCalls)
        assertEquals(0 to 1_000L, engine.lastSeek)
        controller.closePlayer()
        runCurrent()
    }

    @Test fun `initial citation clamps with real map instead of stale session duration`() = scope.runTest {
        seedThreeChunks()
        val stale = database.sessionDao().getById("s1")?.copy(totalDurationMs = 30_000L)
        if (stale != null) database.sessionDao().upsert(stale)
        controller.seekToCitation("s1", 40_000L)
        assertEquals(2 to 8_000L, engine.lastSeek)
        assertEquals(32_000L, controller.state.value.currentSessionMs)
        controller.closePlayer()
        runCurrent()
    }

    @Test fun `initial photo rewind cannot overflow on extreme negative anchor`() = scope.runTest {
        seedThreeChunks()
        controller.seekToPhotoAnchor("s1", Long.MIN_VALUE)
        assertEquals(0 to 0L, engine.lastSeek)
        assertEquals(0L, controller.state.value.currentSessionMs)
        controller.closePlayer()
        runCurrent()
    }
    @Test fun `recording guard pauses only on STARTING and RECORDING`() {
        assertTrue(PlaybackRecordingGuard.shouldPausePlayback(RecordingStatus.STARTING))
        assertTrue(PlaybackRecordingGuard.shouldPausePlayback(RecordingStatus.RECORDING))
        listOf(
            RecordingStatus.IDLE,
            RecordingStatus.PAUSED,
            RecordingStatus.STOPPING,
            RecordingStatus.STOPPED,
            RecordingStatus.ERROR,
        ).forEach { status -> assertEquals(false, PlaybackRecordingGuard.shouldPausePlayback(status)) }
    }

    @Test fun `recording start pauses an active session playback`() = scope.runTest {
        seedThreeChunks()
        controller.loadAndPlaySession("s1")
        runCurrent()
        assertTrue(controller.state.value.isPlaying)
        // Simulates AppContainer's collector reacting to STARTING.
        if (PlaybackRecordingGuard.shouldPausePlayback(RecordingStatus.STARTING)) controller.pause()
        runCurrent()
        assertEquals(false, controller.state.value.isPlaying)
        assertEquals(1, engine.pauseCalls)
        controller.closePlayer()
        runCurrent()
    }
    private suspend fun seedThreeChunks() {
        seedSession(totalDurationMs = 32_000L)
        val chunks = listOf(chunk(0, 0L, 10_000L), chunk(2, 10_000L, 12_000L), chunk(7, 24_000L, 8_000L))
        database.audioChunkDao().upsertAll(chunks.map { it.toEntity() })
        chunks.forEach { layout.m4aChunkFile("s1", it.chunkIndex).writeBytes(byteArrayOf(1)) }
    }

    private suspend fun seedSession(isAudioDeleted: Boolean = false, totalDurationMs: Long = 32_000L) {
        database.sessionDao().upsert(RecordingSession(
            id = "s1", title = "Cross chunk", scenePresetId = "tutoring",
            status = SessionStatus.COMPLETED, createdAtEpochMs = 0L,
            totalDurationMs = totalDurationMs, isAudioDeleted = isAudioDeleted,
        ).toEntity())
    }

    private fun chunk(index: Int, start: Long, duration: Long) = AudioChunk(
        id = "chunk-$index", sessionId = "s1", chunkIndex = index,
        filePath = "chunks/chunk_%04d.m4a".format(index), startSessionMs = start,
        actualDurationMs = duration,
    )
}

private class FakePlaybackEngine : PlaybackEngine {
    var playlist: List<PlaybackMediaChunk> = emptyList()
    var playlistCalls = 0
    var stopCalls = 0
    var playCalls = 0
    var pauseCalls = 0
    var speed = 1f
    var skipSilence = false
    var lastSeek: Pair<Int, Long>? = null
    private var index = 0
    private var position = 0L
    private var playing = false
    private var buffering = false
    private var listener: PlaybackEngine.Listener? = null

    override val currentMediaItemIndex get() = index
    override val currentLocalPositionMs get() = position
    override val isPlaying get() = playing
    override val isBuffering get() = buffering
    override fun setListener(listener: PlaybackEngine.Listener?) { this.listener = listener }
    override fun setPlaylist(items: List<PlaybackMediaChunk>, startIndex: Int, startPositionMs: Long, playWhenReady: Boolean, sessionTitle: String) {
        playlistCalls++
        playlist = items
        index = startIndex
        position = startPositionMs
        playing = playWhenReady
        lastSeek = startIndex to startPositionMs
    }
    override fun play() { playCalls++; playing = true }
    override fun pause() { pauseCalls++; playing = false }
    override fun stopAndClear() { stopCalls++; playing = false; playlist = emptyList() }
    override fun seekTo(mediaItemIndex: Int, localPositionMs: Long) {
        index = mediaItemIndex; position = localPositionMs; lastSeek = index to position
    }
    override fun setPlaybackSpeed(speed: Float) { this.speed = speed }
    override fun setSkipSilenceEnabled(enabled: Boolean) { skipSilence = enabled }
    fun emit(mediaItemIndex: Int, localPositionMs: Long, playing: Boolean) {
        index = mediaItemIndex; position = localPositionMs; this.playing = playing
        listener?.onPlaybackStateChanged()
    }
    fun assertUntouched() {
        assertEquals(0, playlistCalls); assertEquals(0, stopCalls)
        assertEquals(0, playCalls); assertEquals(0, pauseCalls)
        assertEquals(null, lastSeek)
    }
}
