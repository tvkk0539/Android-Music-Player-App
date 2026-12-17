package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.ReplayGainSource
import com.example.data.local.MediaSourceEntity
import com.example.data.local.PureBitDatabase
import com.example.data.local.SourceType
import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.prefs.PureBitPreferences
import com.example.data.repo.PureBitRepository
import com.example.data.vault.PureBitVaultDatabase
import com.example.data.vault.VaultReconciliationEngine
import com.example.data.vault.VaultRepository
import com.example.download.OfflineDownloadService
import com.example.source.LocalFolderScanner
import com.example.source.opensubsonic.NeonForensicsMetadata
import com.example.source.opensubsonic.OpenSubsonicReplayGain
import com.example.source.opensubsonic.OpenSubsonicSong
import com.example.source.opensubsonic.OpenSubsonicTrackMapper
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import kotlin.math.pow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReplayGainMultiSourcePhase1Test {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var libraryDb: PureBitDatabase
    private lateinit var repository: PureBitRepository
    private lateinit var vaultRepository: VaultRepository

    @Before
    fun setUp(): Unit = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        PureBitVaultDatabase.closeAndReset()
        context.getDatabasePath(PureBitVaultDatabase.DB_NAME).delete()

        libraryDb = Room.inMemoryDatabaseBuilder(context, PureBitDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = PureBitRepository(libraryDb, PureBitPreferences(context))
        vaultRepository = VaultRepository(context)

        repository.upsertSource(
            MediaSourceEntity(
                id = "src_neon",
                type = SourceType.OPENSUBSONIC,
                name = "Neon Archive",
                rootUri = "https://neon.example.com"
            )
        )
        repository.upsertSource(
            MediaSourceEntity(
                id = "src_navidrome",
                type = SourceType.OPENSUBSONIC,
                name = "Home Navidrome",
                rootUri = "https://nav.example.com"
            )
        )
        repository.upsertSource(
            MediaSourceEntity(
                id = "src_local",
                type = SourceType.LOCAL_FOLDER,
                name = "Local Hi-Res",
                rootUri = "content://tree/hires"
            )
        )
    }

    @After
    fun tearDown(): Unit = runBlocking {
        libraryDb.close()
        PureBitVaultDatabase.closeAndReset()
        context.getDatabasePath(PureBitVaultDatabase.DB_NAME).delete()
    }

    @Test
    fun libraryMigration6To7_passesRoomSchemaValidationAndBackfillsIsolatedSlotsCleanly() = runBlocking {
        val dbName = "test_library_mig_6_7.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        val rawDb = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            createV6SchemaAndSeedRows(rawDb)
            rawDb.version = 6
        } finally {
            rawDb.close()
        }

        val migrated = Room.databaseBuilder(context, PureBitDatabase::class.java, dbName)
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
            val rows = migrated.trackDao().getAllTracksOnce().associateBy { it.id }
            assertEquals(5, rows.size)

            // 1. Embedded row -> embedded_rg_* only
            val embedded = rows.getValue("trk_v6_embedded")
            assertTrue(embedded.hasEmbeddedReplayGain)
            assertFalse(embedded.hasServerReplayGain)
            assertFalse(embedded.hasR128ReplayGain)
            assertEquals(-3.4, embedded.embeddedRgTrackGainDb!!, 0.0001)
            assertEquals(0.91, embedded.embeddedRgTrackPeak!!, 0.0001)
            assertEquals(-3.9, embedded.embeddedRgAlbumGainDb!!, 0.0001)
            assertEquals(0.94, embedded.embeddedRgAlbumPeak!!, 0.0001)
            assertNull(embedded.serverRgTrackGainDb)
            assertNull(embedded.r128RgTrackGainDb)

            // 2. Neon server row -> server_rg_* + full forensics preserved
            val neon = rows.getValue("trk_v6_server")
            assertFalse(neon.hasEmbeddedReplayGain)
            assertTrue(neon.hasServerReplayGain)
            assertFalse(neon.hasR128ReplayGain)
            assertEquals(-7.4, neon.serverRgTrackGainDb!!, 0.0001)
            assertEquals(0.98, neon.serverRgTrackPeak!!, 0.0001)
            assertEquals(-8.1, neon.serverRgAlbumGainDb!!, 0.0001)
            assertEquals(0.99, neon.serverRgAlbumPeak!!, 0.0001)
            assertEquals("S+", neon.forensicsMasteringGrade)
            assertEquals(-10.6, neon.forensicsLufs!!, 0.0001)
            assertTrue(neon.hasNeonForensics)

            // 3. PureBit R128 row -> r128_rg_* + rg_analyzed_at preserved
            val r128 = rows.getValue("trk_v6_r128")
            assertFalse(r128.hasEmbeddedReplayGain)
            assertFalse(r128.hasServerReplayGain)
            assertTrue(r128.hasR128ReplayGain)
            assertEquals(-5.2, r128.r128RgTrackGainDb!!, 0.0001)
            assertEquals(0.87, r128.r128RgTrackPeak!!, 0.0001)
            assertEquals(99_000L, r128.replayGainAnalyzedAt)

            // 4. Legacy cloud row with rg_source='NONE' but numeric values -> inferred server_rg_*
            val legacyCloud = rows.getValue("trk_v6_legacy_cloud")
            assertTrue(legacyCloud.hasServerReplayGain)
            assertEquals(-6.0, legacyCloud.serverRgTrackGainDb!!, 0.0001)

            // 5. Completely untagged row -> all slots null
            val none = rows.getValue("trk_v6_untagged")
            assertFalse(none.hasAnyReplayGain)
            assertNull(none.embeddedRgTrackGainDb)
            assertNull(none.serverRgTrackGainDb)
            assertNull(none.r128RgTrackGainDb)
        } finally {
            migrated.close()
            dbFile.delete()
        }
    }

    @Test
    fun offlineDownloadAndThreeWayCoexistence_keepEmbeddedServerAndR128StrictlyIsolated() = runBlocking {
        val neonSource = repository.getSourceById("src_neon")!!
        val neonSong = OpenSubsonicSong(
            id = "neon-song-1",
            title = "Midnight Signal",
            album = "Neon Sessions",
            artist = "Kurokawa",
            suffix = "flac",
            bitDepth = 24,
            sampleRateHz = 96_000,
            replayGain = OpenSubsonicReplayGain(
                trackGain = -7.4,
                trackPeak = 0.98,
                albumGain = -8.1,
                albumPeak = 0.99
            ),
            neonForensics = NeonForensicsMetadata(
                masteringGrade = "S+",
                drScore = 13.0,
                lufs = -10.6,
                truePeakDbtp = -0.3
            )
        )
        val initialTrack = OpenSubsonicTrackMapper.mapSongToTrackEntity(neonSource, neonSong)
        repository.upsertTrack(initialTrack)

        // Download file carries real Vorbis embedded ReplayGain tags inside the FLAC header
        val downloadedFlac = tempFolder.newFile("neon_downloaded.flac").apply {
            writeBytes(
                buildSyntheticFlac(
                    listOf(
                        "REPLAYGAIN_TRACK_GAIN=-2.90 dB",
                        "REPLAYGAIN_TRACK_PEAK=0.750000",
                        "REPLAYGAIN_ALBUM_GAIN=-3.10 dB",
                        "REPLAYGAIN_ALBUM_PEAK=0.810000"
                    )
                )
            )
        }
        val extracted = OfflineDownloadService.extractAndSaveEmbeddedReplayGain(
            file = downloadedFlac,
            trackId = initialTrack.id,
            repo = repository
        )
        assertTrue(extracted)

        // Also run PureBit R128 analysis on the same track
        val afterR128 = repository.saveEngineReplayGain(
            trackId = initialTrack.id,
            trackGainDb = -5.15,
            trackPeak = 0.88,
            albumGainDb = -5.40,
            albumPeak = 0.91,
            analyzedAtMs = 123_456L
        )!!

        // ALL THREE slots must coexist independently with zero data loss and intact forensics
        assertTrue(afterR128.hasEmbeddedReplayGain)
        assertTrue(afterR128.hasServerReplayGain)
        assertTrue(afterR128.hasR128ReplayGain)
        assertEquals(3, afterR128.allStoredReplayGainProfiles().size)

        assertEquals(-2.90, afterR128.embeddedRgTrackGainDb!!, 0.0001)
        assertEquals(0.75, afterR128.embeddedRgTrackPeak!!, 0.0001)
        assertEquals(-7.40, afterR128.serverRgTrackGainDb!!, 0.0001)
        assertEquals(-8.10, afterR128.serverRgAlbumGainDb!!, 0.0001)
        assertEquals(-5.15, afterR128.r128RgTrackGainDb!!, 0.0001)
        assertEquals(123_456L, afterR128.replayGainAnalyzedAt)
        assertEquals("S+", afterR128.forensicsMasteringGrade)

        // Priority contract check on TrackEntity.resolveActiveProfile:
        // 1. Embedded always wins over both Neon Server and Local R128
        assertEquals(ReplayGainSource.EMBEDDED_TAG, afterR128.resolveActiveProfile(preferLocalR128ForNeon = false)?.source)
        assertEquals(ReplayGainSource.EMBEDDED_TAG, afterR128.resolveActiveProfile(preferLocalR128ForNeon = true)?.source)

        // 2. When Embedded absent on Neon track, honors Neon vs Local R128 toggle
        val withoutEmbedded = afterR128.copy(
            embeddedRgTrackGainDb = null,
            embeddedRgTrackPeak = null,
            embeddedRgAlbumGainDb = null,
            embeddedRgAlbumPeak = null
        )
        assertEquals(ReplayGainSource.OPENSUBSONIC_SERVER, withoutEmbedded.resolveActiveProfile(preferLocalR128ForNeon = false)?.source)
        assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, withoutEmbedded.resolveActiveProfile(preferLocalR128ForNeon = true)?.source)

        // 3. Navidrome (non-Neon) track ignores Neon setting and prefers R128 > Server when Embedded absent
        val navidromeTrack = withoutEmbedded.copy(
            forensicsMasteringGrade = null,
            forensicsDrScore = null,
            forensicsLufs = null,
            forensicsTruePeakDbtp = null
        )
        assertFalse(navidromeTrack.hasNeonForensics)
        assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, navidromeTrack.resolveActiveProfile(preferLocalR128ForNeon = false)?.source)
        assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, navidromeTrack.resolveActiveProfile(preferLocalR128ForNeon = true)?.source)
    }

    @Test
    fun serverSyncAndLocalRescan_preserveSiblingSlots_andDeriveNeonForensicsLufsFallback() = runBlocking {
        val neonSource = repository.getSourceById("src_neon")!!
        val songOnlyLufs = OpenSubsonicSong(
            id = "neon-lufs-only",
            title = "Forensics Only Stream",
            album = "Clean Mastering",
            artist = "Master Lab",
            replayGain = null,
            neonForensics = NeonForensicsMetadata(
                lufs = -12.0,
                truePeakDbtp = -1.0
            )
        )
        val initial = OpenSubsonicTrackMapper.mapSongToTrackEntity(neonSource, songOnlyLufs)
        assertTrue(initial.hasServerReplayGain)
        assertEquals(-6.0, initial.serverRgTrackGainDb!!, 0.0001)
        assertEquals(10.0.pow(-1.0 / 20.0), initial.serverRgTrackPeak!!, 0.0001)

        // Suppose track now also holds local Embedded tags + local R128 measurement
        val priorWithAllThree = initial.copy(
            embeddedRgTrackGainDb = -2.2,
            embeddedRgTrackPeak = 0.81,
            r128RgTrackGainDb = -5.7,
            r128RgTrackPeak = 0.90,
            replayGainTrackGainDb = -5.7,
            replayGainTrackPeak = 0.90,
            replayGainSource = ReplayGainSource.PUREBIT_R128_ENGINE.dbValue,
            replayGainAnalyzedAt = 77_777L
        )
        // Server sync updates server values; embedded_rg_* and r128_rg_* must stay 100% preserved
        val resynced = OpenSubsonicTrackMapper.mapSongToTrackEntity(
            source = neonSource,
            song = songOnlyLufs.copy(
                replayGain = OpenSubsonicReplayGain(trackGain = -8.25, trackPeak = 0.99, albumGain = -8.6, albumPeak = 1.0)
            ),
            prior = priorWithAllThree
        )
        assertEquals(-8.25, resynced.serverRgTrackGainDb!!, 0.0001)
        assertEquals(-2.2, resynced.embeddedRgTrackGainDb!!, 0.0001)
        assertEquals(-5.7, resynced.r128RgTrackGainDb!!, 0.0001)
        assertEquals(77_777L, resynced.replayGainAnalyzedAt)

        // Local rescan updates embedded_rg_* while preserving both r128_rg_* and server_rg_*
        val rescannedLocal = TrackEntity(
            id = "local-multi-1",
            sourceId = "src_local",
            sourceType = TrackOrigin.LOCAL,
            streamUri = "content://tree/hires/01.flac",
            title = "Local Studio",
            artist = "Quartet",
            album = "Hall",
            embeddedRgTrackGainDb = -1.8,
            embeddedRgTrackPeak = 0.93,
            replayGainTrackGainDb = -1.8,
            replayGainTrackPeak = 0.93,
            replayGainSource = ReplayGainSource.EMBEDDED_TAG.dbValue
        )
        val mergedLocal = LocalFolderScanner.mergeScannedTrackWithPrior(
            scanned = rescannedLocal,
            prior = priorWithAllThree.copy(id = "local-multi-1", sourceId = "src_local", sourceType = TrackOrigin.LOCAL)
        )
        assertEquals(-1.8, mergedLocal.embeddedRgTrackGainDb!!, 0.0001)
        assertEquals(-6.0, mergedLocal.serverRgTrackGainDb!!, 0.0001)
        assertEquals(-5.7, mergedLocal.r128RgTrackGainDb!!, 0.0001)
        assertEquals(77_777L, mergedLocal.replayGainAnalyzedAt)
    }

    @Test
    fun vaultHydration_routesIntoTargetIdentitySlotWithoutClobberingNeonServerOrEmbedded() = runBlocking {
        // Vault contains two tracks: Track 1 measured with PUREBIT_R128_ENGINE, Track 2 carrying EMBEDDED_TAG
        val (_, _) = vaultRepository.addTrackToVault(
            TrackEntity(
                id = "vault_r128_src",
                sourceId = "src_local",
                sourceType = TrackOrigin.LOCAL,
                streamUri = "content://old/1.flac",
                title = "Hydration Track One",
                artist = "Artist One",
                album = "Vault Test Album",
                durationMs = 200_000L,
                replayGainTrackGainDb = -4.8,
                replayGainTrackPeak = 0.85,
                replayGainAlbumGainDb = -5.1,
                replayGainAlbumPeak = 0.90,
                replayGainSource = ReplayGainSource.PUREBIT_R128_ENGINE.dbValue
            )
        )
        val (_, _) = vaultRepository.addTrackToVault(
            TrackEntity(
                id = "vault_embedded_src",
                sourceId = "src_local",
                sourceType = TrackOrigin.LOCAL,
                streamUri = "content://old/2.flac",
                title = "Hydration Track Two",
                artist = "Artist Two",
                album = "Vault Test Album",
                durationMs = 210_000L,
                replayGainTrackGainDb = -2.4,
                replayGainTrackPeak = 0.92,
                replayGainSource = ReplayGainSource.EMBEDDED_TAG.dbValue
            )
        )

        // Fresh device already synced Neon Server tags for both tracks
        val fresh1 = TrackEntity(
            id = "lib_1",
            sourceId = "src_neon",
            sourceType = TrackOrigin.CLOUD,
            streamUri = "https://neon.example.com/1",
            title = "Hydration Track One",
            artist = "Artist One",
            album = "Vault Test Album",
            durationMs = 200_000L,
            serverRgTrackGainDb = -7.2,
            serverRgTrackPeak = 0.99,
            replayGainTrackGainDb = -7.2,
            replayGainTrackPeak = 0.99,
            replayGainSource = ReplayGainSource.OPENSUBSONIC_SERVER.dbValue,
            forensicsMasteringGrade = "S"
        )
        val fresh2 = TrackEntity(
            id = "lib_2",
            sourceId = "src_neon",
            sourceType = TrackOrigin.CLOUD,
            streamUri = "https://neon.example.com/2",
            title = "Hydration Track Two",
            artist = "Artist Two",
            album = "Vault Test Album",
            durationMs = 210_000L,
            serverRgTrackGainDb = -6.9,
            serverRgTrackPeak = 0.97,
            replayGainTrackGainDb = -6.9,
            replayGainTrackPeak = 0.97,
            replayGainSource = ReplayGainSource.OPENSUBSONIC_SERVER.dbValue,
            forensicsMasteringGrade = "A"
        )
        repository.upsertTracks(listOf(fresh1, fresh2))

        val engine = VaultReconciliationEngine(vaultRepository, repository)
        val summary = engine.reconcileAll("vault_restore_slots")
        assertEquals(2, summary.matchedCount)
        assertEquals(2, summary.hydratedReplayGainCount)

        // Track 1: R128 hydrated into r128_rg_*, Neon server_rg_* and forensics strictly preserved!
        val after1 = repository.getTrackWithDownload("lib_1")!!.track
        assertEquals(-4.8, after1.r128RgTrackGainDb!!, 0.0001)
        assertEquals(-5.1, after1.r128RgAlbumGainDb!!, 0.0001)
        assertEquals(-7.2, after1.serverRgTrackGainDb!!, 0.0001)
        assertEquals("S", after1.forensicsMasteringGrade)

        // Track 2: Embedded tag hydrated into embedded_rg_*, Neon server_rg_* and forensics strictly preserved!
        val after2 = repository.getTrackWithDownload("lib_2")!!.track
        assertEquals(-2.4, after2.embeddedRgTrackGainDb!!, 0.0001)
        assertEquals(0.92, after2.embeddedRgTrackPeak!!, 0.0001)
        assertEquals(-6.9, after2.serverRgTrackGainDb!!, 0.0001)
        assertEquals("A", after2.forensicsMasteringGrade)
    }

    private fun createV6SchemaAndSeedRows(rawDb: SQLiteDatabase) {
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
                `rg_source` TEXT NOT NULL DEFAULT 'NONE',
                `rg_analyzed_at` INTEGER,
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

        rawDb.execSQL("INSERT INTO `media_sources` VALUES ('src_cloud', 'OPENSUBSONIC', 'Neon Archive', 'https://neon.example.com', 'u', 1000, 3, 1)")
        rawDb.execSQL("INSERT INTO `media_sources` VALUES ('src_local', 'LOCAL_FOLDER', 'Local FLAC', 'content://tree/1', NULL, 1000, 2, 1)")

        rawDb.execSQL(
            """
            INSERT INTO `tracks` VALUES (
                'trk_v6_embedded', 'src_local', 'LOCAL', 'content://tree/1/e.flac', 'e.flac',
                'Embedded Track', 'Artist', 'Album', '', '', 1, 1, 2024, 'Jazz', 200000, NULL,
                'FLAC', 44100, 16, 900, 2, 20000000, 1, 0, 0, 1000, 1000,
                -3.4, 0.91, -3.9, 0.94, 'EMBEDDED_TAG', NULL,
                NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL
            )
            """.trimIndent()
        )
        rawDb.execSQL(
            """
            INSERT INTO `tracks` VALUES (
                'trk_v6_server', 'src_cloud', 'CLOUD', 'https://neon.example.com/s/1', 's.flac',
                'Neon Track', 'Artist', 'Album', '', '', 2, 1, 2024, 'Electronic', 210000, NULL,
                'FLAC', 96000, 24, 2400, 2, 40000000, 1, 1, 0, 1000, 1000,
                -7.4, 0.98, -8.1, 0.99, 'OPENSUBSONIC_SERVER', NULL,
                'S+', 12.5, -10.6, -0.3, 'Authentic Lossless', 'Verified', 48.0, '24-bit/96kHz FLAC'
            )
            """.trimIndent()
        )
        rawDb.execSQL(
            """
            INSERT INTO `tracks` VALUES (
                'trk_v6_r128', 'src_local', 'LOCAL', 'content://tree/1/r.flac', 'r.flac',
                'R128 Track', 'Artist', 'Album', '', '', 3, 1, 2024, 'Classical', 220000, NULL,
                'FLAC', 96000, 24, 2200, 2, 42000000, 1, 1, 1, 1000, 1000,
                -5.2, 0.87, -5.5, 0.89, 'PUREBIT_R128_ENGINE', 99000,
                NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL
            )
            """.trimIndent()
        )
        rawDb.execSQL(
            """
            INSERT INTO `tracks` VALUES (
                'trk_v6_legacy_cloud', 'src_cloud', 'CLOUD', 'https://neon.example.com/s/2', 'c.flac',
                'Legacy Cloud Track', 'Artist', 'Album', '', '', 4, 1, 2024, 'Ambient', 180000, NULL,
                'FLAC', 44100, 16, 850, 2, 18000000, 1, 0, 0, 1000, 1000,
                -6.0, 0.95, NULL, NULL, 'NONE', NULL,
                NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL
            )
            """.trimIndent()
        )
        rawDb.execSQL(
            """
            INSERT INTO `tracks` VALUES (
                'trk_v6_untagged', 'src_local', 'LOCAL', 'content://tree/1/u.flac', 'u.flac',
                'Untagged Track', 'Artist', 'Album', '', '', 5, 1, 2024, 'Rock', 190000, NULL,
                'FLAC', 44100, 16, 880, 2, 19000000, 1, 0, 0, 1000, 1000,
                NULL, NULL, NULL, NULL, 'NONE', NULL,
                NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL
            )
            """.trimIndent()
        )
    }

    private fun buildSyntheticFlac(vorbisComments: List<String>): ByteArray {
        val commentPayload = ByteArrayOutputStream().apply {
            val vendor = "PureBitTest".toByteArray(Charsets.UTF_8)
            writeLeInt(vendor.size)
            write(vendor)
            writeLeInt(vorbisComments.size)
            for (comment in vorbisComments) {
                val utf8 = comment.toByteArray(Charsets.UTF_8)
                writeLeInt(utf8.size)
                write(utf8)
            }
        }.toByteArray()

        return ByteArrayOutputStream().apply {
            write("fLaC".toByteArray(Charsets.US_ASCII))
            // Last metadata block (0x80) | VORBIS_COMMENT (type 4) -> 0x84
            write(0x84)
            write((commentPayload.size ushr 16) and 0xFF)
            write((commentPayload.size ushr 8) and 0xFF)
            write(commentPayload.size and 0xFF)
            write(commentPayload)
        }.toByteArray()
    }

    private fun ByteArrayOutputStream.writeLeInt(value: Int) {
        write(value and 0xFF)
        write((value ushr 8) and 0xFF)
        write((value ushr 16) and 0xFF)
        write((value ushr 24) and 0xFF)
    }
}
