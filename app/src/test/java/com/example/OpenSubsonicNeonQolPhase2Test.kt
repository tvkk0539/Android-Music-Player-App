package com.example

import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.local.TrackWithDownload
import com.example.ui.screens.AlbumEditionBadgeParser
import com.example.ui.screens.deriveAlbumsFromTracks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for Neon Archive QoL Phase 2:
 * - [AlbumEditionBadgeParser] clean extraction of `[Provider · Quality]` edition tags
 * - Zero false positives on standard Navidrome / Gonic / local bracketed album titles
 * - Strict multi-platform & multi-quality edition non-merging in [deriveAlbumsFromTracks]
 * - Full search compatibility across base title, provider, and quality specs
 */
class OpenSubsonicNeonQolPhase2Test {

    @Test
    fun parsesAllPrimaryNeonArchiveProviderAndQualityVariants() {
        val cases = listOf(
            Triple(
                "Discovery [Qobuz · 24B/96kHz FLAC]",
                "Discovery",
                "Qobuz · 24B/96kHz FLAC"
            ),
            Triple(
                "Random Access Memories [Amazon · 24B/48kHz FLAC]",
                "Random Access Memories",
                "Amazon · 24B/48kHz FLAC"
            ),
            Triple(
                "Midnights [Apple · E-AC-3]",
                "Midnights",
                "Apple · E-AC-3"
            ),
            Triple(
                "Aja [Tidal · 16B/44.1kHz FLAC]",
                "Aja",
                "Tidal · 16B/44.1kHz FLAC"
            ),
            Triple(
                "Blue [Deezer · 16B/44.1kHz FLAC]",
                "Blue",
                "Deezer · 16B/44.1kHz FLAC"
            )
        )

        cases.forEach { (raw, expectedBase, expectedPill) ->
            val parsed = AlbumEditionBadgeParser.parse(raw)
            assertTrue("Expected edition tag for $raw", parsed.hasEditionTag)
            assertEquals(expectedBase, parsed.baseTitle)
            assertEquals(expectedPill, parsed.pillLabel)
        }
    }

    @Test
    fun normalizesProviderCasingSeparatorsAndWhitespaceAndPreservesEarlierBrackets() {
        val bullet = AlbumEditionBadgeParser.parse("Alive 2007 [QOBUZ •  24B/96kHz   FLAC ]")
        assertTrue(bullet.hasEditionTag)
        assertEquals("Alive 2007", bullet.baseTitle)
        assertEquals("Qobuz", bullet.provider)
        assertEquals("24B/96kHz FLAC", bullet.qualitySpec)
        assertEquals("Qobuz · 24B/96kHz FLAC", bullet.pillLabel)

        val pipeAlias = AlbumEditionBadgeParser.parse("Homework [Deluxe Edition] [apple music | ALAC 24/96]")
        assertTrue(pipeAlias.hasEditionTag)
        assertEquals("Homework [Deluxe Edition]", pipeAlias.baseTitle)
        assertEquals("Apple", pipeAlias.provider)
        assertEquals("ALAC 24/96", pipeAlias.qualitySpec)

        val sacd = AlbumEditionBadgeParser.parse("Kind of Blue [sacd · DSD64]")
        assertTrue(sacd.hasEditionTag)
        assertEquals("Kind of Blue", sacd.baseTitle)
        assertEquals("SACD · DSD64", sacd.pillLabel)
    }

    @Test
    fun leavesStandardNavidromeGonicAndLocalBracketsCompletelyUntouched() {
        val nonEditionTitles = listOf(
            "Abbey Road [2019 Mix]",
            "Kind of Blue [Remastered]",
            "The Dark Side of the Moon [50th Anniversary · Remastered]",
            "Live at Massey Hall [1971]",
            "Discovery [Qobuz]",
            "Discovery [Qobuz · ]",
            "[Qobuz · 24B/96kHz FLAC]",
            "Discovery [Qobuz · [Nested]]",
            "Single / Unknown Album",
            ""
        )

        nonEditionTitles.forEach { raw ->
            val parsed = AlbumEditionBadgeParser.parse(raw)
            assertFalse("Unexpected edition tag parsed for '$raw'", parsed.hasEditionTag)
            assertNull(parsed.provider)
            assertNull(parsed.qualitySpec)
            assertNull(parsed.pillLabel)
            assertEquals(raw.trim(), parsed.baseTitle.trim())
        }
    }

