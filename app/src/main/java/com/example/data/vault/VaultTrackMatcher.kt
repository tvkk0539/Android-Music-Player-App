package com.example.data.vault

import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.local.VaultMatchStatus
import com.example.data.local.VaultMatchTier
import com.example.data.local.VaultTrackLinkEntity
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pre-normalized view of a local/cloud track from `purebit_library.db`
 * used for high-speed in-memory matching against `purebit_vault.db`.
 */
data class IndexedLocalTrack(
    val track: TrackEntity,
    val normTitle: String,
    val normArtist: String,
    val normAlbum: String,
    val signatureHash: String,
    val titleTokens: Set<String>,
    val artistTokens: Set<String>,
    val albumTokens: Set<String>,
    val audiophileQualityScore: Int
)

data class ManualCandidateMatch(
    val track: TrackEntity,
    val similarityScore: Int,
    val reason: String
)

/**
 * Inverted in-memory index over `purebit_library.db` tracks.
 * Enables reconciling thousands of Vault tracks in milliseconds without O(N*M) scans.
 */
class LocalTrackCatalogIndex(tracks: List<TrackEntity>) {

    val all: List<IndexedLocalTrack> = tracks.map { track ->
        val normTitle = TrackMetadataNormalizer.normalizeTitle(track.title)
        val normArtist = TrackMetadataNormalizer.normalizeArtist(track.artist)
        val normAlbum = TrackMetadataNormalizer.normalizeAlbum(track.album)
        val signature = TrackMetadataNormalizer.computeSignatureHash(track.title, track.artist, track.album)
        IndexedLocalTrack(
            track = track,
            normTitle = normTitle,
            normArtist = normArtist,
            normAlbum = normAlbum,
            signatureHash = signature,
            titleTokens = TrackMetadataNormalizer.tokenize(normTitle),
            artistTokens = TrackMetadataNormalizer.tokenize(normArtist),
            albumTokens = TrackMetadataNormalizer.tokenize(normAlbum),
            audiophileQualityScore = computeAudiophileQualityScore(track)
        )
    }

    val byId: Map<String, IndexedLocalTrack> = all.associateBy { it.track.id }
    val bySignature: Map<String, List<IndexedLocalTrack>> = all.groupBy { it.signatureHash }
    val byNormTitle: Map<String, List<IndexedLocalTrack>> = all
        .filter { it.normTitle.isNotBlank() }
        .groupBy { it.normTitle }
    val byFileSize: Map<Long, List<IndexedLocalTrack>> = all
        .filter { it.track.fileSizeBytes >= MIN_RELIABLE_FILE_SIZE_BYTES }
        .groupBy { it.track.fileSizeBytes }
    val byTitleToken: Map<String, List<IndexedLocalTrack>> = buildMap<String, MutableList<IndexedLocalTrack>> {
        for (item in all) {
            for (token in item.titleTokens) {
                getOrPut(token) { ArrayList() }.add(item)
            }
        }
    }

    companion object {
        const val MIN_RELIABLE_FILE_SIZE_BYTES = 100_000L

        fun computeAudiophileQualityScore(track: TrackEntity): Int {
            var score = 0
            if (track.sourceType == TrackOrigin.LOCAL) score += 3
            if (track.isHiRes) score += 6
            if (track.isLossless) score += 4
            if (track.bitDepth >= 24) score += 2
            if (track.sampleRateHz >= 88_200) score += 1
            return score
        }
    }
}

/**
 * Pure, deterministic multi-tier matching algorithm connecting portable `VaultTrackEntity`
 * entries to live device-indexed `TrackEntity` rows.
 *
 * Tiers:
 * - MANUAL (100): Existing manual user pin preserved verbatim while target track exists.
 * - Tier 1 EXACT (95..100, Auto-Link): Identical normalized signature + compatible duration.
 * - Tier 2 METADATA (85..94, Auto-Link): Re-tagged album/folder/codec or identical binary file size.
 * - Tier 3 FUZZY (60..84, REVIEW_NEEDED): High-plausibility candidate queued for 1-tap user confirmation.
 * - Tier 4 NONE (<60, UNMATCHED): Marked missing so Vault Mode displays a crisp MISSING badge.
 */
