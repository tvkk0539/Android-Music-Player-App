package com.example.audio

/**
 * Events emitted by [ScrobbleThresholdTracker] on a playback tick.
 * Kept immutable and zero-allocation on idle ticks via [NONE].
 */
data class ScrobbleTickResult(
    val sendNowPlaying: Boolean = false,
    val submitScrobblePlayedAtMs: Long? = null
) {
    val hasAction: Boolean
        get() = sendNowPlaying || submitScrobblePlayedAtMs != null

    companion object {
        val NONE = ScrobbleTickResult()
    }
}

/**
 * Pure-Kotlin, deterministic state machine enforcing industry-standard anti-skip and anti-seek
 * thresholds for outbound OpenSubsonic `/rest/scrobble` reporting.
 *
 * Strictly separate from [PlaybackStartTracker] / [PlaybackHistoryCoordinator] (which govern
 * immediate on-device Room playback history across all sources). Zero Android framework
 * dependencies so it runs directly on plain JVM JUnit tests.
 *
 * Rules:
 * - Accumulates actual continuous playing time ONLY while `isPlaying == true`, clamping each
 *   monotonic tick delta to [MAX_TICK_DELTA_MS] so OS sleep gaps and seek jumps never inflate play time.
 * - Fires a best-effort Now Playing ping (`submission = false`) at most once per track session
 *   after [NOW_PLAYING_THRESHOLD_MS] (`3s`) of continuous playback.
 * - Fires a completed scrobble (`submission = true`) at most once per track session once:
 *   - `durationMs >= 20_000L`: `minOf(durationMs / 2L, 240_000L)` (50% or 4 minutes, whichever comes first)
 *   - `durationMs in 1L..19_999L`: `maxOf(durationMs / 2L, 5_000L)` (at least 50% and >= 5s)
 *   - `durationMs <= 0L` (unknown): `30_000L`
 * - Resets cleanly on track switch, repeat transition (`forceReset = true`), or explicit replay
 *   seek back near `0` (`<= 3_000L` ms) after the track has already scrobbled.
 */
