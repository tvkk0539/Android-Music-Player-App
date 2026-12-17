package com.example.audio.r128

import android.content.Context
import com.example.audio.ReplayGainResolver
import com.example.audio.ReplayGainSource
import com.example.data.local.TrackWithDownload
import com.example.data.repo.PureBitRepository
import com.example.data.vault.VaultRepository
import com.example.data.vault.VaultResolvedAlbum
import com.example.data.vault.VaultResolvedTrack
import com.example.diagnostics.CrashReportManager
import com.example.source.ExternalAudioResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext

typealias OfflineTrackAnalyzer = suspend (targetUri: String, item: TrackWithDownload) -> R128TrackMeasurement?

enum class ReplayGainAlbumPassMode {
    MISSING_FIRST_PRIORITIZED,
    MISSING_ONLY_SKIP_EXISTING,
    FULL_ALBUM_RECALCULATE
}

data class ReplayGainAnalysisUiState(
    val isRunning: Boolean = false,
    val scopeLabel: String = "",
    val currentTrackTitle: String = "",
    val completedCount: Int = 0,
    val totalCount: Int = 0,
    val failedCount: Int = 0,
    val skippedUncachedCount: Int = 0,
    val isAlbumScope: Boolean = false,
    val albumCompletenessSatisfied: Boolean = true,
    val mirroredVaultCount: Int = 0,
    val lastSummaryMessage: String? = null
) {
    val progressFraction: Float
        get() = if (totalCount <= 0) 0f else (completedCount.toFloat() / totalCount.toFloat()).coerceIn(0f, 1f)
}

data class ReplayGainAnalysisOutcome(
    val scopeLabel: String,
    val isAlbumScope: Boolean,
    val analyzedTrackCount: Int,
    val failedCount: Int,
    val skippedUncachedCount: Int,
    val albumGainCommitted: Boolean,
    val mirroredVaultCount: Int,
    val summaryMessage: String
)

/**
 * Coordinates single-track and album-wide EBU R128 loudness analysis for strictly offline audio
 * files, enforces missing-first album queue ordering and the 100%-offline Album Gain completeness
 * gate, persists provenance-stamped results into `purebit_library.db`, mirrors curated entries
 * into `purebit_vault.db`, and triggers live DSP hot-reload for active playback.
 */
