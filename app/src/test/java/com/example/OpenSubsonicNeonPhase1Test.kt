package com.example

import com.example.data.local.MediaSourceEntity
import com.example.data.local.SourceType
import com.example.source.opensubsonic.OpenSubsonicAuthSigner
import com.example.source.opensubsonic.OpenSubsonicClient
import com.example.source.opensubsonic.OpenSubsonicException
import com.example.source.opensubsonic.OpenSubsonicJsonParser
import com.example.source.opensubsonic.OpenSubsonicSong
import com.example.source.opensubsonic.OpenSubsonicTrackMapper
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OpenSubsonicNeonPhase1Test {

    @Test
    fun rewriteEndpointBaseUrlRotatesCloudflareTunnelPreservingRestPathAndRawFormat() {
        val oldBase = "https://old-alpha.trycloudflare.com"
        val newBase = "https://new-beta.trycloudflare.com"

        val oldStream = "https://old-alpha.trycloudflare.com/rest/stream?id=neon-42&format=raw&v=1.16.1&c=PureBit"
        val rewrittenStream = OpenSubsonicAuthSigner.rewriteEndpointBaseUrl(oldStream, oldBase, newBase)
        assertEquals(
            "https://new-beta.trycloudflare.com/rest/stream?id=neon-42&format=raw&v=1.16.1&c=PureBit",
            rewrittenStream
        )

        // Subpath + custom port -> root HTTPS tunnel
        val oldSubBase = "http://192.168.1.50:4533/music"
        val oldArt = "http://192.168.1.50:4533/music/rest/getCoverArt?id=al-9&size=600&v=1.16.1&c=PureBit&t=leaked&s=salt"
        val rewrittenArt = OpenSubsonicAuthSigner.rewriteEndpointBaseUrl(oldArt, oldSubBase, newBase)
        assertEquals(
            "https://new-beta.trycloudflare.com/rest/getCoverArt?id=al-9&size=600&v=1.16.1&c=PureBit",
            rewrittenArt
        )
        assertFalse(rewrittenArt.contains("leaked"))

        // Local file or unrelated external URL MUST remain untouched
        val localArt = "/data/user/0/com.example/files/artwork/cover.jpg"
        assertEquals(localArt, OpenSubsonicAuthSigner.rewriteEndpointBaseUrl(localArt, oldBase, newBase))
        val unrelated = "https://other-host.example.com/rest/getCoverArt?id=1"
        assertEquals(unrelated, OpenSubsonicAuthSigner.rewriteEndpointBaseUrl(unrelated, oldBase, newBase))
    }

    @Test
    fun planTrackUrlRewritePreservesTrackIdsAndSourceIdContinuity() {
        val oldUrl = "https://session-1.trycloudflare.com"
        val newUrl = "https://session-2.trycloudflare.com/bridge"
        val stableSourceId = OpenSubsonicTrackMapper.sourceIdFor(oldUrl)
        val source = MediaSourceEntity(
            id = stableSourceId,
            type = SourceType.OPENSUBSONIC,
            name = "Neon Archive",
            rootUri = oldUrl
        )
        val song = OpenSubsonicSong(
            id = "track-777",
            title = "Midnight Jazz",
            album = "Studio Tape",
            artist = "Neon Quartet",
            suffix = "flac",
            bitDepth = 24,
            sampleRateHz = 96_000,
            coverArtId = "cov-777"
        )
        val originalTrack = OpenSubsonicTrackMapper.mapSongToTrackEntity(source, song, nowMs = 1_000L)
        val rewrites = OpenSubsonicTrackMapper.planTrackUrlRewrite(
            tracks = listOf(originalTrack),
            oldBaseUrl = oldUrl,
            newBaseUrl = newUrl
        )

        assertEquals(1, rewrites.size)
        val entry = rewrites.first()
        // TrackEntity.id MUST stay identical so DownloadEntity, playlists, and Vault links never break
        assertEquals(originalTrack.id, entry.trackId)
        assertEquals(OpenSubsonicTrackMapper.trackIdFor(stableSourceId, "track-777"), entry.trackId)
        assertTrue(entry.streamUri.startsWith("https://session-2.trycloudflare.com/bridge/rest/stream"))
        assertTrue(entry.streamUri.contains("id=track-777"))
        assertTrue(entry.streamUri.contains("format=raw"))
        assertTrue(entry.artworkPath.orEmpty().startsWith("https://session-2.trycloudflare.com/bridge/rest/getCoverArt"))

        // No-op when URL did not change
        val sameRewrites = OpenSubsonicTrackMapper.planTrackUrlRewrite(
            tracks = listOf(originalTrack),
            oldBaseUrl = oldUrl,
            newBaseUrl = "$oldUrl/"
        )
        assertTrue(sameRewrites.isEmpty())
    }

    @Test
    fun parseDiscoveryWebUrlExtractsAndNormalizesValidHttpsAndRejectsInvalidPayloads() {
        val validJson = """{"status":"online","web_url":"https://neon-live.trycloudflare.com/rest/ping"}"""
        assertEquals(
            "https://neon-live.trycloudflare.com",
            OpenSubsonicJsonParser.parseDiscoveryWebUrl(validJson)
        )

        val missingError = runCatching {
            OpenSubsonicJsonParser.parseDiscoveryWebUrl("""{"status":"online"}""")
        }.exceptionOrNull()
        assertTrue(missingError is OpenSubsonicException)

        val badSchemeError = runCatching {
            OpenSubsonicJsonParser.parseDiscoveryWebUrl("""{"web_url":"file:///etc/passwd"}""")
        }.exceptionOrNull()
        assertTrue(badSchemeError is OpenSubsonicException)
    }

    @Test
    fun validateDiscoveryUrlAcceptsPrivateGistAndRejectsForbiddenSchemes() {
        val gist = "https://gist.githubusercontent.com/user/abc123/raw/neon_tunnel.json"
        assertEquals(gist, OpenSubsonicAuthSigner.validateDiscoveryUrl(gist))

        val strippedCreds = OpenSubsonicAuthSigner.validateDiscoveryUrl("https://u:p@example.com/status.json")
        assertEquals("https://example.com/status.json", strippedCreds)

        val forbidden = runCatching {
            OpenSubsonicAuthSigner.validateDiscoveryUrl("javascript:alert(1)")
        }.exceptionOrNull()
        assertTrue(forbidden is IllegalArgumentException)
    }

    @Test
    fun resolveDiscoveryWebUrlPerformsUnauthenticatedGetAndEnforcesSizeCap() = runBlocking {
        var capturedUrl: String? = null
        val okClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                capturedUrl = req.url.toString()
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"web_url":"https://fresh-neon.trycloudflare.com/"}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val client = OpenSubsonicClient(okClient)
        val resolved = client.resolveDiscoveryWebUrl("https://gist.githubusercontent.com/neon/status.json")
        assertEquals("https://fresh-neon.trycloudflare.com", resolved)

        val sent = capturedUrl.orEmpty()
        assertFalse(sent.contains("apiKey="))
        assertFalse(sent.contains("&t="))
        assertFalse(sent.contains("&s="))
        assertFalse(sent.contains("&p="))
        assertNull(okhttp3.HttpUrl.Builder().scheme("https").host("example.com").build().queryParameter("t"))

        // Oversized (>64 KB) discovery payload MUST be rejected
        val oversizedBody = "a".repeat(70_000)
        val oversizedClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(oversizedBody.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val capError = runCatching {
            OpenSubsonicClient(oversizedClient).resolveDiscoveryWebUrl("https://gist.githubusercontent.com/neon/huge.json")
        }.exceptionOrNull()
        assertTrue(capError is OpenSubsonicException)
    }
}