object VaultTrackMatcher {

    const val AUTO_LINK_THRESHOLD = 85
    const val REVIEW_THRESHOLD = 60

    private data class ScoredCandidate(
        val candidate: IndexedLocalTrack,
        val tier: String,
        val confidence: Int,
        val reason: String
    )

    fun reconcileSingle(
        vaultTrack: VaultTrackEntity,
        catalog: LocalTrackCatalogIndex,
        existingLink: VaultTrackLinkEntity?,
        nowMs: Long = System.currentTimeMillis()
    ): VaultTrackLinkEntity {
        // Guard 0: Preserve manual pins as long as the pinned local track still exists
        if (existingLink != null && existingLink.isManualPin && !existingLink.localTrackId.isNullOrBlank()) {
            if (catalog.byId.containsKey(existingLink.localTrackId)) {
                return existingLink.copy(
                    matchStatus = VaultMatchStatus.MATCHED,
                    matchTier = VaultMatchTier.MANUAL,
                    confidence = 100,
                    candidateTrackId = null,
                    candidateConfidence = 0,
                    matchReason = existingLink.matchReason.ifBlank { "Pinned manually" }
                )
            }
        }

        if (catalog.all.isEmpty()) {
            return unmatchedLink(vaultTrack.vaultId, nowMs, "No scanned folders or sources on this device yet")
        }

        val vaultTitleTokens = TrackMetadataNormalizer.tokenize(vaultTrack.normTitle)
        val vaultArtistTokens = TrackMetadataNormalizer.tokenize(vaultTrack.normArtist)
        val vaultAlbumTokens = TrackMetadataNormalizer.tokenize(vaultTrack.normAlbum)

        // Tier 1 Fast Path: Exact portable signature lookup
        val signatureHits = catalog.bySignature[vaultTrack.signatureHash].orEmpty()
        val bestTier1 = signatureHits
            .mapNotNull { candidate -> scoreTier1Exact(vaultTrack, candidate) }
            .maxWithOrNull(candidateComparator())

        if (bestTier1 != null) {
            return matchedLink(vaultTrack.vaultId, bestTier1, nowMs)
        }

        // Gather focused candidate pool via inverted indices (signature + exact title + file size + title tokens)
        val candidatePool = LinkedHashMap<String, IndexedLocalTrack>()
        signatureHits.forEach { candidatePool[it.track.id] = it }
        if (vaultTrack.normTitle.isNotBlank()) {
            catalog.byNormTitle[vaultTrack.normTitle].orEmpty().forEach { candidatePool[it.track.id] = it }
        }
        if (vaultTrack.fileSizeBytes >= LocalTrackCatalogIndex.MIN_RELIABLE_FILE_SIZE_BYTES) {
            catalog.byFileSize[vaultTrack.fileSizeBytes].orEmpty().forEach { candidatePool[it.track.id] = it }
        }
        for (token in vaultTitleTokens) {
            val bucket = catalog.byTitleToken[token] ?: continue
            // Guard against ultra-generic tokens exploding candidate sets on huge libraries
            if (bucket.size <= 400) {
                bucket.forEach { candidatePool[it.track.id] = it }
            }
        }

        if (candidatePool.isEmpty()) {
            return unmatchedLink(vaultTrack.vaultId, nowMs, "Not found in scanned folders")
        }

        // Tier 2: Re-tagged / re-encoded / moved-folder deterministic match
        val bestTier2 = candidatePool.values
            .mapNotNull { candidate ->
                scoreTier2Metadata(
                    vaultTrack = vaultTrack,
                    vaultTitleTokens = vaultTitleTokens,
                    vaultArtistTokens = vaultArtistTokens,
                    vaultAlbumTokens = vaultAlbumTokens,
                    candidate = candidate
                )
            }
            .maxWithOrNull(candidateComparator())

        if (bestTier2 != null) {
            return matchedLink(vaultTrack.vaultId, bestTier2, nowMs)
        }

        // Tier 3: Fuzzy candidate for user Review & Link queue (never silently auto-linked!)
        val bestTier3 = candidatePool.values
            .mapNotNull { candidate ->
                scoreTier3Fuzzy(
                    vaultTrack = vaultTrack,
                    vaultTitleTokens = vaultTitleTokens,
                    vaultArtistTokens = vaultArtistTokens,
                    vaultAlbumTokens = vaultAlbumTokens,
                    candidate = candidate
                )
            }
            .maxWithOrNull(candidateComparator())

        if (bestTier3 != null) {
            return VaultTrackLinkEntity(
                vaultTrackId = vaultTrack.vaultId,
                localTrackId = null,
                matchStatus = VaultMatchStatus.REVIEW_NEEDED,
                matchTier = VaultMatchTier.FUZZY,
                confidence = 0,
                candidateTrackId = bestTier3.candidate.track.id,
                candidateConfidence = bestTier3.confidence,
                matchReason = bestTier3.reason,
                isManualPin = false,
                linkedAt = nowMs
            )
        }

        return unmatchedLink(vaultTrack.vaultId, nowMs, "Not found in scanned folders")
    }

