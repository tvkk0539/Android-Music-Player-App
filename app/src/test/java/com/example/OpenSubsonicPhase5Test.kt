package com.example

import com.example.data.local.MediaSourceEntity
import com.example.data.local.SourceType
import com.example.diagnostics.CrashReportManager
import com.example.source.opensubsonic.OpenSubsonicAuthSigner
import com.example.source.opensubsonic.OpenSubsonicSong
import com.example.source.opensubsonic.OpenSubsonicTrackMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenSubsonicPhase5Test {

    private val testSource = MediaSourceEntity(
        id = "opensubsonic_test_src",
        type = SourceType.OPENSUBSONIC,
        name = "Studio Navidrome",
        rootUri = "https://music.example.com/sub"
    )

    @Test
    fun planPlaylistImportPreservesOrderDeduplicatesAndOnlyUpsertsMissingTracks() {
        val songA = OpenSubsonicSong(
            id = "s-101",
            title = "So What",
            album = "Kind of Blue",
            artist = "Miles Davis",
            suffix = "flac",
            bitDepth = 24,
            sampleRateHz = 96_000,
            coverArtId = "al-1"
        )
        val songB = OpenSubsonicSong(
            id = "s-102",
            title = "Freddie Freeloader",
            album = "Kind of Blue",
            artist = "Miles Davis",
            suffix = "flac",
            bitDepth = 24,
            sampleRateHz = 96_000,
            coverArtId = "al-1"
        )
        val songBlank = OpenSubsonicSong(
            id = "   ",
            title = "Broken Entry",
            album = "Unknown",
            artist = "Unknown"
        )

        val existingTrackA = OpenSubsonicTrackMapper.mapSongToTrackEntity(
            source = testSource,
            song = songA,
            nowMs = 1_000L
        )

        val plan = OpenSubsonicTrackMapper.planPlaylistImport(
            source = testSource,
            serverSongs = listOf(songB, songA, songB, songBlank),
            existingSourceTracks = listOf(existingTrackA),
            nowMs = 2_000L
        )

        val expectedIdA = OpenSubsonicTrackMapper.trackIdFor(testSource.id, "s-101")
        val expectedIdB = OpenSubsonicTrackMapper.trackIdFor(testSource.id, "s-102")

        assertEquals(listOf(expectedIdB, expectedIdA), plan.orderedTrackIds)
        assertEquals(1, plan.tracksToUpsert.size)
        val newlyMapped = plan.tracksToUpsert.first()
        assertEquals(expectedIdB, newlyMapped.id)
        assertTrue(newlyMapped.isLossless)
        assertTrue(newlyMapped.isHiRes)

        // Strict DB credential purity check: zero secrets in streamUri or artworkPath
        assertTrue(newlyMapped.streamUri.contains("id=s-102"))
        assertTrue(newlyMapped.streamUri.contains("format=raw"))
        assertFalse(newlyMapped.streamUri.contains("apiKey="))
        assertFalse(newlyMapped.streamUri.contains("&t="))
        assertFalse(newlyMapped.streamUri.contains("&s="))
        assertFalse(newlyMapped.streamUri.contains("&p="))
        assertFalse(newlyMapped.streamUri.contains("&u="))
        val art = newlyMapped.artworkPath.orEmpty()
        assertTrue(art.contains("/rest/getCoverArt"))
        assertFalse(art.contains("apiKey="))
        assertFalse(art.contains("&t="))
    }

    @Test
    fun crashReportSanitizerScrubsTokensHeadersAndUserinfoFromMultiLineStackTraces() {
        val rawStackTrace = """
            java.io.IOException: HTTP 401 on https://music.example.com/rest/stream?id=song-7&format=raw&u=alice&t=deadbeef1234&s=salt9999&apiKey=sk_live_secret
            Caused by: java.lang.SecurityException: Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.supersecret
                at com.example.source.opensubsonic.OpenSubsonicClient.fetch(OpenSubsonicClient.kt:88)
            Secondary mirror: https://bob:topsecretpass@nas.local:4533/dav/album.flac?p=enc:70617373
        """.trimIndent()

        val sanitized = CrashReportManager.sanitizeDiagnosticText(rawStackTrace)

        // Preserves diagnostic context & track identifiers
        assertTrue(sanitized.contains("HTTP 401"))
        assertTrue(sanitized.contains("id=song-7"))
        assertTrue(sanitized.contains("format=raw"))
        assertTrue(sanitized.contains("OpenSubsonicClient.kt:88"))
        assertTrue(sanitized.contains("https://nas.local:4533/dav/album.flac"))

        // Scrubs every credential & token
        assertFalse(sanitized.contains("deadbeef1234"))
        assertFalse(sanitized.contains("salt9999"))
        assertFalse(sanitized.contains("sk_live_secret"))
        assertFalse(sanitized.contains("alice"))
        assertFalse(sanitized.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse(sanitized.contains("topsecretpass"))
        assertFalse(sanitized.contains("enc:70617373"))
        assertTrue(sanitized.contains("Authorization: Bearer [REDACTED]"))
    }

    @Test
    fun redactUrlScrubsFreeformHttpErrorMessagesAndBasicAuthHeaders() {
        val errorMsg = "Request failed for https://audio.home.lan:4533/rest/getLyricsBySongId?id=42&u=admin&t=998877&s=abc123; Authorization: Basic dXNlcjpwYXNz"
        val redacted = OpenSubsonicAuthSigner.redactUrl(errorMsg)

        assertTrue(redacted.contains("id=42"))
        assertFalse(redacted.contains("998877"))
        assertFalse(redacted.contains("abc123"))
        assertFalse(redacted.contains("admin"))
        assertFalse(redacted.contains("dXNlcjpwYXNz"))
        assertTrue(redacted.contains("Authorization: Basic [REDACTED]"))
    }
}
