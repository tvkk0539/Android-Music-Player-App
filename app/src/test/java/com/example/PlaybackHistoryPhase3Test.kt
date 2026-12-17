package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.example.data.local.DownloadEntity
import com.example.data.local.DownloadStatus
import com.example.data.local.PlaybackHistoryEntity
import com.example.data.local.PlaybackHistoryItem
import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.local.TrackWithDownload
import com.example.ui.screens.LibraryHistoryTabContent
import com.example.ui.screens.LibrarySourceFilter
import com.example.ui.screens.filterLibraryHistory
import com.example.ui.screens.formatPlayedAtLabel
import com.example.ui.screens.resolveHistoryTechnicalBadge
import com.example.ui.theme.PureBitTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Phase 3 verification suite for Library `History` Tab UI & display helpers:
 * - [filterLibraryHistory] scoping across [LibrarySourceFilter] modes and search queries
 *   (covering both live tracks and `liveTrack == null` rescan-removed snapshots).
 * - [resolveHistoryTechnicalBadge] live vs snapshot fallback badge formatting.
 * - [formatPlayedAtLabel] relative and calendar-aware timestamp formatting.
 * - [LibraryHistoryTabContent] Robolectric Compose UI verification: live row + `playCount` pill,
 *   rescan-removed `NOT INDEXED` snapshot row, quick actions, Clear History dialog confirmation,
 *   and editorial empty state.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaybackHistoryPhase3Test {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun liveHistoryItem(
        id: String,
        sourceId: String,
        sourceType: String,
        title: String,
        artist: String = "Artist $id",
        album: String = "Album $id",
        codec: String = "FLAC",
        sampleRateHz: Int = 96_000,
        bitDepth: Int = 24,
        bitrateKbps: Int = 2400,
        isLossless: Boolean = true,
        isHiRes: Boolean = true,
        offlineReady: Boolean = false,
        isFavorite: Boolean = false,
        playedAt: Long = 10_000L,
        playCount: Int = 1
    ): PlaybackHistoryItem {
        val track = TrackEntity(
            id = id,
            sourceId = sourceId,
            sourceType = sourceType,
            streamUri = if (sourceType == TrackOrigin.LOCAL) {
                "content://tree/local/$id"
            } else {
                "https://neon.example.com/rest/stream?id=$id&format=raw"
            },
            title = title,
            artist = artist,
            album = album,
            codec = codec,
            sampleRateHz = sampleRateHz,
            bitDepth = bitDepth,
            bitrateKbps = bitrateKbps,
            durationMs = 215_000L,
            isLossless = isLossless,
            isHiRes = isHiRes,
            isFavorite = isFavorite
        )
        val download = if (offlineReady) {
            DownloadEntity(
                trackId = id,
                localFilePath = "/data/user/0/com.example/files/offline/$id.flac",
                status = DownloadStatus.COMPLETED
            )
        } else null
        return PlaybackHistoryItem(
            entry = PlaybackHistoryEntity(
                historyKey = id,
                trackId = id,
                sourceId = sourceId,
                sourceType = sourceType,
                playedAt = playedAt,
                playCount = playCount,
                title = title,
                artist = artist,
                album = album,
                codec = codec,
                sampleRateHz = sampleRateHz,
                bitDepth = bitDepth,
                bitrateKbps = bitrateKbps,
                durationMs = 215_000L,
                isLossless = isLossless,
                isHiRes = isHiRes
            ),
            liveTrack = TrackWithDownload(track = track, download = download)
        )
    }

    private fun orphanedSnapshotItem(
        historyKey: String,
        sourceId: String,
        sourceType: String,
        title: String,
        artist: String = "Snapshot Artist",
        album: String = "Snapshot Album",
        codec: String = "E-AC-3",
        sampleRateHz: Int = 48_000,
        bitDepth: Int = 0,
        bitrateKbps: Int = 768,
        isLossless: Boolean = false,
        isHiRes: Boolean = false,
        playedAt: Long = 5_000L,
        playCount: Int = 2
    ): PlaybackHistoryItem {
        return PlaybackHistoryItem(
            entry = PlaybackHistoryEntity(
                historyKey = historyKey,
                trackId = null,
                sourceId = sourceId,
                sourceType = sourceType,
                playedAt = playedAt,
                playCount = playCount,
                title = title,
                artist = artist,
                album = album,
                codec = codec,
                sampleRateHz = sampleRateHz,
                bitDepth = bitDepth,
                bitrateKbps = bitrateKbps,
                durationMs = 192_000L,
                isLossless = isLossless,
                isHiRes = isHiRes
            ),
            liveTrack = null
        )
    }

    @Test
    fun filterLibraryHistory_respectsSourceFiltersAndSearchQueryAcrossLiveAndSnapshotRows() {
        val localLive = liveHistoryItem(
            id = "trk_local",
            sourceId = "src_sd",
            sourceType = TrackOrigin.LOCAL,
            title = "Moonlight Sonata",
            artist = "Ludwig",
            album = "Piano Works",
            codec = "ALAC"
        )
        val cloudLive = liveHistoryItem(
            id = "trk_neon",
            sourceId = "src_neon",
            sourceType = TrackOrigin.CLOUD,
            title = "Dethadi Dethadi",
            artist = "S.S. Thaman",
            album = "Dookudu [Apple · E-AC-3]",
            codec = "E-AC-3",
            bitDepth = 0,
            sampleRateHz = 48_000,
            bitrateKbps = 810,
            isLossless = false,
            isHiRes = false
        )
        val orphanedLocal = orphanedSnapshotItem(
            historyKey = "trk_orphan_local",
            sourceId = "src_sd",
            sourceType = TrackOrigin.LOCAL,
            title = "Archived Tape Master",
            artist = "Miles Davis",
            album = "Studio Reels",
            codec = "WAV"
        )

        val all = listOf(localLive, cloudLive, orphanedLocal)

        // AllSources
        assertEquals(3, filterLibraryHistory(all, LibrarySourceFilter.AllSources, "").size)

        // LocalOnly includes both live local & orphaned local snapshot
        val localOnly = filterLibraryHistory(all, LibrarySourceFilter.LocalOnly, "")
        assertEquals(listOf("trk_local", "trk_orphan_local"), localOnly.map { it.entry.historyKey })

        // SpecificSource(src_neon)
        val neonOnly = filterLibraryHistory(
            all,
            LibrarySourceFilter.SpecificSource(
                sourceId = "src_neon",
                label = "Neon Archive",
                sourceType = com.example.data.local.SourceType.OPENSUBSONIC
            ),
            ""
        )
        assertEquals(listOf("trk_neon"), neonOnly.map { it.entry.historyKey })

        // Search by codec on snapshot entry when liveTrack == null
        val wavMatches = filterLibraryHistory(all, LibrarySourceFilter.AllSources, "wav")
        assertEquals(listOf("trk_orphan_local"), wavMatches.map { it.entry.historyKey })

        // Search by album combined with LocalOnly
        val pianoMatches = filterLibraryHistory(all, LibrarySourceFilter.LocalOnly, "piano")
        assertEquals(listOf("trk_local"), pianoMatches.map { it.entry.historyKey })
    }

    @Test
    fun resolveHistoryTechnicalBadge_usesLiveBadgeOrSnapshotFallbackCleanly() {
        val liveHiRes = liveHistoryItem(
            id = "trk_live",
            sourceId = "src_sd",
            sourceType = TrackOrigin.LOCAL,
            title = "Live Track",
            codec = "FLAC",
            bitDepth = 24,
            sampleRateHz = 192_000,
            isLossless = true,
            isHiRes = true
        )
        val liveSpec = resolveHistoryTechnicalBadge(liveHiRes)
        assertEquals(liveHiRes.liveTrack!!.track.technicalBadge, liveSpec.label)
        assertTrue(liveSpec.isHiRes)
        assertTrue(liveSpec.isLossless)

        val snapBitDepthSample = orphanedSnapshotItem(
            historyKey = "snap_1",
            sourceId = "src_sd",
            sourceType = TrackOrigin.LOCAL,
            title = "Snap HiRes",
            codec = "flac",
            bitDepth = 24,
            sampleRateHz = 96_000,
            isLossless = true,
            isHiRes = true
        )
        val snap1 = resolveHistoryTechnicalBadge(snapBitDepthSample)
        assertEquals("FLAC • 24-bit/96 kHz", snap1.label)
        assertTrue(snap1.isHiRes)
        assertTrue(snap1.isLossless)

        val snapSampleOnly = orphanedSnapshotItem(
            historyKey = "snap_2",
            sourceId = "src_neon",
            sourceType = TrackOrigin.CLOUD,
            title = "Snap Atmos",
            codec = "e-ac-3",
            bitDepth = 0,
            sampleRateHz = 48_000,
            bitrateKbps = 768,
            isLossless = false,
            isHiRes = false
        )
        val snap2 = resolveHistoryTechnicalBadge(snapSampleOnly)
        assertEquals("E-AC-3 • 48 kHz", snap2.label)
        assertFalse(snap2.isHiRes)

        val snapBitrateFallback = orphanedSnapshotItem(
            historyKey = "snap_3",
            sourceId = "src_neon",
            sourceType = TrackOrigin.CLOUD,
            title = "Snap MP3",
            codec = "mp3",
            bitDepth = 0,
            sampleRateHz = 0,
            bitrateKbps = 320,
            isLossless = false,
            isHiRes = false
        )
        assertEquals("MP3 • 320 kbps", resolveHistoryTechnicalBadge(snapBitrateFallback).label)
    }

    @Test
    fun formatPlayedAtLabel_formatsRelativeYesterdaySameYearAndPriorYearDeterministically() {
        val zone = ZoneId.of("UTC")
        val now = ZonedDateTime.of(2026, 12, 16, 18, 30, 0, 0, zone).toInstant().toEpochMilli()

        assertEquals("Just now", formatPlayedAtLabel(now - 25_000L, now, zone))
        assertEquals("14m ago", formatPlayedAtLabel(now - 14 * 60_000L, now, zone))
        assertEquals("4h ago", formatPlayedAtLabel(now - 4 * 3_600_000L, now, zone))

        val yesterday = ZonedDateTime.of(2026, 12, 15, 21, 15, 0, 0, zone).toInstant().toEpochMilli()
        assertTrue(formatPlayedAtLabel(yesterday, now, zone).startsWith("Yesterday · "))

        val earlierThisYear = ZonedDateTime.of(2026, 11, 2, 9, 5, 0, 0, zone).toInstant().toEpochMilli()
        assertTrue(formatPlayedAtLabel(earlierThisYear, now, zone).startsWith("Nov 2 · "))

        val priorYear = ZonedDateTime.of(2025, 8, 19, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals("Aug 19, 2025", formatPlayedAtLabel(priorYear, now, zone))
    }

    @Test
    fun libraryHistoryTabContent_rendersLiveAndSnapshotRowsPlayCountDialogAndClearFlow() {
        val liveItem = liveHistoryItem(
            id = "trk_live_ui",
            sourceId = "src_neon",
            sourceType = TrackOrigin.CLOUD,
            title = "Midnight City",
            artist = "M83",
            album = "Hurry Up",
            playCount = 3,
            playedAt = System.currentTimeMillis() - 120_000L,
            offlineReady = true
        )
        val orphanItem = orphanedSnapshotItem(
            historyKey = "trk_orphan_ui",
            sourceId = "src_sd",
            sourceType = TrackOrigin.LOCAL,
            title = "Removed Master",
            artist = "Archive Artist",
            album = "Lost Tape",
            playCount = 1,
            playedAt = System.currentTimeMillis() - 300_000L
        )

        var playedKey: String? = null
        var favoritedId: String? = null
        var removedKey: String? = null
        var clearedCount = 0

        composeTestRule.setContent {
            PureBitTheme {
                LibraryHistoryTabContent(
                    allHistoryCount = 2,
                    filteredHistory = listOf(liveItem, orphanItem),
                    currentTrackId = "trk_live_ui",
                    vaultSignatures = emptySet(),
                    isTrackInVault = { _, _ -> false },
                    onPlayHistoryItem = { playedKey = it.entry.historyKey },
                    onToggleFavorite = { favoritedId = it.id },
                    onToggleVault = {},
                    onAddToPlaylist = {},
                    onDownload = {},
                    onInspectDetails = {},
                    onRemoveHistoryEntry = { removedKey = it.historyKey },
                    onClearAllHistory = { clearedCount++ },
                    bottomContentPadding = 16.dp
                )
            }
        }
        composeTestRule.waitForIdle()

        // Verify list, header count, live row with 3× pill, and orphaned row with NOT INDEXED badge
        composeTestRule.onNodeWithTag("library_history_list").assertIsDisplayed()
        composeTestRule.onNodeWithText("2 PLAYED · CAP 200").assertIsDisplayed()
        composeTestRule.onNodeWithText("Midnight City").assertIsDisplayed()
        composeTestRule.onNodeWithText("3×").assertIsDisplayed()
        composeTestRule.onNodeWithText("Removed Master").assertIsDisplayed()
        composeTestRule.onNodeWithText("NOT INDEXED").assertIsDisplayed()

        // Tapping row triggers playback
        composeTestRule.onNodeWithTag("library_history_row_trk_live_ui").performClick()
        composeTestRule.waitForIdle()
        assertEquals("trk_live_ui", playedKey)

        // Tapping favorite button triggers favorite callback
        composeTestRule.onNodeWithTag("history_fav_trk_live_ui").performClick()
        composeTestRule.waitForIdle()
        assertEquals("trk_live_ui", favoritedId)

        // Orphaned row has 1-tap remove button
        composeTestRule.onNodeWithTag("history_remove_trk_orphan_ui").performClick()
        composeTestRule.waitForIdle()
        assertEquals("trk_orphan_ui", removedKey)

        // Clear History opens confirmation dialog and confirms cleanly
        composeTestRule.onNodeWithTag("clear_library_history_btn").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("confirm_clear_library_history_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("confirm_clear_library_history_btn").performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, clearedCount)
    }

    @Test
    fun libraryHistoryTabContent_showsEditorialEmptyStateWhenNoHistoryExists() {
        composeTestRule.setContent {
            PureBitTheme {
                LibraryHistoryTabContent(
                    allHistoryCount = 0,
                    filteredHistory = emptyList(),
                    currentTrackId = null,
                    vaultSignatures = emptySet(),
                    isTrackInVault = { _, _ -> false },
                    onPlayHistoryItem = {},
                    onToggleFavorite = {},
                    onToggleVault = {},
                    onAddToPlaylist = {},
                    onDownload = {},
                    onInspectDetails = {},
                    onRemoveHistoryEntry = {},
                    onClearAllHistory = {},
                    bottomContentPadding = 16.dp
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("library_history_empty_state").assertIsDisplayed()
        composeTestRule.onNodeWithText("No Playback History Yet").assertIsDisplayed()
    }
}