    /**
     * Ranks tracks in `purebit_library.db` for the Manual Link Picker so plausible files
     * always surface at the top, and supports instant search filtering.
     */
    fun rankManualCandidates(
        vaultTrack: VaultTrackEntity,
        localTracks: List<TrackEntity>,
        query: String,
        limit: Int = 50
    ): List<ManualCandidateMatch> {
        val cleanQuery = query.trim().lowercase(Locale.US)
        val filtered = if (cleanQuery.isBlank()) {
            localTracks
        } else {
            localTracks.filter { t ->
                t.title.contains(cleanQuery, ignoreCase = true) ||
                    t.artist.contains(cleanQuery, ignoreCase = true) ||
                    t.album.contains(cleanQuery, ignoreCase = true) ||
                    t.relativePath.contains(cleanQuery, ignoreCase = true) ||
                    t.codec.contains(cleanQuery, ignoreCase = true)
            }
        }

        val vaultTitleTokens = TrackMetadataNormalizer.tokenize(vaultTrack.normTitle)
        val vaultArtistTokens = TrackMetadataNormalizer.tokenize(vaultTrack.normArtist)

        return filtered
            .map { track ->
                val normTitle = TrackMetadataNormalizer.normalizeTitle(track.title)
                val normArtist = TrackMetadataNormalizer.normalizeArtist(track.artist)
                val titleSim = stringSimilarity(vaultTrack.normTitle, normTitle, vaultTitleTokens, TrackMetadataNormalizer.tokenize(normTitle))
                val artistSim = stringSimilarity(vaultTrack.normArtist, normArtist, vaultArtistTokens, TrackMetadataNormalizer.tokenize(normArtist))
                val durationBonus = durationCloseness(vaultTrack.durationMs, track.durationMs)
                val sizeBonus = if (vaultTrack.fileSizeBytes >= LocalTrackCatalogIndex.MIN_RELIABLE_FILE_SIZE_BYTES &&
                    vaultTrack.fileSizeBytes == track.fileSizeBytes
                ) 15 else 0

                val score = ((titleSim * 55.0) + (artistSim * 25.0) + (durationBonus * 15.0) + sizeBonus)
                    .roundToInt()
                    .coerceIn(0, 100)

                val reason = when {
                    sizeBonus > 0 -> "Exact file size · ${track.technicalBadge}"
                    titleSim >= 0.85 && artistSim >= 0.7 -> "Strong title & artist match"
                    titleSim >= 0.7 -> "Similar title (${(titleSim * 100).roundToInt()}%)"
                    artistSim >= 0.8 -> "Same artist · ${track.album}"
                    else -> track.album.ifBlank { track.technicalBadge }
                }

                ManualCandidateMatch(track = track, similarityScore = score, reason = reason)
            }
            .sortedWith(
                compareByDescending<ManualCandidateMatch> { it.similarityScore }
                    .thenByDescending { LocalTrackCatalogIndex.computeAudiophileQualityScore(it.track) }
                    .thenBy { it.track.title.lowercase(Locale.US) }
            )
            .take(limit)
    }

