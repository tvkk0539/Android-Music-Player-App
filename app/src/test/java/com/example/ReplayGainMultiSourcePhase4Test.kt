package com.example

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.audio.BitPerfectStatus
import com.example.audio.PlaybackUiState
import com.example.audio.ReplayGainDecision
import com.example.audio.ReplayGainResolver
import com.example.audio.ReplayGainSource
import com.example.audio.ReplayGainTagSource
import com.example.audio.SignalPathState
import com.example.data.local.DownloadEntity
import com.example.data.local.DownloadStatus
import com.example.data.local.MediaSourceEntity
import com.example.data.local.SourceType
import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.local.TrackWithDownload
import com.example.data.prefs.ReplayGainMode
import com.example.data.prefs.ReplayGainNeonPriority
import com.example.ui.LyricsUiState
import com.example.ui.screens.ReplayGainNormalizationSection
import com.example.ui.screens.SignalPathBottomSheet
import com.example.ui.screens.TrackDetailsBottomSheet
import com.example.ui.screens.buildTrackDetailsSummary
import com.example.ui.theme.PureBitTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReplayGainMultiSourcePhase4Test {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun neonSource() = MediaSourceEntity(
        id = "src_neon",
        type = SourceType.OPENSUBSONIC,
        name = "Neon Archive",
        rootUri = "https://neon.example.com"
    )

    private fun completedDownload(trackId: String) = DownloadEntity(
        trackId = trackId,
        localFilePath = "/data/user/0/com.example/files/offline/$trackId.flac",
        status = DownloadStatus.COMPLETED,
        bytesDownloaded = 24_000_000L,
        totalBytes = 24_000_000L
    )

    private fun neonMultiSlotTrack(
        withEmbedded: Boolean,
        withServer: Boolean,
        withR128: Boolean,
        hasNeonForensics: Boolean = true
    ): TrackEntity = TrackEntity(
        id = "t_neon_multi",
        sourceId = "src_neon",
        sourceType = TrackOrigin.CLOUD,
        streamUri = "opensubsonic://src_neon/track/500",
        relativePath = "/Neon/Master/Track500.flac",
        title = "Pyramids (Archival Master)",
        artist = "Frank Ocean",
        album = "Channel Orange",
        codec = "FLAC",
        sampleRateHz = 96_000,
        bitDepth = 24,
        channels = 2,
        durationMs = 593_000L,
        isLossless = true,
        isHiRes = true,
        forensicsAuthenticityBadge = if (hasNeonForensics) "Verified Lossless" else null,
        forensicsLufs = if (hasNeonForensics) -6.6 else null,
        embeddedRgTrackGainDb = if (withEmbedded) -9.15 else null,
        embeddedRgTrackPeak = if (withEmbedded) 0.9100 else null,
        embeddedRgAlbumGainDb = if (withEmbedded) -8.80 else null,
        embeddedRgAlbumPeak = if (withEmbedded) 0.9400 else null,
        serverRgTrackGainDb = if (withServer) -7.40 else null,
        serverRgTrackPeak = if (withServer) 0.9600 else null,
        serverRgAlbumGainDb = if (withServer) -7.10 else null,
        serverRgAlbumPeak = if (withServer) 0.9850 else null,
        r128RgTrackGainDb = if (withR128) -5.20 else null,
        r128RgTrackPeak = if (withR128) 0.8900 else null,
        r128RgAlbumGainDb = if (withR128) -5.05 else null,
        r128RgAlbumPeak = if (withR128) 0.9200 else null,
        replayGainTrackGainDb = when {
            withEmbedded -> -9.15
            withServer -> -7.40
            withR128 -> -5.20
            else -> null
        },
        replayGainTrackPeak = when {
            withEmbedded -> 0.9100
            withServer -> 0.9600
            withR128 -> 0.8900
            else -> null
        },
        replayGainSource = when {
            withEmbedded -> ReplayGainSource.EMBEDDED_TAG.dbValue
            withServer -> ReplayGainSource.OPENSUBSONIC_SERVER.dbValue
            withR128 -> ReplayGainSource.PUREBIT_R128_ENGINE.dbValue
            else -> ReplayGainSource.NONE.dbValue
        },
        replayGainAnalyzedAt = if (withR128) 1_755_000_000_000L else null
    )

    @Test
    fun audioEngineScreen_neonPrioritySegmentedControl_rendersChainAndSwitches() {
        val selectedPriorities = mutableListOf<ReplayGainNeonPriority>()

        composeTestRule.setContent {
            PureBitTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    ReplayGainNormalizationSection(
                        mode = ReplayGainMode.AUTO_SMART,
                        preampDb = 0.0f,
                        preventClipping = true,
                        isBitPerfectLocked = false,
                        decision = ReplayGainDecision(mode = ReplayGainMode.AUTO_SMART),
                        onSelectMode = {},
                        onTogglePreventClipping = {},
                        onChangePreampDb = {},
                        neonPriority = ReplayGainNeonPriority.PREFER_NEON_SERVER,
                        onSelectNeonPriority = { selectedPriorities.add(it) }
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("replaygain_neon_priority_section").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("EMB > NEON > R128").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Embedded file tags always take #1 priority when present",
            substring = true
        ).performScrollTo().assertIsDisplayed()

        composeTestRule.onNodeWithTag("replaygain_neon_priority_prefer_local_r128")
            .performScrollTo()
            .performClick()
        assertEquals(listOf(ReplayGainNeonPriority.PREFER_LOCAL_R128), selectedPriorities)
    }

    @Test
    fun audioEngineScreen_neonPriorityControl_reflectsLocalR128Selection() {
        val selectedPriorities = mutableListOf<ReplayGainNeonPriority>()

        composeTestRule.setContent {
            PureBitTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    ReplayGainNormalizationSection(
                        mode = ReplayGainMode.TRACK,
                        preampDb = 0.0f,
                        preventClipping = true,
                        isBitPerfectLocked = false,
                        decision = ReplayGainDecision(mode = ReplayGainMode.TRACK),
                        onSelectMode = {},
                        onTogglePreventClipping = {},
                        onChangePreampDb = {},
                        neonPriority = ReplayGainNeonPriority.PREFER_LOCAL_R128,
                        onSelectNeonPriority = { selectedPriorities.add(it) }
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("EMB > R128 > NEON").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("replaygain_neon_priority_prefer_neon_server")
            .performScrollTo()
            .performClick()
        assertEquals(listOf(ReplayGainNeonPriority.PREFER_NEON_SERVER), selectedPriorities)
    }

    @Test
    fun trackDetailsSheet_withAllThreeIdentities_showsEmbeddedActiveAndAllThreeSideBySide() {
        val track = neonMultiSlotTrack(withEmbedded = true, withServer = true, withR128 = true)

        composeTestRule.setContent {
            PureBitTheme {
                TrackDetailsBottomSheet(
                    current = TrackWithDownload(track, completedDownload(track.id)),
                    playback = PlaybackUiState(),
                    signalPath = SignalPathState(),
                    lyricsState = LyricsUiState(),
                    isInVault = false,
                    source = neonSource(),
                    neonPriority = ReplayGainNeonPriority.PREFER_LOCAL_R128,
                    onAnalyzeReplayGain = {},
                    onInspectSignalPath = {},
                    onDismiss = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("track_details_rg_active_badge").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("track_details_rg_selection_reason").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("-9.15 dB").performScrollTo().assertIsDisplayed()

        // Side-by-side comparison card renders all 3 stored identities
        composeTestRule.onNodeWithTag("track_details_rg_comparison_card").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("track_details_rg_identity_embedded_tag").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("track_details_rg_identity_opensubsonic_server").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("track_details_rg_identity_purebit_r128_engine").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("track_details_rg_identity_active_embedded_tag").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Neon Archive / Forensics").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun trackDetailsSheet_neonAndR128_honorsPreferNeonServerSetting() {
        val track = neonMultiSlotTrack(withEmbedded = false, withServer = true, withR128 = true)

        composeTestRule.setContent {
            PureBitTheme {
                TrackDetailsBottomSheet(
                    current = TrackWithDownload(track, completedDownload(track.id)),
                    playback = PlaybackUiState(),
                    signalPath = SignalPathState(),
                    lyricsState = LyricsUiState(),
                    isInVault = false,
                    source = neonSource(),
                    neonPriority = ReplayGainNeonPriority.PREFER_NEON_SERVER,
                    onAnalyzeReplayGain = {},
                    onInspectSignalPath = {},
                    onDismiss = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("-7.40 dB").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("track_details_rg_identity_active_opensubsonic_server")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("track_details_rg_identity_active_purebit_r128_engine")
            .assertDoesNotExist()
    }

    @Test
    fun trackDetailsSheet_neonAndR128_honorsPreferLocalR128Setting_andEnrichesCopyInfo() {
        val track = neonMultiSlotTrack(withEmbedded = false, withServer = true, withR128 = true)

        composeTestRule.setContent {
            PureBitTheme {
                TrackDetailsBottomSheet(
                    current = TrackWithDownload(track, completedDownload(track.id)),
                    playback = PlaybackUiState(),
                    signalPath = SignalPathState(),
                    lyricsState = LyricsUiState(),
                    isInVault = false,
                    source = neonSource(),
                    neonPriority = ReplayGainNeonPriority.PREFER_LOCAL_R128,
                    onAnalyzeReplayGain = {},
                    onInspectSignalPath = {},
                    onDismiss = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("-5.20 dB").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("track_details_rg_identity_active_purebit_r128_engine")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("track_details_rg_identity_active_opensubsonic_server")
            .assertDoesNotExist()

        val summary = buildTrackDetailsSummary(
            track = track,
            albumArtist = "Frank Ocean",
            composer = "",
            genre = "Alternative R&B",
            releaseDate = "2012",
            trackNumber = 10,
            trackTotal = 17,
            discNumber = 1,
            discTotal = 1,
            label = "Def Jam",
            durationMs = 593_000L,
            resolution = "24-bit / 96 kHz",
            bitrate = "2,900 kbps",
            channels = "2.0 Stereo",
            origin = "Neon Archive (OpenSubsonic)",
            serverUrl = "https://neon.example.com",
            path = "/Neon/Master/Track500.flac",
            rgTrackGain = -5.20,
            rgTrackPeak = 0.8900,
            rgAlbumGain = -5.05,
            rgAlbumPeak = 0.9200,
            rgSource = ReplayGainSource.PUREBIT_R128_ENGINE,
            rgVaultSynced = false,
            storedProfiles = com.example.audio.ReplayGainPrioritySelector.select(
                track = track,
                preferAlbum = false,
                neonPriority = ReplayGainNeonPriority.PREFER_LOCAL_R128
            ).storedProfiles,
            rgSelectionReason = "Active via Local R128 Priority (PureBit EBU R128 over Neon Archive)"
        )
        assertTrue(summary.contains("ReplayGain Priority Rule: Active via Local R128 Priority"))
        assertTrue(summary.contains("ReplayGain Stored Identities:"))
        assertTrue(summary.contains("Neon Archive (Track -7.40 dB, Album -7.10 dB)"))
        assertTrue(summary.contains("PureBit R128 [ACTIVE] (Track -5.20 dB, Album -5.05 dB)"))
    }

    @Test
    fun replayGainResolverAndSignalPath_distinguishNeonArchiveVsStandardServerTag() {
        val neonTrack = neonMultiSlotTrack(
            withEmbedded = false,
            withServer = true,
            withR128 = true,
            hasNeonForensics = true
        )
        val neonDecision = ReplayGainResolver.resolve(
            track = neonTrack,
            queue = listOf(neonTrack),
            currentIndex = 0,
            shuffleEnabled = false,
            mode = ReplayGainMode.ALBUM,
            preampDb = 0f,
            preventClipping = true,
            bitPerfectStatus = BitPerfectStatus.SYSTEM_OUTPUT,
            neonPriority = ReplayGainNeonPriority.PREFER_NEON_SERVER
        )
        assertEquals(ReplayGainSource.OPENSUBSONIC_SERVER, neonDecision.provenance)
        assertEquals("Neon Archive", neonDecision.provenanceBadgeLabel)
        assertTrue(neonDecision.signalStageLabel.endsWith("· Neon Archive"))

        val navidromeTrack = neonMultiSlotTrack(
            withEmbedded = false,
            withServer = true,
            withR128 = false,
            hasNeonForensics = false
        )
        val navidromeDecision = ReplayGainResolver.resolve(
            track = navidromeTrack,
            queue = listOf(navidromeTrack),
            currentIndex = 0,
            shuffleEnabled = false,
            mode = ReplayGainMode.ALBUM,
            preampDb = 0f,
            preventClipping = true,
            bitPerfectStatus = BitPerfectStatus.SYSTEM_OUTPUT,
            neonPriority = ReplayGainNeonPriority.PREFER_LOCAL_R128
        )
        assertEquals(ReplayGainSource.OPENSUBSONIC_SERVER, navidromeDecision.provenance)
        assertEquals("Server Tag", navidromeDecision.provenanceBadgeLabel)
        assertTrue(navidromeDecision.signalStageLabel.endsWith("· Server Tag"))

        composeTestRule.setContent {
            PureBitTheme {
                SignalPathBottomSheet(
                    signalPath = SignalPathState(
                        sourceFormatLabel = "FLAC · 24-bit · 96 kHz",
                        decoderFormatLabel = "32-bit Float PCM · 96 kHz · Stereo",
                        audioTrackFormatLabel = "AudioTrack PCM · 24-bit PCM · 96 kHz",
                        outputDeviceName = "Wired DAC",
                        outputDeviceType = "USB Audio",
                        bitPerfectStatus = BitPerfectStatus.SYSTEM_OUTPUT,
                        replayGainDecision = neonDecision
                    ),
                    onDismiss = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("signal_path_replaygain_stage").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Album Gain · -7.1 dB · Neon Archive").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(neonDecision.selectionReason).performScrollTo().assertIsDisplayed()
    }
}
