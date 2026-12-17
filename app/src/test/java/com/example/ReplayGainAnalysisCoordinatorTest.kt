package com.example

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.ReplayGainSource
import com.example.audio.r128.EbuR128LoudnessAnalyzer
import com.example.audio.r128.R128TrackMeasurement
import com.example.audio.r128.ReplayGainAlbumPassMode
import com.example.audio.r128.ReplayGainAnalysisCoordinator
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
import kotlinx.coroutines.CancellationException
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
import java.io.ByteArrayOutputStream
import java.util.Collections
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReplayGainAnalysisCoordinatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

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

        vaultRepository.getAllVaultTracksOnce().forEach { vt ->
            vaultRepository.removeVaultTrack(vt.vaultId)
        }
        repository.upsertSource(
            MediaSourceEntity(
                id = "src_local",
                type = SourceType.LOCAL_FOLDER,
                name = "Local FLAC",
                rootUri = "content://tree/local"
            )
        )
        repository.upsertSource(
            MediaSourceEntity(
                id = "src_cloud",
                type = SourceType.OPENSUBSONIC,
                name = "Neon Archive",
                rootUri = "https://neon.example.com"
            )
        )
    }

    @After
    fun tearDown() = runBlocking {
        testScope.cancel()
        vaultRepository.getAllVaultTracksOnce().forEach { vt ->
            vaultRepository.removeVaultTrack(vt.vaultId)
        }
        db.close()
    }

    @Test
    fun missingFirstOrdering_andCompleteAlbumGate_commitsPooledAlbumGainMirrorsVaultAndHotReloads() = runBlocking {
        val t1 = TrackEntity(
            id = "t1",
            sourceId = "src_local",
            sourceType = TrackOrigin.LOCAL,
            streamUri = "content://tree/local/1",
            title = "Track One (Tagged)",
            artist = "Artist",
            album = "Complete Album",
            trackNumber = 1,
            replayGainTrackGainDb = -3.0,
            replayGainTrackPeak = 0.85,
            replayGainAlbumGainDb = -3.2,
            replayGainAlbumPeak = 0.85,
            replayGainSource = ReplayGainSource.EMBEDDED_TAG.dbValue
        )
        val t2 = TrackEntity(
            id = "t2",
            sourceId = "src_local",
            sourceType = TrackOrigin.LOCAL,
            streamUri = "content://tree/local/2",
            title = "Track Two (Missing)",
            artist = "Artist",
            album = "Complete Album",
            trackNumber = 2
        )
        val t3 = TrackEntity(
            id = "t3",
            sourceId = "src_local",
            sourceType = TrackOrigin.LOCAL,
            streamUri = "content://tree/local/3",
            title = "Track Three (Missing Uncurated)",
            artist = "Artist",
            album = "Complete Album",
            trackNumber = 3
        )
        repository.upsertTracks(listOf(t1, t2, t3))

        // Curate ONLY Track 1 and Track 2 into My Vault
        val (vault1Id, _) = vaultRepository.addTrackToVault(t1)
        val (vault2Id, _) = vaultRepository.addTrackToVault(t2)
        db.vaultLinkDao().upsertLinks(
            listOf(
                VaultTrackLinkEntity(vaultTrackId = vault1Id, localTrackId = "t1", matchStatus = VaultMatchStatus.MATCHED, matchTier = VaultMatchTier.EXACT, confidence = 100),
                VaultTrackLinkEntity(vaultTrackId = vault2Id, localTrackId = "t2", matchStatus = VaultMatchStatus.MATCHED, matchTier = VaultMatchTier.EXACT, confidence = 100)
            )
        )

        val meas1 = fakeMeasurement(lufs = -10.0, peak = 0.96, blockCount = 40) // long loud track (-8.0 dB)
        val meas2 = fakeMeasurement(lufs = -28.0, peak = 0.25, blockCount = 8)  // short quiet interlude (+10.0 dB)
        val meas3 = fakeMeasurement(lufs = -11.0, peak = 0.88, blockCount = 30) // (-7.0 dB)
        val expectedAlbum = EbuR128LoudnessAnalyzer.computeAlbumGain(listOf(meas2, meas3, meas1))!!

        val executionOrder = Collections.synchronizedList(mutableListOf<String>())
        val hotReloadSnapshots = Collections.synchronizedList(mutableListOf<TrackWithDownload>())

        val coordinator = ReplayGainAnalysisCoordinator(
            context = context,
            repository = repository,
            vaultRepository = vaultRepository,
            scope = testScope,
            onTracksUpdated = { updated -> hotReloadSnapshots.addAll(updated) },
            trackAnalyzer = { _, item ->
                executionOrder.add(item.track.id)
                when (item.track.id) {
                    "t1" -> meas1
                    "t2" -> meas2
                    "t3" -> meas3
                    else -> null
                }
            }
        )

        val items = repository.getAlbumTracksWithDownloads("Complete Album")
        val job = coordinator.analyzeAlbum(
            albumName = "Complete Album",
            albumTracks = items,
            expectedTotalTrackCount = items.size,
            mode = ReplayGainAlbumPassMode.MISSING_FIRST_PRIORITIZED
        )
        job.join()

        // Priority: untagged t2 & t3 MUST run before already-tagged t1
        assertEquals(listOf("t2", "t3", "t1"), executionOrder)

        // All 3 Library rows commit with pooled Album Gain & PUREBIT_R128_ENGINE provenance
        val savedTracks = repository.getAlbumTracksWithDownloads("Complete Album").associateBy { it.track.id }
        assertEquals(3, savedTracks.size)
        listOf("t1", "t2", "t3").forEach { id ->
            val track = savedTracks.getValue(id).track
            assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, track.replayGainSourceEnum)
            assertNotNull(track.replayGainAnalyzedAt)
            assertEquals(expectedAlbum.albumGainDb, track.replayGainAlbumGainDb!!, 0.001)
            assertEquals(0.96, track.replayGainAlbumPeak!!, 0.0001)
        }
        assertEquals(-8.0, savedTracks.getValue("t1").track.replayGainTrackGainDb!!, 0.001)
        assertEquals(10.0, savedTracks.getValue("t2").track.replayGainTrackGainDb!!, 0.001)
        assertEquals(-7.0, savedTracks.getValue("t3").track.replayGainTrackGainDb!!, 0.001)

        // Only curated Vault rows (t1 & t2) were updated cleanly in purebit_vault.db; t3 was not added
        val vaultTracks = vaultRepository.getAllVaultTracksOnce().associateBy { it.vaultId }
        assertEquals(2, vaultTracks.size)
        val vt1 = vaultTracks.getValue(vault1Id)
        val vt2 = vaultTracks.getValue(vault2Id)
        assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, vt1.replayGainSourceEnum)
        assertEquals(expectedAlbum.albumGainDb, vt1.replayGainAlbumGainDb!!, 0.001)
        assertEquals(-8.0, vt1.replayGainTrackGainDb!!, 0.001)
        assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, vt2.replayGainSourceEnum)
        assertEquals(expectedAlbum.albumGainDb, vt2.replayGainAlbumGainDb!!, 0.001)
        assertEquals(10.0, vt2.replayGainTrackGainDb!!, 0.001)

        // Live playback hot-reload received all 3 updated album tracks
        assertTrue(hotReloadSnapshots.any { it.track.id == "t1" && it.track.replayGainAlbumGainDb != null })
        assertFalse(coordinator.uiState.value.isRunning)
    }

    @Test
    fun partialAlbumDownload_enforcesAlbumCompletenessGateAndAnalyzesOnlyMissingOfflineTracks() = runBlocking {
        val offline1 = tempFolder.newFile("p1.flac").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val offline2 = tempFolder.newFile("p2.flac").apply { writeBytes(byteArrayOf(4, 5, 6)) }

        val p1 = TrackEntity(
            id = "p1",
            sourceId = "src_cloud",
            sourceType = TrackOrigin.CLOUD,
            streamUri = "https://neon.example.com/stream/1",
            title = "Cloud Tagged Offline",
            artist = "Artist",
            album = "Partial Album",
            trackNumber = 1,
            replayGainTrackGainDb = -4.2,
            replayGainTrackPeak = 0.91,
            replayGainAlbumGainDb = -4.5,
            replayGainAlbumPeak = 0.95,
            replayGainSource = ReplayGainSource.OPENSUBSONIC_SERVER.dbValue
        )
        val p2 = TrackEntity(
            id = "p2",
            sourceId = "src_cloud",
            sourceType = TrackOrigin.CLOUD,
            streamUri = "https://neon.example.com/stream/2",
            title = "Cloud Untagged Offline",
            artist = "Artist",
            album = "Partial Album",
            trackNumber = 2
        )
        val p3 = TrackEntity(
            id = "p3",
            sourceId = "src_cloud",
            sourceType = TrackOrigin.CLOUD,
            streamUri = "https://neon.example.com/stream/3",
            title = "Cloud Remote Stream Only",
            artist = "Artist",
            album = "Partial Album",
            trackNumber = 3
        )
        repository.upsertTracks(listOf(p1, p2, p3))
        db.downloadDao().upsertDownload(
            DownloadEntity("p1", offline1.absolutePath, DownloadStatus.COMPLETED, 3, 3)
        )
        db.downloadDao().upsertDownload(
            DownloadEntity("p2", offline2.absolutePath, DownloadStatus.COMPLETED, 3, 3)
        )

        val executionOrder = Collections.synchronizedList(mutableListOf<String>())
        val coordinator = ReplayGainAnalysisCoordinator(
            context = context,
            repository = repository,
            vaultRepository = vaultRepository,
            scope = testScope,
            trackAnalyzer = { _, item ->
                executionOrder.add(item.track.id)
                fakeMeasurement(lufs = -14.0, peak = 0.80, blockCount = 15)
            }
        )

        val albumItems = repository.getAlbumTracksWithDownloads("Partial Album")
        val outcomeDeferred = CompletableDeferred<String>()
        val collectJob = testScope.launch {
            val outcome = coordinator.completionEvents.first()
            outcomeDeferred.complete("${outcome.analyzedTrackCount}:${outcome.albumGainCommitted}:${outcome.skippedUncachedCount}")
        }

        coordinator.analyzeAlbum(
            albumName = "Partial Album",
            albumTracks = albumItems,
            expectedTotalTrackCount = albumItems.size,
            mode = ReplayGainAlbumPassMode.MISSING_FIRST_PRIORITIZED
        ).join()

        val outcomeSummary = withTimeout(5_000L) { outcomeDeferred.await() }
        collectJob.cancel()

        // Missing-first on partial album analyzed ONLY p2 (preserving p1's Server tag and skipping remote p3)
        assertEquals(listOf("p2"), executionOrder)
        assertEquals("1:false:1", outcomeSummary)

        val after = repository.getAlbumTracksWithDownloads("Partial Album").associateBy { it.track.id }
        val p1After = after.getValue("p1").track
        assertEquals(ReplayGainSource.OPENSUBSONIC_SERVER, p1After.replayGainSourceEnum)
        assertEquals(-4.5, p1After.replayGainAlbumGainDb!!, 0.001)

        val p2After = after.getValue("p2").track
        assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, p2After.replayGainSourceEnum)
        assertEquals(-4.0, p2After.replayGainTrackGainDb!!, 0.001)
        assertNull("Album Gain must stay null on partial albums", p2After.replayGainAlbumGainDb)
        assertNull("Album Peak must stay null on partial albums", p2After.replayGainAlbumPeak)

        val p3After = after.getValue("p3").track
        assertEquals(ReplayGainSource.NONE, p3After.replayGainSourceEnum)
        assertNull(p3After.replayGainTrackGainDb)
    }

    @Test
    fun realWavSingleTrackEndToEnd_decodesMeasuresPersistsMirrorsAndHotReloads() = runBlocking {
        // -12.0 LUFS 997 Hz stereo tone -> +(-6.0 dB) ReplayGain target
        val wavFile = tempFolder.newFile("real_sine_12lufs.wav").apply {
            writeBytes(
                buildWaveBytes(
                    sampleRateHz = 44_100,
                    channels = 2,
                    bitsPerSample = 16,
                    freqHz = 997.0,
                    amplitude = 10.0.pow(-12.0 / 20.0),
                    durationSec = 1.5
                )
            )
        }
        val localTrack = TrackEntity(
            id = "wav_real_1",
            sourceId = "src_local",
            sourceType = TrackOrigin.LOCAL,
            streamUri = Uri.fromFile(wavFile).toString(),
            title = "Real Reference Tone",
            artist = "Test Labs",
            album = "Calibration"
        )
        repository.upsertTrack(localTrack)
        val (vaultId, _) = vaultRepository.addTrackToVault(localTrack)
        db.vaultLinkDao().upsertLink(
            VaultTrackLinkEntity(
                vaultTrackId = vaultId,
                localTrackId = "wav_real_1",
                matchStatus = VaultMatchStatus.MATCHED,
                matchTier = VaultMatchTier.EXACT,
                confidence = 100
            )
        )

        val hotReloaded = Collections.synchronizedList(mutableListOf<TrackWithDownload>())
        // Default analyzer -> real OfflineAudioPcmDecoder -> real EbuR128LoudnessAnalyzer
        val coordinator = ReplayGainAnalysisCoordinator(
            context = context,
            repository = repository,
            vaultRepository = vaultRepository,
            scope = testScope,
            onTracksUpdated = { hotReloaded.addAll(it) }
        )

        val item = repository.getTrackWithDownload("wav_real_1")!!
        coordinator.analyzeSingleTrack(item).join()

        val savedLib = repository.getTrackWithDownload("wav_real_1")!!.track
        assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, savedLib.replayGainSourceEnum)
        assertEquals(-6.0, savedLib.replayGainTrackGainDb!!, 0.1)
        assertNotNull(savedLib.replayGainAnalyzedAt)

        val savedVault = vaultRepository.getAllVaultTracksOnce().first { it.vaultId == vaultId }
        assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, savedVault.replayGainSourceEnum)
        assertEquals(-6.0, savedVault.replayGainTrackGainDb!!, 0.1)

        assertEquals(1, hotReloaded.size)
        assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, hotReloaded.first().track.replayGainSourceEnum)
    }

    @Test
    fun uncachedCloudAndUnmatchedVaultTrack_areSafelyRejectedWithoutDbWrites() = runBlocking {
        val cloudOnly = TrackEntity(
            id = "cloud_uncached",
            sourceId = "src_cloud",
            sourceType = TrackOrigin.CLOUD,
            streamUri = "https://neon.example.com/rest/stream?id=999",
            title = "Uncached Stream",
            artist = "Artist",
            album = "Cloud Album"
        )
        repository.upsertTrack(cloudOnly)
        val (vaultId, _) = vaultRepository.addTrackToVault(cloudOnly)
        val vaultTrack = vaultRepository.getAllVaultTracksOnce().first { it.vaultId == vaultId }

        var analyzerInvoked = false
        val coordinator = ReplayGainAnalysisCoordinator(
            context = context,
            repository = repository,
            vaultRepository = vaultRepository,
            scope = testScope,
            trackAnalyzer = { _, _ ->
                analyzerInvoked = true
                fakeMeasurement(-14.0, 0.8, 10)
            }
        )

        coordinator.analyzeSingleTrack(TrackWithDownload(cloudOnly, null)).join()
        assertFalse(analyzerInvoked)
        assertEquals(ReplayGainSource.NONE, repository.getTrackWithDownload("cloud_uncached")!!.track.replayGainSourceEnum)
        assertEquals(1, coordinator.uiState.value.skippedUncachedCount)

        coordinator.analyzeVaultTrack(
            VaultResolvedTrack(vaultTrack = vaultTrack, link = null, matchedTrack = null, candidateTrack = null)
        ).join()
        assertFalse(analyzerInvoked)
        assertFalse(coordinator.uiState.value.isRunning)
    }

    @Test
    fun cancellationMidAlbum_preservesAlreadyCompletedTracksAndBlocksPartialAlbumGain() = runBlocking {
        val a1 = TrackEntity("a1", "src_local", TrackOrigin.LOCAL, "content://tree/a1", title = "A1", artist = "X", album = "CancelAlbum", trackNumber = 1)
        val a2 = TrackEntity("a2", "src_local", TrackOrigin.LOCAL, "content://tree/a2", title = "A2", artist = "X", album = "CancelAlbum", trackNumber = 2)
        val a3 = TrackEntity("a3", "src_local", TrackOrigin.LOCAL, "content://tree/a3", title = "A3", artist = "X", album = "CancelAlbum", trackNumber = 3)
        repository.upsertTracks(listOf(a1, a2, a3))

        val startedTrack2 = CompletableDeferred<Unit>()
        val releaseTrack2 = CompletableDeferred<Unit>()

        val coordinator = ReplayGainAnalysisCoordinator(
            context = context,
            repository = repository,
            vaultRepository = vaultRepository,
            scope = testScope,
            trackAnalyzer = { _, item ->
                when (item.track.id) {
                    "a1" -> fakeMeasurement(lufs = -12.0, peak = 0.90, blockCount = 12)
                    "a2" -> {
                        startedTrack2.complete(Unit)
                        releaseTrack2.await()
                        fakeMeasurement(lufs = -14.0, peak = 0.80, blockCount = 12)
                    }
                    else -> fakeMeasurement(lufs = -15.0, peak = 0.70, blockCount = 12)
                }
            }
        )

        val job = coordinator.analyzeAlbum(
            albumName = "CancelAlbum",
            albumTracks = repository.getAlbumTracksWithDownloads("CancelAlbum")
        )
        withTimeout(5_000L) { startedTrack2.await() }
        coordinator.cancel()
        job.join()

        assertFalse(coordinator.uiState.value.isRunning)
        val a1Saved = repository.getTrackWithDownload("a1")!!.track
        val a2Saved = repository.getTrackWithDownload("a2")!!.track
        assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, a1Saved.replayGainSourceEnum)
        assertEquals(-6.0, a1Saved.replayGainTrackGainDb!!, 0.01)
        assertNull("Album Gain must never be written if album run was cancelled", a1Saved.replayGainAlbumGainDb)
        assertEquals(ReplayGainSource.NONE, a2Saved.replayGainSourceEnum)
    }

    @Test
    fun analyzeVaultAlbum_prioritizesVaultMissingTracksAndMirrorsFullAlbumGain() = runBlocking {
        val v1 = TrackEntity("v1", "src_local", TrackOrigin.LOCAL, "content://tree/v1", title = "V1 Tagged", artist = "VA", album = "Vault Album", trackNumber = 1, replayGainTrackGainDb = -2.0, replayGainSource = ReplayGainSource.EMBEDDED_TAG.dbValue)
        val v2 = TrackEntity("v2", "src_local", TrackOrigin.LOCAL, "content://tree/v2", title = "V2 Missing", artist = "VA", album = "Vault Album", trackNumber = 2)
        repository.upsertTracks(listOf(v1, v2))
        val (id1, _) = vaultRepository.addTrackToVault(v1)
        val (id2, _) = vaultRepository.addTrackToVault(v2)
        val vaultMap = vaultRepository.getAllVaultTracksOnce().associateBy { it.vaultId }

        val resolved = VaultResolvedAlbum(
            album = "Vault Album",
            artist = "VA",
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
                    vaultTrack = vaultMap.getValue(id1),
                    link = VaultTrackLinkEntity(id1, "v1", VaultMatchStatus.MATCHED, VaultMatchTier.EXACT, 100),
                    matchedTrack = TrackWithDownload(v1, null),
                    candidateTrack = null
                ),
                VaultResolvedTrack(
                    vaultTrack = vaultMap.getValue(id2),
                    link = VaultTrackLinkEntity(id2, "v2", VaultMatchStatus.MATCHED, VaultMatchTier.EXACT, 100),
                    matchedTrack = TrackWithDownload(v2, null),
                    candidateTrack = null
                )
            )
        )

        val order = Collections.synchronizedList(mutableListOf<String>())
        val coordinator = ReplayGainAnalysisCoordinator(
            context = context,
            repository = repository,
            vaultRepository = vaultRepository,
            scope = testScope,
            trackAnalyzer = { _, item ->
                order.add(item.track.id)
                if (item.track.id == "v1") fakeMeasurement(-12.0, 0.9, 20) else fakeMeasurement(-16.0, 0.7, 20)
            }
        )

        coordinator.analyzeVaultAlbum(resolved).join()

        assertEquals(listOf("v2", "v1"), order)
        val vaultAfter = vaultRepository.getAllVaultTracksOnce().associateBy { it.vaultId }
        assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, vaultAfter.getValue(id1).replayGainSourceEnum)
        assertEquals(ReplayGainSource.PUREBIT_R128_ENGINE, vaultAfter.getValue(id2).replayGainSourceEnum)
        assertNotNull(vaultAfter.getValue(id1).replayGainAlbumGainDb)
        assertEquals(vaultAfter.getValue(id1).replayGainAlbumGainDb, vaultAfter.getValue(id2).replayGainAlbumGainDb)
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

    private fun buildWaveBytes(
        sampleRateHz: Int,
        channels: Int,
        bitsPerSample: Int,
        freqHz: Double,
        amplitude: Double,
        durationSec: Double
    ): ByteArray {
        val frames = (sampleRateHz * durationSec).toInt()
        val bytesPerSample = bitsPerSample / 8
        val dataSize = frames * channels * bytesPerSample
        val out = ByteArrayOutputStream(44 + dataSize)

        fun writeLeInt(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }

        fun writeLeShort(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }

        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        writeLeInt(36 + dataSize)
        out.write("WAVE".toByteArray(Charsets.US_ASCII))
        out.write("fmt ".toByteArray(Charsets.US_ASCII))
        writeLeInt(16)
        writeLeShort(1)
        writeLeShort(channels)
        writeLeInt(sampleRateHz)
        writeLeInt(sampleRateHz * channels * bytesPerSample)
        writeLeShort(channels * bytesPerSample)
        writeLeShort(bitsPerSample)
        out.write("data".toByteArray(Charsets.US_ASCII))
        writeLeInt(dataSize)
        for (i in 0 until frames) {
            val s = amplitude * sin(2.0 * PI * freqHz * i / sampleRateHz)
            for (ch in 0 until channels) {
                writeLeShort((s * 32767.0).roundToInt().coerceIn(-32768, 32767))
            }
        }
        return out.toByteArray()
    }
}