    private fun scoreTier1Exact(
        vault: VaultTrackEntity,
        candidate: IndexedLocalTrack
    ): ScoredCandidate? {
        if (candidate.signatureHash != vault.signatureHash) return null
        val durationDiff = durationDiffMs(vault.durationMs, candidate.track.durationMs)
        if (durationDiff != null && durationDiff > 4_000L) return null

        var score = 95
        val notes = mutableListOf("Exact title, artist & album")
        if (vault.fileSizeBytes >= LocalTrackCatalogIndex.MIN_RELIABLE_FILE_SIZE_BYTES &&
            vault.fileSizeBytes == candidate.track.fileSizeBytes
        ) {
            score += 3
        }
        if (vault.codec.equals(candidate.track.codec, ignoreCase = true) &&
            vault.sampleRateHz > 0 && vault.sampleRateHz == candidate.track.sampleRateHz
        ) {
            score += 1
        }
        if (durationDiff != null && durationDiff <= 1_000L) {
            score += 1
        }
        if (candidate.track.isHiRes || candidate.track.isLossless) {
            notes.add(candidate.track.technicalBadge)
        }
        return ScoredCandidate(
            candidate = candidate,
            tier = VaultMatchTier.EXACT,
            confidence = score.coerceAtMost(100),
            reason = notes.joinToString(" · ")
        )
    }

    private fun scoreTier2Metadata(
        vaultTrack: VaultTrackEntity,
        vaultTitleTokens: Set<String>,
        vaultArtistTokens: Set<String>,
        vaultAlbumTokens: Set<String>,
        candidate: IndexedLocalTrack
    ): ScoredCandidate? {
        val durationDiff = durationDiffMs(vaultTrack.durationMs, candidate.track.durationMs)
        val exactTitle = vaultTrack.normTitle.isNotBlank() && vaultTrack.normTitle == candidate.normTitle
        val artistSim = stringSimilarity(vaultTrack.normArtist, candidate.normArtist, vaultArtistTokens, candidate.artistTokens)
        val albumSim = stringSimilarity(vaultTrack.normAlbum, candidate.normAlbum, vaultAlbumTokens, candidate.albumTokens)
        val sameExactSize = vaultTrack.fileSizeBytes >= LocalTrackCatalogIndex.MIN_RELIABLE_FILE_SIZE_BYTES &&
            vaultTrack.fileSizeBytes == candidate.track.fileSizeBytes

        // Case 2A: Exact normalized title + strong artist match + compatible duration (catches moved/re-tagged album or format upgrade)
        if (exactTitle && artistSim >= 0.72 && (durationDiff == null || durationDiff <= 4_500L)) {
            var score = 88
            if (artistSim >= 0.95) score += 2
            if (albumSim >= 0.5) score += 2
            if (sameExactSize) score += 2
            val reason = when {
                !vaultTrack.codec.equals(candidate.track.codec, ignoreCase = true) ->
                    "Matched title & artist (${candidate.track.codec} master)"
                albumSim < 0.5 ->
                    "Matched title & artist (different album tag)"
                else ->
                    "Matched title & artist · ${candidate.track.technicalBadge}"
            }
            return ScoredCandidate(
                candidate = candidate,
                tier = VaultMatchTier.METADATA,
                confidence = score.coerceIn(AUTO_LINK_THRESHOLD, 94),
                reason = reason
            )
        }

        // Case 2B: Exact normalized title + strong album match + tight duration (catches Unknown/featuring artist differences)
        val artistMissingOnEither = vaultTrack.normArtist.isBlank() || candidate.normArtist.isBlank()
        val sameTrackNumber = vaultTrack.trackNumber > 0 && vaultTrack.trackNumber == candidate.track.trackNumber
        if (exactTitle && albumSim >= 0.80 && (durationDiff == null || durationDiff <= 3_500L) &&
            (artistMissingOnEither || sameTrackNumber || artistSim >= 0.45)
        ) {
            val score = (86 + (if (sameTrackNumber) 3 else 0) + (if (sameExactSize) 2 else 0))
                .coerceIn(AUTO_LINK_THRESHOLD, 92)
            return ScoredCandidate(
                candidate = candidate,
                tier = VaultMatchTier.METADATA,
                confidence = score,
                reason = "Matched title & album (artist tag differed)"
            )
        }

        // Case 2C: Identical binary file size + tight duration + corroborating title/artist signal
        if (sameExactSize && (durationDiff == null || durationDiff <= 1_500L)) {
            val titleSim = stringSimilarity(vaultTrack.normTitle, candidate.normTitle, vaultTitleTokens, candidate.titleTokens)
            if (titleSim >= 0.50 || artistSim >= 0.75) {
                val score = (90 + (if (titleSim >= 0.8) 3 else 0)).coerceIn(AUTO_LINK_THRESHOLD, 93)
                return ScoredCandidate(
                    candidate = candidate,
                    tier = VaultMatchTier.METADATA,
                    confidence = score,
                    reason = "Identical audio file size & duration (tags updated)"
                )
            }
        }

        return null
    }

