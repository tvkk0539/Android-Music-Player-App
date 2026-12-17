package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.BitPerfectStatus
import com.example.audio.ReplayGainResolver
import com.example.audio.ReplayGainSource
import com.example.audio.ReplayGainTagSource
import com.example.data.local.MediaSourceEntity
import com.example.data.local.PureBitDatabase
import com.example.data.local.SourceType
import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.prefs.PureBitPreferences
import com.example.data.prefs.ReplayGainMode
import com.example.data.repo.PureBitRepository
import com.example.data.vault.PureBitVaultDatabase
import com.example.data.vault.VaultRepository
import com.example.source.opensubsonic.OpenSubsonicReplayGain
import com.example.source.opensubsonic.OpenSubsonicSong
import com.example.source.opensubsonic.OpenSubsonicTrackMapper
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReplayGainPhase1MigrationAndProvenanceTest {

    @Test
    fun libraryMigration5To6_passesRoomSchemaValidationPreservesRowsAndBackfillsProvenance() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "test_library_mig_5_6.db"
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
                    `forensics_quality_badge` TEXT,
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
            rawDb.execSQL(
                """
                CREATE TABLE `playback_history` (
                    `history_key` TEXT NOT NULL PRIMARY KEY,
                    `track_id` TEXT,
                    `source_id` TEXT NOT NULL,
                    `source_type` TEXT NOT NULL,
                    `played_at` INTEGER NOT NULL,
                    `play_count` INTEGER NOT NULL,
                    `title` TEXT NOT NULL,
                    `artist` TEXT NOT NULL,
                    `album` TEXT NOT NULL,
                    `artwork_path` TEXT,
                    `codec` TEXT NOT NULL,
                    `sample_rate_hz` INTEGER NOT NULL,
                    `bit_depth` INTEGER NOT NULL,
                    `bitrate_kbps` INTEGER NOT NULL,
                    `duration_ms` INTEGER NOT NULL,
                    `is_lossless` INTEGER NOT NULL,
                    `is_hi_res` INTEGER NOT NULL,
                    FOREIGN KEY(`track_id`) REFERENCES `tracks`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL
                )
                """.trimIndent()
            )
            rawDb.execSQL("CREATE INDEX `index_playback_history_track_id` ON `playback_history` (`track_id`)")
            rawDb.execSQL("CREATE INDEX `index_playback_history_played_at` ON `playback_history` (`played_at`)")

            rawDb.execSQL(
                "INSERT INTO `media_sources` VALUES ('src_cloud', 'OPENSUBSONIC', 'Neon Archive', 'https://neon.example.com', 'user', 1000, 2, 1)"
            )
            rawDb.execSQL(
                "INSERT INTO `media_sources` VALUES ('src_local', 'LOCAL_FOLDER', 'Local FLAC', 'content://tree/1', NULL, 1000, 1, 1)"
            )
            rawDb.execSQL(
                """
                INSERT INTO `tracks` VALUES (
                    'trk_cloud_rg', 'src_cloud', 'CLOUD', 'https://neon.example.com/rest/stream?id=1',
                    'Artist/Album/01.flac', 'Cloud RG', 'Artist', 'Album', 'Album Artist',
                    '', 1, 1, 2025, 'Electronic', 200000, NULL, 'FLAC', 96000, 24, 2400,
                    2, 30000000, 1, 1, 0, 1000, 2000,
                    -7.4, 0.96, -8.1, 0.98, 'S', 11.8, -10.6, -0.4, 'Authentic Lossless', 'Verified', 48.0, '24-bit/96kHz FLAC'
                )
                """.trimIndent()
            )
            rawDb.execSQL(
                """
                INSERT INTO `tracks` VALUES (
                    'trk_local_rg', 'src_local', 'LOCAL', 'content://tree/1/doc/2',
                    'Album/02.flac', 'Local RG', 'Artist', 'Album', 'Album Artist',
                    '', 2, 1, 2025, 'Jazz', 220000, NULL, 'FLAC', 44100, 16, 950,
                    2, 22000000, 1, 0, 1, 1000, 2000,
                    -5.2, 0.92, -5.2, 0.92, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL
                )
                """.trimIndent()
            )
            rawDb.execSQL(
                """
                INSERT INTO `tracks` VALUES (
                    'trk_untagged', 'src_local', 'LOCAL', 'content://tree/1/doc/3',
                    'Album/03.flac', 'Untagged', 'Artist', 'Album', 'Album Artist',
                    '', 3, 1, 2025, 'Jazz', 180000, NULL, 'FLAC', 44100, 16, 900,
                    2, 18000000, 1, 0, 0, 1000, 2000,
                    NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL
                )
                """.trimIndent()
            )
            rawDb.version = 5
        } finally {
            rawDb.close()
        }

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
            val tracks = roomDb.trackDao().getAllTracksOnce().associateBy { it.id }
            assertEquals(3, tracks.size)

            val cloud = tracks.getValue("trk_cloud_rg")
            assertEquals(ReplayGainSource.OPENSUBSONIC_SERVER.dbValue, cloud.replayGainSource)
            assertEquals(ReplayGainSource.OPENSUBSONIC_SERVER, cloud.replayGainSourceEnum)
            assertNull(cloud.replayGainAnalyzedAt)
            assertEquals(-7.4, cloud.replayGainTrackGainDb!!, 0.0001)

            val local = tracks.getValue("trk_local_rg")
            assertEquals(ReplayGainSource.EMBEDDED_TAG.dbValue, local.replayGainSource)
            assertEquals(ReplayGainSource.EMBEDDED_TAG, local.replayGainSourceEnum)
            assertNull(local.replayGainAnalyzedAt)

            val untagged = tracks.getValue("trk_untagged")
            assertEquals(ReplayGainSource.NONE.dbValue, untagged.replayGainSource)
            assertEquals(ReplayGainSource.NONE, untagged.replayGainSourceEnum)
            assertFalse(untagged.hasReplayGain)
        } finally {
            roomDb.close()
            dbFile.delete()
        }
    }

    @Test
    fun vaultMigration3To4_passesRoomSchemaValidationPreservesDataAndEnforcesZeroPathColumns() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "test_vault_mig_3_4.db"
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
                CREATE TABLE `vault_playback_history` (
                    `vault_track_id` TEXT NOT NULL PRIMARY KEY,
                    `played_at` INTEGER NOT NULL,
                    `play_count` INTEGER NOT NULL,
                    `delivery_mode` TEXT NOT NULL,
                    FOREIGN KEY(`vault_track_id`) REFERENCES `vault_tracks`(`vault_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            rawDb.execSQL("CREATE INDEX `index_vault_playback_history_played_at` ON `vault_playback_history` (`played_at`)")

            rawDb.execSQL(
                """
                INSERT INTO `vault_tracks` VALUES (
                    'vt_1', 'Clair de Lune', 'Debussy', 'Suite bergamasque', 'Debussy', 'Debussy',
                    3, 1, 1905, 'Classical', 302000, 'FLAC', 96000, 24, 2400, 2, 48000000,
                    1, 1, 1, 'clair de lune', 'debussy', 'suite bergamasque', 'sig_clair', 1000, 1000, ''
                )
                """.trimIndent()
            )
            rawDb.execSQL("INSERT INTO `vault_playback_history` VALUES ('vt_1', 5000, 3, 'VAULT')")
            rawDb.execSQL("INSERT INTO `vault_meta` VALUES ('schema_tag', 'purebit_vault_v3')")
            rawDb.version = 3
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
            assertEquals("vt_1", preserved.vaultId)
            assertEquals("Clair de Lune", preserved.title)
            assertEquals(ReplayGainSource.NONE.dbValue, preserved.replayGainSource)
            assertFalse(preserved.hasReplayGain)
            assertEquals("purebit_vault_v4", vaultDb.vaultMetaDao().get("schema_tag"))

            val columns = mutableSetOf<String>()
            vaultDb.openHelper.readableDatabase.query("PRAGMA table_info(`vault_tracks`)").use { c ->
                val idx = c.getColumnIndex("name")
                while (c.moveToNext()) columns.add(c.getString(idx))
            }
            assertTrue(columns.containsAll(listOf("rg_track_gain", "rg_track_peak", "rg_album_gain", "rg_album_peak", "rg_source")))
            assertFalse(columns.contains("stream_uri"))
            assertFalse(columns.contains("source_id"))
            assertFalse(columns.contains("relative_path"))
            assertFalse(columns.contains("artwork_path"))
        } finally {
            vaultDb.close()
            dbFile.delete()
        }
    }

    @Test
    fun openSubsonicTrackMapper_setsServerProvenanceAndPreservesR128AndEmbeddedTags() {
        val source = MediaSourceEntity(
            id = "src_neon",
            type = SourceType.OPENSUBSONIC,
            name = "Neon Archive",
            rootUri = "https://neon.example.com"
        )
        val songWithRg = OpenSubsonicSong(
            id = "song_1",
            title = "Midnight Signal",
            artist = "Artist",
            album = "Reference Album",
            replayGain = OpenSubsonicReplayGain(
                trackGain = -6.2,
                trackPeak = 0.98,
                albumGain = -7.0,
                albumPeak = 0.99
            )
        )

        val mappedFresh = OpenSubsonicTrackMapper.mapSongToTrackEntity(
            source = source,
            song = songWithRg,
            prior = null,
            nowMs = 1000L
        )
        assertEquals(ReplayGainSource.OPENSUBSONIC_SERVER.dbValue, mappedFresh.replayGainSource)
        assertEquals(-6.2, mappedFresh.replayGainTrackGainDb!!, 0.0001)

        // Prior row was analyzed locally with PureBit R128 Engine -> sync must not overwrite it
        val priorR128 = mappedFresh.copy(
            replayGainTrackGainDb = -4.1,
            replayGainTrackPeak = 0.89,
            replayGainAlbumGainDb = -4.5,
            replayGainAlbumPeak = 0.91,
            replayGainSource = ReplayGainSource.PUREBIT_R128_ENGINE.dbValue,
            replayGainAnalyzedAt = 9999L
        )
        val resyncOverR128 = OpenSubsonicTrackMapper.mapSongToTrackEntity(
            source = source,
            song = songWithRg,
            prior = priorR128,
            nowMs = 2000L
        )
        assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE.dbValue, resyncOverR128.replayGainSource)
        assertEquals(-4.1, resyncOverR128.replayGainTrackGainDb!!, 0.0001)
        assertEquals(9999L, resyncOverR128.replayGainAnalyzedAt)

        // Prior row extracted embedded tags from an offline download and server returns no replayGain
        val priorEmbedded = mappedFresh.copy(
            replayGainTrackGainDb = -3.3,
            replayGainTrackPeak = 0.95,
            replayGainAlbumGainDb = null,
            replayGainAlbumPeak = null,
            replayGainSource = ReplayGainSource.EMBEDDED_TAG.dbValue,
            replayGainAnalyzedAt = null
        )
        val resyncWithoutServerRg = OpenSubsonicTrackMapper.mapSongToTrackEntity(
            source = source,
            song = songWithRg.copy(replayGain = null),
            prior = priorEmbedded,
            nowMs = 3000L
        )
        assertEquals(ReplayGainSource.EMBEDDED_TAG.dbValue, resyncWithoutServerRg.replayGainSource)
        assertEquals(-3.3, resyncWithoutServerRg.replayGainTrackGainDb!!, 0.0001)
    }

    @Test
    fun repositoryAndVault_saveEngineReplayGainMirrorsToCuratedVaultAndProtectsPassiveOverwrite() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, PureBitDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val vaultDbFile = context.getDatabasePath(PureBitVaultDatabase.DB_NAME)
        PureBitVaultDatabase.closeAndReset()
        if (vaultDbFile.exists()) vaultDbFile.delete()

        val prefs = PureBitPreferences(context)
        val repo = PureBitRepository(db, prefs)
        val vaultRepo = VaultRepository(context)

        try {
            repo.upsertSource(
                MediaSourceEntity(
                    id = "src_local_test",
                    type = SourceType.LOCAL_FOLDER,
                    name = "Local",
                    rootUri = "content://tree/test"
                )
            )
            val baseTrack = TrackEntity(
                id = "trk_local_untagged",
                sourceId = "src_local_test",
                sourceType = TrackOrigin.LOCAL,
                streamUri = "content://tree/test/01.flac",
                title = "Ambient Etude",
                artist = "Studio Quartet",
                album = "Quiet Room",
                durationMs = 210_000L,
                codec = "FLAC",
                sampleRateHz = 96_000,
                bitDepth = 24,
                isLossless = true,
                isHiRes = true
            )
            repo.upsertTrack(baseTrack)
            val (vaultId, added) = vaultRepo.addTrackToVault(baseTrack)
            assertTrue(added)

            // Run explicit Engine persistence and mirror to curated Vault track
            val updatedTrack = repo.saveEngineReplayGain(
                trackId = baseTrack.id,
                trackGainDb = +3.25,
                trackPeak = 0.62,
                albumGainDb = +2.80,
                albumPeak = 0.74,
                analyzedAtMs = 42_000L
            )
            assertNotNull(updatedTrack)
            assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, updatedTrack!!.replayGainSourceEnum)
            assertEquals(42_000L, updatedTrack.replayGainAnalyzedAt)

            // Passive file-tag backfill must not overwrite PureBit R128 measurements
            repo.updateTrackReplayGainTags(
                trackId = baseTrack.id,
                trackGainDb = -9.0,
                trackPeak = 1.0,
                albumGainDb = -9.0,
                albumPeak = 1.0,
                source = ReplayGainSource.EMBEDDED_TAG
            )
            val afterPassive = repo.getTrackWithDownload(baseTrack.id)!!.track
            assertEquals(+3.25, afterPassive.replayGainTrackGainDb!!, 0.0001)
            assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, afterPassive.replayGainSourceEnum)

            // Mirror into curated Vault DB
            val mirrored = vaultRepo.mirrorReplayGainToVault(afterPassive)
            assertTrue(mirrored)

            val vaultTrack = vaultRepo.inspectVaultTrackById(vaultId)!!.vaultTrack
            assertEquals(+3.25, vaultTrack.replayGainTrackGainDb!!, 0.0001)
            assertEquals(+2.80, vaultTrack.replayGainAlbumGainDb!!, 0.0001)
            assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, vaultTrack.replayGainSourceEnum)

            // Verify ReplayGainResolver picks up Vault DB fallback when Library track lacks tags
            val decision = ReplayGainResolver.resolve(
                track = baseTrack, // untagged Library instance
                queue = listOf(baseTrack),
                currentIndex = 0,
                shuffleEnabled = false,
                mode = ReplayGainMode.TRACK,
                preampDb = 0.0f,
                preventClipping = true,
                bitPerfectStatus = BitPerfectStatus.SYSTEM_OUTPUT,
                vaultFallback = vaultTrack
            )
            assertEquals(ReplayGainTagSource.TRACK, decision.tagSource)
            assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, decision.provenance)
            assertEquals(+3.25, decision.appliedGainDb, 0.01)
        } finally {
            db.close()
            PureBitVaultDatabase.closeAndReset()
            vaultDbFile.delete()
        }
    }
}
