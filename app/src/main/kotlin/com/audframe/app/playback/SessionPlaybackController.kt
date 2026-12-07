package com.audframe.app.playback

import com.audframe.core.data.db.AudFrameDatabase
import com.audframe.core.data.db.EntityMappers.toDomain
import com.audframe.core.data.storage.SessionFileLayout
import com.audframe.core.domain.model.RecordingSession
import com.audframe.core.domain.timeline.SessionTimeMap
import com.audframe.core.domain.timeline.TranscriptPlaybackLocator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Owns session coordinates; the engine only ever sees media-item indices/local positions.
 * A single mutating operation runs at a time so seek/load calls cannot rebuild stale playlists.
 *
 * Threading contract: ExoPlayer must only be touched from the thread that created it (main).
 * [engineDispatcher] is the single thread every `engine.*` access runs on; [ioDispatcher] runs
 * Room queries and disk `isFile` checks so the main thread is never blocked by I/O.
 */
class SessionPlaybackController(
    private val database: AudFrameDatabase,
    private val sessionFileLayout: SessionFileLayout,
    private val engine: PlaybackEngine,
    private val engineDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val progressPollIntervalMs: Long = 150L,
) : PlaybackEngine.Listener {
    private val scope = CoroutineScope(SupervisorJob() + engineDispatcher)
    private val mutationLock = Mutex()
    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()
    private val _effects = MutableSharedFlow<PlaybackUiEffect>(extraBufferCapacity = 8)
    val effects: SharedFlow<PlaybackUiEffect> = _effects.asSharedFlow()

    private var loadedSessionId: String? = null
    private var timeMap: SessionTimeMap? = null
    private var mediaItemIndexByChunkIndex: Map<Int, Int> = emptyMap()
    private var chunkIndexByMediaItemIndex: List<Int> = emptyList()
    private var progressJob: Job? = null

    init {
        engine.setListener(this)
    }

    suspend fun loadAndPlaySession(sessionId: String, startSessionMs: Long = 0L, autoPlay: Boolean = true) =
        onEngine { loadAndPlaySessionLocked(sessionId, startSessionMs, autoPlay) }
    suspend fun seekToSessionMs(sessionOffsetMs: Long) = onEngine {
        seekToSessionMsLocked(sessionOffsetMs)
    }

    /** Serializes mutations and pins every `engine.*` access to [engineDispatcher]. */
    private suspend fun <T> onEngine(block: suspend () -> T): T =
        withContext(engineDispatcher) { mutationLock.withLock { block() } }

    private suspend fun <T> onIo(block: suspend () -> T): T = withContext(ioDispatcher) { block() }

    private fun seekToSessionMsLocked(sessionOffsetMs: Long) {
        val map = timeMap ?: return
        val target = sessionOffsetMs.coerceIn(0L, map.totalDurationMs)
        val position = map.toChunkPosition(target) ?: return
        val mediaIndex = mediaItemIndexByChunkIndex[position.chunkIndex] ?: return
        // Optimistic update avoids slider rebound until the next engine sample. Report the mapped
        // chunk position, not the raw gap value, so a drag into a silent gap never shows time
        // that has no audio behind it.
        val authoritativeMs = map.toSessionOffsetOrNull(position.chunkIndex, position.localOffsetMs) ?: target
        _state.value = _state.value.copy(currentSessionMs = authoritativeMs, activeChunkIndex = position.chunkIndex)
        engine.seekTo(mediaIndex, position.localOffsetMs)
        if (engine.isPlaying) startProgressPolling()
    }

    /**
     * Resolves an anchor to an authoritative session offset. When this session is already loaded,
     * the live `SessionTimeMap` clamps. For a first-time jump the requested (possibly unbounded)
     * offset is handed to [loadNewPlaylist], which clamps against the freshly built map so a
     * stale `session.totalDurationMs` can never cut the target short.
     */
    private suspend fun seekToAnchor(
        sessionId: String,
        anchorOffsetMs: Long,
        rewindBufferMs: Long,
        resolver: (SessionTimeMap, Long, Long) -> Long,
    ) = onEngine {
        val target = if (loadedSessionId == sessionId) {
            timeMap?.let { resolver(it, anchorOffsetMs, rewindBufferMs) }
        } else {
            RewindMath.apply(anchorOffsetMs, rewindBufferMs)
        } ?: return@onEngine
        loadAndPlaySessionLocked(sessionId, target, autoPlay = true)
    }

    suspend fun seekToCitation(
        sessionId: String,
        targetMs: Long,
        rewindBufferMs: Long = TranscriptPlaybackLocator.DEFAULT_CITATION_REWIND_MS,
    ) = seekToAnchor(sessionId, targetMs, rewindBufferMs, TranscriptPlaybackLocator::computeCitationSeekTarget)

    suspend fun seekToPhotoAnchor(
        sessionId: String,
        photoOffsetMs: Long,
        rewindBufferMs: Long = TranscriptPlaybackLocator.DEFAULT_PHOTO_REWIND_MS,
    ) = seekToAnchor(sessionId, photoOffsetMs, rewindBufferMs, TranscriptPlaybackLocator::computePhotoSeekTarget)

    /** Overflow-safe `offset - rewind` used before an authoritative map exists. */
    private object RewindMath {
        fun apply(offsetMs: Long, rewindBufferMs: Long): Long {
            val rewind = rewindBufferMs.coerceAtLeast(0L)
            if (offsetMs < Long.MIN_VALUE + rewind) return 0L
            return (offsetMs - rewind).coerceAtLeast(0L)
        }
    }
    private suspend fun loadAndPlaySessionLocked(sessionId: String, start: Long, autoPlay: Boolean) {
        // withLock is non-reentrant; this private path is called while holding mutationLock.
        val session = onIo { database.sessionDao().getById(sessionId)?.toDomain() }
        if (session == null) { reportError(PlaybackError.NoPlayableChunks); return }
        if (session.isAudioDeleted) { reportError(PlaybackError.AudioDeletedArchived); return }
        if (loadedSessionId == sessionId && timeMap != null) {
            _state.value = _state.value.copy(sessionTitle = session.title, error = null)
            seekToSessionMsLocked(start)
            if (autoPlay) engine.play()
            refreshFromEngine()
            return
        }
        loadNewPlaylist(session, start, autoPlay)
    }

    /**
     * Builds the playlist from chunks whose .m4a actually exists on disk, in chunkIndex
     * order (non-contiguous indices supported), and clamps the target against the freshly built
     * [SessionTimeMap] so it is authoritative even when session.totalDurationMs is stale.
     */
    private suspend fun loadNewPlaylist(session: RecordingSession, start: Long, autoPlay: Boolean) {
        val chunks = onIo { database.audioChunkDao().getBySession(session.id).map { it.toDomain() } }
            .filter { it.actualDurationMs > 0L }.sortedBy { it.chunkIndex }
        val media = onIo {
            chunks.mapNotNull { chunk ->
                sessionFileLayout.m4aChunkFile(session.id, chunk.chunkIndex).takeIf { it.isFile }?.let {
                    PlaybackMediaChunk(chunk.chunkIndex, it.absolutePath, chunk.actualDurationMs)
                }
            }
        }
        if (media.isEmpty()) { reportError(PlaybackError.NoPlayableChunks); return }
        val domainChunks = media.map { item -> chunks.first { it.chunkIndex == item.chunkIndex } }
        val map = SessionTimeMap(domainChunks)
        val target = start.coerceIn(0L, map.totalDurationMs)
        val position = map.toChunkPosition(target) ?: run { reportError(PlaybackError.NoPlayableChunks); return }
        val mediaIndex = media.indexOfFirst { it.chunkIndex == position.chunkIndex }
        if (mediaIndex < 0) { reportError(PlaybackError.NoPlayableChunks); return }
        engine.stopAndClear()
        engine.setPlaylist(media, mediaIndex, position.localOffsetMs, autoPlay, sessionTitle = session.title)
        engine.setPlaybackSpeed(_state.value.playbackSpeed)
        engine.setSkipSilenceEnabled(_state.value.skipSilenceEnabled)
        loadedSessionId = session.id
        timeMap = map
        mediaItemIndexByChunkIndex = media.mapIndexed { index, item -> item.chunkIndex to index }.toMap()
        chunkIndexByMediaItemIndex = media.map { it.chunkIndex }
        _state.value = _state.value.copy(sessionId = session.id, sessionTitle = session.title,
            currentSessionMs = target, totalDurationMs = map.totalDurationMs,
            activeChunkIndex = position.chunkIndex, error = null)
        refreshFromEngine()
    }

    suspend fun togglePlayPause() = onEngine {
        if (loadedSessionId == null) return@onEngine
        if (engine.isPlaying) engine.pause() else engine.play()
        refreshFromEngine()
    }

    suspend fun pause() = onEngine {
        if (loadedSessionId != null) engine.pause()
        refreshFromEngine()
    }

    suspend fun closePlayer() = onEngine {
        clearLoadedPlayer()
    }

    suspend fun setPlaybackSpeed(speed: Float) = onEngine {
        val safeSpeed = PlaybackSpeedPresets.sanitize(speed)
        _state.value = _state.value.copy(playbackSpeed = safeSpeed)
        engine.setPlaybackSpeed(safeSpeed)
    }

    suspend fun cyclePlaybackSpeed() = setPlaybackSpeed(PlaybackSpeedPresets.nextSpeed(_state.value.playbackSpeed))

    suspend fun setSkipSilenceEnabled(enabled: Boolean) = onEngine {
        _state.value = _state.value.copy(skipSilenceEnabled = enabled)
        engine.setSkipSilenceEnabled(enabled)
    }

    fun setAutoScrollTranscript(enabled: Boolean) {
        _state.value = _state.value.copy(autoScrollTranscript = enabled)
    }

    // Player callbacks arrive on the engine's application thread; the scope is bound to
    // engineDispatcher, so these launches resume on the same thread the engine lives on.
    override fun onPlaybackStateChanged() {
        scope.launch { onEngine { refreshFromEngine() } }
    }

    override fun onPlaybackError(detail: String) {
        scope.launch {
            onEngine {
                _state.value = _state.value.copy(isPlaying = false, isBuffering = false,
                    error = PlaybackError.PlaybackEngineError(detail))
                _effects.emit(PlaybackUiEffect.ShowMessage(PlaybackError.PlaybackEngineError(detail)))
                stopProgressPolling()
            }
        }
    }

    private fun refreshFromEngine() {
        val map = timeMap
        val mediaIndex = engine.currentMediaItemIndex
        val chunkIndex = chunkIndexByMediaItemIndex.getOrNull(mediaIndex)
        val sessionMs = if (map != null && chunkIndex != null) {
            map.toSessionOffsetOrNull(chunkIndex, engine.currentLocalPositionMs)
        } else null
        _state.value = _state.value.copy(
            isPlaying = engine.isPlaying,
            isBuffering = engine.isBuffering,
            currentSessionMs = sessionMs ?: _state.value.currentSessionMs,
            activeChunkIndex = chunkIndex ?: _state.value.activeChunkIndex,
        )
        if (engine.isPlaying) startProgressPolling() else stopProgressPolling()
    }
    /**
     * Low-cost progress sync. The loop exits on its own once the engine stops playing, so an
     * idle or paused player keeps zero timers running (no battery drain, no stray wakeups).
     */
    private fun startProgressPolling() {
        if (progressJob?.isActive == true) return
        progressJob = scope.launch {
            while (true) {
                delay(progressPollIntervalMs)
                val stillPlaying = onEngine {
                    if (!engine.isPlaying) return@onEngine false
                    refreshFromEngine()
                    engine.isPlaying
                }
                if (!stillPlaying) break
            }
            progressJob = null
        }
    }

    private fun stopProgressPolling() {
        progressJob?.cancel()
        progressJob = null
    }

    private suspend fun reportError(error: PlaybackError) {
        _state.value = _state.value.copy(error = error)
        _effects.emit(PlaybackUiEffect.ShowMessage(error))
    }

    private fun clearLoadedPlayer() {
        stopProgressPolling()
        engine.stopAndClear()
        loadedSessionId = null
        timeMap = null
        mediaItemIndexByChunkIndex = emptyMap()
        chunkIndexByMediaItemIndex = emptyList()
        _state.value = PlaybackState(
            playbackSpeed = _state.value.playbackSpeed,
            skipSilenceEnabled = _state.value.skipSilenceEnabled,
            autoScrollTranscript = _state.value.autoScrollTranscript,
        )
    }

    /**
     * Used by application teardown; normal UI dismissal should call [closePlayer].
     * The scope is cancelled *last* so a listener callback racing with teardown never touches a
     * dead scope. `engine.setListener(null)` is a plain field write on the engine and safe here;
     * every other engine access stays on [engineDispatcher].
     */
    fun release() {
        stopProgressPolling()
        scope.coroutineContext[Job]?.cancel(CancellationException("Playback controller released"))
        engine.setListener(null)
    }
}
