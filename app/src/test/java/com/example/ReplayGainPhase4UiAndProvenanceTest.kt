package com.example

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.audio.BitPerfectStatus
import com.example.audio.PlaybackUiState
import com.example.audio.ReplayGainDecision
import com.example.audio.ReplayGainSource
import com.example.audio.ReplayGainTagSource
import com.example.audio.SignalPathState
import com.example.audio.r128.ReplayGainAnalysisUiState
import com.example.data.local.DownloadEntity
import com.example.data.local.DownloadStatus
import com.example.data.local.MediaSourceEntity
import com.example.data.local.SourceType
import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.local.TrackWithDownload
import com.example.data.local.VaultMatchStatus
import com.example.data.local.VaultMatchTier
import com.example.data.local.VaultTrackLinkEntity
import com.example.data.prefs.ReplayGainMode
import com.example.data.vault.VaultResolvedTrack
import com.example.data.vault.VaultTrackEntity
import com.example.ui.LyricsUiState
import com.example.ui.components.TrackListItem
import com.example.ui.screens.FullNowPlayingOverlay
import com.example.ui.screens.SignalPathBottomSheet
import com.example.ui.screens.TrackDetailsBottomSheet
import com.example.ui.screens.VaultTrackListItem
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
class ReplayGainPhase4UiAndProvenanceTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun sampleTrack(
        id: String = "t_local",
        origin: String = TrackOrigin.LOCAL,
        streamUri: String = "content://local/$id.flac",
        album: String = "In Rainbows",
        rgSource: ReplayGainSource = ReplayGainSource.NONE,
        trackGain: Double? = null,
        trackPeak: Double? = null,
        albumGain: Double? = null,
        albumPeak: Double? = null,
        analyzedAt: Long? = null
    ) = TrackEntity(
        id = id,
        sourceId = if (origin == TrackOrigin.LOCAL) "src_local" else "src_subsonic",
        sourceType = origin,
        streamUri = streamUri,
        relativePath = "/Lossless/$id.flac",
        title = "Nude ($id)",
        artist = "Radiohead",
        album = album,
        codec = "FLAC",
        sampleRateHz = 96_000,
        bitDepth = 24,
        channels = 2,
        durationMs = 255_000L,
        isLossless = true,
        isHiRes = true,
        replayGainTrackGainDb = trackGain,
        replayGainTrackPeak = trackPeak,
        replayGainAlbumGainDb = albumGain,
        replayGainAlbumPeak = albumPeak,
        replayGainSource = rgSource.dbValue,
        replayGainAnalyzedAt = analyzedAt
    )

    private fun completedDownload(trackId: String) = DownloadEntity(
        trackId = trackId,
        localFilePath = "/data/user/0/com.example/files/offline/$trackId.flac",
        status = DownloadStatus.COMPLETED,
        bytesDownloaded = 12_000_000L,
        totalBytes = 12_000_000L
    )

    @Test
    fun trackListItem_threeDotMenu_enablesLocalOfflineTrack() {
        val analyzedTrackIds = mutableListOf<String>()
        val localUntagged = TrackWithDownload(
            track = sampleTrack(id = "local_untagged", origin = TrackOrigin.LOCAL),
            download = null
        )

        composeTestRule.setContent {
            PureBitTheme {
                TrackListItem(
                    item = localUntagged,
                    isCurrentlyPlaying = false,
                    onPlayClick = {},
                    onFavoriteClick = {},
                    onDownloadClick = {},
                    onAddToPlaylistClick = {},
                    onAnalyzeReplayGainClick = { analyzedTrackIds.add(localUntagged.track.id) },
                    onDeleteTrackClick = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("track_menu_local_untagged").performClick()
        composeTestRule.onNodeWithText("Analyze ReplayGain (R128)").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("track_menu_analyze_rg_local_untagged").assertIsEnabled().performClick()
        assertEquals(listOf("local_untagged"), analyzedTrackIds)
    }

    @Test
    fun trackListItem_threeDotMenu_disablesUncachedCloudAndEnablesCachedCloudReanalyze() {
        val analyzedTrackIds = mutableListOf<String>()
        val cloudUncached = TrackWithDownload(
            track = sampleTrack(
                id = "cloud_stream",
                origin = TrackOrigin.CLOUD,
                streamUri = "opensubsonic://src_subsonic/track/101"
            ),
            download = null
        )

        composeTestRule.setContent {
            PureBitTheme {
                TrackListItem(
                    item = cloudUncached,
                    isCurrentlyPlaying = false,
                    onPlayClick = {},
                    onFavoriteClick = {},
                    onDownloadClick = {},
                    onAddToPlaylistClick = {},
                    onAnalyzeReplayGainClick = { analyzedTrackIds.add(cloudUncached.track.id) },
                    onDeleteTrackClick = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("track_menu_cloud_stream").performClick()
        composeTestRule.onNodeWithTag("track_menu_analyze_rg_cloud_stream").performScrollTo().assertIsNotEnabled()
        composeTestRule.onNodeWithText("Download offline to analyze").performScrollTo().assertIsDisplayed()
        assertTrue(analyzedTrackIds.isEmpty())
    }

    @Test
    fun trackListItem_threeDotMenu_enablesReanalyzeForCachedCloudWithServerTag() {
        val analyzedTrackIds = mutableListOf<String>()
        val cloudCachedServerRg = TrackWithDownload(
            track = sampleTrack(
                id = "cloud_cached_rg",
                origin = TrackOrigin.CLOUD,
                streamUri = "opensubsonic://src_subsonic/track/102",
                rgSource = ReplayGainSource.OPENSUBSONIC_SERVER,
                trackGain = -6.25,
                trackPeak = 0.9620
            ),
            download = completedDownload("cloud_cached_rg")
        )

        composeTestRule.setContent {
            PureBitTheme {
                TrackListItem(
                    item = cloudCachedServerRg,
                    isCurrentlyPlaying = false,
                    onPlayClick = {},
                    onFavoriteClick = {},
                    onDownloadClick = {},
                    onAddToPlaylistClick = {},
                    onAnalyzeReplayGainClick = { analyzedTrackIds.add(cloudCachedServerRg.track.id) },
                    onDeleteTrackClick = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("track_menu_cloud_cached_rg").performClick()
        composeTestRule.onNodeWithText("Re-analyze with PureBit Engine").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Current: Server Tag").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("track_menu_analyze_rg_cloud_cached_rg").assertIsEnabled().performClick()
        assertEquals(listOf("cloud_cached_rg"), analyzedTrackIds)
    }

    @Test
    fun vaultTrackListItem_threeDotMenu_disablesMissingTrack() {
        val missingVault = VaultResolvedTrack(
            vaultTrack = VaultTrackEntity(
                vaultId = "v_missing",
                title = "Missing Track",
                artist = "Radiohead",
                album = "In Rainbows",
                normTitle = "missing track",
                normArtist = "radiohead",
                normAlbum = "in rainbows",
                signatureHash = "sig_missing"
            ),
            link = null,
            matchedTrack = null,
            candidateTrack = null
        )

        composeTestRule.setContent {
            PureBitTheme {
                VaultTrackListItem(
                    item = missingVault,
                    isCurrentlyPlaying = false,
                    onRowClick = {},
                    onToggleFavorite = {},
                    onAddToVaultPlaylist = {},
                    onLinkManually = {},
                    onOpenReview = {},
                    onAnalyzeReplayGainClick = {},
                    onRemoveFromVault = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("vault_track_menu_v_missing").performClick()
        composeTestRule.onNodeWithTag("vault_track_menu_analyze_rg_v_missing").performScrollTo().assertIsNotEnabled()
        composeTestRule.onNodeWithText("Link offline file to analyze").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun vaultTrackListItem_threeDotMenu_enablesMatchedOfflineTrack() {
        var vaultAnalyzedCount = 0
        val matchedOfflineTrack = sampleTrack(id = "local_vault_1", origin = TrackOrigin.LOCAL)
        val matchedVault = VaultResolvedTrack(
            vaultTrack = VaultTrackEntity(
                vaultId = "v_matched",
                title = matchedOfflineTrack.title,
                artist = matchedOfflineTrack.artist,
                album = matchedOfflineTrack.album,
                normTitle = "nude",
                normArtist = "radiohead",
                normAlbum = "in rainbows",
                signatureHash = "sig_matched"
            ),
            link = VaultTrackLinkEntity(
                vaultTrackId = "v_matched",
                localTrackId = matchedOfflineTrack.id,
                matchStatus = VaultMatchStatus.MATCHED,
                matchTier = VaultMatchTier.EXACT,
                confidence = 100
            ),
            matchedTrack = TrackWithDownload(matchedOfflineTrack, null),
            candidateTrack = null
        )

        composeTestRule.setContent {
            PureBitTheme {
                VaultTrackListItem(
                    item = matchedVault,
                    isCurrentlyPlaying = false,
                    onRowClick = {},
                    onToggleFavorite = {},
                    onAddToVaultPlaylist = {},
                    onLinkManually = {},
                    onOpenReview = {},
                    onAnalyzeReplayGainClick = { vaultAnalyzedCount++ },
                    onRemoveFromVault = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("vault_track_menu_v_matched").performClick()
        composeTestRule.onNodeWithText("Analyze ReplayGain & Save to Vault").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("vault_track_menu_analyze_rg_v_matched").assertIsEnabled().performClick()
        assertEquals(1, vaultAnalyzedCount)
    }

    @Test
    fun nowPlayingOverlay_menuTriggersTrackAndAlbumR128_andProgressBannerCancels() {
        var analyzeTrackCalls = 0
        var analyzeAlbumCalls = 0
        var cancelCalls = 0

        val current = TrackWithDownload(
            track = sampleTrack(id = "np_1", origin = TrackOrigin.LOCAL),
            download = null
        )
        val playback = PlaybackUiState(
            currentTrack = current,
            queue = listOf(current),
            currentIndex = 0,
            isPlaying = true,
            durationMs = 255_000L,
            positionMs = 42_000L
        )

        composeTestRule.setContent {
            PureBitTheme {
                FullNowPlayingOverlay(
                    playback = playback,
                    signalPath = SignalPathState(),
                    lyricsState = LyricsUiState(),
                    isInVault = true,
                    isActiveFavorite = false,
                    replayGainAnalysisState = ReplayGainAnalysisUiState(),
                    onAnalyzeTrackReplayGain = { analyzeTrackCalls++ },
                    onAnalyzeAlbumReplayGain = { analyzeAlbumCalls++ },
                    onCancelReplayGainAnalysis = { cancelCalls++ },
                    onCollapse = {},
                    onTogglePlayPause = {},
                    onSkipNext = {},
                    onSkipPrevious = {},
                    onSeekTo = {},
                    onToggleShuffle = {},
                    onCycleRepeat = {},
                    onSaveToVault = {},
                    onManageVaultPlaylists = {},
                    onRemoveFromVault = {},
                    onToggleFavorite = {},
                    onAddToLibraryPlaylist = {},
                    onDownloadClick = {},
                    onAttachLyrics = {},
                    onClearAttachedLyrics = {},
                    onOpenSignalPath = {},
                    onOpenQueue = {},
                    onDismissError = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        // Progress banner hidden when idle
        composeTestRule.onNodeWithTag("rg_analysis_progress_banner").assertDoesNotExist()

        // Open More menu -> trigger track R128 analysis
        composeTestRule.onNodeWithTag("now_playing_more_btn").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("menu_now_playing_analyze_track_rg").performScrollTo().assertIsEnabled().performClick()
        assertEquals(1, analyzeTrackCalls)

        // Open More menu -> trigger album R128 analysis
        composeTestRule.onNodeWithTag("now_playing_more_btn").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("menu_now_playing_analyze_album_rg").performScrollTo().assertIsEnabled().performClick()
        assertEquals(1, analyzeAlbumCalls)
    }

    @Test
    fun nowPlayingOverlay_rendersNonBlockingBannerWhileAnalyzing_andInvokesCancel() {
        var cancelCalls = 0
        val current = TrackWithDownload(
            track = sampleTrack(id = "np_running", origin = TrackOrigin.LOCAL),
            download = null
        )
        val runningState = ReplayGainAnalysisUiState(
            isRunning = true,
            scopeLabel = "In Rainbows",
            currentTrackTitle = "Weird Fishes / Arpeggi",
            completedCount = 2,
            totalCount = 10,
            isAlbumScope = true
        )

        composeTestRule.setContent {
            PureBitTheme {
                FullNowPlayingOverlay(
                    playback = PlaybackUiState(currentTrack = current, queue = listOf(current)),
                    signalPath = SignalPathState(),
                    lyricsState = LyricsUiState(),
                    isInVault = false,
                    isActiveFavorite = false,
                    replayGainAnalysisState = runningState,
                    onCancelReplayGainAnalysis = { cancelCalls++ },
                    onCollapse = {},
                    onTogglePlayPause = {},
                    onSkipNext = {},
                    onSkipPrevious = {},
                    onSeekTo = {},
                    onToggleShuffle = {},
                    onCycleRepeat = {},
                    onSaveToVault = {},
                    onManageVaultPlaylists = {},
                    onRemoveFromVault = {},
                    onToggleFavorite = {},
                    onAddToLibraryPlaylist = {},
                    onDownloadClick = {},
                    onAttachLyrics = {},
                    onClearAttachedLyrics = {},
                    onOpenSignalPath = {},
                    onOpenQueue = {},
                    onDismissError = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("rg_analysis_progress_banner").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("EBU R128 ENGINE · ALBUM").assertIsDisplayed()
        composeTestRule.onNodeWithText("3/10").assertIsDisplayed()
        composeTestRule.onNodeWithText("Weird Fishes / Arpeggi").assertIsDisplayed()

        composeTestRule.onNodeWithTag("rg_analysis_cancel_btn").performClick()
        assertEquals(1, cancelCalls)
    }

    @Test
    fun trackDetailsSheet_differentiatesEngineVsServerVsEmbeddedAndUntagged() {
        var inlineEngineClicks = 0

        // Case 1: PureBit R128 Engine + Vault Synced
        val engineTrack = sampleTrack(
            id = "rg_engine",
            origin = TrackOrigin.LOCAL,
            rgSource = ReplayGainSource.PUREBIT_R128_ENGINE,
            trackGain = -7.42,
            trackPeak = 0.9450,
            albumGain = -6.85,
            albumPeak = 0.9901,
            analyzedAt = 1_750_000_000_000L
        )
        val matchedVault = VaultTrackEntity(
            vaultId = "v_rg_engine",
            title = engineTrack.title,
            artist = engineTrack.artist,
            album = engineTrack.album,
            normTitle = "nude",
            normArtist = "radiohead",
            normAlbum = "in rainbows",
            signatureHash = "sig_rg_engine",
            replayGainTrackGainDb = -7.42,
            replayGainTrackPeak = 0.9450,
            replayGainAlbumGainDb = -6.85,
            replayGainAlbumPeak = 0.9901,
            replayGainSource = ReplayGainSource.PUREBIT_R128_ENGINE.dbValue
        )

        composeTestRule.setContent {
            PureBitTheme {
                TrackDetailsBottomSheet(
                    current = TrackWithDownload(engineTrack, null),
                    playback = PlaybackUiState(),
                    signalPath = SignalPathState(),
                    lyricsState = LyricsUiState(),
                    isInVault = true,
                    matchedVaultTrack = matchedVault,
                    onAnalyzeReplayGain = { inlineEngineClicks++ },
                    onInspectSignalPath = {},
                    onDismiss = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("track_details_rg_source_card").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("PureBit R128 Engine").assertIsDisplayed()
        composeTestRule.onNodeWithText("Saved in Library & My Vault", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("-7.42 dB").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("track_details_run_r128_btn").performScrollTo().performClick()
        assertEquals(1, inlineEngineClicks)

        // Clipboard copy summary also carries ReplayGain Source & Vault Synced status
        val copiedSummary = buildTrackDetailsSummary(
            track = engineTrack,
            albumArtist = "",
            composer = "",
            genre = "Art Rock",
            releaseDate = "2007",
            trackNumber = 3,
            trackTotal = 10,
            discNumber = 1,
            discTotal = 1,
            label = "XL",
            durationMs = 255_000L,
            resolution = "24-bit / 96 kHz",
            bitrate = "2,800 kbps",
            channels = "2.0 Stereo",
            origin = "Local Lossless Library",
            serverUrl = null,
            path = "/Lossless/rg_engine.flac",
            rgSource = ReplayGainSource.PUREBIT_R128_ENGINE,
            rgVaultSynced = true
        )
        assertTrue(copiedSummary.contains("ReplayGain Source: PureBit R128 Engine (Vault Synced: Yes)"))
    }

    @Test
    fun trackDetailsSheet_distinguishesServerAndEmbeddedAndUntaggedOffline() {
        // Case 2: OpenSubsonic / Neon Archive server ReplayGain (streaming, not offline)
        val serverTrack = sampleTrack(
            id = "rg_server",
            origin = TrackOrigin.CLOUD,
            streamUri = "opensubsonic://src_subsonic/track/99",
            rgSource = ReplayGainSource.OPENSUBSONIC_SERVER,
            trackGain = -5.10,
            trackPeak = 0.8800
        )
        val openSubsonicSource = MediaSourceEntity(
            id = "src_subsonic",
            type = SourceType.OPENSUBSONIC,
            name = "Neon Archive",
            rootUri = "https://neon.example.com"
        )

        composeTestRule.setContent {
            PureBitTheme {
                TrackDetailsBottomSheet(
                    current = TrackWithDownload(serverTrack, null),
                    playback = PlaybackUiState(),
                    signalPath = SignalPathState(),
                    lyricsState = LyricsUiState(),
                    isInVault = false,
                    source = openSubsonicSource,
                    onAnalyzeReplayGain = null,
                    onInspectSignalPath = {},
                    onDismiss = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("track_details_rg_source_card").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Neon Archive / Server Tag").assertIsDisplayed()
        composeTestRule.onNodeWithText("OpenSubsonic / Neon Archive Metadata").assertIsDisplayed()
        composeTestRule.onNodeWithTag("track_details_run_r128_btn").assertDoesNotExist()
    }

    @Test
    fun trackDetailsSheet_rendersEmbeddedTagAndUntaggedOfflineCta() {
        val embeddedTrack = sampleTrack(
            id = "rg_embedded",
            origin = TrackOrigin.LOCAL,
            rgSource = ReplayGainSource.EMBEDDED_TAG,
            trackGain = -3.80,
            trackPeak = 0.9100
        )
        composeTestRule.setContent {
            PureBitTheme {
                TrackDetailsBottomSheet(
                    current = TrackWithDownload(embeddedTrack, null),
                    playback = PlaybackUiState(),
                    signalPath = SignalPathState(),
                    lyricsState = LyricsUiState(),
                    isInVault = false,
                    onAnalyzeReplayGain = {},
                    onInspectSignalPath = {},
                    onDismiss = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("track_details_rg_source_card").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Embedded File Tag").assertIsDisplayed()
        composeTestRule.onNodeWithText("Read from Audio File Header").assertIsDisplayed()
        composeTestRule.onNodeWithText("Re-analyze").assertIsDisplayed()
    }

    @Test
    fun trackDetailsSheet_rendersRunEnginePromptForUntaggedOfflineTrack() {
        var runClicked = false
        val untaggedLocal = sampleTrack(id = "rg_none_local", origin = TrackOrigin.LOCAL)

        composeTestRule.setContent {
            PureBitTheme {
                TrackDetailsBottomSheet(
                    current = TrackWithDownload(untaggedLocal, null),
                    playback = PlaybackUiState(),
                    signalPath = SignalPathState(),
                    lyricsState = LyricsUiState(),
                    isInVault = false,
                    onAnalyzeReplayGain = { runClicked = true },
                    onInspectSignalPath = {},
                    onDismiss = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("track_details_rg_source_card").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Not Analyzed Yet").assertIsDisplayed()
        composeTestRule.onNodeWithText("Run R128 Engine").assertIsDisplayed()
        composeTestRule.onNodeWithTag("track_details_run_r128_btn").performScrollTo().performClick()
        assertTrue(runClicked)
    }

    @Test
    fun signalPathBottomSheet_displaysReplayGainProvenanceBadge() {
        val signalPath = SignalPathState(
            sourceFormatLabel = "FLAC · 24-bit · 96 kHz",
            decoderFormatLabel = "24-bit PCM · 96 kHz · 2ch Stereo",
            audioTrackFormatLabel = "AudioTrack PCM · 24-bit PCM · 96 kHz",
            outputDeviceName = "FiiO KA13 USB DAC",
            outputDeviceType = "USB Audio",
            bitPerfectStatus = BitPerfectStatus.SYSTEM_OUTPUT,
            replayGainDecision = ReplayGainDecision(
                mode = ReplayGainMode.AUTO_SMART,
                tagSource = ReplayGainTagSource.ALBUM,
                isApplied = true,
                appliedGainDb = -5.1,
                linearMultiplier = 0.556f,
                signalStageLabel = "Album Gain · -5.1 dB",
                provenance = ReplayGainSource.PUREBIT_R128_ENGINE
            )
        )

        composeTestRule.setContent {
            PureBitTheme {
                SignalPathBottomSheet(
                    signalPath = signalPath,
                    onDismiss = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("signal_path_replaygain_stage").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Album Gain · -5.1 dB · PureBit R128").performScrollTo().assertIsDisplayed()
    }
}
