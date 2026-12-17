package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.audio.BitPerfectStatus
import com.example.audio.ReplayGainPrioritySelector
import com.example.audio.ReplayGainResolver
import com.example.audio.ReplayGainSource
import com.example.audio.ReplayGainTagSource
import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.prefs.PureBitPreferences
import com.example.data.prefs.ReplayGainMode
import com.example.data.prefs.ReplayGainNeonPriority
import com.example.data.vault.VaultTrackEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReplayGainNeonPriorityPhase2Test {

    private fun neonTrack(
        embeddedGain: Double? = null,
        serverGain: Double? = null,
        r128Gain: Double? = null
    ) = TrackEntity(
        id = "neon_1",
        sourceId = "src_neon",
        sourceType = TrackOrigin.CLOUD,
        streamUri = "https://neon.example.com/rest/stream?id=neon_1&format=raw",
        title = "Studio Master",
        artist = "Kurokawa",
        album = "Midnight Reference",
        embeddedRgTrackGainDb = embeddedGain,
        embeddedRgTrackPeak = if (embeddedGain != null) 0.85 else null,
        serverRgTrackGainDb = serverGain,
        serverRgTrackPeak = if (serverGain != null) 0.96 else null,
        r128RgTrackGainDb = r128Gain,
        r128RgTrackPeak = if (r128Gain != null) 0.91 else null,
        forensicsMasteringGrade = "S+",
        forensicsLufs = -10.6
    )

    private fun navidromeTrack(
        embeddedGain: Double? = null,
        serverGain: Double? = null,
        r128Gain: Double? = null
    ) = TrackEntity(
        id = "nav_1",
        sourceId = "src_navidrome",
        sourceType = TrackOrigin.CLOUD,
        streamUri = "https://nav.example.com/rest/stream?id=nav_1&format=raw",
        title = "Standard OpenSubsonic Track",
        artist = "Miles Davis",
        album = "Kind of Blue",
        embeddedRgTrackGainDb = embeddedGain,
        embeddedRgTrackPeak = if (embeddedGain != null) 0.82 else null,
        serverRgTrackGainDb = serverGain,
        serverRgTrackPeak = if (serverGain != null) 0.94 else null,
        r128RgTrackGainDb = r128Gain,
        r128RgTrackPeak = if (r128Gain != null) 0.89 else null
    )

    @Test
    fun preferences_persistsAndDefaultsReplayGainNeonPriorityCleanly() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PureBitPreferences(context)

        assertEquals(ReplayGainNeonPriority.PREFER_NEON_SERVER, ReplayGainNeonPriority.fromName(null))
        assertEquals(ReplayGainNeonPriority.PREFER_NEON_SERVER, ReplayGainNeonPriority.fromName("UNKNOWN"))

        prefs.setReplayGainNeonPriority(ReplayGainNeonPriority.PREFER_LOCAL_R128)
        assertEquals(ReplayGainNeonPriority.PREFER_LOCAL_R128, prefs.settingsFlow.first().replayGainNeonPriority)

        prefs.setReplayGainNeonPriority(ReplayGainNeonPriority.PREFER_NEON_SERVER)
        assertEquals(ReplayGainNeonPriority.PREFER_NEON_SERVER, prefs.settingsFlow.first().replayGainNeonPriority)
    }

    @Test
    fun neonTrack_embeddedAlwaysWinsOverBothNeonServerAndLocalR128() {
        val allThree = neonTrack(embeddedGain = -2.5, serverGain = -7.4, r128Gain = -5.1)

        val dPreferNeon = ReplayGainResolver.resolve(
            track = allThree,
            queue = listOf(allThree),
            currentIndex = 0,
            shuffleEnabled = false,
            mode = ReplayGainMode.TRACK,
            preampDb = 0.0f,
            preventClipping = true,
            bitPerfectStatus = BitPerfectStatus.SYSTEM_OUTPUT,
            neonPriority = ReplayGainNeonPriority.PREFER_NEON_SERVER
        )
        assertEquals(ReplayGainSource.EMBEDDED_TAG, dPreferNeon.provenance)
        assertEquals(-2.5, dPreferNeon.appliedGainDb, 0.01)
        assertTrue(dPreferNeon.selectionReason.contains("Embedded", ignoreCase = true))

        val dPreferLocal = ReplayGainResolver.resolve(
            track = allThree,
            queue = listOf(allThree),
            currentIndex = 0,
            shuffleEnabled = false,
            mode = ReplayGainMode.TRACK,
            preampDb = 0.0f,
            preventClipping = true,
            bitPerfectStatus = BitPerfectStatus.SYSTEM_OUTPUT,
            neonPriority = ReplayGainNeonPriority.PREFER_LOCAL_R128
        )
        assertEquals(ReplayGainSource.EMBEDDED_TAG, dPreferLocal.provenance)
        assertEquals(-2.5, dPreferLocal.appliedGainDb, 0.01)
    }

    @Test
    fun neonTrack_withoutEmbeddedHonorsNeonPrioritySettingAcrossBothBranchesAndFallbacks() {
        val bothServerAndR128 = neonTrack(embeddedGain = null, serverGain = -7.4, r128Gain = -5.1)

        val preferNeon = ReplayGainResolver.resolve(
            track = bothServerAndR128,
            queue = listOf(bothServerAndR128),
            currentIndex = 0,
            shuffleEnabled = false,
            mode = ReplayGainMode.TRACK,
            preampDb = 0.0f,
            preventClipping = true,
            bitPerfectStatus = BitPerfectStatus.SYSTEM_OUTPUT,
            neonPriority = ReplayGainNeonPriority.PREFER_NEON_SERVER
        )
        assertEquals(ReplayGainSource.OPENSUBSONIC_SERVER, preferNeon.provenance)
        assertEquals(-7.4, preferNeon.appliedGainDb, 0.01)

        val preferLocal = ReplayGainResolver.resolve(
            track = bothServerAndR128,
            queue = listOf(bothServerAndR128),
            currentIndex = 0,
            shuffleEnabled = false,
            mode = ReplayGainMode.TRACK,
            preampDb = 0.0f,
            preventClipping = true,
            bitPerfectStatus = BitPerfectStatus.SYSTEM_OUTPUT,
            neonPriority = ReplayGainNeonPriority.PREFER_LOCAL_R128
        )
        assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, preferLocal.provenance)
        assertEquals(-5.1, preferLocal.appliedGainDb, 0.01)

        // Fallback when preferred slot is missing
        val onlyR128 = neonTrack(embeddedGain = null, serverGain = null, r128Gain = -5.1)
        val fallbackToR128 = ReplayGainResolver.resolve(
            track = onlyR128,
            queue = listOf(onlyR128),
            currentIndex = 0,
            shuffleEnabled = false,
            mode = ReplayGainMode.TRACK,
            preampDb = 0.0f,
            preventClipping = true,
            bitPerfectStatus = BitPerfectStatus.SYSTEM_OUTPUT,
            neonPriority = ReplayGainNeonPriority.PREFER_NEON_SERVER
        )
        assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, fallbackToR128.provenance)
        assertEquals(-5.1, fallbackToR128.appliedGainDb, 0.01)

        val onlyServer = neonTrack(embeddedGain = null, serverGain = -7.4, r128Gain = null)
        val fallbackToServer = ReplayGainResolver.resolve(
            track = onlyServer,
            queue = listOf(onlyServer),
            currentIndex = 0,
            shuffleEnabled = false,
            mode = ReplayGainMode.TRACK,
            preampDb = 0.0f,
            preventClipping = true,
            bitPerfectStatus = BitPerfectStatus.SYSTEM_OUTPUT,
            neonPriority = ReplayGainNeonPriority.PREFER_LOCAL_R128
        )
        assertEquals(ReplayGainSource.OPENSUBSONIC_SERVER, fallbackToServer.provenance)
        assertEquals(-7.4, fallbackToServer.appliedGainDb, 0.01)
    }

    @Test
    fun standardNavidromeAndLocalTracks_areCompletelyUnaffectedByNeonPriorityToggle() {
        val navBoth = navidromeTrack(embeddedGain = null, serverGain = -6.8, r128Gain = -4.3)
        assertFalse(navBoth.hasNeonForensics)

        val underNeonDefault = ReplayGainResolver.resolve(
            track = navBoth,
            queue = listOf(navBoth),
            currentIndex = 0,
            shuffleEnabled = false,
            mode = ReplayGainMode.TRACK,
            preampDb = 0.0f,
            preventClipping = true,
            bitPerfectStatus = BitPerfectStatus.SYSTEM_OUTPUT,
            neonPriority = ReplayGainNeonPriority.PREFER_NEON_SERVER
        )
        assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, underNeonDefault.provenance)
        assertEquals(-4.3, underNeonDefault.appliedGainDb, 0.01)

        val underLocalPref = ReplayGainResolver.resolve(
            track = navBoth,
            queue = listOf(navBoth),
            currentIndex = 0,
            shuffleEnabled = false,
            mode = ReplayGainMode.TRACK,
            preampDb = 0.0f,
            preventClipping = true,
            bitPerfectStatus = BitPerfectStatus.SYSTEM_OUTPUT,
            neonPriority = ReplayGainNeonPriority.PREFER_LOCAL_R128
        )
        assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, underLocalPref.provenance)
        assertEquals(-4.3, underLocalPref.appliedGainDb, 0.01)

        // When Navidrome track carries embedded tags, Embedded still wins #1
        val navEmbedded = navidromeTrack(embeddedGain = -2.1, serverGain = -6.8, r128Gain = -4.3)
        val embeddedDecision = ReplayGainResolver.resolve(
            track = navEmbedded,
            queue = listOf(navEmbedded),
            currentIndex = 0,
            shuffleEnabled = false,
            mode = ReplayGainMode.TRACK,
            preampDb = 0.0f,
            preventClipping = true,
            bitPerfectStatus = BitPerfectStatus.SYSTEM_OUTPUT,
            neonPriority = ReplayGainNeonPriority.PREFER_NEON_SERVER
        )
        assertEquals(ReplayGainSource.EMBEDDED_TAG, embeddedDecision.provenance)
        assertEquals(-2.1, embeddedDecision.appliedGainDb, 0.01)
    }

    @Test
    fun selector_mergesVaultFallbackSlotAndRespectsAlbumTrackLoyaltyAndBitPerfectLock() {
        val neonServerOnly = neonTrack(embeddedGain = null, serverGain = -8.0, r128Gain = null)
        val vaultR128 = VaultTrackEntity(
            vaultId = "v1",
            title = "Studio Master",
            artist = "Kurokawa",
            album = "Midnight Reference",
            normTitle = "studio master",
            normArtist = "kurokawa",
            normAlbum = "midnight reference",
            signatureHash = "sig",
            replayGainTrackGainDb = -4.9,
            replayGainTrackPeak = 0.88,
            replayGainSource = ReplayGainSource.PUREBIT_R128_ENGINE.dbValue
        )

        // PREFER_NEON_SERVER chooses Neon Server over Vault R128
        val preferServer = ReplayGainResolver.resolve(
            track = neonServerOnly,
            queue = listOf(neonServerOnly),
            currentIndex = 0,
            shuffleEnabled = false,
            mode = ReplayGainMode.TRACK,
            preampDb = 0.0f,
            preventClipping = true,
            bitPerfectStatus = BitPerfectStatus.SYSTEM_OUTPUT,
            vaultFallback = vaultR128,
            neonPriority = ReplayGainNeonPriority.PREFER_NEON_SERVER
        )
        assertEquals(ReplayGainSource.OPENSUBSONIC_SERVER, preferServer.provenance)
        assertEquals(-8.0, preferServer.appliedGainDb, 0.01)

        // PREFER_LOCAL_R128 seamlessly elevates Vault R128 over Neon Server
        val preferVaultR128 = ReplayGainResolver.resolve(
            track = neonServerOnly,
            queue = listOf(neonServerOnly),
            currentIndex = 0,
            shuffleEnabled = false,
            mode = ReplayGainMode.TRACK,
            preampDb = 0.0f,
            preventClipping = true,
            bitPerfectStatus = BitPerfectStatus.SYSTEM_OUTPUT,
            vaultFallback = vaultR128,
            neonPriority = ReplayGainNeonPriority.PREFER_LOCAL_R128
        )
        assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, preferVaultR128.provenance)
        assertEquals(-4.9, preferVaultR128.appliedGainDb, 0.01)

        // Track loyalty in ALBUM mode: if Embedded only carries trackGain, fallback to Embedded trackGain
        // rather than mixing R128 albumGain into Embedded provenance.
        val embeddedTrackOnlyWithR128Album = neonTrack(embeddedGain = -3.0, serverGain = -7.4, r128Gain = -5.0).copy(
            r128RgAlbumGainDb = -5.5,
            r128RgAlbumPeak = 0.92
        )
        val selection = ReplayGainPrioritySelector.select(
            track = embeddedTrackOnlyWithR128Album,
            preferAlbum = true,
            neonPriority = ReplayGainNeonPriority.PREFER_LOCAL_R128
        )
        assertEquals(ReplayGainSource.EMBEDDED_TAG, selection.provenance)
        assertEquals(ReplayGainTagSource.TRACK, selection.tagSource)
        assertEquals(-3.0, selection.gainDb!!, 0.0001)
        assertEquals(3, selection.storedProfiles.size)

        // Bit-Perfect USB Lock always bypasses DSP to unity 1.0f regardless of Neon priority
        val bitPerfectBypassed = ReplayGainResolver.resolve(
            track = embeddedTrackOnlyWithR128Album,
            queue = listOf(embeddedTrackOnlyWithR128Album),
            currentIndex = 0,
            shuffleEnabled = false,
            mode = ReplayGainMode.TRACK,
            preampDb = 2.0f,
            preventClipping = true,
            bitPerfectStatus = BitPerfectStatus.BIT_PERFECT_LOCKED,
            neonPriority = ReplayGainNeonPriority.PREFER_LOCAL_R128
        )
        assertTrue(bitPerfectBypassed.isBypassedForBitPerfect)
        assertFalse(bitPerfectBypassed.isApplied)
        assertEquals(1.0f, bitPerfectBypassed.linearMultiplier, 0.0001f)
        assertEquals(0.0, bitPerfectBypassed.appliedGainDb, 0.0001)
    }
}
