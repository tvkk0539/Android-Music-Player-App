package com.example.audio

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.example.data.local.DownloadStatus
import com.example.data.local.TrackWithDownload
import com.example.data.repo.PureBitRepository
import com.example.diagnostics.CrashReportManager
import com.example.source.ExternalAudioResolver
import com.example.source.opensubsonic.OpenSubsonicAuthSigner
import com.example.source.opensubsonic.OpenSubsonicDownloadResolver
import com.example.source.opensubsonic.OpenSubsonicSyncEngine
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

data class PlaybackUiState(
    val currentTrack: TrackWithDownload? = null,
    val queue: List<TrackWithDownload> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedPositionMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val isSeekable: Boolean = true,
    val playingFromOfflineCache: Boolean = false,
    val errorMessage: String? = null
)

class PlaybackController(
    private val context: Context,
    private val repository: PureBitRepository,
    val usbDacAudioController: UsbDacAudioController,
    private val onTrackPlaybackStarted: ((TrackWithDownload) -> Unit)? = null,
    private val openSubsonicSyncEngine: OpenSubsonicSyncEngine? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null
    private var progressJob: Job? = null

    private val _state = MutableStateFlow(PlaybackUiState())
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    private data class PendingPlayRequest(
        val tracks: List<TrackWithDownload>,
        val startIndex: Int,
        val persistSession: Boolean
    )

    private var queueSnapshot: List<TrackWithDownload> = emptyList()
    private var seekHoldUntilMs: Long = 0L
    private var pendingPlayRequest: PendingPlayRequest? = null
    private val playbackStartTracker = PlaybackStartTracker()
    private val scrobbleTracker = ScrobbleThresholdTracker(
        nowMs = { android.os.SystemClock.elapsedRealtime() }
    )

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _state.update { it.copy(isPlaying = isPlaying) }
            val current = _state.value.currentTrack
            if (isPlaying) {
                startProgressTicker()
                val currentIndex = _state.value.currentIndex
                if (playbackStartTracker.onIsPlayingChanged(current, currentIndex, isPlaying = true) && current != null) {
                    onTrackPlaybackStarted?.invoke(current)
                }
                if (current != null && scrobbleTracker.currentTrackId != current.track.id) {
                    scrobbleTracker.onTrackStarted(
                        trackId = current.track.id,
                        durationMs = _state.value.durationMs.takeIf { d -> d > 0L } ?: current.track.durationMs,
                        isPlaying = true
                    )
                } else {
                    dispatchScrobbleAction(current, scrobbleTracker.onIsPlayingChanged(true))
                }
            } else {
                dispatchScrobbleAction(current, scrobbleTracker.onIsPlayingChanged(false))
                persistCurrentSession()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val controller = mediaController ?: return
            val now = android.os.SystemClock.elapsedRealtime()
            val effectiveDuration = controller.duration.takeIf { d -> d > 0L }
                ?: _state.value.currentTrack?.track?.durationMs
                ?: 0L
            if (effectiveDuration > 0L) {
                scrobbleTracker.onDurationUpdated(effectiveDuration)
            }
            _state.update {
                it.copy(
                    isBuffering = playbackState == Player.STATE_BUFFERING,
                    durationMs = effectiveDuration,
                    positionMs = if (now < seekHoldUntilMs) it.positionMs else controller.currentPosition.coerceAtLeast(0L),
                    bufferedPositionMs = controller.bufferedPosition.coerceAtLeast(0L),
                    isSeekable = controller.isCurrentMediaItemSeekable
                )
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val previousTrack = _state.value.currentTrack
            val controller = mediaController
            val wasPlaying = controller?.isPlaying == true
            val incomingId = mediaItem?.mediaId
            val isRepeat = reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
            val isChangingTrack = incomingId != scrobbleTracker.currentTrackId
            if (previousTrack != null && (isChangingTrack || isRepeat)) {
                dispatchScrobbleAction(
                    previousTrack,
                    scrobbleTracker.onTick(isCurrentlyPlaying = wasPlaying)
                )
            }

            syncCurrentTrackFromPlayer()
            persistCurrentSession()
            val currentItem = _state.value.currentTrack
            val currentIndex = _state.value.currentIndex
            val isPlaybackActive = controller?.let { it.playWhenReady || it.isPlaying } ?: false
            if (playbackStartTracker.onMediaItemTransition(currentItem, currentIndex, reason, isPlaybackActive) &&
                currentItem != null
            ) {
                onTrackPlaybackStarted?.invoke(currentItem)
            }

            val scrobbleDuration = controller?.duration?.takeIf { d -> d > 0L }
                ?: currentItem?.track?.durationMs
                ?: 0L
            val forceReset = isRepeat ||
                (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
                    currentItem?.track?.id != scrobbleTracker.currentTrackId)
            scrobbleTracker.onTrackStarted(
                trackId = currentItem?.track?.id,
                durationMs = scrobbleDuration,
                isPlaying = wasPlaying,
                forceReset = forceReset
            )

            val t = currentItem?.track
            if (t != null) {
                CrashReportManager.recordBreadcrumb(
                    "PLAYBACK",
                    "Transition reason=$reason codec=${t.codec} ${t.bitDepth}bit/${t.sampleRateHz}Hz src=${t.sourceType}"
                )
            }
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            _state.update { it.copy(shuffleEnabled = shuffleModeEnabled) }
            persistCurrentSession()
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            _state.update { it.copy(repeatMode = repeatMode) }
            persistCurrentSession()
        }

        override fun onPlayerError(error: PlaybackException) {
            val safeErrorMessage = OpenSubsonicAuthSigner.redactUrl(
                error.localizedMessage ?: "Unable to decode or reach audio stream (${error.errorCodeName})."
            )
            Log.e("PlaybackController", "Playback error (${error.errorCodeName}): $safeErrorMessage")
            CrashReportManager.recordNonFatal(
                tag = "ExoPlayer",
                message = "Playback failed (${error.errorCodeName}): $safeErrorMessage",
                throwable = error
            )
            _state.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = false,
                    errorMessage = safeErrorMessage
                )
            }
        }
    }

    fun connect() {
        if (controllerFuture != null) return
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        controllerFuture = future
        future.addListener(
            {
                runCatching {
                    val controller = future.get()
                    mediaController = controller
                    controller.addListener(playerListener)
                    val pending = pendingPlayRequest
                    if (pending != null) {
                        pendingPlayRequest = null
                        applyQueueAndPlay(
                            controller = controller,
                            tracks = pending.tracks,
                            startIndex = pending.startIndex,
                            autoPlay = true,
                            startPositionMs = 0L,
                            persistSession = pending.persistSession
                        )
                    } else {
                        syncCurrentTrackFromPlayer()
                        if (controller.mediaItemCount == 0) {
                            restoreLastSavedSession()
                        } else {
                            playbackStartTracker.seedActiveTrack(
                                track = _state.value.currentTrack,
                                index = _state.value.currentIndex,
                                isPlaying = controller.isPlaying
                            )
                            scrobbleTracker.onTrackStarted(
                                trackId = _state.value.currentTrack?.track?.id,
                                durationMs = _state.value.durationMs,
                                isPlaying = controller.isPlaying
                            )
                            if (controller.isPlaying) {
                                startProgressTicker()
                            }
                        }
                    }
                }.onFailure {
                    Log.e("PlaybackController", "Failed to bind MediaController", it)
                }
            },
            ContextCompat.getMainExecutor(context)
        )
    }

    fun playQueue(
        tracks: List<TrackWithDownload>,
        startIndex: Int = 0,
        persistSession: Boolean = true
    ) {
        if (tracks.isEmpty()) return
        val safeIndex = startIndex.coerceIn(0, tracks.lastIndex)
        queueSnapshot = tracks
        val controller = mediaController
        if (controller == null) {
            pendingPlayRequest = PendingPlayRequest(
                tracks = tracks,
                startIndex = safeIndex,
                persistSession = persistSession
            )
            // Seed UI state immediately so Now Playing opens smoothly while MediaController connects
            val activeTrack = tracks[safeIndex]
            _state.update {
                it.copy(
                    queue = tracks,
                    currentIndex = safeIndex,
                    currentTrack = activeTrack,
                    positionMs = 0L,
                    durationMs = activeTrack.track.durationMs,
                    isBuffering = true,
                    errorMessage = null
                )
            }
            connect()
            return
        }
        pendingPlayRequest = null
        applyQueueAndPlay(
            controller = controller,
            tracks = tracks,
            startIndex = safeIndex,
            autoPlay = true,
            startPositionMs = 0L,
            persistSession = persistSession
        )
    }

    fun togglePlayPause() {
        val controller = mediaController ?: return
        _state.update { it.copy(errorMessage = null) }
        if (controller.isPlaying) {
            controller.pause()
        } else {
            if (controller.playbackState == Player.STATE_IDLE && controller.mediaItemCount > 0) {
                controller.prepare()
            }
            controller.play()
        }
    }

    fun skipToNext() {
        val controller = mediaController ?: return
        if (controller.hasNextMediaItem()) {
            controller.seekToNextMediaItem()
        }
    }

    fun skipToPrevious() {
        val controller = mediaController ?: return
        if (controller.currentPosition > 3_500L) {
            scrobbleTracker.onSeekTo(0L)
            controller.seekTo(0L)
        } else if (controller.hasPreviousMediaItem()) {
            controller.seekToPreviousMediaItem()
        } else {
            scrobbleTracker.onSeekTo(0L)
            controller.seekTo(0L)
        }
    }

    fun seekTo(positionMs: Long) {
        val controller = mediaController ?: return
        val maxDuration = controller.duration.takeIf { it > 0L } ?: _state.value.durationMs
        val clamped = if (maxDuration > 0L) {
            positionMs.coerceIn(0L, maxDuration)
        } else {
            positionMs.coerceAtLeast(0L)
        }
        scrobbleTracker.onSeekTo(clamped)
        CrashReportManager.recordBreadcrumb(
            "SEEK",
            "target=${clamped}ms playerDur=${controller.duration}ms seekable=${controller.isCurrentMediaItemSeekable}"
        )
        seekHoldUntilMs = android.os.SystemClock.elapsedRealtime() + 700L
        controller.seekTo(clamped)
        _state.update {
            it.copy(
                positionMs = clamped,
                isSeekable = controller.isCurrentMediaItemSeekable
            )
        }
    }

    fun jumpToQueueIndex(index: Int) {
        val controller = mediaController ?: return
        if (index in 0 until controller.mediaItemCount) {
            controller.seekToDefaultPosition(index)
            controller.play()
        }
    }

    fun toggleShuffle() {
        val controller = mediaController ?: return
        controller.shuffleModeEnabled = !controller.shuffleModeEnabled
    }

    fun cycleRepeatMode() {
        val controller = mediaController ?: return
        controller.repeatMode = when (controller.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    fun clearError() {
        _state.update { it.copy(errorMessage = null) }
    }

    fun refreshCurrentTrackMetadata(updatedTracks: List<TrackWithDownload>) {
        if (queueSnapshot.isEmpty()) return
        val map = updatedTracks.associateBy { it.track.id }
        val refreshedQueue = queueSnapshot.map { existing ->
            val updated = map[existing.track.id] ?: return@map existing
            if (updated.track.artworkPath.isNullOrBlank() && !existing.track.artworkPath.isNullOrBlank()) {
                updated.copy(track = updated.track.copy(artworkPath = existing.track.artworkPath))
            } else {
                updated
            }
        }
        queueSnapshot = refreshedQueue
        val idx = _state.value.currentIndex
        val current = refreshedQueue.getOrNull(idx)
        _state.update {
            it.copy(
                queue = refreshedQueue,
                currentTrack = current ?: it.currentTrack
            )
        }
    }

    private fun applyQueueAndPlay(
        controller: MediaController,
        tracks: List<TrackWithDownload>,
        startIndex: Int,
        autoPlay: Boolean,
        startPositionMs: Long,
        persistSession: Boolean = true
    ) {
        val resolvedPairs = tracks.map { item -> buildMediaItem(item) }
        val mediaItems = resolvedPairs.map { it.first }
        controller.setMediaItems(mediaItems, startIndex, startPositionMs)
        controller.prepare()
        if (autoPlay) controller.play()

        val activePair = resolvedPairs.getOrNull(startIndex)
        val activeTrack = tracks.getOrNull(startIndex)
        _state.update {
            it.copy(
                queue = tracks,
                currentIndex = startIndex,
                currentTrack = activeTrack,
                playingFromOfflineCache = activePair?.second == true,
                positionMs = startPositionMs,
                durationMs = activeTrack?.track?.durationMs ?: 0L,
                errorMessage = null
            )
        }
        if (persistSession) {
            persistCurrentSession()
        }
        if (playbackStartTracker.onQueueApplied(activeTrack, startIndex, autoPlay) && activeTrack != null) {
            onTrackPlaybackStarted?.invoke(activeTrack)
        }
        scrobbleTracker.onTrackStarted(
            trackId = activeTrack?.track?.id,
            durationMs = activeTrack?.track?.durationMs ?: 0L,
            isPlaying = autoPlay && controller.isPlaying,
            forceReset = true
        )
        startProgressTicker()
    }

    /**
     * Resolves playback URI in strict audiophile reliability order:
     * 1. Completed in-app offline download file (zero network, instant seeking)
     * 2. Persisted local SAF content:// URI
     * 3. Authenticated remote WebDAV / HTTPS stream URL
     */
    private fun buildMediaItem(item: TrackWithDownload): Pair<MediaItem, Boolean> {
        val downloadPath = item.download?.takeIf { it.status == DownloadStatus.COMPLETED }?.localFilePath
        val offlineFile = downloadPath?.let { File(it) }?.takeIf { it.exists() && it.length() > 0L }
        val (resolvedUri, fromOfflineCache) = if (offlineFile != null) {
            Uri.fromFile(offlineFile) to true
        } else {
            val streamUrl = OpenSubsonicDownloadResolver.ensureRawPlaybackStreamUrl(item.track)
            Uri.parse(streamUrl) to false
        }

        val artworkUri = item.track.artworkPath?.let { path ->
            val file = File(path)
            if (file.exists()) Uri.fromFile(file) else null
        }

        val metadata = MediaMetadata.Builder()
            .setTitle(item.track.title)
            .setArtist(item.track.artist)
            .setAlbumTitle(item.track.album)
            .setArtworkUri(artworkUri)
            .build()

        val mediaItem = MediaItem.Builder()
            .setMediaId(item.track.id)
            .setUri(resolvedUri)
            .setMediaMetadata(metadata)
            .build()

        return mediaItem to fromOfflineCache
    }

    private fun syncCurrentTrackFromPlayer() {
        val controller = mediaController ?: return
        val index = controller.currentMediaItemIndex
        val currentId = controller.currentMediaItem?.mediaId
        val track = queueSnapshot.getOrNull(index)
            ?: queueSnapshot.firstOrNull { it.track.id == currentId }
        val isOfflineCached = track?.download?.let {
            it.status == DownloadStatus.COMPLETED && !it.localFilePath.isNullOrBlank() && File(it.localFilePath).exists()
        } == true

        _state.update {
            it.copy(
                currentTrack = track ?: it.currentTrack,
                currentIndex = index,
                queue = queueSnapshot,
                isPlaying = controller.isPlaying,
                shuffleEnabled = controller.shuffleModeEnabled,
                repeatMode = controller.repeatMode,
                isSeekable = controller.isCurrentMediaItemSeekable,
                durationMs = controller.duration.takeIf { d -> d > 0L } ?: track?.track?.durationMs ?: it.durationMs,
                positionMs = controller.currentPosition.coerceAtLeast(0L),
                playingFromOfflineCache = isOfflineCached
            )
        }
    }

    private fun startProgressTicker() {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (isActive) {
                val controller = mediaController
                if (controller != null) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    val currentTrack = _state.value.currentTrack
                    val effectiveDuration = controller.duration.takeIf { d -> d > 0L }
                        ?: currentTrack?.track?.durationMs
                        ?: _state.value.durationMs
                    _state.update {
                        it.copy(
                            positionMs = if (now < seekHoldUntilMs) it.positionMs else controller.currentPosition.coerceAtLeast(0L),
                            durationMs = controller.duration.takeIf { d -> d > 0L } ?: it.durationMs,
                            bufferedPositionMs = controller.bufferedPosition.coerceAtLeast(0L),
                            isPlaying = controller.isPlaying,
                            isSeekable = controller.isCurrentMediaItemSeekable
                        )
                    }
                    if (currentTrack != null && scrobbleTracker.currentTrackId != currentTrack.track.id) {
                        scrobbleTracker.onTrackStarted(
                            trackId = currentTrack.track.id,
                            durationMs = effectiveDuration,
                            isPlaying = controller.isPlaying
                        )
                    }
                    dispatchScrobbleAction(
                        currentTrack,
                        scrobbleTracker.onTick(
                            isCurrentlyPlaying = controller.isPlaying,
                            durationMs = effectiveDuration
                        )
                    )
                }
                delay(500L)
            }
        }
    }

    private fun dispatchScrobbleAction(
        trackWithDownload: TrackWithDownload?,
        result: ScrobbleTickResult
    ) {
        if (!result.hasAction || trackWithDownload == null) return
        val engine = openSubsonicSyncEngine ?: return
        val track = trackWithDownload.track
        if (ExternalAudioResolver.isTransientExternalTrack(track)) return
        if (!OpenSubsonicDownloadResolver.isOpenSubsonicTrack(track)) return

        scope.launch(Dispatchers.IO) {
            if (result.sendNowPlaying) {
                engine.sendNowPlayingIfEnabled(track)
            }
            val playedAtMs = result.submitScrobblePlayedAtMs
            if (playedAtMs != null) {
                engine.submitTrackScrobbleWithOutbox(track, playedAtMs = playedAtMs)
            }
        }
    }

    private fun restoreLastSavedSession() {
        scope.launch(Dispatchers.IO) {
            val (session, queue) = repository.loadSavedPlaybackSession()
            if (session != null && queue.isNotEmpty()) {
                val safeIndex = session.currentIndex.coerceIn(0, queue.lastIndex)
                scope.launch(Dispatchers.Main.immediate) {
                    val controller = mediaController ?: return@launch
                    // Never clobber an active or pending queue (e.g. cold-start "Open with PureBit")
                    if (queueSnapshot.isNotEmpty() || pendingPlayRequest != null || controller.mediaItemCount > 0) {
                        return@launch
                    }
                    queueSnapshot = queue
                    controller.shuffleModeEnabled = session.shuffleEnabled
                    controller.repeatMode = session.repeatMode
                    applyQueueAndPlay(
                        controller = controller,
                        tracks = queue,
                        startIndex = safeIndex,
                        autoPlay = false,
                        startPositionMs = session.positionMs
                    )
                }
            }
        }
    }

    private fun persistCurrentSession() {
        val snapshot = _state.value
        if (queueSnapshot.isEmpty()) return
        // Never persist transient external ACTION_VIEW URIs since Android revokes their grants after restart
        if (queueSnapshot.any { ExternalAudioResolver.isTransientExternalTrack(it.track) }) return
        val trackIds = queueSnapshot.map { it.track.id }
        scope.launch(Dispatchers.IO) {
            repository.savePlaybackSession(
                currentTrackId = snapshot.currentTrack?.track?.id,
                currentIndex = snapshot.currentIndex.coerceAtLeast(0),
                positionMs = snapshot.positionMs,
                shuffleEnabled = snapshot.shuffleEnabled,
                repeatMode = snapshot.repeatMode,
                queueTrackIds = trackIds
            )
        }
    }
}
