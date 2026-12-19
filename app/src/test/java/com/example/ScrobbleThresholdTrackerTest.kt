package com.example

import com.example.audio.ScrobbleThresholdTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for [ScrobbleThresholdTracker].
 * Verifies anti-skip, anti-pause, anti-seek, sleep-gap clamping, 50% vs 4-minute cap rules,
 * short/unknown duration bounds, zero double-fires, and repeat/replay session resets.
 */
class ScrobbleThresholdTrackerTest {

    private class FakeClocks(
        var monoMs: Long = 10_000L,
        var wallMs: Long = 1_760_000_000_000L
    ) {
        fun advance(ms: Long) {
            monoMs += ms
            wallMs += ms
        }
    }

    @Test
    fun skipAfterFewSeconds_sendsNowPlayingOnceButNeverScrobbles() {
        val clocks = FakeClocks()
        val tracker = ScrobbleThresholdTracker(
            nowMs = { clocks.monoMs },
            wallClockMs = { clocks.wallMs }
        )

        tracker.onTrackStarted(trackId = "t1", durationMs = 180_000L, isPlaying = true)

        var nowPlayingCount = 0
        var scrobbleCount = 0

        // Play 5 seconds in 500ms ticks
        repeat(10) {
            clocks.advance(500L)
            val result = tracker.onTick()
            if (result.sendNowPlaying) nowPlayingCount++
            if (result.submitScrobblePlayedAtMs != null) scrobbleCount++
        }

        assertEquals(1, nowPlayingCount)
        assertEquals(0, scrobbleCount)
        assertEquals(5_000L, tracker.currentAccumulatedPlayMs)

        // Skip to next track
        tracker.onTrackStarted(trackId = "t2", durationMs = 200_000L, isPlaying = true)
        assertEquals(0L, tracker.currentAccumulatedPlayMs)
        assertFalse(tracker.hasSentNowPlaying)
        assertFalse(tracker.hasSubmittedScrobble)
    }

    @Test
    fun pausedTime_doesNotAccumulateTowardThreshold() {
        val clocks = FakeClocks()
        val tracker = ScrobbleThresholdTracker(
            nowMs = { clocks.monoMs },
            wallClockMs = { clocks.wallMs }
        )

        tracker.onTrackStarted(trackId = "t1", durationMs = 180_000L, isPlaying = true)
        // Play 2s -> pause
        repeat(4) {
            clocks.advance(500L)
            assertFalse(tracker.onTick().hasAction)
        }
        assertEquals(2_000L, tracker.currentAccumulatedPlayMs)

        clocks.advance(500L)
        val pauseResult = tracker.onIsPlayingChanged(false)
        assertFalse(pauseResult.hasAction)
        assertEquals(2_500L, tracker.currentAccumulatedPlayMs)

        // Stay paused for 10 minutes
        clocks.advance(600_000L)
        assertFalse(tracker.onTick(isCurrentlyPlaying = false).hasAction)
        assertEquals(2_500L, tracker.currentAccumulatedPlayMs)

        // Resume -> no jump from paused interval
        assertFalse(tracker.onIsPlayingChanged(true).hasAction)
        assertEquals(2_500L, tracker.currentAccumulatedPlayMs)

        // Play another 500ms -> Now Playing triggers cleanly at 3_000L total active play time
        clocks.advance(500L)
        val resumeTick = tracker.onTick()
        assertTrue(resumeTick.sendNowPlaying)
        assertNull(resumeTick.submitScrobblePlayedAtMs)
        assertEquals(3_000L, tracker.currentAccumulatedPlayMs)
    }

