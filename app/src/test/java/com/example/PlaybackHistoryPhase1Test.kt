package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.MediaSourceEntity
import com.example.data.local.PureBitDatabase
import com.example.data.local.SourceType
import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.prefs.PureBitPreferences
import com.example.data.repo.PureBitRepository
import com.example.data.vault.PureBitVaultDatabase
import com.example.data.vault.VaultDeliveryMode
import com.example.data.vault.VaultRepository
import com.example.source.opensubsonic.OpenSubsonicJsonParser
import com.example.source.opensubsonic.OpenSubsonicTrackMapper
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Phase 1 verification suite for Dual-Database Playback History & `qualityBadge` Persistence:
 * - Room schema-validated non-destructive `PureBitDatabase.MIGRATION_4_5`
 * - Room schema-validated non-destructive `PureBitVaultDatabase.MIGRATION_2_3` (`SCHEMA_TAG = "purebit_vault_v3"`, zero path columns)
 * - Move-to-Top deduplication, `play_count` increments, and strict 200-entry rolling cap in both DBs
 * - Snapshot preservation (`ON DELETE SET NULL`) on Library rescan deletions vs `ON DELETE CASCADE` in Vault
 * - `OpenSubsonicTrackMapper` persistence of `neonForensics.qualityBadge`
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaybackHistoryPhase1Test {

    @Test
    fun libraryMigration4To5_passesRoomSchemaValidationAndPreservesV4Data() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "test_library_mig_4_5.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        val rawDb = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            rawDb.execSQL(
                """
                CREATE TABLE `media_sources` (
                    `id` TEXT NOT NULL PRIMARY KEY,
                    `type` TEXT NOT NULL,
                    `name` TEXT NOT NULL,
                    `root_uri` TEXT NOT NULL,
                    `username` TEXT,
                    `last_scanned_at` INTEGER NOT NULL,
                    `track_count` INTEGER NOT NULL,
                    `is_enabled` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            rawDb.execSQL(
                """
                CREATE TABLE `tracks` (
                    `id` TEXT NOT NULL PRIMARY KEY,
                    `source_id` TEXT NOT NULL,
                    `source_type` TEXT NOT NULL,
                    `stream_uri` TEXT NOT NULL,
                    `relative_path` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `artist` TEXT NOT NULL,
                    `album` TEXT NOT NULL,
                    `album_artist` TEXT NOT NULL,
                    `composer` TEXT NOT NULL,
                    `track_number` INTEGER NOT NULL,
                    `disc_number` INTEGER NOT NULL,
                    `year` INTEGER NOT NULL,
                    `genre` TEXT NOT NULL,
                    `duration_ms` INTEGER NOT NULL,
                    `artwork_path` TEXT,
                    `codec` TEXT NOT NULL,
                    `sample_rate_hz` INTEGER NOT NULL,
                    `bit_depth` INTEGER NOT NULL,
                    `bitrate_kbps` INTEGER NOT NULL,
                    `channels` INTEGER NOT NULL,
                    `file_size_bytes` INTEGER NOT NULL,
                    `is_lossless` INTEGER NOT NULL,
                    `is_hi_res` INTEGER NOT NULL,
                    `is_favorite` INTEGER NOT NULL,
                    `added_at` INTEGER NOT NULL,
                    `modified_at` INTEGER NOT NULL,
                    `rg_track_gain` REAL,
                    `rg_track_peak` REAL,
                    `rg_album_gain` REAL,
                    `rg_album_peak` REAL,
                    `forensics_mastering_grade` TEXT,
                    `forensics_dr_score` REAL,
                    `forensics_lufs` REAL,
                    `forensics_true_peak_dbtp` REAL,
                    `forensics_transcode_verdict` TEXT,
                    `forensics_authenticity_badge` TEXT,
                    `forensics_nyquist_khz` REAL,
                    FOREIGN KEY(`source_id`) REFERENCES `media_sources`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            rawDb.execSQL("CREATE INDEX `index_tracks_source_id` ON `tracks` (`source_id`)")
            rawDb.execSQL("CREATE INDEX `index_tracks_album` ON `tracks` (`album`)")
            rawDb.execSQL("CREATE INDEX `index_tracks_artist` ON `tracks` (`artist`)")
            rawDb.execSQL("CREATE INDEX `index_tracks_is_favorite` ON `tracks` (`is_favorite`)")

            rawDb.execSQL(
                """
                CREATE TABLE `downloads` (
                    `track_id` TEXT NOT NULL PRIMARY KEY,
                    `local_file_path` TEXT,
                    `status` TEXT NOT NULL,
                    `bytes_downloaded` INTEGER NOT NULL,
                    `total_bytes` INTEGER NOT NULL,
                    `etag` TEXT,
                    `downloaded_at` INTEGER NOT NULL,
                    `error_message` TEXT,
                    FOREIGN KEY(`track_id`) REFERENCES `tracks`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            rawDb.execSQL(
                """
                CREATE TABLE `playlists` (
                    `id` TEXT NOT NULL PRIMARY KEY,
                    `name` TEXT NOT NULL,
                    `description` TEXT NOT NULL,
                    `created_at` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            rawDb.execSQL(
                """
                CREATE TABLE `playlist_tracks` (
                    `playlist_id` TEXT NOT NULL,
                    `track_id` TEXT NOT NULL,
                    `position` INTEGER NOT NULL,
                    `added_at` INTEGER NOT NULL,
                    PRIMARY KEY(`playlist_id`, `track_id`),
                    FOREIGN KEY(`playlist_id`) REFERENCES `playlists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`track_id`) REFERENCES `tracks`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            rawDb.execSQL("CREATE INDEX `index_playlist_tracks_playlist_id` ON `playlist_tracks` (`playlist_id`)")
            rawDb.execSQL("CREATE INDEX `index_playlist_tracks_track_id` ON `playlist_tracks` (`track_id`)")
            rawDb.execSQL(
                """
                CREATE TABLE `playback_session` (
                    `id` INTEGER NOT NULL PRIMARY KEY,
                    `current_track_id` TEXT,
                    `current_index` INTEGER NOT NULL,
                    `position_ms` INTEGER NOT NULL,
                    `shuffle_enabled` INTEGER NOT NULL,
                    `repeat_mode` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            rawDb.execSQL(
                """
                CREATE TABLE `playback_queue_items` (
                    `queue_position` INTEGER NOT NULL PRIMARY KEY,
                    `track_id` TEXT NOT NULL
                )
                """.trimIndent()
            )
            rawDb.execSQL(
                """
                CREATE TABLE `vault_track_links` (
                    `vault_track_id` TEXT NOT NULL PRIMARY KEY,
                    `local_track_id` TEXT,
                    `match_status` TEXT NOT NULL,
                    `match_tier` TEXT NOT NULL,
                    `confidence` INTEGER NOT NULL,
                    `candidate_track_id` TEXT,
                    `candidate_confidence` INTEGER NOT NULL,
                    `match_reason` TEXT NOT NULL,
                    `is_manual_pin` INTEGER NOT NULL,
                    `linked_at` INTEGER NOT NULL,
                    FOREIGN KEY(`local_track_id`) REFERENCES `tracks`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL,
                    FOREIGN KEY(`candidate_track_id`) REFERENCES `tracks`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL
                )
                """.trimIndent()
            )
            rawDb.execSQL("CREATE INDEX `index_vault_track_links_local_track_id` ON `vault_track_links` (`local_track_id`)")
            rawDb.execSQL("CREATE INDEX `index_vault_track_links_candidate_track_id` ON `vault_track_links` (`candidate_track_id`)")
            rawDb.execSQL("CREATE INDEX `index_vault_track_links_match_status` ON `vault_track_links` (`match_status`)")

            // Seed v4 data before migrating to v5
            rawDb.execSQL(
                "INSERT INTO `media_sources` VALUES ('src_v4', 'OPENSUBSONIC', 'Neon Archive', 'https://neon.example.com', 'user', 1000, 1, 1)"
            )
            rawDb.execSQL(
                """
                INSERT INTO `tracks` VALUES (
                    'trk_v4_1', 'src_v4', 'CLOUD', 'https://neon.example.com/rest/stream?id=1',
                    'Artist/Album/01.flac', 'V4 Preserved Track', 'Artist', 'Album', 'Album Artist',
                    'Composer', 1, 1, 2025, 'Soundtrack', 240000, NULL, 'FLAC', 96000, 24, 2400,
                    2, 42000000, 1, 1, 1, 1000, 2000,
                    -6.5, 0.98, -7.0, 0.99, 'S', 12.2, -14.1, -0.75, 'Authentic Lossless', 'Verified', 48.0
                )
                """.trimIndent()
            )
            rawDb.version = 4
        } finally {
            rawDb.close()
        }

        // Let Room execute MIGRATION_4_5 + MIGRATION_5_6 + strict schema verification
        val roomDb = Room.databaseBuilder(context, PureBitDatabase::class.java, dbName)
            .addMigrations(
                PureBitDatabase.MIGRATION_1_2,
                PureBitDatabase.MIGRATION_2_3,
                PureBitDatabase.MIGRATION_3_4,
                PureBitDatabase.MIGRATION_4_5,
                PureBitDatabase.MIGRATION_5_6,
                PureBitDatabase.MIGRATION_6_7
            )
            .allowMainThreadQueries()
            .build()
        try {
            val migratedTrack = roomDb.trackDao().getAllTracksOnce().single()
            assertEquals("trk_v4_1", migratedTrack.id)
            assertEquals("V4 Preserved Track", migratedTrack.title)
            assertEquals("S", migratedTrack.forensicsMasteringGrade)
            assertEquals(-6.5, migratedTrack.replayGainTrackGainDb!!, 0.0001)
            assertNull(migratedTrack.forensicsQualityBadge)
            assertTrue(migratedTrack.hasNeonForensics)

            assertTrue(roomDb.playbackHistoryDao().observeHistory().first().isEmpty())
        } finally {
            roomDb.close()
            dbFile.delete()
        }
    }

    @Test
    fun vaultMigration2To3_passesRoomSchemaValidationPreservesVaultAndUpdatesSchemaTag() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "test_vault_mig_2_3.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        val rawDb = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            rawDb.execSQL(
                """
                CREATE TABLE `vault_tracks` (
                    `vault_id` TEXT NOT NULL PRIMARY KEY,
                    `title` TEXT NOT NULL,
                    `artist` TEXT NOT NULL,
                    `album` TEXT NOT NULL,
                    `album_artist` TEXT NOT NULL,
                    `composer` TEXT NOT NULL,
                    `track_number` INTEGER NOT NULL,
                    `disc_number` INTEGER NOT NULL,
                    `year` INTEGER NOT NULL,
                    `genre` TEXT NOT NULL,
                    `duration_ms` INTEGER NOT NULL,
                    `codec` TEXT NOT NULL,
                    `sample_rate_hz` INTEGER NOT NULL,
                    `bit_depth` INTEGER NOT NULL,
                    `bitrate_kbps` INTEGER NOT NULL,
                    `channels` INTEGER NOT NULL,
                    `file_size_bytes` INTEGER NOT NULL,
                    `is_lossless` INTEGER NOT NULL,
                    `is_hi_res` INTEGER NOT NULL,
                    `is_favorite` INTEGER NOT NULL,
                    `norm_title` TEXT NOT NULL,
                    `norm_artist` TEXT NOT NULL,
                    `norm_album` TEXT NOT NULL,
                    `signature_hash` TEXT NOT NULL,
                    `curated_at` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL,
                    `notes` TEXT NOT NULL
                )
                """.trimIndent()
            )
            rawDb.execSQL("CREATE INDEX `index_vault_tracks_signature_hash` ON `vault_tracks` (`signature_hash`)")
            rawDb.execSQL("CREATE INDEX `index_vault_tracks_norm_title` ON `vault_tracks` (`norm_title`)")
            rawDb.execSQL("CREATE INDEX `index_vault_tracks_norm_artist` ON `vault_tracks` (`norm_artist`)")
            rawDb.execSQL("CREATE INDEX `index_vault_tracks_norm_album` ON `vault_tracks` (`norm_album`)")
            rawDb.execSQL("CREATE INDEX `index_vault_tracks_is_favorite` ON `vault_tracks` (`is_favorite`)")

            rawDb.execSQL(
                """
                CREATE TABLE `vault_playlists` (
                    `id` TEXT NOT NULL PRIMARY KEY,
                    `name` TEXT NOT NULL,
                    `description` TEXT NOT NULL,
                    `created_at` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            rawDb.execSQL("CREATE INDEX `index_vault_playlists_name` ON `vault_playlists` (`name`)")

            rawDb.execSQL(
                """
                CREATE TABLE `vault_playlist_tracks` (
                    `playlist_id` TEXT NOT NULL,
                    `vault_track_id` TEXT NOT NULL,
                    `position` INTEGER NOT NULL,
                    `added_at` INTEGER NOT NULL,
                    PRIMARY KEY(`playlist_id`, `vault_track_id`),
                    FOREIGN KEY(`playlist_id`) REFERENCES `vault_playlists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`vault_track_id`) REFERENCES `vault_tracks`(`vault_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            rawDb.execSQL("CREATE INDEX `index_vault_playlist_tracks_playlist_id` ON `vault_playlist_tracks` (`playlist_id`)")
            rawDb.execSQL("CREATE INDEX `index_vault_playlist_tracks_vault_track_id` ON `vault_playlist_tracks` (`vault_track_id`)")

            rawDb.execSQL(
                """
                CREATE TABLE `vault_meta` (
                    `key` TEXT NOT NULL PRIMARY KEY,
                    `value` TEXT NOT NULL
                )
                """.trimIndent()
            )

            rawDb.execSQL(
                """
                INSERT INTO `vault_tracks` VALUES (
                    'vt_legacy_1', 'Nocturne', 'Kurokawa', 'Reference', 'Kurokawa', 'Kurokawa',
                    1, 1, 2024, 'Classical', 300000, 'FLAC', 96000, 24, 2400, 2, 50000000,
                    1, 1, 1, 'nocturne', 'kurokawa', 'reference', 'sig_nocturne', 1000, 1000, ''
                )
                """.trimIndent()
            )
            rawDb.execSQL(
                "INSERT INTO `vault_meta` VALUES ('schema_tag', 'purebit_vault_v2')"
            )
            rawDb.version = 2
        } finally {
            rawDb.close()
        }

        val vaultDb = Room.databaseBuilder(context, PureBitVaultDatabase::class.java, dbName)
            .addMigrations(
                PureBitVaultDatabase.MIGRATION_1_2,
                PureBitVaultDatabase.MIGRATION_2_3,
                PureBitVaultDatabase.MIGRATION_3_4
            )
            .allowMainThreadQueries()
            .build()
        try {
            val preserved = vaultDb.vaultTrackDao().getAllVaultTracksOnce().single()
            assertEquals("vt_legacy_1", preserved.vaultId)
            assertEquals("Nocturne", preserved.title)
            assertEquals(PureBitVaultDatabase.SCHEMA_TAG, vaultDb.vaultMetaDao().get("schema_tag"))
            assertEquals("purebit_vault_v4", PureBitVaultDatabase.SCHEMA_TAG)

            // Verify zero device/path columns exist on vault_playback_history
            val columns = mutableSetOf<String>()
            vaultDb.openHelper.readableDatabase.query("PRAGMA table_info(`vault_playback_history`)").use { c ->
                val idx = c.getColumnIndex("name")
                while (c.moveToNext()) columns.add(c.getString(idx))
            }
            assertEquals(
                setOf("vault_track_id", "played_at", "play_count", "delivery_mode"),
                columns
            )
        } finally {
            vaultDb.close()
            dbFile.delete()
        }
    }

    @Test
    fun libraryHistory_moveToTopDeduplicatesIncrementsPlayCountCapsAt200AndSurvivesTrackDeletion() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, PureBitDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefs = PureBitPreferences(context)
        try {
            val repo = PureBitRepository(db, prefs)
            val source = MediaSourceEntity(
                id = "src_hist_lib",
                type = SourceType.OPENSUBSONIC,
                name = "Neon Archive",
                rootUri = "https://neon.example.com"
            )
            repo.upsertSource(source)

            val tracks = (1..205).map { idx ->
                TrackEntity(
                    id = "trk_${idx.toString().padStart(3, '0')}",
                    sourceId = source.id,
                    sourceType = TrackOrigin.CLOUD,
                    streamUri = "https://neon.example.com/rest/stream?id=$idx&format=raw",
                    title = "Track $idx",
                    artist = "Artist $idx",
                    album = "Album $idx",
                    codec = "FLAC",
                    sampleRateHz = 96_000,
                    bitDepth = 24,
                    bitrateKbps = 2100,
                    durationMs = 200_000L,
                    isLossless = true,
                    isHiRes = true
                )
            }
            repo.upsertTracks(tracks)

            // Record 205 distinct tracks sequentially; tracks 1..5 must be pruned, leaving 205..6
            tracks.forEachIndexed { index, track ->
                repo.recordPlaybackHistory(track, playedAtMs = 1_000L + index)
            }

            val after205 = repo.playbackHistoryFlow.first()
            assertEquals(200, after205.size)
            assertEquals("trk_205", after205.first().entry.historyKey)
            assertEquals("trk_006", after205.last().entry.historyKey)
            assertFalse(after205.any { it.entry.historyKey == "trk_001" })

            // Replaying trk_010 moves it to index 0, increments playCount -> 2, and preserves 200 unique tracks
            val replayed = tracks.first { it.id == "trk_010" }
            repo.recordPlaybackHistory(replayed, playedAtMs = 5_000L)

            val afterReplay = repo.playbackHistoryFlow.first()
            assertEquals(200, afterReplay.size)
            assertEquals("trk_010", afterReplay.first().entry.historyKey)
            assertEquals(2, afterReplay.first().entry.playCount)
            assertEquals(1, afterReplay.count { it.entry.historyKey == "trk_010" })
            assertNotNull(afterReplay.first().liveTrack)

            // Deleting underlying track sets track_id = NULL while keeping snapshot readable in History!
            db.trackDao().deleteTrack("trk_010")
            val afterTrackDeleted = repo.playbackHistoryFlow.first()
            val snapshotRow = afterTrackDeleted.first()
            assertEquals("trk_010", snapshotRow.entry.historyKey)
            assertNull(snapshotRow.entry.trackId)
            assertNull(snapshotRow.liveTrack)
            assertEquals("Track 10", snapshotRow.entry.title)
            assertEquals("FLAC", snapshotRow.entry.codec)

            // Remove single entry + clear all
            repo.deleteHistoryEntry("trk_010")
            assertEquals(199, repo.playbackHistoryFlow.first().size)

            repo.clearPlaybackHistory()
            assertTrue(repo.playbackHistoryFlow.first().isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun vaultHistory_moveToTopDeduplicatesCapsAt200CascadesOnVaultDeleteAndIgnoresUnknownId() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val vaultDbFile = context.getDatabasePath(PureBitVaultDatabase.DB_NAME)
        PureBitVaultDatabase.closeAndReset()
        if (vaultDbFile.exists()) vaultDbFile.delete()

        val vaultRepo = VaultRepository(context)
        try {
            val sourceTracks = (1..205).map { idx ->
                TrackEntity(
                    id = "lib_v_${idx.toString().padStart(3, '0')}",
                    sourceId = "src_neon",
                    sourceType = TrackOrigin.CLOUD,
                    streamUri = "https://neon.example.com/rest/stream?id=v$idx",
                    title = "Vault Song $idx",
                    artist = "Vault Artist $idx",
                    album = "Vault Album $idx",
                    codec = "FLAC",
                    sampleRateHz = 48_000,
                    bitDepth = 24,
                    bitrateKbps = 1500,
                    durationMs = 180_000L + idx,
                    isLossless = true
                )
            }
            val vaultIds = sourceTracks.map { vaultRepo.addTrackToVault(it).first }
            assertEquals(205, vaultIds.size)

            // Ignored safely for unknown vault ID
            vaultRepo.recordVaultPlaybackHistory("vt_does_not_exist", VaultDeliveryMode.STREAM, 999L)
            assertTrue(vaultRepo.vaultHistoryFlow.first().isEmpty())

            // Record all 205 Vault tracks -> strictly trims to 200 most recent
            vaultIds.forEachIndexed { index, vaultId ->
                vaultRepo.recordVaultPlaybackHistory(
                    vaultTrackId = vaultId,
                    deliveryMode = VaultDeliveryMode.STREAM,
                    playedAtMs = 10_000L + index
                )
            }

            val after205 = vaultRepo.vaultHistoryFlow.first()
            assertEquals(200, after205.size)
            assertEquals(vaultIds.last(), after205.first().history.vaultTrackId)
            assertEquals(VaultDeliveryMode.STREAM, after205.first().history.deliveryMode)
            assertFalse(after205.any { it.history.vaultTrackId == vaultIds.first() })

            // Replaying vaultIds[10] offline moves it to top, updates deliveryMode to OFFLINE & increments playCount
            val replayedVaultId = vaultIds[10]
            vaultRepo.recordVaultPlaybackHistory(
                vaultTrackId = replayedVaultId,
                deliveryMode = VaultDeliveryMode.OFFLINE,
                playedAtMs = 99_000L
            )
            val afterReplay = vaultRepo.vaultHistoryFlow.first()
            assertEquals(200, afterReplay.size)
            assertEquals(replayedVaultId, afterReplay.first().history.vaultTrackId)
            assertEquals(2, afterReplay.first().history.playCount)
            assertEquals(VaultDeliveryMode.OFFLINE, afterReplay.first().history.deliveryMode)

            // Removing track from Vault cascades cleanly (`ON DELETE CASCADE`)
            vaultRepo.removeVaultTrack(replayedVaultId)
            val afterCascade = vaultRepo.vaultHistoryFlow.first()
            assertEquals(199, afterCascade.size)
            assertFalse(afterCascade.any { it.history.vaultTrackId == replayedVaultId })

            // Delete entry & clear all
            vaultRepo.deleteVaultHistoryEntry(afterCascade.first().history.vaultTrackId)
            assertEquals(198, vaultRepo.vaultHistoryFlow.first().size)

            vaultRepo.clearVaultHistory()
            assertTrue(vaultRepo.vaultHistoryFlow.first().isEmpty())
        } finally {
            PureBitVaultDatabase.closeAndReset()
            if (vaultDbFile.exists()) vaultDbFile.delete()
        }
    }

    @Test
    fun openSubsonicTrackMapper_persistsForensicsQualityBadgeAndKeepsStandardNull() {
        val neonPayload = """
            {
              "subsonic-response": {
                "status": "ok",
                "version": "1.16.1",
                "type": "Neon Archive",
                "openSubsonic": true,
                "album": {
                  "id": "alb-eac3",
                  "name": "Dookudu [Apple · E-AC-3]",
                  "artist": "S.S. Thaman",
                  "song": [
                    {
                      "id": "song-eac3",
                      "title": "Dethadi Dethadi",
                      "album": "Dookudu [Apple · E-AC-3]",
                      "artist": "S.S. Thaman",
                      "suffix": "m4a",
                      "contentType": "audio/mp4",
                      "bitRate": 810,
                      "bitDepth": 16,
                      "samplingRate": 48000,
                      "channelCount": 2,
                      "neonForensics": {
                        "qualityBadge": "🔊 E-AC-3 (2-Channel Surround)"
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val source = MediaSourceEntity(
            id = "opensubsonic_neon_qb",
            type = SourceType.OPENSUBSONIC,
            name = "Neon Archive",
            rootUri = "https://neon.example.com"
        )
        val eac3Song = OpenSubsonicJsonParser.parseAlbumSongs(neonPayload).single()
        val mappedEac3 = OpenSubsonicTrackMapper.mapSongToTrackEntity(source, eac3Song)
        assertEquals("🔊 E-AC-3 (2-Channel Surround)", mappedEac3.forensicsQualityBadge)
        assertTrue(mappedEac3.hasNeonForensics)
        assertEquals("E-AC-3", mappedEac3.codec)
        assertFalse(mappedEac3.isLossless)

        val navidromePayload = """
            {
              "subsonic-response": {
                "status": "ok",
                "version": "1.16.1",
                "type": "navidrome",
                "album": {
                  "id": "alb-nav",
                  "name": "Plain Release",
                  "song": [
                    {
                      "id": "song-nav",
                      "title": "Plain Track",
                      "album": "Plain Release",
                      "artist": "Artist",
                      "suffix": "flac",
                      "contentType": "audio/flac",
                      "bitDepth": 16,
                      "samplingRate": 44100
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        val navSong = OpenSubsonicJsonParser.parseAlbumSongs(navidromePayload).single()
        val mappedNav = OpenSubsonicTrackMapper.mapSongToTrackEntity(source, navSong)
        assertNull(mappedNav.forensicsQualityBadge)
        assertFalse(mappedNav.hasNeonForensics)
    }
}
