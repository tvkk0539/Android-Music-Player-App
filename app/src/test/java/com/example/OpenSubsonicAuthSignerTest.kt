package com.example

import com.example.source.opensubsonic.OpenSubsonicAuthMode
import com.example.source.opensubsonic.OpenSubsonicAuthSigner
import com.example.source.opensubsonic.OpenSubsonicCredentials
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenSubsonicAuthSignerTest {

    @Test
    fun normalizeBaseUrlPreservesPortsAndSubpathsAndStripsRestSuffix() {
        assertEquals(
            "https://music.example.com",
            OpenSubsonicAuthSigner.normalizeBaseUrl("https://music.example.com/")
        )
        assertEquals(
            "http://192.168.1.40:4533",
            OpenSubsonicAuthSigner.normalizeBaseUrl("http://192.168.1.40:4533/rest/ping")
        )
        assertEquals(
            "https://nas.example.com/music",
            OpenSubsonicAuthSigner.normalizeBaseUrl("https://nas.example.com/music/rest/")
        )
        assertEquals(
            "https://navidrome.example.org",
            OpenSubsonicAuthSigner.normalizeBaseUrl("navidrome.example.org/")
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun normalizeBaseUrlRejectsForbiddenSchemes() {
        OpenSubsonicAuthSigner.normalizeBaseUrl("javascript:alert(1)")
    }

    @Test(expected = IllegalArgumentException::class)
    fun normalizeBaseUrlRejectsFileScheme() {
        OpenSubsonicAuthSigner.normalizeBaseUrl("file:///etc/passwd")
    }

    @Test
    fun computeSaltedTokenMatchesOfficialSubsonicSpecVector() {
        // Official Subsonic API documentation vector: md5("sesame" + "c19b2d")
        assertEquals(
            "26719a1196d2a940705a59634eb18eab",
            OpenSubsonicAuthSigner.computeSaltedToken("sesame", "c19b2d")
        )
    }

    @Test
    fun generateSaltProducesRandomAlphanumericSalts() {
        val s1 = OpenSubsonicAuthSigner.generateSalt()
        val s2 = OpenSubsonicAuthSigner.generateSalt()
        assertEquals(12, s1.length)
        assertTrue(s1.all { it in 'a'..'z' || it in '0'..'9' })
        assertNotEquals(s1, s2)
    }

    @Test
    fun signUrlSupportsSaltedTokenApiKeyAndLegacyHexModes() {
        val unsigned = OpenSubsonicAuthSigner.buildUnsignedStreamUrl(
            baseUrl = "https://music.example.com/sub",
            songId = "song-42"
        ).toHttpUrl()

        assertEquals("raw", unsigned.queryParameter("format"))
        assertFalse(OpenSubsonicAuthSigner.hasAuthParams(unsigned))

        val tokenSigned = OpenSubsonicAuthSigner.signUrl(
            url = unsigned,
            credentials = OpenSubsonicCredentials(
                baseUrl = "https://music.example.com/sub",
                username = "audiophile",
                secret = "sesame",
                authMode = OpenSubsonicAuthMode.SALTED_TOKEN
            ),
            saltOverride = "c19b2d"
        )
        assertEquals("audiophile", tokenSigned.queryParameter("u"))
        assertEquals("26719a1196d2a940705a59634eb18eab", tokenSigned.queryParameter("t"))
        assertEquals("c19b2d", tokenSigned.queryParameter("s"))
        assertNull(tokenSigned.queryParameter("p"))
        assertTrue(OpenSubsonicAuthSigner.hasAuthParams(tokenSigned))

        val apiKeySigned = OpenSubsonicAuthSigner.signUrl(
            url = tokenSigned,
            credentials = OpenSubsonicCredentials(
                baseUrl = "https://music.example.com/sub",
                username = "",
                secret = "os_key_xyz",
                authMode = OpenSubsonicAuthMode.API_KEY
            )
        )
        assertEquals("os_key_xyz", apiKeySigned.queryParameter("apiKey"))
        assertNull(apiKeySigned.queryParameter("t"))
        assertNull(apiKeySigned.queryParameter("s"))

        val legacySigned = OpenSubsonicAuthSigner.signUrl(
            url = unsigned,
            credentials = OpenSubsonicCredentials(
                baseUrl = "https://music.example.com/sub",
                username = "retro",
                secret = "abc",
                authMode = OpenSubsonicAuthMode.LEGACY_HEX_PASSWORD
            )
        )
        assertEquals("retro", legacySigned.queryParameter("u"))
        assertEquals("enc:616263", legacySigned.queryParameter("p"))
    }

    @Test
    fun matchesServerRestEndpointEnforcesStrictOriginAndRestPathBoundary() {
        val serverBase = "https://music.example.com/app"

        assertTrue(
            OpenSubsonicAuthSigner.matchesServerRestEndpoint(
                "https://music.example.com/app/rest/stream?id=123".toHttpUrl(),
                serverBase
            )
        )
        assertTrue(
            OpenSubsonicAuthSigner.matchesServerRestEndpoint(
                "https://music.example.com/app/rest/getCoverArt?id=al-1".toHttpUrl(),
                serverBase
            )
        )

        // Lookalike domain MUST NOT match (prevents credential leakage)
        assertFalse(
            OpenSubsonicAuthSigner.matchesServerRestEndpoint(
                "https://music.example.com.evil.net/app/rest/stream?id=123".toHttpUrl(),
                serverBase
            )
        )
        // Different port or scheme MUST NOT match
        assertFalse(
            OpenSubsonicAuthSigner.matchesServerRestEndpoint(
                "http://music.example.com/app/rest/stream?id=123".toHttpUrl(),
                serverBase
            )
        )
        assertFalse(
            OpenSubsonicAuthSigner.matchesServerRestEndpoint(
                "https://music.example.com:8443/app/rest/stream?id=123".toHttpUrl(),
                serverBase
            )
        )
        // Unrelated non-/rest/ path on same host MUST NOT match
        assertFalse(
            OpenSubsonicAuthSigner.matchesServerRestEndpoint(
                "https://music.example.com/app/public/file.flac".toHttpUrl(),
                serverBase
            )
        )
    }

    @Test
    fun redactUrlRemovesAllSensitiveAuthParametersWhilePreservingSongId() {
        val signed = "https://music.example.com/rest/stream?id=song-99&format=raw&u=user&t=deadbeef&s=salt123&apiKey=secret&p=enc:1234"
        val redacted = OpenSubsonicAuthSigner.redactUrl(signed)

        assertTrue(redacted.contains("id=song-99"))
        assertTrue(redacted.contains("format=raw"))
        assertFalse(redacted.contains("deadbeef"))
        assertFalse(redacted.contains("salt123"))
        assertFalse(redacted.contains("secret"))
        assertFalse(redacted.contains("enc:1234"))
        assertEquals("song-99", OpenSubsonicAuthSigner.extractSongIdFromUrl(redacted))
    }
}