    @Test
    fun multiPlatformAndMultiQualityEditionsNeverMergeAndRemainSearchable() {
        val qobuzTrack1 = sampleTrack(
            id = "os:src1:q1",
            album = "Random Access Memories [Qobuz · 24B/88.2kHz FLAC]",
            title = "Give Life Back to Music",
            bitDepth = 24,
            sampleRateHz = 88200,
            codec = "FLAC",
            isLossless = true,
            isHiRes = true
        )
        val qobuzTrack2 = sampleTrack(
            id = "os:src1:q2",
            album = "Random Access Memories [Qobuz · 24B/88.2kHz FLAC]",
            title = "The Game of Love",
            bitDepth = 24,
            sampleRateHz = 88200,
            codec = "FLAC",
            isLossless = true,
            isHiRes = true
        )
        val tidalTrack = sampleTrack(
            id = "os:src1:t1",
            album = "Random Access Memories [Tidal · 16B/44.1kHz FLAC]",
            title = "Give Life Back to Music",
            bitDepth = 16,
            sampleRateHz = 44100,
            codec = "FLAC",
            isLossless = true,
            isHiRes = false
        )
        val appleTrack = sampleTrack(
            id = "os:src1:a1",
            album = "Random Access Memories [Apple · E-AC-3]",
            title = "Give Life Back to Music",
            bitDepth = 16,
            sampleRateHz = 48000,
            codec = "E-AC-3",
            isLossless = false,
            isHiRes = false
        )

        val derivedAlbums = deriveAlbumsFromTracks(
            listOf(qobuzTrack1, qobuzTrack2, tidalTrack, appleTrack)
        )

        // All 3 editions stay strictly separate AlbumSummary groups
        assertEquals(3, derivedAlbums.size)
        assertEquals(3, derivedAlbums.map { it.album }.distinct().size)

        // Every edition displays the clean base title with its own distinct pill badge
        val parsedByRaw = derivedAlbums.associate { it.album to AlbumEditionBadgeParser.parse(it.album) }
        assertTrue(parsedByRaw.values.all { it.baseTitle == "Random Access Memories" })
        assertEquals(
            setOf("Qobuz · 24B/88.2kHz FLAC", "Tidal · 16B/44.1kHz FLAC", "Apple · E-AC-3"),
            parsedByRaw.values.mapNotNull { it.pillLabel }.toSet()
        )

        val qobuzSummary = derivedAlbums.first { it.album.contains("Qobuz") }
        assertEquals(2, qobuzSummary.trackCount)
        assertTrue(qobuzSummary.isHiRes)

        val appleSummary = derivedAlbums.first { it.album.contains("Apple") }
        assertEquals(1, appleSummary.trackCount)
        assertFalse(appleSummary.isLossless)

        // Raw album search matches base title, provider name, and codec/quality spec
        assertEquals(3, derivedAlbums.count { it.album.contains("Random Access", ignoreCase = true) })
        assertEquals(1, derivedAlbums.count { it.album.contains("Qobuz", ignoreCase = true) })
        assertEquals(1, derivedAlbums.count { it.album.contains("E-AC-3", ignoreCase = true) })
        assertEquals(1, derivedAlbums.count { it.album.contains("88.2kHz", ignoreCase = true) })
    }

    private fun sampleTrack(
        id: String,
        album: String,
        title: String,
        bitDepth: Int,
        sampleRateHz: Int,
        codec: String,
        isLossless: Boolean,
        isHiRes: Boolean
    ): TrackWithDownload = TrackWithDownload(
        track = TrackEntity(
            id = id,
            sourceId = "os_src_neon",
            sourceType = TrackOrigin.CLOUD,
            title = title,
            artist = "Daft Punk",
            album = album,
            albumArtist = "Daft Punk",
            trackNumber = 1,
            discNumber = 1,
            year = 2013,
            genre = "Electronic",
            durationMs = 274_000L,
            streamUri = "https://neon.example.test/rest/stream?id=$id&format=raw",
            relativePath = "/music/$id.flac",
            artworkPath = "https://neon.example.test/rest/getCoverArt?id=al-1",
            codec = codec,
            sampleRateHz = sampleRateHz,
            bitDepth = bitDepth,
            bitrateKbps = if (isLossless) 2800 else 768,
            channels = 2,
            fileSizeBytes = 42_000_000L,
            isLossless = isLossless,
            isHiRes = isHiRes,
            isFavorite = false
        ),
        download = null
    )
}
