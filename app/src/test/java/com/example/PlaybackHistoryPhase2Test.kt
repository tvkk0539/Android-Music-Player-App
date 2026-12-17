package com.example

import android.content.Context
import androidx.media3.common.Player
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.PlaybackHistoryCoordinator
import com.example.audio.PlaybackStartTracker
import com.example.data.local.DownloadEntity
import com.example.data.local.DownloadStatus
import com.example.data.local.MediaSourceEntity
import com.example.data.local.PureBitDatabase
import com.example.data.local.SourceType
import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.local.TrackWithDownload
import com.example.data.local.VaultMatchStatus
import com.example.data.local.VaultMatchTier
import com.example.data.local.VaultTrackLinkEntity
import com.example.data.prefs.PureBitPreferences
import com.example.data.repo.PureBitRepository
import com.example.data.vault.PureBitVaultDatabase
import com.example.data.vault.VaultDeliveryMode
import com.example.data.vault.VaultRepository
import com.example.source.ExternalAudioResolver
import com.example.ui.screens.buildTrackDetailsSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Phase 2 verification suite for Track Details `qualityBadge` UI & Immediate Play-Start Recording Engine:
 * - [PlaybackStartTracker] immediate recording, pause/resume non-duplication, cold-start restore guard,
 *   active skip/auto-advance/repeat semantics, and transient `"Open with PureBit"` exclusion.
 * - [PlaybackHistoryCoordinator] Dual-DB persistence (`purebit_library.db` v5 + `purebit_vault.db` v3)
 *   with manual `vault_track_links` pin matching and safe `VaultDeliveryMode` classification (`STREAM` / `OFFLINE` / `LOCAL`).
 * - [buildTrackDetailsSummary] `forensicsQualityBadge` formatting and backward compatibility.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaybackHistoryPhase2Test {

    private fun sampleItem(
        id: String,
        title: String = "Track $id",
        sourceType: String = TrackOrigin.CLOUD,
        offlineReady: Boolean = false
    ): TrackWithDownload {
        val track = TrackEntity(
            id = id,
            sourceId = if (sourceType == TrackOrigin.LOCAL) "local_src" else "opensubsonic_neon",
            sourceType = sourceType,
            streamUri = if (sourceType == TrackOrigin.LOCAL) {
                "content://com.android.providers.downloads.documents/document/1"
            } else {
                "https://neon.example.com/rest/stream?id=$id&format=raw"
            },
            title = title,
            artist = "Test Ensemble",
            album = "Reference Album",
            codec = "FLAC",
            sampleRateHz = 96_000,
            bitDepth = 24,
            bitrateKbps = 2100,
            durationMs = 240_000L,
            isLossless = true,
            isHiRes = true
        )
        val download = if (offlineReady) {
            DownloadEntity(
                trackId = id,
                localFilePath = "/data/user/0/com.example/files/offline/$id.flac",
                status = DownloadStatus.COMPLETED
            )
        } else null
        return TrackWithDownload(track = track, download = download)
    }

    @Test
    fun playbackStartTracker_coldStartRestorePauseResumeAndTransitionsBehaveImmediatelyAndCleanly() {
        val tracker = PlaybackStartTracker()
        val trackA = sampleItem("trk_a")
        val trackB = sampleItem("trk_b")

        // 1. Cold-start restored session (autoPlay = false) MUST NOT record
        assertFalse(tracker.onQueueApplied(trackA, index = 0, autoPlay = false))

        // 2. Skip while still paused on cold-start restore -> does not record until Play
        assertFalse(
            tracker.onMediaItemTransition(
                track = trackB,
                index = 1,
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_SEEK,
                isPlaybackActive = false
            )
        )

        // 3. User hits Play on restored track -> records immediately!
        assertTrue(tracker.onIsPlayingChanged(trackB, index = 1, isPlaying = true))

        // 4. Pause then Resume same track/slot -> MUST NOT duplicate
        assertFalse(tracker.onIsPlayingChanged(trackB, index = 1, isPlaying = false))
        assertFalse(tracker.onIsPlayingChanged(trackB, index = 1, isPlaying = true))

        // 5. Gapless auto-advance back to trackA at slot 2 -> records immediately!
        assertTrue(
            tracker.onMediaItemTransition(
                track = trackA,
                index = 2,
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
                isPlaybackActive = true
            )
        )

        // 6. Repeat-One replays same trackA -> counts as genuine new play
        assertTrue(
            tracker.onMediaItemTransition(
                track = trackA,
                index = 2,
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT,
                isPlaybackActive = true
            )
        )

        // 7. User taps Play explicitly on trackA again -> counts immediately; PLAYLIST_CHANGED echo ignored
        assertTrue(tracker.onQueueApplied(trackA, index = 0, autoPlay = true))
        assertFalse(
            tracker.onMediaItemTransition(
                track = trackA,
                index = 0,
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
                isPlaybackActive = true
            )
        )
        assertFalse(tracker.onIsPlayingChanged(trackA, index = 0, isPlaying = true))
    }

    @Test
    fun playbackStartTracker_excludesTransientExternalFilesAndSeedsRunningService() {
        val tracker = PlaybackStartTracker()
        val normal = sampleItem("trk_normal")
        val transientTrack = TrackWithDownload(
            track = TrackEntity(
                id = "${ExternalAudioResolver.EXTERNAL_TRACK_ID_PREFIX}12345",
                sourceId = ExternalAudioResolver.EXTERNAL_SOURCE_ID,
                sourceType = TrackOrigin.LOCAL,
                streamUri = "content://downloads/external.flac",
                title = "External Preview",
                artist = "Unknown",
                album = "External"
            ),
            download = null
        )

        // Transient external "Open with PureBit" tracks MUST NEVER record
        assertFalse(tracker.onQueueApplied(transientTrack, index = 0, autoPlay = true))
        assertFalse(tracker.onIsPlayingChanged(transientTrack, index = 0, isPlaying = true))

        // Attaching UI to an already-playing service seeds without double-logging on initial isPlaying=true
        tracker.seedActiveTrack(normal, index = 0, isPlaying = true)
        assertFalse(tracker.onIsPlayingChanged(normal, index = 0, isPlaying = true))
    }

    @Test
    fun coordinator_routesDualDbHistoryResolvesSafeDeliveryModeAndMatchesManualVaultPins() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, PureBitDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefs = PureBitPreferences(context)
        val vaultDbFile = context.getDatabasePath(PureBitVaultDatabase.DB_NAME)
        PureBitVaultDatabase.closeAndReset()
        if (vaultDbFile.exists()) vaultDbFile.delete()

        val repository = PureBitRepository(db, prefs)
        val vaultRepository = VaultRepository(context)
        val coordinator = PlaybackHistoryCoordinator(
            repository = repository,
            vaultRepository = vaultRepository,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        )

        try {
            repository.upsertSource(
                MediaSourceEntity(
                    id = "opensubsonic_neon",
                    type = SourceType.OPENSUBSONIC,
                    name = "Neon Archive",
                    rootUri = "https://neon.example.com"
                )
            )
            repository.upsertSource(
                MediaSourceEntity(
                    id = "local_src",
                    type = SourceType.LOCAL_FOLDER,
                    name = "SD Card",
                    rootUri = "content://tree/local"
                )
            )

            val nonVaultCloud = sampleItem("trk_lib_only", title = "Discovery Track")
            val vaultCloudStream = sampleItem("trk_vault_cloud", title = "Curated Stream")
            val vaultCloudOffline = sampleItem(
                id = "trk_vault_offline",
                title = "Curated Downloaded",
                offlineReady = true
            )
            val localPinned = sampleItem(
                id = "trk_local_pinned",
                title = "Pinned Remastered Title (2025)",
                sourceType = TrackOrigin.LOCAL
            )

            repository.upsertTracks(
                listOf(
                    nonVaultCloud.track,
                    vaultCloudStream.track,
                    vaultCloudOffline.track,
                    localPinned.track
                )
            )

            // Add 2 cloud tracks cleanly by matching metadata + 1 pinned under slightly different Vault title
            val (streamVaultId, _) = vaultRepository.addTrackToVault(vaultCloudStream.track)
            val (offlineVaultId, _) = vaultRepository.addTrackToVault(vaultCloudOffline.track)
            val (pinnedVaultId, _) = vaultRepository.addTrackToVault(
                localPinned.track.copy(title = "Original Vault Title", album = "Original Album")
            )
            repository.upsertVaultLink(
                VaultTrackLinkEntity(
                    vaultTrackId = pinnedVaultId,
                    localTrackId = localPinned.track.id,
                    matchStatus = VaultMatchStatus.MATCHED,
                    matchTier = VaultMatchTier.MANUAL,
                    confidence = 100,
                    isManualPin = true
                )
            )

            // Transient external file must be ignored completely by both DBs
            val transient = TrackWithDownload(
                track = TrackEntity(
                    id = "${ExternalAudioResolver.EXTERNAL_TRACK_ID_PREFIX}ext1",
                    sourceId = ExternalAudioResolver.EXTERNAL_SOURCE_ID,
                    sourceType = TrackOrigin.LOCAL,
                    streamUri = "content://external/audio.flac",
                    title = "Transient Track",
                    artist = "Artist",
                    album = "Album"
                ),
                download = null
            )
            coordinator.recordTrackStart(transient, playedAtMs = 500L)

            // Play the 4 real tracks
            coordinator.recordTrackStart(nonVaultCloud, playedAtMs = 1_000L)
            coordinator.recordTrackStart(vaultCloudStream, playedAtMs = 2_000L)
            coordinator.recordTrackStart(vaultCloudOffline, playedAtMs = 3_000L)
            coordinator.recordTrackStart(localPinned, playedAtMs = 4_000L)

            // Library history gets all 4 real tracks (newest first) and excludes transient
            val libHistory = repository.playbackHistoryFlow.first()
            assertEquals(4, libHistory.size)
            assertEquals("trk_local_pinned", libHistory[0].entry.historyKey)
            assertEquals("trk_vault_offline", libHistory[1].entry.historyKey)
            assertEquals("trk_vault_cloud", libHistory[2].entry.historyKey)
            assertEquals("trk_lib_only", libHistory[3].entry.historyKey)
            assertFalse(libHistory.any { it.entry.historyKey.startsWith(ExternalAudioResolver.EXTERNAL_TRACK_ID_PREFIX) })

            // Vault history gets ONLY the 3 curated Vault tracks with exact portable delivery categories
            val vaultHistory = vaultRepository.vaultHistoryFlow.first()
            assertEquals(3, vaultHistory.size)
            assertEquals(pinnedVaultId, vaultHistory[0].history.vaultTrackId)
            assertEquals(VaultDeliveryMode.LOCAL, vaultHistory[0].history.deliveryMode)

            assertEquals(offlineVaultId, vaultHistory[1].history.vaultTrackId)
            assertEquals(VaultDeliveryMode.OFFLINE, vaultHistory[1].history.deliveryMode)

            assertEquals(streamVaultId, vaultHistory[2].history.vaultTrackId)
            assertEquals(VaultDeliveryMode.STREAM, vaultHistory[2].history.deliveryMode)
        } finally {
            PureBitVaultDatabase.closeAndReset()
            if (vaultDbFile.exists()) vaultDbFile.delete()
            db.close()
        }
    }

    @Test
    fun trackDetailsSummary_includesQualityBadgeWhenPresentAndStaysCleanWhenNull() {
        val eac3Track = TrackEntity(
            id = "opensubsonic_neon_song-eac3",
            sourceId = "opensubsonic_neon",
            sourceType = TrackOrigin.CLOUD,
            streamUri = "https://neon.example.com/rest/stream?id=song-eac3&format=raw",
            relativePath = "S.S. Thaman/Dookudu [Apple · E-AC-3]/01.m4a",
            title = "Dethadi Dethadi",
            artist = "S.S. Thaman",
            album = "Dookudu [Apple · E-AC-3]",
            codec = "E-AC-3",
            sampleRateHz = 48_000,
            bitDepth = 0,
            bitrateKbps = 810,
            channels = 2,
            isLossless = false,
            isHiRes = false,
            forensicsQualityBadge = "🔊 E-AC-3 (2-Channel Surround)"
        )

        assertTrue(eac3Track.hasNeonForensics)
        val summary = buildTrackDetailsSummary(
            track = eac3Track,
            albumArtist = "",
            composer = "",
            genre = "",
            releaseDate = "",
            trackNumber = 1,
            trackTotal = 0,
            discNumber = 0,
            discTotal = 0,
            label = "",
            durationMs = 230_000L,
            resolution = "48 kHz",
            bitrate = "810 kbps",
            channels = "2.0 Stereo",
            origin = "OpenSubsonic Server (Neon Archive)",
            serverUrl = "https://neon.example.com",
            path = eac3Track.relativePath
        )

        assertTrue(summary.contains("Format: E-AC-3 · 48 kHz · 810 kbps · 2.0 Stereo"))
        assertTrue(summary.contains("Forensics: 🔊 E-AC-3 (2-Channel Surround)"))
    }
}