    @Test
    fun seekForwardAndDeviceSleepJump_doNotInflateAccumulatedPlayTime() {
        val clocks = FakeClocks()
        val tracker = ScrobbleThresholdTracker(
            nowMs = { clocks.monoMs },
            wallClockMs = { clocks.wallMs }
        )

        tracker.onTrackStarted(trackId = "t1", durationMs = 240_000L, isPlaying = true)
        // Normal 3s listen
        repeat(6) {
            clocks.advance(500L)
            tracker.onTick()
        }
        assertEquals(3_000L, tracker.currentAccumulatedPlayMs)

        // User seeks forward +180s to near end of track
        tracker.onSeekTo(183_000L)
        clocks.advance(500L)
        val afterSeek = tracker.onTick()
        assertNull(afterSeek.submitScrobblePlayedAtMs)
        assertEquals(3_500L, tracker.currentAccumulatedPlayMs)

        // Simulate OS doze / sleep gap of 15 minutes between ticks -> clamped to MAX_TICK_DELTA_MS (2_000L)
        clocks.advance(900_000L)
        val afterSleep = tracker.onTick()
        assertNull(afterSleep.submitScrobblePlayedAtMs)
        assertEquals(5_500L, tracker.currentAccumulatedPlayMs)
    }

    @Test
    fun threeMinuteTrack_scrobblesOnceAt50Percent_andNeverDoubleFires() {
        val clocks = FakeClocks(wallMs = 1_760_100_000_000L)
        val tracker = ScrobbleThresholdTracker(
            nowMs = { clocks.monoMs },
            wallClockMs = { clocks.wallMs }
        )

        tracker.onTrackStarted(trackId = "t3m", durationMs = 180_000L, isPlaying = true)

        var nowPlayingTicks = 0
        val scrobbleTimes = mutableListOf<Long>()

        // Full 3-minute playback (360 ticks x 500ms)
        repeat(360) {
            clocks.advance(500L)
            val result = tracker.onTick()
            if (result.sendNowPlaying) nowPlayingTicks++
            result.submitScrobblePlayedAtMs?.let { scrobbleTimes.add(it) }
        }

        assertEquals(1, nowPlayingTicks)
        assertEquals(1, scrobbleTimes.size)
        // Exactly at 90s elapsed
        assertEquals(1_760_100_090_000L, scrobbleTimes.single())
    }

    @Test
    fun fifteenMinuteTrack_capsScrobbleThresholdAt4Minutes() {
        val clocks = FakeClocks(wallMs = 1_760_200_000_000L)
        val tracker = ScrobbleThresholdTracker(
            nowMs = { clocks.monoMs },
            wallClockMs = { clocks.wallMs }
        )

        tracker.onTrackStarted(trackId = "t15m", durationMs = 900_000L, isPlaying = true)

        var scrobbleAt: Long? = null
        // Play 4m05s (245s) in 500ms ticks
        repeat(490) {
            clocks.advance(500L)
            val result = tracker.onTick()
            if (result.submitScrobblePlayedAtMs != null) {
                assertNull("Expected single scrobble", scrobbleAt)
                scrobbleAt = result.submitScrobblePlayedAtMs
            }
        }

        assertNotNull(scrobbleAt)
        assertEquals(1_760_200_240_000L, scrobbleAt)
    }