class ScrobbleThresholdTracker(
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val wallClockMs: () -> Long = { System.currentTimeMillis() }
) {
    var currentTrackId: String? = null
        private set
    var currentDurationMs: Long = 0L
        private set
    var currentAccumulatedPlayMs: Long = 0L
        private set
    var hasSentNowPlaying: Boolean = false
        private set
    var hasSubmittedScrobble: Boolean = false
        private set

    private var isPlaying: Boolean = false
    private var lastTickMonoMs: Long? = null

    fun onTrackStarted(
        trackId: String?,
        durationMs: Long,
        isPlaying: Boolean,
        forceReset: Boolean = false
    ) {
        if (trackId.isNullOrBlank()) {
            reset()
            return
        }
        val safeDuration = durationMs.coerceAtLeast(0L)
        if (!forceReset && trackId == currentTrackId) {
            if (safeDuration > 0L) {
                currentDurationMs = safeDuration
            }
            this.isPlaying = isPlaying
            lastTickMonoMs = if (isPlaying) (lastTickMonoMs ?: nowMs()) else null
            return
        }

        currentTrackId = trackId
        currentDurationMs = safeDuration
        currentAccumulatedPlayMs = 0L
        hasSentNowPlaying = false
        hasSubmittedScrobble = false
        this.isPlaying = isPlaying
        lastTickMonoMs = if (isPlaying) nowMs() else null
    }

    fun onDurationUpdated(durationMs: Long) {
        if (currentTrackId != null && durationMs > 0L) {
            currentDurationMs = durationMs
        }
    }

    /**
     * Updates playing state. When pausing, flushes the final clamped playing delta up to `nowMs()`
     * and clears the tick anchor so paused wall-clock time never counts toward thresholds.
     */
    fun onIsPlayingChanged(isPlaying: Boolean): ScrobbleTickResult {
        if (currentTrackId == null) {
            this.isPlaying = false
            lastTickMonoMs = null
            return ScrobbleTickResult.NONE
        }
        return if (isPlaying) {
            if (!this.isPlaying) {
                this.isPlaying = true
                lastTickMonoMs = nowMs()
                ScrobbleTickResult.NONE
            } else {
                onTick(isCurrentlyPlaying = true)
            }
        } else {
            val result = if (this.isPlaying) onTick(isCurrentlyPlaying = true) else ScrobbleTickResult.NONE
            this.isPlaying = false
            lastTickMonoMs = null
            result
        }
    }

    /**
     * Handles user seeks or manual restarts (`seekTo` / `skipToPrevious`).
     * Never inflates [currentAccumulatedPlayMs] across seeks. If the track already scrobbled and
     * playback jumps back to near start (`<= REPLAY_NEAR_START_MS`), resets the session so a
     * legitimate repeat listen can scrobble again.
     */
    fun onSeekTo(positionMs: Long) {
        if (currentTrackId == null) return
        if (hasSubmittedScrobble && positionMs <= REPLAY_NEAR_START_MS) {
            currentAccumulatedPlayMs = 0L
            hasSentNowPlaying = false
            hasSubmittedScrobble = false
        }
        lastTickMonoMs = if (isPlaying) nowMs() else null
    }

    /**
     * Advances monotonic listening accumulation using [nowMs] and evaluates Now Playing (`3s`)
     * and Scrobble completion thresholds.
     */
    fun onTick(
        isCurrentlyPlaying: Boolean = this.isPlaying,
        durationMs: Long = this.currentDurationMs
    ): ScrobbleTickResult {
        if (currentTrackId == null) return ScrobbleTickResult.NONE
        if (durationMs > 0L) {
            currentDurationMs = durationMs
        }
        if (!isCurrentlyPlaying) {
            this.isPlaying = false
            lastTickMonoMs = null
            return ScrobbleTickResult.NONE
        }

        val now = nowMs()
        val previous = lastTickMonoMs
        if (!this.isPlaying || previous == null) {
            this.isPlaying = true
            lastTickMonoMs = now
            return ScrobbleTickResult.NONE
        }

        lastTickMonoMs = now
        val rawDelta = now - previous
        if (rawDelta <= 0L) return ScrobbleTickResult.NONE

        val clampedDelta = rawDelta.coerceAtMost(MAX_TICK_DELTA_MS)
        currentAccumulatedPlayMs += clampedDelta

        var triggerNowPlaying = false
        var triggerScrobbleAt: Long? = null

        if (!hasSentNowPlaying && currentAccumulatedPlayMs >= NOW_PLAYING_THRESHOLD_MS) {
            hasSentNowPlaying = true
            triggerNowPlaying = true
        }

        val threshold = scrobbleThresholdForDurationMs(currentDurationMs)
        if (!hasSubmittedScrobble && currentAccumulatedPlayMs >= threshold) {
            hasSubmittedScrobble = true
            triggerScrobbleAt = wallClockMs()
        }

        return if (!triggerNowPlaying && triggerScrobbleAt == null) {
            ScrobbleTickResult.NONE
        } else {
            ScrobbleTickResult(
                sendNowPlaying = triggerNowPlaying,
                submitScrobblePlayedAtMs = triggerScrobbleAt
            )
        }
    }

    fun reset() {
        currentTrackId = null
        currentDurationMs = 0L
        currentAccumulatedPlayMs = 0L
        hasSentNowPlaying = false
        hasSubmittedScrobble = false
        isPlaying = false
        lastTickMonoMs = null
    }

    companion object {
        const val MAX_TICK_DELTA_MS = 2_000L
        const val NOW_PLAYING_THRESHOLD_MS = 3_000L
        const val SHORT_TRACK_BOUNDARY_MS = 20_000L
        const val MIN_SHORT_TRACK_PLAY_MS = 5_000L
        const val MAX_SCROBBLE_THRESHOLD_MS = 240_000L
        const val UNKNOWN_DURATION_THRESHOLD_MS = 30_000L
        const val REPLAY_NEAR_START_MS = 3_000L

        fun scrobbleThresholdForDurationMs(durationMs: Long): Long = when {
            durationMs >= SHORT_TRACK_BOUNDARY_MS -> minOf(durationMs / 2L, MAX_SCROBBLE_THRESHOLD_MS)
            durationMs in 1L until SHORT_TRACK_BOUNDARY_MS -> maxOf(durationMs / 2L, MIN_SHORT_TRACK_PLAY_MS)
            else -> UNKNOWN_DURATION_THRESHOLD_MS
        }
    }
}