    private fun scoreTier3Fuzzy(
        vaultTrack: VaultTrackEntity,
        vaultTitleTokens: Set<String>,
        vaultArtistTokens: Set<String>,
        vaultAlbumTokens: Set<String>,
        candidate: IndexedLocalTrack
    ): ScoredCandidate? {
        val titleSim = stringSimilarity(vaultTrack.normTitle, candidate.normTitle, vaultTitleTokens, candidate.titleTokens)
        val sameExactSize = vaultTrack.fileSizeBytes >= LocalTrackCatalogIndex.MIN_RELIABLE_FILE_SIZE_BYTES &&
            vaultTrack.fileSizeBytes == candidate.track.fileSizeBytes

        // Prevent false positives between unrelated tracks that happen to share an artist or length
        if (titleSim < 0.55 && !sameExactSize) return null

        val artistSim = stringSimilarity(vaultTrack.normArtist, candidate.normArtist, vaultArtistTokens, candidate.artistTokens)
        val albumSim = stringSimilarity(vaultTrack.normAlbum, candidate.normAlbum, vaultAlbumTokens, candidate.albumTokens)
        val durationDiff = durationDiffMs(vaultTrack.durationMs, candidate.track.durationMs)
        val durationScore = durationCloseness(vaultTrack.durationMs, candidate.track.durationMs)

        // Penalize large duration divergence (> 15 seconds) so radio edits vs 10-min live versions are clearly flagged
        if (durationDiff != null && durationDiff > 25_000L && titleSim < 0.90) return null

        val artistPoints = when {
            vaultTrack.normArtist.isBlank() || candidate.normArtist.isBlank() -> 11.0
            else -> artistSim * 22.0
        }
        val albumPoints = when {
            vaultTrack.normAlbum.isBlank() || candidate.normAlbum.isBlank() -> 4.0
            else -> albumSim * 10.0
        }
        val sizeBonus = if (sameExactSize) 12.0 else 0.0

        val rawScore = (titleSim * 52.0) + artistPoints + albumPoints + (durationScore * 16.0) + sizeBonus
        val finalScore = rawScore.roundToInt().coerceAtMost(AUTO_LINK_THRESHOLD - 1)
        if (finalScore < REVIEW_THRESHOLD) return null

        val reasonParts = mutableListOf<String>()
        if (titleSim >= 0.99) {
            reasonParts.add("Exact title")
        } else {
            reasonParts.add("Similar title (${(titleSim * 100).roundToInt()}%)")
        }
        if (artistSim >= 0.70) {
            reasonParts.add("artist matched")
        } else if (vaultTrack.normArtist.isBlank() || candidate.normArtist.isBlank()) {
            reasonParts.add("missing artist tag")
        } else {
            reasonParts.add("artist differs")
        }
        if (durationDiff != null) {
            val sec = durationDiff / 1000.0
            reasonParts.add(String.format(Locale.US, "duration ±%.1fs", sec))
        }

        return ScoredCandidate(
            candidate = candidate,
            tier = VaultMatchTier.FUZZY,
            confidence = finalScore.coerceIn(REVIEW_THRESHOLD, AUTO_LINK_THRESHOLD - 1),
            reason = reasonParts.joinToString(" · ")
        )
    }

