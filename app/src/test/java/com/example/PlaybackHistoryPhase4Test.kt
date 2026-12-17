package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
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
import com.example.data.vault.VaultBackupManager
import com.example.data.vault.VaultDeliveryMode
import com.example.data.vault.VaultHistoryEntryWithTrack
import com.example.data.vault.VaultPlaybackHistoryEntity
import com.example.data.vault.VaultReconciliationEngine
import com.example.data.vault.VaultRepository
import com.example.data.vault.VaultResolvedTrack
import com.example.data.vault.VaultTrackEntity
import com.example.ui.screens.VaultDeliveryTone
import com.example.ui.screens.VaultHistoryTabContent
import com.example.ui.screens.VaultHistoryUiEntry
import com.example.ui.screens.VaultPortableTrackInfoSheet
import com.example.ui.screens.joinAndFilterVaultHistory
import com.example.ui.screens.resolveVaultDeliveryTone
import com.example.ui.theme.PureBitTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Phase 4 verification suite for My Vault `History` Tab UI & `purebit_vault.db` v3 Backup/Restore:
 * - [joinAndFilterVaultHistory] and [resolveVaultDeliveryTone] resolution across live, missing, and delivery modes.
 * - [VaultHistoryTabContent] & [VaultPortableTrackInfoSheet] Robolectric Compose UI verification:
 *   `STREAM` / `OFFLINE` delivery pills, `MISSING` + 1-tap `Link`, `playCount` pill,
 *   Track Info / Favorite / Remove overflow actions, Clear Vault History dialog, and editorial empty state.
 * - [VaultBackupManager] verified v3 export/restore preserving `vault_playback_history`, zero path-column
 *   guarantee across every SQLite table in `purebit_vault.db`, and seamless legacy v2 backup restore upgrade.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaybackHistoryPhase4Test {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun sampleVaultTrack(
        vaultId: String,
        title: String,
        artist: String = "Miles Davis",
        album: String = "Kind of Blue",
        codec: String = "FLAC",
        sampleRateHz: Int = 96_000,
        bitDepth: Int = 24,
        isFavorite: Boolean = false
    ): VaultTrackEntity = VaultTrackEntity(
        vaultId = vaultId,
        title = title,
        artist = artist,
        album = album,
        composer = "Bill Evans",
        year = 1959,
        durationMs = 345_000L,
        codec = codec,
        sampleRateHz = sampleRateHz,
        bitDepth = bitDepth,
        bitrateKbps = 2400,
        isLossless = true,
        isHiRes = bitDepth >= 24,
        isFavorite = isFavorite,
        normTitle = title.lowercase(),
        normArtist = artist.lowercase(),
        normAlbum = album.lowercase(),
        signatureHash = "sig_${vaultId}_abcdef123456"
    )

    private fun sampleResolvedPlayable(
        vaultTrack: VaultTrackEntity,
        localTrackId: String = "trk_${vaultTrack.vaultId}",
        offlineReady: Boolean = false
    ): VaultResolvedTrack {
        val track = TrackEntity(
            id = localTrackId,
            sourceId = "src_neon",
            sourceType = TrackOrigin.CLOUD,
            streamUri = "https://neon.example.com/rest/stream?id=$localTrackId&format=raw",
            title = vaultTrack.title,
            artist = vaultTrack.artist,
            album = vaultTrack.album,
            codec = vaultTrack.codec,
            sampleRateHz = vaultTrack.sampleRateHz,
            bitDepth = vaultTrack.bitDepth,
            durationMs = vaultTrack.durationMs,
            isLossless = true,
            isHiRes = vaultTrack.isHiRes
        )
        val link = VaultTrackLinkEntity(
            vaultTrackId = vaultTrack.vaultId,
            localTrackId = localTrackId,
            matchStatus = VaultMatchStatus.MATCHED,
            matchTier = VaultMatchTier.EXACT,
            confidence = 100
        )
        val dl = if (offlineReady) {
            DownloadEntity(
                trackId = localTrackId,
                localFilePath = "/data/user/0/com.example/files/offline/$localTrackId.flac",
                status = DownloadStatus.COMPLETED
            )
        } else null
        return VaultResolvedTrack(
            vaultTrack = vaultTrack,
            link = link,
            matchedTrack = TrackWithDownload(track = track, download = dl),
            candidateTrack = null
        )
    }

    @Test
    fun joinAndFilterVaultHistory_andDeliveryToneResolveCleanly() {
        assertEquals(VaultDeliveryMode.OFFLINE to VaultDeliveryTone.OFFLINE, resolveVaultDeliveryTone("offline"))
        assertEquals(VaultDeliveryMode.STREAM to VaultDeliveryTone.STREAM, resolveVaultDeliveryTone("STREAM"))
        assertEquals(VaultDeliveryMode.LOCAL to VaultDeliveryTone.LOCAL, resolveVaultDeliveryTone("LOCAL"))
        assertEquals(VaultDeliveryMode.VAULT to VaultDeliveryTone.VAULT, resolveVaultDeliveryTone("unknown"))

        val vtPlayable = sampleVaultTrack("v_1", title = "So What", codec = "FLAC")
        val vtMissing = sampleVaultTrack("v_2", title = "Blue in Green", codec = "ALAC")

        val historyEntries = listOf(
            VaultHistoryEntryWithTrack(
                history = VaultPlaybackHistoryEntity(
                    vaultTrackId = "v_1",
                    playedAt = 2_000L,
                    playCount = 4,
                    deliveryMode = VaultDeliveryMode.STREAM
                ),
                vaultTrack = vtPlayable
            ),
            VaultHistoryEntryWithTrack(
                history = VaultPlaybackHistoryEntity(
                    vaultTrackId = "v_2",
                    playedAt = 1_000L,
                    playCount = 1,
                    deliveryMode = VaultDeliveryMode.OFFLINE
                ),
                vaultTrack = vtMissing
            )
        )
        val resolved = listOf(
            sampleResolvedPlayable(vtPlayable),
            VaultResolvedTrack(vtMissing, link = null, matchedTrack = null, candidateTrack = null)
        )

        val allJoined = joinAndFilterVaultHistory(historyEntries, resolved, "")
        assertEquals(2, allJoined.size)
        assertTrue(allJoined[0].resolved?.isPlayable == true)
        assertFalse(allJoined[1].resolved?.isPlayable == true)

        // Filtering by delivery mode tag matches cleanly
        val offlineMatches = joinAndFilterVaultHistory(historyEntries, resolved, "offline")
        assertEquals(listOf("v_2"), offlineMatches.map { it.vaultTrack.vaultId })

        // Filtering by title matches cleanly
        val titleMatches = joinAndFilterVaultHistory(historyEntries, resolved, "what")
        assertEquals(listOf("v_1"), titleMatches.map { it.vaultTrack.vaultId })
    }

    @Test
    fun vaultHistoryTabContent_rendersDeliveryBadgesMissingLinkActionsAndClearDialog() {
        val vtPlayable = sampleVaultTrack("v_stream", title = "Freddie Freeloader", isFavorite = true)
        val vtMissing = sampleVaultTrack("v_missing", title = "All Blues")

        val playableEntry = VaultHistoryUiEntry(
            history = VaultPlaybackHistoryEntity(
                vaultTrackId = "v_stream",
                playedAt = System.currentTimeMillis() - 90_000L,
                playCount = 3,
                deliveryMode = VaultDeliveryMode.STREAM
            ),
            vaultTrack = vtPlayable,
            resolved = sampleResolvedPlayable(vtPlayable, localTrackId = "trk_stream")
        )
        val missingEntry = VaultHistoryUiEntry(
            history = VaultPlaybackHistoryEntity(
                vaultTrackId = "v_missing",
                playedAt = System.currentTimeMillis() - 300_000L,
                playCount = 1,
                deliveryMode = VaultDeliveryMode.OFFLINE
            ),
            vaultTrack = vtMissing,
            resolved = VaultResolvedTrack(vtMissing, link = null, matchedTrack = null, candidateTrack = null)
        )

        var playedVaultId: String? = null
        var linkedVaultId: String? = null
        var inspectedVaultId: String? = null
        var removedVaultId: String? = null
        var clearedCount = 0

        composeTestRule.setContent {
            PureBitTheme {
                VaultHistoryTabContent(
                    allVaultHistoryCount = 2,
                    filteredHistory = listOf(playableEntry, missingEntry),
                    currentTrackId = "trk_stream",
                    onPlayEntry = { playedVaultId = it.vaultTrack.vaultId },
                    onToggleFavorite = {},
                    onAddToVaultPlaylist = {},
                    onInspectInfo = { inspectedVaultId = it.vaultTrack.vaultId },
                    onLinkManually = { linkedVaultId = it.vaultId },
                    onOpenReview = {},
                    onRemoveEntry = { removedVaultId = it.vaultId },
                    onClearAllVaultHistory = { clearedCount++ },
                    bottomContentPadding = 16.dp
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("vault_history_list").assertIsDisplayed()
        composeTestRule.onNodeWithText("2 PLAYED · CAP 200").assertIsDisplayed()
        composeTestRule.onNodeWithText("Freddie Freeloader").assertIsDisplayed()
        composeTestRule.onNodeWithText("STREAM").assertIsDisplayed()
        composeTestRule.onNodeWithText("3×").assertIsDisplayed()

        composeTestRule.onNodeWithText("All Blues").assertIsDisplayed()
        composeTestRule.onNodeWithText("OFFLINE").assertIsDisplayed()
        composeTestRule.onNodeWithText("MISSING").assertIsDisplayed()

        // Clicking playable row triggers Vault history play
        composeTestRule.onNodeWithTag("vault_history_row_v_stream").performClick()
        composeTestRule.waitForIdle()
        assertEquals("v_stream", playedVaultId)

        // Clicking 1-tap Link button on MISSING row triggers manual linker
        composeTestRule.onNodeWithTag("vault_history_link_v_missing").performClick()
        composeTestRule.waitForIdle()
        assertEquals("v_missing", linkedVaultId)

        // Overflow menu -> Track Info
        composeTestRule.onNodeWithTag("vault_history_menu_v_stream").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("vault_history_info_v_stream").performClick()
        composeTestRule.waitForIdle()
        assertEquals("v_stream", inspectedVaultId)

        // Overflow menu -> Remove from Vault History
        composeTestRule.onNodeWithTag("vault_history_menu_v_missing").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("vault_history_remove_v_missing").performClick()
        composeTestRule.waitForIdle()
        assertEquals("v_missing", removedVaultId)

        // Clear Vault History confirmation dialog
        composeTestRule.onNodeWithTag("clear_vault_history_btn").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("confirm_clear_vault_history_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("confirm_clear_vault_history_btn").performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, clearedCount)
    }

    @Test
    fun vaultHistoryTabContent_showsEditorialEmptyStateAndPortableTrackInfoSheet() {
        val vtMissing = sampleVaultTrack("v_info", title = "Flamenco Sketches")
        val entry = VaultHistoryUiEntry(
            history = VaultPlaybackHistoryEntity(
                vaultTrackId = "v_info",
                playedAt = 12_000L,
                playCount = 5,
                deliveryMode = VaultDeliveryMode.LOCAL
            ),
            vaultTrack = vtMissing,
            resolved = null
        )

        var linkTriggered = false
        var showSheet = true

        composeTestRule.setContent {
            PureBitTheme {
                VaultHistoryTabContent(
                    allVaultHistoryCount = 0,
                    filteredHistory = emptyList(),
                    currentTrackId = null,
                    onPlayEntry = {},
                    onToggleFavorite = {},
                    onAddToVaultPlaylist = {},
                    onInspectInfo = {},
                    onLinkManually = {},
                    onOpenReview = {},
                    onRemoveEntry = {},
                    onClearAllVaultHistory = {},
                    bottomContentPadding = 16.dp
                )
                if (showSheet) {
                    VaultPortableTrackInfoSheet(
                        entry = entry,
                        onLinkManually = { linkTriggered = true },
                        onDismiss = { showSheet = false }
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("vault_history_empty_state").assertIsDisplayed()
        composeTestRule.onNodeWithText("No Vault History Yet").assertIsDisplayed()
        composeTestRule.onNodeWithTag("vault_portable_track_info_sheet").assertIsDisplayed()
        composeTestRule.onNodeWithText("PORTABLE VAULT RECORD").assertIsDisplayed()
        composeTestRule.onNodeWithText("LOCAL · 5× PLAYS").assertIsDisplayed()
        composeTestRule.onNodeWithTag("vault_portable_info_link_btn").performClick()
        composeTestRule.waitForIdle()
        assertTrue(linkTriggered)
    }

    @Test
    fun vaultBackupManager_exportsAndRestoresV3WithHistoryAndZeroPathColumnsAndUpgradesLegacyV2() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val libDb = Room.inMemoryDatabaseBuilder(context, PureBitDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefs = PureBitPreferences(context)
        val vaultDbFile = context.getDatabasePath(PureBitVaultDatabase.DB_NAME)
        PureBitVaultDatabase.closeAndReset()
        if (vaultDbFile.exists()) vaultDbFile.delete()

        val libraryRepo = PureBitRepository(libDb, prefs)
        val vaultRepo = VaultRepository(context)
        val reconciliationEngine = VaultReconciliationEngine(vaultRepo, libraryRepo)
        val backupManager = VaultBackupManager(context, vaultRepo, reconciliationEngine)
        val exportedCopy = File(context.cacheDir, "phase4_export_copy.db")
        val legacyV2File = File(context.cacheDir, "phase4_legacy_v2.db")

        try {
            libraryRepo.upsertSource(
                MediaSourceEntity(
                    id = "src_neon",
                    type = SourceType.OPENSUBSONIC,
                    name = "Neon Archive",
                    rootUri = "https://neon.example.com"
                )
            )
            val libTrack = TrackEntity(
                id = "trk_v3_backup",
                sourceId = "src_neon",
                sourceType = TrackOrigin.CLOUD,
                streamUri = "https://neon.example.com/rest/stream?id=1&format=raw",
                title = "Nardis",
                artist = "Bill Evans Trio",
                album = "Explorations",
                codec = "FLAC",
                sampleRateHz = 96_000,
                bitDepth = 24,
                isLossless = true,
                isHiRes = true
            )
            libraryRepo.upsertTracks(listOf(libTrack))

            val (vaultId, _) = vaultRepo.addTrackToVault(libTrack)
            vaultRepo.recordVaultPlaybackHistory(
                vaultTrackId = vaultId,
                deliveryMode = VaultDeliveryMode.OFFLINE,
                playedAtMs = 777_000L
            )
            vaultRepo.recordVaultPlaybackHistory(
                vaultTrackId = vaultId,
                deliveryMode = VaultDeliveryMode.STREAM,
                playedAtMs = 888_000L
            )

            // 1. Export verified v3 Vault DB snapshot
            val snapshot = backupManager.createVerifiedExportSnapshot().getOrThrow()
            assertEquals(PureBitVaultDatabase.SCHEMA_TAG, snapshot.schemaTag)
            assertEquals(1, snapshot.trackCount)
            snapshot.stagedFile.copyTo(exportedCopy, overwrite = true)
            snapshot.stagedFile.delete()

            // Audit every table in exported purebit_vault.db for zero path/URI/source columns
            val forbiddenColumns = setOf("stream_uri", "source_id", "relative_path", "artwork_path", "local_file_path", "root_uri")
            val inspectedDb = SQLiteDatabase.openDatabase(exportedCopy.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
            try {
                val tables = mutableListOf<String>()
                inspectedDb.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
                    while (c.moveToNext()) tables.add(c.getString(0))
                }
                assertTrue("vault_playback_history" in tables)
                for (table in tables) {
                    inspectedDb.rawQuery("PRAGMA table_info(`$table`)", null).use { cols ->
                        while (cols.moveToNext()) {
                            val colName = cols.getString(1)
                            assertFalse(
                                "Forbidden path column '$colName' found in Vault table '$table'",
                                colName in forbiddenColumns
                            )
                        }
                    }
                }
            } finally {
                inspectedDb.close()
            }

            // 2. Wipe live Vault DB and restore from exported v3 copy
            PureBitVaultDatabase.closeAndReset()
            if (vaultDbFile.exists()) vaultDbFile.delete()
            val stagedV3 = backupManager.stageAndInspectFile(exportedCopy, "backup_v3.db").getOrThrow()
            val restoreV3 = backupManager.commitStagedRestore(stagedV3).getOrThrow()
            assertEquals(1, restoreV3.restoredTracks)

            val restoredHistory = vaultRepo.vaultHistoryFlow.first()
            assertEquals(1, restoredHistory.size)
            assertEquals(vaultId, restoredHistory[0].history.vaultTrackId)
            assertEquals(2, restoredHistory[0].history.playCount)
            assertEquals(VaultDeliveryMode.STREAM, restoredHistory[0].history.deliveryMode)
            assertEquals(888_000L, restoredHistory[0].history.playedAt)

            // 3. Build a legacy v2 backup file (without vault_playback_history) and verify restore auto-upgrades to v3
            if (legacyV2File.exists()) legacyV2File.delete()
            val rawV2 = SQLiteDatabase.openOrCreateDatabase(legacyV2File, null)
            try {
                rawV2.execSQL(
                    """
                    CREATE TABLE `vault_tracks` (
                        `vault_id` TEXT NOT NULL PRIMARY KEY,
                        `title` TEXT NOT NULL, `artist` TEXT NOT NULL, `album` TEXT NOT NULL,
                        `album_artist` TEXT NOT NULL, `composer` TEXT NOT NULL,
                        `track_number` INTEGER NOT NULL, `disc_number` INTEGER NOT NULL,
                        `year` INTEGER NOT NULL, `genre` TEXT NOT NULL, `duration_ms` INTEGER NOT NULL,
                        `codec` TEXT NOT NULL, `sample_rate_hz` INTEGER NOT NULL, `bit_depth` INTEGER NOT NULL,
                        `bitrate_kbps` INTEGER NOT NULL, `channels` INTEGER NOT NULL,
                        `file_size_bytes` INTEGER NOT NULL, `is_lossless` INTEGER NOT NULL,
                        `is_hi_res` INTEGER NOT NULL, `is_favorite` INTEGER NOT NULL,
                        `norm_title` TEXT NOT NULL, `norm_artist` TEXT NOT NULL,
                        `norm_album` TEXT NOT NULL, `signature_hash` TEXT NOT NULL,
                        `curated_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `notes` TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                rawV2.execSQL("CREATE INDEX `index_vault_tracks_signature_hash` ON `vault_tracks` (`signature_hash`)")
                rawV2.execSQL("CREATE INDEX `index_vault_tracks_norm_title` ON `vault_tracks` (`norm_title`)")
                rawV2.execSQL("CREATE INDEX `index_vault_tracks_norm_artist` ON `vault_tracks` (`norm_artist`)")
                rawV2.execSQL("CREATE INDEX `index_vault_tracks_norm_album` ON `vault_tracks` (`norm_album`)")
                rawV2.execSQL("CREATE INDEX `index_vault_tracks_is_favorite` ON `vault_tracks` (`is_favorite`)")
                rawV2.execSQL(
                    "CREATE TABLE `vault_playlists` (`id` TEXT NOT NULL PRIMARY KEY, `name` TEXT NOT NULL, `description` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL)"
                )
                rawV2.execSQL("CREATE INDEX `index_vault_playlists_name` ON `vault_playlists` (`name`)")
                rawV2.execSQL(
                    """
                    CREATE TABLE `vault_playlist_tracks` (
                        `playlist_id` TEXT NOT NULL, `vault_track_id` TEXT NOT NULL,
                        `position` INTEGER NOT NULL, `added_at` INTEGER NOT NULL,
                        PRIMARY KEY(`playlist_id`, `vault_track_id`),
                        FOREIGN KEY(`playlist_id`) REFERENCES `vault_playlists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`vault_track_id`) REFERENCES `vault_tracks`(`vault_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                rawV2.execSQL("CREATE INDEX `index_vault_playlist_tracks_playlist_id` ON `vault_playlist_tracks` (`playlist_id`)")
                rawV2.execSQL("CREATE INDEX `index_vault_playlist_tracks_vault_track_id` ON `vault_playlist_tracks` (`vault_track_id`)")
                rawV2.execSQL("CREATE TABLE `vault_meta` (`key` TEXT NOT NULL PRIMARY KEY, `value` TEXT NOT NULL)")
                rawV2.execSQL("INSERT INTO `vault_meta` VALUES ('schema_tag', 'purebit_vault_v2')")
                rawV2.execSQL(
                    """
                    INSERT INTO `vault_tracks` VALUES (
                        'legacy_v2_id', 'Waltz for Debby', 'Bill Evans', 'Sunday at the Village Vanguard',
                        'Bill Evans', 'Bill Evans', 1, 1, 1961, 'Jazz', 418000,
                        'FLAC', 96000, 24, 2400, 2, 120000000, 1, 1, 1,
                        'waltz for debby', 'bill evans', 'sunday at the village vanguard', 'sig_legacy_v2',
                        5000, 5000, ''
                    )
                    """.trimIndent()
                )
                rawV2.version = 2
            } finally {
                rawV2.close()
            }

            val stagedV2 = backupManager.stageAndInspectFile(legacyV2File, "legacy_v2.db").getOrThrow()
            assertEquals("purebit_vault_v2", stagedV2.schemaTag)
            assertEquals(1, stagedV2.trackCount)

            val restoreV2 = backupManager.commitStagedRestore(stagedV2).getOrThrow()
            assertEquals(1, restoreV2.restoredTracks)

            // Upgraded live DB is now v3 and accepts new Vault history entries immediately
            val reopened = PureBitVaultDatabase.getInstance(context)
            assertEquals(PureBitVaultDatabase.SCHEMA_TAG, reopened.vaultMetaDao().get("schema_tag"))
            assertEquals(0, reopened.vaultHistoryDao().getHistoryCount())

            vaultRepo.recordVaultPlaybackHistory("legacy_v2_id", VaultDeliveryMode.LOCAL, playedAtMs = 999_000L)
            val afterNewPlay = vaultRepo.vaultHistoryFlow.first()
            assertEquals(1, afterNewPlay.size)
            assertEquals("legacy_v2_id", afterNewPlay[0].vaultTrack.vaultId)
            assertEquals(VaultDeliveryMode.LOCAL, afterNewPlay[0].history.deliveryMode)
        } finally {
            PureBitVaultDatabase.closeAndReset()
            if (vaultDbFile.exists()) vaultDbFile.delete()
            exportedCopy.delete()
            legacyV2File.delete()
            libDb.close()
        }
    }
}
