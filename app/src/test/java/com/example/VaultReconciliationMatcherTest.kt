package com.example

import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.local.VaultMatchStatus
import com.example.data.local.VaultMatchTier
import com.example.data.local.VaultTrackLinkEntity
import com.example.data.vault.LocalTrackCatalogIndex
import com.example.data.vault.TrackMetadataNormalizer
import com.example.data.vault.VaultTrackEntity
import com.example.data.vault.VaultTrackMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultReconciliationMatcherTest {

    private fun vaultTrack(
        id: String = "vt_1",
        title: String,
        artist: String,
        album: String,
        durationMs: Long = 240_000L,
        codec: String = "FLAC",
        sampleRateHz: Int = 96_000,
        bitDepth: Int = 24,
        fileSizeBytes: Long = 48_000_000L,
        trackNumber: Int = 1
    ): VaultTrackEntity = VaultTrackEntity(
        vaultId = id,
        title = title,
        artist = artist,
        album = album,
        durationMs = durationMs,
        codec = codec,
        sampleRateHz = sampleRateHz,
        bitDepth = bitDepth,
        fileSizeBytes = fileSizeBytes,
        trackNumber = trackNumber,
        isLossless = codec in setOf("FLAC", "WAV", "ALAC"),
        isHiRes = bitDepth >= 24 && sampleRateHz >= 48_000,
        normTitle = TrackMetadataNormalizer.normalizeTitle(title),
        normArtist = TrackMetadataNormalizer.normalizeArtist(artist),
        normAlbum = TrackMetadataNormalizer.normalizeAlbum(album),
        signatureHash = TrackMetadataNormalizer.computeSignatureHash(title, artist, album)
    )

    private fun localTrack(
        id: String,
        title: String,
        artist: String,
        album: String,
        durationMs: Long = 240_000L,
        codec: String = "FLAC",
        sampleRateHz: Int = 96_000,
        bitDepth: Int = 24,
        fileSizeBytes: Long = 48_000_000L,
        sourceType: String = TrackOrigin.LOCAL,
        trackNumber: Int = 1,
        relativePath: String = "Music/Scattered/$id.$codec"
    ): TrackEntity = TrackEntity(
        id = id,
        sourceId = "src_local",
        sourceType = sourceType,
        streamUri = "content://com.android.externalstorage/$id",
        relativePath = relativePath,
        title = title,
        artist = artist,
        album = album,
        trackNumber = trackNumber,
        durationMs = durationMs,
        codec = codec,
        sampleRateHz = sampleRateHz,
        bitDepth = bitDepth,
        fileSizeBytes = fileSizeBytes,
        isLossless = codec in setOf("FLAC", "WAV", "ALAC"),
        isHiRes = bitDepth >= 24 && sampleRateHz >= 48_000
    )

    @Test
    fun tier1Exact_prefersHiResLocalMasterOverLossyDuplicateInScatteredFolder() {
        val vt = vaultTrack(
            title = "Time (Remastered 2020)",
            artist = "Hans Zimmer",
            album = "Inception (Deluxe Edition)",
            durationMs = 275_000L,
            fileSizeBytes = 0L
        )
        val lossy = localTrack(
            id = "mp3_copy",
            title = "12 - Time",
            artist = "Hans Zimmer",
            album = "Inception",
            durationMs = 275_400L,
            codec = "MP3",
            sampleRateHz = 44_100,
            bitDepth = 16,
            fileSizeBytes = 10_000_000L
        )
        val hiRes = localTrack(
            id = "flac_master",
            title = "Time",
            artist = "Hans Zimmer",
            album = "Inception [24-bit 96kHz FLAC]",
            durationMs = 275_200L,
            codec = "FLAC",
            sampleRateHz = 96_000,
            bitDepth = 24,
            fileSizeBytes = 92_000_000L
        )

        val catalog = LocalTrackCatalogIndex(listOf(lossy, hiRes))
        val link = VaultTrackMatcher.reconcileSingle(vt, catalog, existingLink = null)

        assertEquals(VaultMatchStatus.MATCHED, link.matchStatus)
        assertEquals(VaultMatchTier.EXACT, link.matchTier)
        assertEquals("flac_master", link.localTrackId)
        assertTrue(link.confidence >= 95)
    }

    @Test
    fun tier2Metadata_autoLinksReTaggedAlbumAndFormatUpgrade() {
        val vt = vaultTrack(
            title = "Run For The Podium",
            artist = "Hans Zimmer",
            album = "F1 Movie Soundtrack",
            durationMs = 212_000L,
            codec = "M4A",
            sampleRateHz = 48_000,
            bitDepth = 16,
            fileSizeBytes = 8_500_000L
        )
        val upgraded = localTrack(
            id = "new_phone_flac",
            title = "04. Run For The Podium",
            artist = "Hans Zimmer & Friends",
            album = "Downloads Misc Folder",
            durationMs = 213_200L,
            codec = "FLAC",
            sampleRateHz = 96_000,
            bitDepth = 24,
            fileSizeBytes = 65_000_000L
        )

        val catalog = LocalTrackCatalogIndex(listOf(upgraded))
        val link = VaultTrackMatcher.reconcileSingle(vt, catalog, existingLink = null)

        assertEquals(VaultMatchStatus.MATCHED, link.matchStatus)
        assertEquals(VaultMatchTier.METADATA, link.matchTier)
        assertEquals("new_phone_flac", link.localTrackId)
        assertTrue(link.confidence in 85..94)
    }

    @Test
    fun tier3Fuzzy_queuesForReviewInsteadOfBlindAutoLink() {
        val vt = vaultTrack(
            title = "Cornfield Chase",
            artist = "Hans Zimmer",
            album = "Interstellar",
            durationMs = 126_000L,
            fileSizeBytes = 25_000_000L
        )
        val uncertain = localTrack(
            id = "live_variant",
            title = "Cornfield Chase Live Orchestra",
            artist = "Hans Zimmer",
            album = "Live in Prague",
            durationMs = 130_000L,
            fileSizeBytes = 31_000_000L
        )

        val catalog = LocalTrackCatalogIndex(listOf(uncertain))
        val link = VaultTrackMatcher.reconcileSingle(vt, catalog, existingLink = null)

        assertEquals(VaultMatchStatus.REVIEW_NEEDED, link.matchStatus)
        assertEquals(VaultMatchTier.FUZZY, link.matchTier)
        assertNull(link.localTrackId)
        assertEquals("live_variant", link.candidateTrackId)
        assertTrue(link.candidateConfidence in 60..84)
    }

    @Test
    fun tier4Unmatched_marksMissingWhenAbsent() {
        val vt = vaultTrack(
            title = "Hotel California",
            artist = "Eagles",
            album = "Hotel California",
            durationMs = 391_000L
        )
        val unrelated = localTrack(
            id = "other",
            title = "Bohemian Rhapsody",
            artist = "Queen",
            album = "A Night at the Opera",
            durationMs = 354_000L
        )

        val catalog = LocalTrackCatalogIndex(listOf(unrelated))
        val link = VaultTrackMatcher.reconcileSingle(vt, catalog, existingLink = null)

        assertEquals(VaultMatchStatus.UNMATCHED, link.matchStatus)
        assertEquals(VaultMatchTier.NONE, link.matchTier)
        assertNull(link.localTrackId)
        assertNull(link.candidateTrackId)
    }

    @Test
    fun manualPinIsPreservedWhileTargetExists_andRelinksAutomaticallyIfDeleted() {
        val vt = vaultTrack(
            title = "Custom Vinyl Rip",
            artist = "Pink Floyd",
            album = "Wish You Were Here",
            durationMs = 334_000L
        )
        val pinnedTarget = localTrack(
            id = "weird_filename_track",
            title = "Side A Track 01",
            artist = "Unknown Artist",
            album = "Vinyl Archive",
            durationMs = 335_000L
        )
        val exactMovedTarget = localTrack(
            id = "clean_flac_copy",
            title = "Custom Vinyl Rip",
            artist = "Pink Floyd",
            album = "Wish You Were Here",
            durationMs = 334_000L
        )

        val existingPin = VaultTrackLinkEntity(
            vaultTrackId = vt.vaultId,
            localTrackId = pinnedTarget.id,
            matchStatus = VaultMatchStatus.MATCHED,
            matchTier = VaultMatchTier.MANUAL,
            confidence = 100,
            isManualPin = true,
            matchReason = "Pinned manually"
        )

        // While pinned target exists, manual pin wins even over an exact tag match
        val catalogWithBoth = LocalTrackCatalogIndex(listOf(pinnedTarget, exactMovedTarget))
        val preserved = VaultTrackMatcher.reconcileSingle(vt, catalogWithBoth, existingPin)
        assertEquals("weird_filename_track", preserved.localTrackId)
        assertEquals(VaultMatchTier.MANUAL, preserved.matchTier)
        assertTrue(preserved.isManualPin)

        // If pinned file is deleted/unmounted, engine seamlessly falls back and finds clean_flac_copy
        val catalogAfterDelete = LocalTrackCatalogIndex(listOf(exactMovedTarget))
        val relinked = VaultTrackMatcher.reconcileSingle(vt, catalogAfterDelete, existingPin)
        assertEquals("clean_flac_copy", relinked.localTrackId)
        assertEquals(VaultMatchTier.EXACT, relinked.matchTier)
    }

    @Test
    fun manualCandidateRanker_surfacesMostPlausibleFilesFirst() {
        val vt = vaultTrack(
            title = "Nuvole Bianche",
            artist = "Ludovico Einaudi",
            album = "Una Mattina",
            durationMs = 357_000L
        )
        val tracks = listOf(
            localTrack("t1", "Random Ambient", "Various", "Chill", 120_000L),
            localTrack("t2", "Nuvole Bianche (Piano)", "Ludovico Einaudi", "Solo Piano", 358_000L),
            localTrack("t3", "Experience", "Ludovico Einaudi", "In A Time Lapse", 315_000L)
        )

        val ranked = VaultTrackMatcher.rankManualCandidates(vt, tracks, query = "")
        assertEquals("t2", ranked.first().track.id)
    }
}
