package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.ReplayGainSource
import com.example.audio.r128.EbuR128LoudnessAnalyzer
import com.example.audio.r128.PendingReplayGainAnalysisPrompt
import com.example.audio.r128.R128TrackMeasurement
import com.example.audio.r128.ReplayGainAlbumPassMode
import com.example.audio.r128.ReplayGainAnalysisCoordinator
import com.example.audio.r128.ReplayGainPreFlightInspector
import com.example.audio.r128.ReplayGainPromptController
import com.example.audio.r128.StoredReplayGainSummary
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
import com.example.data.vault.VaultRepository
import com.example.data.vault.VaultResolvedAlbum
import com.example.data.vault.VaultResolvedTrack
import com.example.ui.components.ReplayGainAlbumWarningDialog
import com.example.ui.components.ReplayGainOverwriteWarningDialog
import com.example.ui.theme.PureBitTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import java.util.Collections
import kotlin.math.pow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReplayGainAnalysisPhase3Test {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PureBitDatabase
    private lateinit var prefs: PureBitPreferences
    private lateinit var repository: PureBitRepository
    private lateinit var vaultRepository: VaultRepository
    private lateinit var testScope: CoroutineScope

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, PureBitDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        prefs = PureBitPreferences(context)
        repository = PureBitRepository(db, prefs)
        vaultRepository = VaultRepository(context)
        testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        vaultRepository.getAllVaultTracksOnce().forEach { vaultRepository.removeVaultTrack(it.vaultId) }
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
                id = "src_local",
                type = SourceType.LOCAL_FOLDER,
                name = "Local FLAC",
                rootUri = "content://tree/local"
            )
        )
    }

    @After
    fun tearDown() = runBlocking {
        testScope.cancel()
        vaultRepository.getAllVaultTracksOnce().forEach { vaultRepository.removeVaultTrack(it.vaultId) }
        db.close()
    }

    @Test
    fun missingOnlySkipExisting_analyzesOnlyUntaggedOfflineTracksAndPreservesNeonAndEmbeddedSlots() = runBlocking {
        val f1 = tempFolder.newFile("m1.flac").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val f2 = tempFolder.newFile("m2.flac").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val f3 = tempFolder.newFile("m3.flac").apply { writeBytes(byteArrayOf(7, 8, 9)) }

        val neonTagged = TrackEntity(
            id = "m1",
            sourceId = "src_neon",
            sourceType = TrackOrigin.CLOUD,
            streamUri = "https://neon.example.com/rest/stream?id=m1",
            title = "Neon Tagged",
            artist = "Artist",
            album = "Hybrid Album",
            trackNumber = 1,
            replayGainTrackGainDb = -6.8,
            replayGainTrackPeak = 0.91,
            replayGainAlbumGainDb = -7.0,
            replayGainAlbumPeak = 0.95,
            replayGainSource = ReplayGainSource.OPENSUBSONIC_SERVER.dbValue,
            serverRgTrackGainDb = -6.8,
            serverRgTrackPeak = 0.91,
            serverRgAlbumGainDb = -7.0,
            serverRgAlbumPeak = 0.95,
            forensicsMasteringGrade = "A",
            forensicsLufs = -11.2
        )
        val embeddedTagged = TrackEntity(
            id = "m2",
            sourceId = "src_local",
            sourceType = TrackOrigin.LOCAL,
            streamUri = "content://tree/local/m2",
            title = "Embedded Tagged",
            artist = "Artist",
            album = "Hybrid Album",
            trackNumber = 2,
            replayGainTrackGainDb = -5.2,
            replayGainTrackPeak = 0.87,
            replayGainAlbumGainDb = -5.4,
            replayGainAlbumPeak = 0.89,
            replayGainSource = ReplayGainSource.EMBEDDED_TAG.dbValue,
            embeddedRgTrackGainDb = -5.2,
            embeddedRgTrackPeak = 0.87,
            embeddedRgAlbumGainDb = -5.4,
            embeddedRgAlbumPeak = 0.89
        )
        val missingOffline = TrackEntity(
            id = "m3",
            sourceId = "src_neon",
            sourceType = TrackOrigin.CLOUD,
            streamUri = "https://neon.example.com/rest/stream?id=m3",
            title = "Missing Offline",
            artist = "Artist",
            album = "Hybrid Album",
            trackNumber = 3
        )
        val remoteUncached = TrackEntity(
            id = "m4",
            sourceId = "src_neon",
            sourceType = TrackOrigin.CLOUD,
            streamUri = "https://neon.example.com/rest/stream?id=m4",
            title = "Uncached Remote",
            artist = "Artist",
            album = "Hybrid Album",
            trackNumber = 4
        )
        repository.upsertTracks(listOf(neonTagged, embeddedTagged, missingOffline, remoteUncached))
        db.downloadDao().upsertDownload(DownloadEntity("m1", f1.absolutePath, DownloadStatus.COMPLETED, 3, 3))
        db.downloadDao().upsertDownload(DownloadEntity("m2", f2.absolutePath, DownloadStatus.COMPLETED, 3, 3))
        db.downloadDao().upsertDownload(DownloadEntity("m3", f3.absolutePath, DownloadStatus.COMPLETED, 3, 3))

        val executedIds = Collections.synchronizedList(mutableListOf<String>())
        val coordinator = ReplayGainAnalysisCoordinator(
            context = context,
            repository = repository,
            vaultRepository = vaultRepository,
            scope = testScope,
            trackAnalyzer = { _, item ->
                executedIds.add(item.track.id)
                fakeMeasurement(lufs = -13.0, peak = 0.82, blockCount = 12)
            }
        )

        val outcomeDeferred = CompletableDeferred<String>()
        val collectJob = testScope.launch {
            val outcome = coordinator.completionEvents.first()
            outcomeDeferred.complete("${outcome.analyzedTrackCount}:${outcome.albumGainCommitted}:${outcome.summaryMessage}")
        }

        val albumTracks = repository.getAlbumTracksWithDownloads("Hybrid Album")
        coordinator.analyzeAlbum(
            albumName = "Hybrid Album",
            albumTracks = albumTracks,
            expectedTotalTrackCount = albumTracks.size,
            mode = ReplayGainAlbumPassMode.MISSING_ONLY_SKIP_EXISTING
        ).join()

        val outcomeText = withTimeout(5_000L) { outcomeDeferred.await() }
        collectJob.cancel()

        assertEquals(listOf("m3"), executedIds)
        assertTrue(outcomeText.startsWith("1:false:"))
        assertTrue(outcomeText.contains("2 tagged skipped"))

        val after = repository.getAlbumTracksWithDownloads("Hybrid Album").associateBy { it.track.id }
        val m1After = after.getValue("m1").track
        assertEquals(ReplayGainSource.OPENSUBSONIC_SERVER, m1After.replayGainSourceEnum)
        assertNull(m1After.r128RgTrackGainDb)
        assertEquals(-6.8, m1After.serverRgTrackGainDb!!, 0.001)

        val m2After = after.getValue("m2").track
        assertEquals(ReplayGainSource.EMBEDDED_TAG, m2After.replayGainSourceEnum)
        assertNull(m2After.r128RgTrackGainDb)

        val m3After = after.getValue("m3").track
        assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, m3After.replayGainSourceEnum)
        assertEquals(-5.0, m3After.r128RgTrackGainDb!!, 0.001)
        assertNull(m3After.replayGainAlbumGainDb)
    }

    @Test
    fun missingOnlySkipExisting_onAllTaggedAlbum_skipsDecoderWithoutTouch() = runBlocking {
        val f1 = tempFolder.newFile("all1.flac").apply { writeBytes(byteArrayOf(1)) }
        val tagged = TrackEntity(
            id = "all1",
            sourceId = "src_neon",
            sourceType = TrackOrigin.CLOUD,
            streamUri = "https://neon.example.com/rest/stream?id=all1",
            title = "Already Tagged",
            artist = "Artist",
            album = "Complete Neon",
            serverRgTrackGainDb = -7.1,
            serverRgTrackPeak = 0.90,
            replayGainTrackGainDb = -7.1,
            replayGainTrackPeak = 0.90,
            replayGainSource = ReplayGainSource.OPENSUBSONIC_SERVER.dbValue,
            forensicsLufs = -10.9
        )
        repository.upsertTrack(tagged)
        db.downloadDao().upsertDownload(DownloadEntity("all1", f1.absolutePath, DownloadStatus.COMPLETED, 1, 1))

        var analyzerCalled = false
        val coordinator = ReplayGainAnalysisCoordinator(
            context = context,
            repository = repository,
            vaultRepository = vaultRepository,
            scope = testScope,
            trackAnalyzer = { _, _ ->
                analyzerCalled = true
                fakeMeasurement(-12.0, 0.9, 10)
            }
        )

        val albumTracks = repository.getAlbumTracksWithDownloads("Complete Neon")
        coordinator.analyzeAlbum(
            albumName = "Complete Neon",
            albumTracks = albumTracks,
            mode = ReplayGainAlbumPassMode.MISSING_ONLY_SKIP_EXISTING
        ).join()

        assertFalse(analyzerCalled)
        assertTrue(coordinator.uiState.value.lastSummaryMessage?.contains("already have ReplayGain") == true)
    }

    @Test
    fun vaultMissingOnlySkipExisting_skipsAlreadyTaggedLocalTracksEvenIfVaultUnmirrored() = runBlocking {
        val f1 = tempFolder.newFile("v1.flac").apply { writeBytes(byteArrayOf(1)) }
        val f2 = tempFolder.newFile("v2.flac").apply { writeBytes(byteArrayOf(2)) }
        val vt1Source = TrackEntity(
            id = "v_t1",
            sourceId = "src_neon",
            sourceType = TrackOrigin.CLOUD,
            streamUri = "https://neon.example.com/rest/stream?id=v1",
            title = "Neon Tagged In Library",
            artist = "Artist",
            album = "Vault Hybrid",
            trackNumber = 1,
            serverRgTrackGainDb = -6.0,
            serverRgTrackPeak = 0.88,
            replayGainTrackGainDb = -6.0,
            replayGainTrackPeak = 0.88,
            replayGainSource = ReplayGainSource.OPENSUBSONIC_SERVER.dbValue,
            forensicsLufs = -12.0
        )
        val vt2Source = TrackEntity(
            id = "v_t2",
            sourceId = "src_local",
            sourceType = TrackOrigin.LOCAL,
            streamUri = "content://tree/local/v2",
            title = "Untagged Vault Track",
            artist = "Artist",
            album = "Vault Hybrid",
            trackNumber = 2
        )
        repository.upsertTracks(listOf(vt1Source, vt2Source))
        db.downloadDao().upsertDownload(DownloadEntity("v_t1", f1.absolutePath, DownloadStatus.COMPLETED, 1, 1))
        db.downloadDao().upsertDownload(DownloadEntity("v_t2", f2.absolutePath, DownloadStatus.COMPLETED, 1, 1))

        val (vid1, _) = vaultRepository.addTrackToVault(vt1Source.copy(serverRgTrackGainDb = null, replayGainTrackGainDb = null, replayGainSource = ReplayGainSource.NONE.dbValue))
        val (vid2, _) = vaultRepository.addTrackToVault(vt2Source)
        val vaultMap = vaultRepository.getAllVaultTracksOnce().associateBy { it.vaultId }

        val resolvedAlbum = VaultResolvedAlbum(
            album = "Vault Hybrid",
            artist = "Artist",
            artworkPath = null,
            trackCount = 2,
            playableCount = 2,
            missingCount = 0,
            reviewCount = 0,
            maxBitDepth = 24,
            maxSampleRateHz = 96000,
            isHiRes = true,
            isLossless = true,
            codec = "FLAC",
            tracks = listOf(
                VaultResolvedTrack(
                    vaultTrack = vaultMap.getValue(vid1),
                    link = VaultTrackLinkEntity(vid1, "v_t1", VaultMatchStatus.MATCHED, VaultMatchTier.EXACT, 100),
                    matchedTrack = repository.getTrackWithDownload("v_t1"),
                    candidateTrack = null
                ),
                VaultResolvedTrack(
                    vaultTrack = vaultMap.getValue(vid2),
                    link = VaultTrackLinkEntity(vid2, "v_t2", VaultMatchStatus.MATCHED, VaultMatchTier.EXACT, 100),
                    matchedTrack = repository.getTrackWithDownload("v_t2"),
                    candidateTrack = null
                )
            )
        )

        val analyzedIds = Collections.synchronizedList(mutableListOf<String>())
        val coordinator = ReplayGainAnalysisCoordinator(
            context = context,
            repository = repository,
            vaultRepository = vaultRepository,
            scope = testScope,
            trackAnalyzer = { _, item ->
                analyzedIds.add(item.track.id)
                fakeMeasurement(-14.0, 0.78, 10)
            }
        )

        coordinator.analyzeVaultAlbum(resolvedAlbum, ReplayGainAlbumPassMode.MISSING_ONLY_SKIP_EXISTING).join()

        assertEquals(listOf("v_t2"), analyzedIds)
        val v2Saved = repository.getTrackWithDownload("v_t2")!!.track
        assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, v2Saved.replayGainSourceEnum)
        assertEquals(-4.0, v2Saved.r128RgTrackGainDb!!, 0.001)
    }

    @Test
    fun preFlightInspector_detectsTaggedVsUntaggedAcrossTracksAndAlbums() {
        val untaggedOffline = TrackWithDownload(
            track = TrackEntity("u1", "src_local", TrackOrigin.LOCAL, "content://local/u1", title = "Untagged", artist = "A", album = "Test"),
            download = null
        )
        assertNull(ReplayGainPreFlightInspector.inspectSingleTrackPrompt(untaggedOffline))

        val uncachedCloudWithTag = TrackWithDownload(
            track = TrackEntity(
                id = "c1",
                sourceId = "src_neon",
                sourceType = TrackOrigin.CLOUD,
                streamUri = "https://neon.example.com/stream/c1",
                title = "Uncached",
                artist = "A",
                album = "Test",
                serverRgTrackGainDb = -7.0,
                replayGainTrackGainDb = -7.0,
                replayGainSource = ReplayGainSource.OPENSUBSONIC_SERVER.dbValue,
                forensicsLufs = -11.0
            ),
            download = null
        )
        assertNull(ReplayGainPreFlightInspector.inspectSingleTrackPrompt(uncachedCloudWithTag))

        val cachedNeonAndEmbedded = TrackWithDownload(
            track = TrackEntity(
                id = "n1",
                sourceId = "src_neon",
                sourceType = TrackOrigin.CLOUD,
                streamUri = "https://neon.example.com/stream/n1",
                title = "Downloaded Neon",
                artist = "A",
                album = "Test",
                embeddedRgTrackGainDb = -6.0,
                serverRgTrackGainDb = -6.5,
                forensicsLufs = -11.5
            ),
            download = DownloadEntity("n1", "/tmp/n1.flac", DownloadStatus.COMPLETED, 10, 10)
        )
        val prompt = ReplayGainPreFlightInspector.inspectSingleTrackPrompt(cachedNeonAndEmbedded)
        assertNotNull(prompt)
        assertTrue(prompt!!.hasEmbedded)
        assertTrue(prompt.hasNeonArchive)
        assertEquals(2, prompt.existingProfiles.size)

        val untaggedAlbumPrompt = ReplayGainPreFlightInspector.inspectAlbumPrompt(
            albumName = "Untagged Album",
            albumTracks = listOf(untaggedOffline),
            requestedMode = ReplayGainAlbumPassMode.MISSING_FIRST_PRIORITIZED
        )
        assertNull(untaggedAlbumPrompt)

        val partialPrompt = ReplayGainPreFlightInspector.inspectAlbumPrompt(
            albumName = "Partial Album",
            albumTracks = listOf(cachedNeonAndEmbedded, untaggedOffline, uncachedCloudWithTag),
            requestedMode = ReplayGainAlbumPassMode.MISSING_FIRST_PRIORITIZED
        )
        assertNotNull(partialPrompt)
        assertEquals(2, partialPrompt!!.offlineTrackCount)
        assertEquals(1, partialPrompt.taggedOfflineCount)
        assertEquals(1, partialPrompt.missingOfflineCount)
        assertEquals(1, partialPrompt.neonServerTaggedCount)
        assertEquals(1, partialPrompt.embeddedTaggedCount)
        assertTrue(partialPrompt.hasBothMissingAndTagged)
        assertFalse(partialPrompt.isAllOfflineTagged)
    }

    @Test
    fun promptController_skipsPromptWhenUntagged_andEnforcesWarningBeforeRunningOnTaggedTracksAndAlbums() = runBlocking {
        val fTagged = tempFolder.newFile("pc_tagged.flac").apply { writeBytes(byteArrayOf(1)) }
        val fMissing = tempFolder.newFile("pc_missing.flac").apply { writeBytes(byteArrayOf(2)) }

        val taggedNeonTrack = TrackEntity(
            id = "pc_neon",
            sourceId = "src_neon",
            sourceType = TrackOrigin.CLOUD,
            streamUri = "https://neon.example.com/stream/pc_neon",
            title = "Midnight City",
            artist = "M83",
            album = "Hurry Up",
            trackNumber = 1,
            serverRgTrackGainDb = -7.4,
            serverRgTrackPeak = 0.92,
            replayGainTrackGainDb = -7.4,
            replayGainTrackPeak = 0.92,
            replayGainSource = ReplayGainSource.OPENSUBSONIC_SERVER.dbValue,
            forensicsLufs = -10.6
        )
        val untaggedLocalTrack = TrackEntity(
            id = "pc_missing",
            sourceId = "src_local",
            sourceType = TrackOrigin.LOCAL,
            streamUri = "content://local/pc_missing",
            title = "Intro",
            artist = "M83",
            album = "Hurry Up",
            trackNumber = 2
        )
        val untaggedFresh = TrackEntity(
            id = "pc_fresh",
            sourceId = "src_local",
            sourceType = TrackOrigin.LOCAL,
            streamUri = "content://local/pc_fresh",
            title = "Fresh Track",
            artist = "M83",
            album = "Solo",
            trackNumber = 1
        )
        repository.upsertTracks(listOf(taggedNeonTrack, untaggedLocalTrack, untaggedFresh))
        db.downloadDao().upsertDownload(DownloadEntity("pc_neon", fTagged.absolutePath, DownloadStatus.COMPLETED, 1, 1))
        db.downloadDao().upsertDownload(DownloadEntity("pc_missing", fMissing.absolutePath, DownloadStatus.COMPLETED, 1, 1))

        val executedIds = Collections.synchronizedList(mutableListOf<String>())
        val coordinator = ReplayGainAnalysisCoordinator(
            context = context,
            repository = repository,
            vaultRepository = vaultRepository,
            scope = testScope,
            trackAnalyzer = { _, item ->
                executedIds.add(item.track.id)
                fakeMeasurement(lufs = -13.0, peak = 0.84, blockCount = 12)
            }
        )
        val controller = ReplayGainPromptController(
            coordinator = coordinator,
            scope = testScope,
            loadAlbumTracks = { albumName -> repository.getAlbumTracksWithDownloads(albumName) }
        )

        // 1. Untagged local track skips dialog and executes immediately
        controller.requestTrackAnalysis(repository.getTrackWithDownload("pc_fresh")!!)?.join()
        assertNull(controller.pendingPrompt.value)
        assertEquals(listOf("pc_fresh"), executedIds)

        // 2. Neon-tagged offline track prompts instead of executing; dismiss cancels without running
        executedIds.clear()
        val taggedItem = repository.getTrackWithDownload("pc_neon")!!
        controller.requestTrackAnalysis(taggedItem)
        val singlePrompt = controller.pendingPrompt.value as? PendingReplayGainAnalysisPrompt.SingleTrack
        assertNotNull(singlePrompt)
        assertTrue(singlePrompt!!.hasNeonArchive)
        assertTrue(executedIds.isEmpty())

        controller.dismiss()
        assertNull(controller.pendingPrompt.value)
        assertTrue(executedIds.isEmpty())

        // 3. Re-request and confirm single track -> analyzes and saves r128_rg_* while preserving server_rg_*
        controller.requestTrackAnalysis(taggedItem)
        controller.confirmSingleTrack()?.join()
        assertNull(controller.pendingPrompt.value)
        assertEquals(listOf("pc_neon"), executedIds)
        val afterSingle = repository.getTrackWithDownload("pc_neon")!!.track
        assertEquals(-7.4, afterSingle.serverRgTrackGainDb!!, 0.001)
        assertEquals(-5.0, afterSingle.r128RgTrackGainDb!!, 0.001)

        // 4. Partial album -> prompts, then confirmMissingOnlyAlbum runs ONLY pc_missing
        executedIds.clear()
        val albumTracks = repository.getAlbumTracksWithDownloads("Hurry Up")
        controller.requestAlbumAnalysis(
            albumName = "Hurry Up",
            albumTracks = albumTracks,
            mode = ReplayGainAlbumPassMode.MISSING_FIRST_PRIORITIZED
        )
        val albumPrompt = controller.pendingPrompt.value as? PendingReplayGainAnalysisPrompt.Album
        assertNotNull(albumPrompt)
        assertEquals(1, albumPrompt!!.taggedOfflineCount)
        assertEquals(1, albumPrompt.missingOfflineCount)

        controller.confirmMissingOnlyAlbum()?.join()
        assertEquals(listOf("pc_missing"), executedIds)
        assertNull(controller.pendingPrompt.value)

        // 5. Full album confirmation runs BOTH tracks in FULL_ALBUM_RECALCULATE mode
        executedIds.clear()
        val updatedAlbumTracks = repository.getAlbumTracksWithDownloads("Hurry Up")
        controller.requestAlbumAnalysis(
            albumName = "Hurry Up",
            albumTracks = updatedAlbumTracks,
            mode = ReplayGainAlbumPassMode.MISSING_FIRST_PRIORITIZED
        )
        assertNotNull(controller.pendingPrompt.value)
        controller.confirmFullAlbum()?.join()
        assertEquals(2, executedIds.size)
        assertTrue(executedIds.containsAll(listOf("pc_neon", "pc_missing")))
    }

    @Test
    fun overwriteWarningDialog_rendersNeonSummaryAndInvokesConfirmOrCancel() {
        var confirmCalls = 0
        var dismissCalls = 0
        val prompt = PendingReplayGainAnalysisPrompt.SingleTrack(
            target = TrackWithDownload(
                track = TrackEntity(
                    id = "dlg_t1",
                    sourceId = "src_neon",
                    sourceType = TrackOrigin.CLOUD,
                    streamUri = "https://neon.example.com/stream/1",
                    title = "Weird Fishes / Arpeggi",
                    artist = "Radiohead",
                    album = "In Rainbows",
                    forensicsLufs = -10.6
                ),
                download = DownloadEntity("dlg_t1", "/tmp/dlg_t1.flac", DownloadStatus.COMPLETED, 10, 10)
            ),
            existingProfiles = listOf(
                StoredReplayGainSummary(
                    source = ReplayGainSource.OPENSUBSONIC_SERVER,
                    isNeonArchive = true,
                    trackGainDb = -7.4,
                    albumGainDb = -8.1
                )
            )
        )

        composeTestRule.setContent {
            PureBitTheme {
                ReplayGainOverwriteWarningDialog(
                    prompt = prompt,
                    onConfirmAnalyzeAnyway = { confirmCalls++ },
                    onDismiss = { dismissCalls++ }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("rg_overwrite_warning_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithText("Neon Archive (+ Forensics)").assertIsDisplayed()
        composeTestRule.onNodeWithText("Track -7.4 dB · Album -8.1 dB").assertIsDisplayed()

        composeTestRule.onNodeWithTag("rg_overwrite_confirm_btn").performClick()
        composeTestRule.onNodeWithTag("rg_overwrite_cancel_btn").performClick()
        assertEquals(1, confirmCalls)
        assertEquals(1, dismissCalls)
    }

    @Test
    fun albumWarningDialog_rendersPartialThreeActionsAndAllTaggedTwoActions() {
        var missingOnlyCalls = 0
        var fullAlbumCalls = 0
        var dismissCalls = 0

        val partialPrompt = PendingReplayGainAnalysisPrompt.Album(
            albumName = "Random Access Memories",
            albumTracks = emptyList(),
            requestedMode = ReplayGainAlbumPassMode.MISSING_FIRST_PRIORITIZED,
            totalTrackCount = 13,
            offlineTrackCount = 12,
            taggedOfflineCount = 10,
            missingOfflineCount = 2,
            neonServerTaggedCount = 8,
            embeddedTaggedCount = 2,
            r128TaggedCount = 0
        )

        composeTestRule.setContent {
            PureBitTheme {
                ReplayGainAlbumWarningDialog(
                    prompt = partialPrompt,
                    onAnalyzeMissingOnly = { missingOnlyCalls++ },
                    onAnalyzeFullAlbum = { fullAlbumCalls++ },
                    onDismiss = { dismissCalls++ }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("rg_album_warning_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithText("10 of 12 offline tracks already have ReplayGain · 2 missing").assertIsDisplayed()
        composeTestRule.onNodeWithTag("rg_album_missing_only_btn").performClick()
        composeTestRule.onNodeWithTag("rg_album_full_recalc_btn").performClick()
        composeTestRule.onNodeWithTag("rg_album_cancel_btn").performClick()
        assertEquals(1, missingOnlyCalls)
        assertEquals(1, fullAlbumCalls)
        assertEquals(1, dismissCalls)
    }

    @Test
    fun albumWarningDialog_whenAllTagged_hidesMissingOnlyButtonAndShowsReanalyze() {
        var fullCalls = 0
        val allTaggedPrompt = PendingReplayGainAnalysisPrompt.Album(
            albumName = "Kid A",
            albumTracks = emptyList(),
            requestedMode = ReplayGainAlbumPassMode.MISSING_FIRST_PRIORITIZED,
            totalTrackCount = 10,
            offlineTrackCount = 10,
            taggedOfflineCount = 10,
            missingOfflineCount = 0,
            neonServerTaggedCount = 10,
            embeddedTaggedCount = 0,
            r128TaggedCount = 0
        )

        composeTestRule.setContent {
            PureBitTheme {
                ReplayGainAlbumWarningDialog(
                    prompt = allTaggedPrompt,
                    onAnalyzeMissingOnly = {},
                    onAnalyzeFullAlbum = { fullCalls++ },
                    onDismiss = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("rg_album_missing_only_btn").assertDoesNotExist()
        composeTestRule.onNodeWithText("Re-analyze Full Album (10)").assertIsDisplayed()
        composeTestRule.onNodeWithTag("rg_album_full_recalc_btn").performClick()
        assertEquals(1, fullCalls)
    }

    private fun fakeMeasurement(
        lufs: Double,
        peak: Double,
        blockCount: Int
    ): R128TrackMeasurement {
        val power = 10.0.pow((lufs - (-0.691)) / 10.0)
        return R128TrackMeasurement(
            integratedLufs = lufs,
            trackGainDb = EbuR128LoudnessAnalyzer.REPLAYGAIN_REFERENCE_LUFS - lufs,
            trackPeak = peak,
            sampleRateHz = 44_100,
            channels = 2,
            totalFrames = blockCount * 4_410L,
            gatingBlockPowers = DoubleArray(blockCount) { power }
        )
    }
}