    @Test
    fun shortTrackAndUnknownDuration_applySafeThresholdBounds() {
        assertEquals(90_000L, ScrobbleThresholdTracker.scrobbleThresholdForDurationMs(180_000L))
        assertEquals(240_000L, ScrobbleThresholdTracker.scrobbleThresholdForDurationMs(600_000L))
        assertEquals(10_000L, ScrobbleThresholdTracker.scrobbleThresholdForDurationMs(20_000L))
        assertEquals(8_000L, ScrobbleThresholdTracker.scrobbleThresholdForDurationMs(16_000L))
        assertEquals(5_000L, ScrobbleThresholdTracker.scrobbleThresholdForDurationMs(8_000L))
        assertEquals(5_000L, ScrobbleThresholdTracker.scrobbleThresholdForDurationMs(3_000L))
        assertEquals(30_000L, ScrobbleThresholdTracker.scrobbleThresholdForDurationMs(0L))
        assertEquals(30_000L, ScrobbleThresholdTracker.scrobbleThresholdForDurationMs(-5_000L))

        // Unknown duration track scrobbles at 30s
        val clocks = FakeClocks(wallMs = 1_760_300_000_000L)
        val tracker = ScrobbleThresholdTracker(
            nowMs = { clocks.monoMs },
            wallClockMs = { clocks.wallMs }
        )
        tracker.onTrackStarted(trackId = "t_unknown", durationMs = 0L, isPlaying = true)

        var scrobbleAt: Long? = null
        repeat(80) {
            clocks.advance(500L)
            val result = tracker.onTick()
            result.submitScrobblePlayedAtMs?.let { scrobbleAt = it }
        }
        assertEquals(1_760_300_030_000L, scrobbleAt)

        // Short 6s interlude requires >= 5s (not 3s)
        tracker.onTrackStarted(trackId = "t_short", durationMs = 6_000L, isPlaying = true)
        var shortScrobbleAt: Long? = null
        repeat(9) { // 4.5s
            clocks.advance(500L)
            val result = tracker.onTick()
            result.submitScrobblePlayedAtMs?.let { shortScrobbleAt = it }
        }
        assertNull(shortScrobbleAt)
        clocks.advance(500L) // 5.0s
        shortScrobbleAt = tracker.onTick().submitScrobblePlayedAtMs
        assertNotNull(shortScrobbleAt)
    }

    @Test
    fun repeatTransitionAndReplaySeekNearZero_resetSessionSoSecondListenScrobblesAgain() {
        val clocks = FakeClocks()
        val tracker = ScrobbleThresholdTracker(
            nowMs = { clocks.monoMs },
            wallClockMs = { clocks.wallMs }
        )

        tracker.onTrackStarted(trackId = "t_loop", durationMs = 40_000L, isPlaying = true)
        // First listen: 20s triggers scrobble
        var scrobbleCount = 0
        repeat(45) {
            clocks.advance(500L)
            if (tracker.onTick().submitScrobblePlayedAtMs != null) scrobbleCount++
        }
        assertEquals(1, scrobbleCount)

        // Same track ID WITHOUT forceReset (e.g., metadata refresh) MUST NOT reset
        tracker.onTrackStarted(trackId = "t_loop", durationMs = 40_000L, isPlaying = true, forceReset = false)
        assertTrue(tracker.hasSubmittedScrobble)

        // Seek near start AFTER scrobble DOES reset cleanly for repeat listen
        tracker.onSeekTo(1_000L)
        assertFalse(tracker.hasSubmittedScrobble)
        assertFalse(tracker.hasSentNowPlaying)
        assertEquals(0L, tracker.currentAccumulatedPlayMs)

        repeat(45) {
            clocks.advance(500L)
            if (tracker.onTick().submitScrobblePlayedAtMs != null) scrobbleCount++
        }
        assertEquals(2, scrobbleCount)

        // Explicit repeat transition (forceReset = true) resets for 3rd listen
        tracker.onTrackStarted(trackId = "t_loop", durationMs = 40_000L, isPlaying = true, forceReset = true)
        repeat(45) {
            clocks.advance(500L)
            if (tracker.onTick().submitScrobblePlayedAtMs != null) scrobbleCount++
        }
        assertEquals(3, scrobbleCount)
    }

    @Test
    fun seekNearStartBeforeScrobble_keepsCurrentProgressIntact() {
        val clocks = FakeClocks()
        val tracker = ScrobbleThresholdTracker(
            nowMs = { clocks.monoMs },
            wallClockMs = { clocks.wallMs }
        )

        tracker.onTrackStarted(trackId = "t_seek_early", durationMs = 120_000L, isPlaying = true)
        repeat(20) {
            clocks.advance(500L)
            tracker.onTick()
        }
        assertEquals(10_000L, tracker.currentAccumulatedPlayMs)
        assertTrue(tracker.hasSentNowPlaying)
        assertFalse(tracker.hasSubmittedScrobble)

        tracker.onSeekTo(0L)
        assertEquals(10_000L, tracker.currentAccumulatedPlayMs)
        assertTrue(tracker.hasSentNowPlaying)
    }
}
