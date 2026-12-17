package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.ReplayGainSource
import com.example.data.local.MediaSourceEntity
import com.example.data.local.PureBitDatabase
import com.example.data.local.SourceType
import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.local.TrackWithDownload
import com.example.data.local.VaultMatchStatus
import com.example.data.prefs.PureBitPreferences
import com.example.data.repo.PureBitRepository
import com.example.data.vault.PureBitVaultDatabase
import com.example.data.vault.VaultReconciliationEngine
import com.example.data.vault.VaultRepository
import com.example.source.LocalFolderScanner
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Collections

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VaultReplayGainHydrationTest {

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
                id = "src_local",
                type = SourceType.LOCAL_FOLDER,
                name = "New Phone Music",
                rootUri = "content://tree/newphone"
            )
        )
        repository.upsertSource(
            MediaSourceEntity(
                id = "src_neon",
                type = SourceType.OPENSUBSONIC,
                name = "Neon Archive",
                rootUri = "https://neon.example.com"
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
    fun reconcileAll_hydratesRestoredVaultReplayGainIntoLibraryPreservingForensicsAndIsIdempotent() = runBlocking {
        // Vault contains R128-analyzed track + Neon server-tagged track
        val vaultR128Template = TrackEntity(
            id = "old_phone_1",
            sourceId = "src_local",
            sourceType = TrackOrigin.LOCAL,
            streamUri = "content://old/1.flac",
            title = "Glass Cathedral",
            artist = "Floating Points",
            album = "Cascade",
            durationMs = 285_000L,
            codec = "FLAC",
            sampleRateHz = 96_000,
            bitDepth = 24,
            isLossless = true,
            isHiRes = true,
            replayGainTrackGainDb = -5.4,
            replayGainTrackPeak = 0.91,
            replayGainAlbumGainDb = -6.1,
            replayGainAlbumPeak = 0.97,
            replayGainSource = ReplayGainSource.PUREBIT_R128_ENGINE.dbValue
        )
        val vaultServerTemplate = TrackEntity(
            id = "old_phone_2",
            sourceId = "src_neon",
            sourceType = TrackOrigin.CLOUD,
            streamUri = "https://old.example.com/2",
            title = "Midnight Telemetry",
            artist = "Jon Hopkins",
            album = "Ritual",
            durationMs = 210_000L,
            codec = "FLAC",
            sampleRateHz = 44_100,
            bitDepth = 16,
            isLossless = true,
            replayGainTrackGainDb = -4.2,
            replayGainTrackPeak = 0.88,
            replayGainSource = ReplayGainSource.OPENSUBSONIC_SERVER.dbValue
        )
        val (vaultId1, _) = vaultRepository.addTrackToVault(vaultR128Template)
        val (vaultId2, _) = vaultRepository.addTrackToVault(vaultServerTemplate)

        // New phone scans: Track 1 has Neon Archive forensics & server RG (to test R128 upgrade + forensics preservation),
        // Track 2 is a freshly scanned untagged local file (to test NONE -> Vault hydration)
        val newPhoneTrack1 = TrackEntity(
            id = "new_phone_1",
            sourceId = "src_neon",
            sourceType = TrackOrigin.CLOUD,
            streamUri = "https://neon.example.com/stream/1",
            title = "Glass Cathedral",
            artist = "Floating Points",
            album = "Cascade",
            durationMs = 285_000L,
            codec = "FLAC",
            sampleRateHz = 96_000,
            bitDepth = 24,
            isLossless = true,
            isHiRes = true,
            replayGainTrackGainDb = -7.8,
            replayGainTrackPeak = 0.99,
            replayGainSource = ReplayGainSource.OPENSUBSONIC_SERVER.dbValue,
            forensicsMasteringGrade = "A+",
            forensicsDrScore = 12.6,
            forensicsLufs = -11.4,
            forensicsTruePeakDbtp = -0.35,
            forensicsTranscodeVerdict = "Authentic Lossless",
            forensicsAuthenticityBadge = "Verified"
        )
        val newPhoneTrack2 = TrackEntity(
            id = "new_phone_2",
            sourceId = "src_local",
            sourceType = TrackOrigin.LOCAL,
            streamUri = "content://tree/newphone/2.flac",
            title = "Midnight Telemetry",
            artist = "Jon Hopkins",
            album = "Ritual",
            durationMs = 210_000L,
            codec = "FLAC",
            sampleRateHz = 44_100,
            bitDepth = 16,
            isLossless = true
        )
        repository.upsertTracks(listOf(newPhoneTrack1, newPhoneTrack2))

        val hydratedCallbacks = Collections.synchronizedList(mutableListOf<TrackWithDownload>())
        val engine = VaultReconciliationEngine(
            vaultRepository = vaultRepository,
            libraryRepository = repository,
            onLibraryTracksHydrated = { hydrated -> hydratedCallbacks.addAll(hydrated) }
        )

        val firstRun = engine.reconcileAll(triggerReason = "vault_restore")
        assertEquals(2, firstRun.matchedCount)
        assertEquals(2, firstRun.hydratedReplayGainCount)
        assertEquals(2, hydratedCallbacks.size)

        // Track 1: upgraded cleanly to PUREBIT_R128_ENGINE, Neon Archive forensics untouched
        val lib1 = repository.getTrackWithDownload("new_phone_1")!!.track
        assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, lib1.replayGainSourceEnum)
        assertEquals(-5.4, lib1.replayGainTrackGainDb!!, 0.0001)
        assertEquals(-6.1, lib1.replayGainAlbumGainDb!!, 0.0001)
        assertEquals("A+", lib1.forensicsMasteringGrade)
        assertEquals(12.6, lib1.forensicsDrScore!!, 0.0001)
        assertEquals(-11.4, lib1.forensicsLufs!!, 0.0001)
        assertEquals(-0.35, lib1.forensicsTruePeakDbtp!!, 0.0001)

        // Track 2: untagged library file hydrated with Vault's OPENSUBSONIC_SERVER values & provenance
        val lib2 = repository.getTrackWithDownload("new_phone_2")!!.track
        assertEquals(ReplayGainSource.OPENSUBSONIC_SERVER, lib2.replayGainSourceEnum)
        assertEquals(-4.2, lib2.replayGainTrackGainDb!!, 0.0001)
        assertEquals(0.88, lib2.replayGainTrackPeak!!, 0.0001)
        assertEquals(vaultId1, repository.getVaultLink("new_phone_1".let { vaultId1 })?.vaultTrackId)
        assertNotNull(repository.getVaultLink(vaultId2))

        // Second reconciliation pass must be completely idempotent (0 writes, 0 callbacks)
        hydratedCallbacks.clear()
        val secondRun = engine.reconcileAll(triggerReason = "startup")
        assertEquals(0, secondRun.hydratedReplayGainCount)
        assertTrue(hydratedCallbacks.isEmpty())
    }

    @Test
    fun reconcileAll_neverDowngradesLocalR128WithServerVaultTag_andFillsPartialR128AlbumGain() = runBlocking {
        // Vault Track A has older Server Tag; Library Track A already has local PUREBIT_R128_ENGINE
        val (vtAId, _) = vaultRepository.addTrackToVault(
            TrackEntity(
                id = "vt_a",
                sourceId = "src_neon",
                sourceType = TrackOrigin.CLOUD,
                streamUri = "https://neon/a",
                title = "Track Alpha",
                artist = "Artist One",
                album = "Album Alpha",
                durationMs = 200_000L,
                replayGainTrackGainDb = -9.0,
                replayGainTrackPeak = 0.99,
                replayGainSource = ReplayGainSource.OPENSUBSONIC_SERVER.dbValue
            )
        )
        // Vault Track B has complete PUREBIT_R128_ENGINE (track + album); Library Track B only has single-track R128
        val (vtBId, _) = vaultRepository.addTrackToVault(
            TrackEntity(
                id = "vt_b",
                sourceId = "src_local",
                sourceType = TrackOrigin.LOCAL,
                streamUri = "content://local/b",
                title = "Track Beta",
                artist = "Artist Two",
                album = "Album Beta",
                durationMs = 220_000L,
                replayGainTrackGainDb = -4.5,
                replayGainTrackPeak = 0.82,
                replayGainAlbumGainDb = -5.1,
                replayGainAlbumPeak = 0.94,
                replayGainSource = ReplayGainSource.PUREBIT_R128_ENGINE.dbValue
            )
        )

        val localA = TrackEntity(
            id = "lib_a",
            sourceId = "src_local",
            sourceType = TrackOrigin.LOCAL,
            streamUri = "content://tree/newphone/a.flac",
            title = "Track Alpha",
            artist = "Artist One",
            album = "Album Alpha",
            durationMs = 200_000L,
            replayGainTrackGainDb = -3.8,
            replayGainTrackPeak = 0.77,
            replayGainSource = ReplayGainSource.PUREBIT_R128_ENGINE.dbValue,
            replayGainAnalyzedAt = 123_456L
        )
        val localB = TrackEntity(
            id = "lib_b",
            sourceId = "src_local",
            sourceType = TrackOrigin.LOCAL,
            streamUri = "content://tree/newphone/b.flac",
            title = "Track Beta",
            artist = "Artist Two",
            album = "Album Beta",
            durationMs = 220_000L,
            replayGainTrackGainDb = -4.5,
            replayGainTrackPeak = 0.82,
            replayGainAlbumGainDb = null,
            replayGainAlbumPeak = null,
            replayGainSource = ReplayGainSource.PUREBIT_R128_ENGINE.dbValue,
            replayGainAnalyzedAt = 555_000L
        )
        repository.upsertTracks(listOf(localA, localB))

        val engine = VaultReconciliationEngine(vaultRepository, repository)
        val result = engine.reconcileAll("test")

        assertEquals(2, result.matchedCount)
        assertEquals(1, result.hydratedReplayGainCount)

        // Track A stayed untouched at local R128 values
        val afterA = repository.getTrackWithDownload("lib_a")!!.track
        assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, afterA.replayGainSourceEnum)
        assertEquals(-3.8, afterA.replayGainTrackGainDb!!, 0.0001)
        assertEquals(123_456L, afterA.replayGainAnalyzedAt)
        assertNotNull(vtAId)

        // Track B had Album Gain & Album Peak filled from Vault while keeping its analyzedAt timestamp
        val afterB = repository.getTrackWithDownload("lib_b")!!.track
        assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, afterB.replayGainSourceEnum)
        assertEquals(-4.5, afterB.replayGainTrackGainDb!!, 0.0001)
        assertEquals(-5.1, afterB.replayGainAlbumGainDb!!, 0.0001)
        assertEquals(0.94, afterB.replayGainAlbumPeak!!, 0.0001)
        assertEquals(555_000L, afterB.replayGainAnalyzedAt)
        assertNotNull(vtBId)
    }

    @Test
    fun approveCandidateAndPinManualLink_hydrateVaultReplayGainToLibraryAndNotifyListener() = runBlocking {
        val (vaultReviewId, _) = vaultRepository.addTrackToVault(
            TrackEntity(
                id = "old_rev",
                sourceId = "src_local",
                sourceType = TrackOrigin.LOCAL,
                streamUri = "content://old/rev.flac",
                title = "Nocturne in E Flat",
                artist = "Chopin",
                album = "Complete Nocturnes",
                durationMs = 260_000L,
                replayGainTrackGainDb = +4.6,
                replayGainTrackPeak = 0.54,
                replayGainSource = ReplayGainSource.PUREBIT_R128_ENGINE.dbValue
            )
        )
        val (vaultPinId, _) = vaultRepository.addTrackToVault(
            TrackEntity(
                id = "old_pin",
                sourceId = "src_local",
                sourceType = TrackOrigin.LOCAL,
                streamUri = "content://old/pin.flac",
                title = "Completely Renamed Bonus",
                artist = "Different Alias",
                album = "Archive Vault",
                durationMs = 190_000L,
                replayGainTrackGainDb = -2.9,
                replayGainTrackPeak = 0.86,
                replayGainSource = ReplayGainSource.PUREBIT_R128_ENGINE.dbValue
            )
        )

        // Create a fuzzy-reviewable candidate (slightly different duration / album) and an unmatchable track for manual pin
        val reviewCandidateLocal = TrackEntity(
            id = "new_rev_candidate",
            sourceId = "src_local",
            sourceType = TrackOrigin.LOCAL,
            streamUri = "content://tree/newphone/nocturne.flac",
            title = "Nocturne in E Flat",
            artist = "Chopin",
            album = "Misc Piano Folder",
            durationMs = 268_000L // >4s diff -> review candidate instead of exact
        )
        val manualTargetLocal = TrackEntity(
            id = "new_pin_target",
            sourceId = "src_local",
            sourceType = TrackOrigin.LOCAL,
            streamUri = "content://tree/newphone/unknown_file.flac",
            title = "Track 09",
            artist = "Unknown",
            album = "Rip",
            durationMs = 190_000L
        )
        repository.upsertTracks(listOf(reviewCandidateLocal, manualTargetLocal))

        val callbacks = Collections.synchronizedList(mutableListOf<String>())
        val engine = VaultReconciliationEngine(
            vaultRepository = vaultRepository,
            libraryRepository = repository,
            onLibraryTracksHydrated = { tracks -> tracks.forEach { callbacks.add(it.track.id) } }
        )

        engine.reconcileAll("initial")
        val revLinkBefore = repository.getVaultLink(vaultReviewId)
        assertEquals(VaultMatchStatus.REVIEW_NEEDED, revLinkBefore?.matchStatus)
        assertNull(repository.getTrackWithDownload("new_rev_candidate")!!.track.replayGainTrackGainDb)

        // Approving review candidate must immediately hydrate Vault R128 ReplayGain into Library
        assertTrue(engine.approveCandidate(vaultReviewId))
        val revAfter = repository.getTrackWithDownload("new_rev_candidate")!!.track
        assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, revAfter.replayGainSourceEnum)
        assertEquals(+4.6, revAfter.replayGainTrackGainDb!!, 0.0001)
        assertTrue(callbacks.contains("new_rev_candidate"))

        // Manual pin must immediately hydrate Vault R128 ReplayGain into Library
        assertTrue(engine.pinManualLink(vaultPinId, "new_pin_target"))
        val pinAfter = repository.getTrackWithDownload("new_pin_target")!!.track
        assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, pinAfter.replayGainSourceEnum)
        assertEquals(-2.9, pinAfter.replayGainTrackGainDb!!, 0.0001)
        assertTrue(callbacks.contains("new_pin_target"))
    }

    @Test
    fun localFolderScannerMerge_preservesR128OverrideEvenWhenFileHasEmbeddedTags_andPreservesVaultHydratedTags() {
        val priorR128 = TrackEntity(
            id = "trk_1",
            sourceId = "src_local",
            sourceType = TrackOrigin.LOCAL,
            streamUri = "content://tree/1.flac",
            title = "Override Test",
            artist = "Artist",
            album = "Album",
            isFavorite = true,
            addedAt = 1_000L,
            replayGainTrackGainDb = -5.5,
            replayGainTrackPeak = 0.89,
            replayGainAlbumGainDb = -6.0,
            replayGainAlbumPeak = 0.95,
            replayGainSource = ReplayGainSource.PUREBIT_R128_ENGINE.dbValue,
            replayGainAnalyzedAt = 77_000L
        )
        val rescannedWithEmbedded = TrackEntity(
            id = "trk_1",
            sourceId = "src_local",
            sourceType = TrackOrigin.LOCAL,
            streamUri = "content://tree/1.flac",
            title = "Override Test",
            artist = "Artist",
            album = "Album",
            replayGainTrackGainDb = -2.1,
            replayGainTrackPeak = 0.99,
            replayGainSource = ReplayGainSource.EMBEDDED_TAG.dbValue
        )

        val mergedOverride = LocalFolderScanner.mergeScannedTrackWithPrior(rescannedWithEmbedded, priorR128)
        assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, mergedOverride.replayGainSourceEnum)
        assertEquals(-5.5, mergedOverride.replayGainTrackGainDb!!, 0.0001)
        assertEquals(-6.0, mergedOverride.replayGainAlbumGainDb!!, 0.0001)
        assertEquals(77_000L, mergedOverride.replayGainAnalyzedAt)
        assertTrue(mergedOverride.isFavorite)
        assertEquals(1_000L, mergedOverride.addedAt)

        // Vault-hydrated server tags on an untagged local copy must survive local rescan
        val priorVaultServer = priorR128.copy(
            replayGainTrackGainDb = -4.0,
            replayGainTrackPeak = 0.85,
            replayGainAlbumGainDb = null,
            replayGainAlbumPeak = null,
            replayGainSource = ReplayGainSource.OPENSUBSONIC_SERVER.dbValue,
            replayGainAnalyzedAt = null
        )
        val rescannedUntagged = rescannedWithEmbedded.copy(
            replayGainTrackGainDb = null,
            replayGainTrackPeak = null,
            replayGainSource = ReplayGainSource.NONE.dbValue
        )
        val mergedVaultServer = LocalFolderScanner.mergeScannedTrackWithPrior(rescannedUntagged, priorVaultServer)
        assertEquals(ReplayGainSource.OPENSUBSONIC_SERVER, mergedVaultServer.replayGainSourceEnum)
        assertEquals(-4.0, mergedVaultServer.replayGainTrackGainDb!!, 0.0001)

        // Non-R128 prior upgrades to real embedded file tags when file later gains embedded tags
        val upgradedToEmbedded = LocalFolderScanner.mergeScannedTrackWithPrior(rescannedWithEmbedded, priorVaultServer)
        assertEquals(ReplayGainSource.EMBEDDED_TAG, upgradedToEmbedded.replayGainSourceEnum)
        assertEquals(-2.1, upgradedToEmbedded.replayGainTrackGainDb!!, 0.0001)
    }
}