    private fun candidateComparator(): Comparator<ScoredCandidate> =
        Comparator { a, b ->
            // If confidence scores are within 2 points, prefer the superior audiophile master (Hi-Res / Lossless / Local)
            val diff = a.confidence - b.confidence
            if (abs(diff) <= 2) {
                val qualityCmp = a.candidate.audiophileQualityScore.compareTo(b.candidate.audiophileQualityScore)
                if (qualityCmp != 0) return@Comparator qualityCmp
            }
            diff
        }

    private fun matchedLink(
        vaultTrackId: String,
        scored: ScoredCandidate,
        nowMs: Long
    ): VaultTrackLinkEntity = VaultTrackLinkEntity(
        vaultTrackId = vaultTrackId,
        localTrackId = scored.candidate.track.id,
        matchStatus = VaultMatchStatus.MATCHED,
        matchTier = scored.tier,
        confidence = scored.confidence,
        candidateTrackId = null,
        candidateConfidence = 0,
        matchReason = scored.reason,
        isManualPin = false,
        linkedAt = nowMs
    )

    private fun unmatchedLink(
        vaultTrackId: String,
        nowMs: Long,
        reason: String
    ): VaultTrackLinkEntity = VaultTrackLinkEntity(
        vaultTrackId = vaultTrackId,
        localTrackId = null,
        matchStatus = VaultMatchStatus.UNMATCHED,
        matchTier = VaultMatchTier.NONE,
        confidence = 0,
        candidateTrackId = null,
        candidateConfidence = 0,
        matchReason = reason,
        isManualPin = false,
        linkedAt = nowMs
    )

    private fun durationDiffMs(a: Long, b: Long): Long? {
        if (a <= 0L || b <= 0L) return null
        return abs(a - b)
    }

    private fun durationCloseness(a: Long, b: Long): Double {
        val diff = durationDiffMs(a, b) ?: return 0.5
        return when {
            diff <= 1_500L -> 1.0
            diff <= 3_500L -> 0.85
            diff <= 6_000L -> 0.60
            diff <= 12_000L -> 0.30
            else -> 0.0
        }
    }

    private fun stringSimilarity(
        a: String,
        b: String,
        tokensA: Set<String>,
        tokensB: Set<String>
    ): Double {
        if (a.isBlank() || b.isBlank()) return 0.0
        if (a == b) return 1.0
        val dice = TrackMetadataNormalizer.diceSimilarity(tokensA, tokensB)
        // Substring boost for cases like "hans zimmer" vs "hans zimmer and lisa gerrard"
        val containment = if (a.length >= 4 && b.length >= 4 && (a.contains(b) || b.contains(a))) {
            val ratio = minOf(a.length, b.length).toDouble() / maxOf(a.length, b.length).toDouble()
            0.70 + (ratio * 0.25)
        } else {
            0.0
        }
        return maxOf(dice, containment).coerceIn(0.0, 1.0)
    }
}