class ReplayGainAnalysisCoordinator(
    private val context: Context,
    private val repository: PureBitRepository,
    private val vaultRepository: VaultRepository,
    private val scope: CoroutineScope,
    private val onTracksUpdated: (List<TrackWithDownload>) -> Unit = {},
    private val trackAnalyzer: OfflineTrackAnalyzer = { targetUri, _ ->
        OfflineAudioPcmDecoder.decodeAndAnalyze(context, targetUri)
    }
) {
    private val jobLock = Any()
    private var activeJob: Job? = null

    private val _uiState = MutableStateFlow(ReplayGainAnalysisUiState())
    val uiState: StateFlow<ReplayGainAnalysisUiState> = _uiState.asStateFlow()

    private val _completionEvents = MutableSharedFlow<ReplayGainAnalysisOutcome>(extraBufferCapacity = 8)
    val completionEvents: SharedFlow<ReplayGainAnalysisOutcome> = _completionEvents.asSharedFlow()

    fun analyzeSingleTrack(
        item: TrackWithDownload,
        explicitVaultId: String? = null
    ): Job = enqueueJob {
        executeSingleTrack(item = item, explicitVaultId = explicitVaultId)
    }

    fun analyzeVaultTrack(resolvedTrack: VaultResolvedTrack): Job = enqueueJob {
        val matched = resolvedTrack.matchedTrack
        if (matched == null) {
            emitImmediateFailure(
                scopeLabel = resolvedTrack.vaultTrack.title,
                isAlbumScope = false,
                skippedUncached = 1,
                message = "Track '${resolvedTrack.vaultTrack.title}' must be linked to an offline file to analyze ReplayGain."
            )
            return@enqueueJob
        }
        executeSingleTrack(
            item = matched,
            explicitVaultId = resolvedTrack.vaultTrack.vaultId
        )
    }

    fun analyzeAlbum(
        albumName: String,
        albumTracks: List<TrackWithDownload>,
        expectedTotalTrackCount: Int = albumTracks.size,
        mode: ReplayGainAlbumPassMode = ReplayGainAlbumPassMode.MISSING_FIRST_PRIORITIZED,
        explicitVaultIdByTrackId: Map<String, String> = emptyMap(),
        prioritizeTrackIds: Set<String> = emptySet()
    ): Job = enqueueJob {
        executeAlbum(
            albumName = albumName,
            albumTracks = albumTracks,
            expectedTotalTrackCount = expectedTotalTrackCount,
            mode = mode,
            explicitVaultIdByTrackId = explicitVaultIdByTrackId,
            prioritizeTrackIds = prioritizeTrackIds
        )
    }

    fun analyzeVaultAlbum(
        album: VaultResolvedAlbum,
        mode: ReplayGainAlbumPassMode = ReplayGainAlbumPassMode.MISSING_FIRST_PRIORITIZED
    ): Job = enqueueJob {
        val matchedTracks = mutableListOf<TrackWithDownload>()
        val explicitVaultIds = LinkedHashMap<String, String>(album.tracks.size)
        val missingVaultReplayGainTrackIds = LinkedHashSet<String>()

        for (resolved in album.tracks) {
            val matched = resolved.matchedTrack ?: continue
            matchedTracks.add(matched)
            explicitVaultIds[matched.track.id] = resolved.vaultTrack.vaultId
            val isMissing = if (mode == ReplayGainAlbumPassMode.MISSING_ONLY_SKIP_EXISTING) {
                !matched.track.hasAnyReplayGain
            } else {
                !resolved.vaultTrack.hasReplayGain || !matched.track.hasAnyReplayGain
            }
            if (isMissing) {
                missingVaultReplayGainTrackIds.add(matched.track.id)
            }
        }

        executeAlbum(
            albumName = album.album,
            albumTracks = matchedTracks,
            expectedTotalTrackCount = album.tracks.size,
            mode = mode,
            explicitVaultIdByTrackId = explicitVaultIds,
            prioritizeTrackIds = missingVaultReplayGainTrackIds
        )
    }

    fun cancel() {
        val jobToCancel = synchronized(jobLock) {
            activeJob.also { activeJob = null }
        }
        jobToCancel?.cancel()
    }

    private fun enqueueJob(block: suspend () -> Unit): Job {
        return synchronized(jobLock) {
            val previous = activeJob
            val job = scope.launch(Dispatchers.IO) {
                try {
                    previous?.cancelAndJoin()
                    coroutineContext.ensureActive()
                    block()
                } finally {
                    synchronized(jobLock) {
                        if (activeJob === coroutineContext[Job]) {
                            activeJob = null
                        }
                    }
                }
            }
            activeJob = job
            job
        }
    }

    private suspend fun executeSingleTrack(
        item: TrackWithDownload,
        explicitVaultId: String?
    ) {
        val track = item.track
        val targetUri = OfflineAudioPcmDecoder.resolveOfflineTargetUri(item)
        if (targetUri == null) {
            emitImmediateFailure(
                scopeLabel = track.title,
                isAlbumScope = false,
                skippedUncached = 1,
                message = "Download '${track.title}' offline to analyze ReplayGain."
            )
            return
        }

        _uiState.value = ReplayGainAnalysisUiState(
            isRunning = true,
            scopeLabel = track.title,
            currentTrackTitle = track.title,
            completedCount = 0,
            totalCount = 1,
            isAlbumScope = false,
            albumCompletenessSatisfied = false
        )

        var completedNormally = false
        try {
            coroutineContext.ensureActive()
            val measurement = trackAnalyzer(targetUri, item)
            coroutineContext.ensureActive()

            if (measurement == null) {
                val msg = "Unable to decode PCM loudness for '${track.title}'."
                val outcome = ReplayGainAnalysisOutcome(
                    scopeLabel = track.title,
                    isAlbumScope = false,
                    analyzedTrackCount = 0,
                    failedCount = 1,
                    skippedUncachedCount = 0,
                    albumGainCommitted = false,
                    mirroredVaultCount = 0,
                    summaryMessage = msg
                )
                _uiState.value = ReplayGainAnalysisUiState(
                    isRunning = false,
                    scopeLabel = track.title,
                    failedCount = 1,
                    totalCount = 1,
                    lastSummaryMessage = msg
                )
                _completionEvents.tryEmit(outcome)
                completedNormally = true
                return
            }

            val nowMs = System.currentTimeMillis()
            val isTransientExternal = ExternalAudioResolver.isTransientExternalTrack(track)
            var mirroredCount = 0
            val updatedItem: TrackWithDownload

            if (isTransientExternal) {
                // External ACTION_VIEW files update only live in-memory playback state (never persisted to DBs)
                updatedItem = item.copy(
                    track = track.copy(
                        r128RgTrackGainDb = measurement.trackGainDb,
                        r128RgTrackPeak = measurement.trackPeak,
                        replayGainTrackGainDb = measurement.trackGainDb,
                        replayGainTrackPeak = measurement.trackPeak,
                        replayGainAlbumGainDb = null,
                        replayGainAlbumPeak = null,
                        replayGainSource = ReplayGainSource.PUREBIT_R128_ENGINE.dbValue,
                        replayGainAnalyzedAt = nowMs
                    )
                )
            } else {
                val savedTrack = repository.saveEngineReplayGain(
                    trackId = track.id,
                    trackGainDb = measurement.trackGainDb,
                    trackPeak = measurement.trackPeak,
                    albumGainDb = null,
                    albumPeak = null,
                    analyzedAtMs = nowMs
                )
                if (savedTrack != null) {
                    val resolvedVaultId = explicitVaultId ?: repository.getVaultLinkByLocalTrackId(track.id)?.vaultTrackId
                    if (vaultRepository.mirrorReplayGainToVault(savedTrack, resolvedVaultId, nowMs)) {
                        mirroredCount = 1
                    }
                    updatedItem = repository.getTrackWithDownload(track.id) ?: item.copy(track = savedTrack)
                } else {
                    updatedItem = item
                }
            }

            onTracksUpdated(listOf(updatedItem))

            val gainText = ReplayGainResolver.formatDb(measurement.trackGainDb)
            val msg = buildString {
                append("R128: ${track.title} ($gainText)")
                if (mirroredCount > 0) append(" · Saved to Library & Vault")
                else if (isTransientExternal) append(" · Applied to Session")
                else append(" · Saved to Library")
            }
            CrashReportManager.recordBreadcrumb(
                "R128_ENGINE",
                "Track analyzed trackId=${track.id} lufs=${measurement.integratedLufs} gain=${measurement.trackGainDb} peak=${measurement.trackPeak} vaultMirrored=$mirroredCount"
            )

            val outcome = ReplayGainAnalysisOutcome(
                scopeLabel = track.title,
                isAlbumScope = false,
                analyzedTrackCount = 1,
                failedCount = 0,
                skippedUncachedCount = 0,
                albumGainCommitted = false,
                mirroredVaultCount = mirroredCount,
                summaryMessage = msg
            )
            _uiState.value = ReplayGainAnalysisUiState(
                isRunning = false,
                scopeLabel = track.title,
                currentTrackTitle = track.title,
                completedCount = 1,
                totalCount = 1,
                mirroredVaultCount = mirroredCount,
                lastSummaryMessage = msg
            )
            _completionEvents.tryEmit(outcome)
            completedNormally = true
        } catch (ce: CancellationException) {
            _uiState.value = ReplayGainAnalysisUiState(
                isRunning = false,
                scopeLabel = track.title,
                lastSummaryMessage = "ReplayGain analysis cancelled"
            )
            throw ce
        } finally {
            if (!completedNormally && _uiState.value.isRunning) {
                _uiState.value = _uiState.value.copy(isRunning = false)
            }
        }
    }

    private suspend fun executeAlbum(
        albumName: String,
        albumTracks: List<TrackWithDownload>,
        expectedTotalTrackCount: Int,
        mode: ReplayGainAlbumPassMode,
        explicitVaultIdByTrackId: Map<String, String>,
        prioritizeTrackIds: Set<String>
    ) {
        val totalExpected = maxOf(albumTracks.size, expectedTotalTrackCount)
        val offlineResolved = albumTracks.mapNotNull { item ->
            OfflineAudioPcmDecoder.resolveOfflineTargetUri(item)?.let { uri -> item to uri }
        }
        val skippedUncached = (totalExpected - offlineResolved.size).coerceAtLeast(0)

        if (offlineResolved.isEmpty()) {
            emitImmediateFailure(
                scopeLabel = albumName,
                isAlbumScope = true,
                skippedUncached = skippedUncached,
                message = "No offline tracks available in '$albumName'. Download tracks first to run ReplayGain Engine."
            )
            return
        }

        val allTracksOffline = totalExpected > 0 && offlineResolved.size == totalExpected
        val naturalOrder = compareBy<Pair<TrackWithDownload, String>>(
            { it.first.track.discNumber },
            { it.first.track.trackNumber },
            { it.first.track.title.lowercase() }
        )

        val (missingBucket, taggedBucket) = offlineResolved.partition { (item, _) ->
            val track = item.track
            if (mode == ReplayGainAlbumPassMode.MISSING_ONLY_SKIP_EXISTING) {
                !track.hasAnyReplayGain
            } else {
                !track.hasAnyReplayGain ||
                    track.replayGainSourceEnum == ReplayGainSource.NONE ||
                    track.id in prioritizeTrackIds
            }
        }

        if (mode == ReplayGainAlbumPassMode.MISSING_ONLY_SKIP_EXISTING && missingBucket.isEmpty()) {
            emitImmediateFailure(
                scopeLabel = albumName,
                isAlbumScope = true,
                skippedUncached = skippedUncached,
                message = "All ${offlineResolved.size} offline track(s) in '$albumName' already have ReplayGain."
            )
            return
        }

        // Always prioritize missing ReplayGain tracks first.
        // - MISSING_ONLY_SKIP_EXISTING analyzes ONLY untagged offline tracks, preserving all
        //   Neon Archive / Embedded / existing R128 measurements untouched.
        // - MISSING_FIRST_PRIORITIZED on complete (100% offline) albums (or FULL_ALBUM_RECALCULATE)
        //   continues cleanly through tagged tracks so pooled EBU R128 Album Gain is complete.
        val orderedQueue = when {
            mode == ReplayGainAlbumPassMode.MISSING_ONLY_SKIP_EXISTING ->
                missingBucket.sortedWith(naturalOrder)
            allTracksOffline || mode == ReplayGainAlbumPassMode.FULL_ALBUM_RECALCULATE ->
                missingBucket.sortedWith(naturalOrder) + taggedBucket.sortedWith(naturalOrder)
            missingBucket.isNotEmpty() ->
                missingBucket.sortedWith(naturalOrder)
            else ->
                taggedBucket.sortedWith(naturalOrder)
        }
        val skippedAlreadyTagged = (offlineResolved.size - orderedQueue.size).coerceAtLeast(0)

        _uiState.value = ReplayGainAnalysisUiState(
            isRunning = true,
            scopeLabel = albumName,
            currentTrackTitle = orderedQueue.first().first.track.title,
            completedCount = 0,
            totalCount = orderedQueue.size,
            skippedUncachedCount = skippedUncached,
            isAlbumScope = true,
            albumCompletenessSatisfied = allTracksOffline
        )

        var completedCount = 0
        var analyzedCount = 0
        var failedCount = 0
        var mirroredCount = 0
        val measurementsByTrackId = LinkedHashMap<String, R128TrackMeasurement>(orderedQueue.size)
        val refreshedItems = ArrayList<TrackWithDownload>(orderedQueue.size)
        var completedNormally = false

        try {
            for ((item, targetUri) in orderedQueue) {
                coroutineContext.ensureActive()
                val track = item.track
                _uiState.value = _uiState.value.copy(
                    currentTrackTitle = track.title,
                    completedCount = completedCount,
                    failedCount = failedCount,
                    mirroredVaultCount = mirroredCount
                )

                val measurement = runCatching {
                    trackAnalyzer(targetUri, item)
                }.getOrElse { err ->
                    if (err is CancellationException) throw err
                    null
                }
                coroutineContext.ensureActive()

                if (measurement != null) {
                    analyzedCount++
                    measurementsByTrackId[track.id] = measurement
                    val nowMs = System.currentTimeMillis()
                    if (!ExternalAudioResolver.isTransientExternalTrack(track)) {
                        val saved = repository.saveEngineReplayGain(
                            trackId = track.id,
                            trackGainDb = measurement.trackGainDb,
                            trackPeak = measurement.trackPeak,
                            albumGainDb = null,
                            albumPeak = null,
                            analyzedAtMs = nowMs
                        )
                        if (saved != null) {
                            val explicitVaultId = explicitVaultIdByTrackId[track.id]
                                ?: repository.getVaultLinkByLocalTrackId(track.id)?.vaultTrackId
                            if (vaultRepository.mirrorReplayGainToVault(saved, explicitVaultId, nowMs)) {
                                mirroredCount++
                            }
                            val refreshed = repository.getTrackWithDownload(track.id) ?: item.copy(track = saved)
                            refreshedItems.add(refreshed)
                            onTracksUpdated(listOf(refreshed))
                        }
                    }
                } else {
                    failedCount++
                }
                completedCount++
            }

            // Album Completeness Gate: commit true multi-track Album Gain ONLY when 100% of album
            // tracks are offline AND decoded cleanly with zero decode failures.
            var albumGainCommitted = false
            var committedAlbumGainDb: Double? = null
            if (allTracksOffline &&
                failedCount == 0 &&
                measurementsByTrackId.size == totalExpected
            ) {
                val allMeasurements = orderedQueue.mapNotNull { (item, _) -> measurementsByTrackId[item.track.id] }
                val albumMeasurement = EbuR128LoudnessAnalyzer.computeAlbumGain(allMeasurements)
                if (albumMeasurement != null) {
                    val commitMs = System.currentTimeMillis()
                    val trackTuples = orderedQueue.mapNotNull { (item, _) ->
                        val m = measurementsByTrackId[item.track.id] ?: return@mapNotNull null
                        Triple(item.track.id, m.trackGainDb, m.trackPeak)
                    }
                    val committedRows = repository.saveAlbumEngineReplayGain(
                        albumGainDb = albumMeasurement.albumGainDb,
                        albumPeak = albumMeasurement.albumPeak,
                        trackResults = trackTuples,
                        analyzedAtMs = commitMs
                    )
                    val mirrorPayload = committedRows.map { row ->
                        val explicitVaultId = explicitVaultIdByTrackId[row.track.id]
                            ?: repository.getVaultLinkByLocalTrackId(row.track.id)?.vaultTrackId
                        row.track to explicitVaultId
                    }
                    mirroredCount = vaultRepository.mirrorTracksReplayGainToVault(mirrorPayload, commitMs)
                    if (committedRows.isNotEmpty()) {
                        onTracksUpdated(committedRows)
                    }
                    albumGainCommitted = true
                    committedAlbumGainDb = albumMeasurement.albumGainDb
                }
            }

            val summaryMsg = buildString {
                if (analyzedCount == 0) {
                    append("ReplayGain analysis failed for '$albumName'.")
                } else {
                    append("Analyzed $analyzedCount/${orderedQueue.size} track(s) in '$albumName'")
                    if (albumGainCommitted && committedAlbumGainDb != null) {
                        append(" · Album Gain ${ReplayGainResolver.formatDb(committedAlbumGainDb)}")
                    } else if (skippedAlreadyTagged > 0) {
                        append(" · Track Gain only ($skippedAlreadyTagged tagged skipped")
                        if (skippedUncached > 0) append(", $skippedUncached uncached")
                        append(")")
                    } else if (!allTracksOffline) {
                        append(" · Track Gain only ($skippedUncached uncached)")
                    }
                    if (mirroredCount > 0) append(" · Mirrored to Vault")
                }
            }
            CrashReportManager.recordBreadcrumb(
                "R128_ALBUM",
                "Album='$albumName' analyzed=$analyzedCount failed=$failedCount skipped=$skippedUncached albumGain=$albumGainCommitted vaultMirrored=$mirroredCount"
            )

            val outcome = ReplayGainAnalysisOutcome(
                scopeLabel = albumName,
                isAlbumScope = true,
                analyzedTrackCount = analyzedCount,
                failedCount = failedCount,
                skippedUncachedCount = skippedUncached,
                albumGainCommitted = albumGainCommitted,
                mirroredVaultCount = mirroredCount,
                summaryMessage = summaryMsg
            )
            _uiState.value = ReplayGainAnalysisUiState(
                isRunning = false,
                scopeLabel = albumName,
                completedCount = completedCount,
                totalCount = orderedQueue.size,
                failedCount = failedCount,
                skippedUncachedCount = skippedUncached,
                isAlbumScope = true,
                albumCompletenessSatisfied = allTracksOffline,
                mirroredVaultCount = mirroredCount,
                lastSummaryMessage = summaryMsg
            )
            _completionEvents.tryEmit(outcome)
            completedNormally = true
        } catch (ce: CancellationException) {
            _uiState.value = ReplayGainAnalysisUiState(
                isRunning = false,
                scopeLabel = albumName,
                completedCount = completedCount,
                totalCount = orderedQueue.size,
                isAlbumScope = true,
                lastSummaryMessage = "Album ReplayGain analysis cancelled ($analyzedCount saved)"
            )
            throw ce
        } finally {
            if (!completedNormally && _uiState.value.isRunning) {
                _uiState.value = _uiState.value.copy(isRunning = false)
            }
        }
    }

    private fun emitImmediateFailure(
        scopeLabel: String,
        isAlbumScope: Boolean,
        skippedUncached: Int,
        message: String
    ) {
        val outcome = ReplayGainAnalysisOutcome(
            scopeLabel = scopeLabel,
            isAlbumScope = isAlbumScope,
            analyzedTrackCount = 0,
            failedCount = 0,
            skippedUncachedCount = skippedUncached,
            albumGainCommitted = false,
            mirroredVaultCount = 0,
            summaryMessage = message
        )
        _uiState.value = ReplayGainAnalysisUiState(
            isRunning = false,
            scopeLabel = scopeLabel,
            isAlbumScope = isAlbumScope,
            skippedUncachedCount = skippedUncached,
            albumCompletenessSatisfied = !isAlbumScope,
            lastSummaryMessage = message
        )
        _completionEvents.tryEmit(outcome)
    }
}
