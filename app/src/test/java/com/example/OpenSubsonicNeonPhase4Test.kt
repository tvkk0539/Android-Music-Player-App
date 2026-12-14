package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.MediaSourceEntity
import com.example.data.local.PureBitDatabase
import com.example.data.local.SourceType
import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.prefs.PureBitPreferences
import com.example.data.repo.PureBitRepository
import com.example.source.opensubsonic.OpenSubsonicAuthMode
import com.example.source.opensubsonic.OpenSubsonicClient
import com.example.source.opensubsonic.OpenSubsonicCredentials
import com.example.source.opensubsonic.OpenSubsonicException
import com.example.source.opensubsonic.OpenSubsonicPlaylistBadge
import com.example.source.opensubsonic.OpenSubsonicSong
import com.example.source.opensubsonic.OpenSubsonicSyncEngine
import com.example.source.opensubsonic.OpenSubsonicTrackMapper
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Phase 4 verification suite for Neon Archive OpenSubsonic upgrades:
 * - `/rest/star` & `/rest/unstar` execution, auth signing, and Subsonic protocol error handling
 * - Strict opt-in default-OFF guard on `OpenSubsonicSyncEngine.syncTrackStarToServer`
 * - Opt-in inbound favorite merge rules in `OpenSubsonicTrackMapper`
 * - `[Collection]` playlist badge classification (`OpenSubsonicPlaylistBadge`)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OpenSubsonicNeonPhase4Test {

    private val testCreds = OpenSubsonicCredentials(
        baseUrl = "https://neon-bridge.trycloudflare.com",
        username = "audiophile",
        secret = "s3cr3t-pass",
        authMode = OpenSubsonicAuthMode.SALTED_TOKEN,
        twoWayStarSyncEnabled = false
    )

    private fun buildInterceptedClient(
        recordedEndpoints: MutableList<Pair<String, String?>>,
        responseJson: String = """{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""
    ): OpenSubsonicClient {
        val interceptor = Interceptor { chain ->
            val req = chain.request()
            val endpoint = req.url.pathSegments.lastOrNull().orEmpty()
            recordedEndpoints.add(endpoint to req.url.queryParameter("id"))
            // Verify every star/unstar call is properly signed
            assertTrue("Expected auth token or apiKey", !req.url.queryParameter("t").isNullOrBlank())
            assertEquals("json", req.url.queryParameter("f"))
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(responseJson.toResponseBody("application/json".toMediaType()))
                .build()
        }
        return OpenSubsonicClient(
            OkHttpClient.Builder().addInterceptor(interceptor).build()
        )
    }

    @Test
    fun starAndUnstarEndpoints_signRequestsAndValidateSubsonicEnvelope() = runBlocking {
        val calls = CopyOnWriteArrayList<Pair<String, String?>>()
        val client = buildInterceptedClient(calls)

        client.star(testCreds, "song-777")
        client.unstar(testCreds, "song-777")

        assertEquals(listOf("star" to "song-777", "unstar" to "song-777"), calls)
    }

    @Test
    fun starSong_surfacesSubsonicPermissionErrorCleanly() = runBlocking {
        val calls = CopyOnWriteArrayList<Pair<String, String?>>()
        val errorJson = """
            {
              "subsonic-response": {
                "status": "failed",
                "version": "1.16.1",
                "error": { "code": 50, "message": "Read-only account" }
              }
            }
        """.trimIndent()
        val client = buildInterceptedClient(calls, responseJson = errorJson)

        try {
            client.starSong(testCreds, "song-999")
            fail("Expected OpenSubsonicException on Subsonic error code 50")
        } catch (e: OpenSubsonicException) {
            assertEquals(50, e.subsonicCode)
            assertTrue(e.message.orEmpty().contains("permission", ignoreCase = true))
        }
    }

    @Test
    fun syncTrackStarToServer_respectsDefaultOffGuardAndSyncsWhenOptedIn() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, PureBitDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val prefs = PureBitPreferences(context)
            val repo = PureBitRepository(db, prefs)
            val calls = CopyOnWriteArrayList<Pair<String, String?>>()
            val client = buildInterceptedClient(calls)
            val engine = OpenSubsonicSyncEngine(client, repo)

            val source = MediaSourceEntity(
                id = "opensubsonic_phase4_src",
                type = SourceType.OPENSUBSONIC,
                name = "Neon Archive",
                rootUri = testCreds.baseUrl
            )
            repo.upsertSource(source)

            // Default credentials have twoWayStarSyncEnabled = false
            prefs.saveOpenSubsonicCredentials(testCreds)

            val osTrack = TrackEntity(
                id = "trk_os_1",
                sourceId = source.id,
                sourceType = TrackOrigin.CLOUD,
                streamUri = "${testCreds.baseUrl}/rest/stream?id=song-42&format=raw",
                title = "Reference Master",
                artist = "Quartet",
                album = "Session"
            )
            val localTrack = TrackEntity(
                id = "trk_local_1",
                sourceId = "local_folder_1",
                sourceType = TrackOrigin.LOCAL,
                streamUri = "content://media/external/audio/1",
                title = "Local FLAC",
                artist = "Local Artist",
                album = "Local Album"
            )

            // 1. Default OFF: zero HTTP requests!
            val defaultOffRes = engine.syncTrackStarToServer(osTrack, starred = true)
            assertTrue(defaultOffRes.isSuccess)
            assertEquals(false, defaultOffRes.getOrNull())
            assertTrue("Expected zero network calls when opt-in toggle is OFF", calls.isEmpty())

            // 2. Enable opt-in Two-Way Star Sync via engine
            val enableRes = engine.setTwoWayStarSync(source, enabled = true)
            assertEquals(true, enableRes.getOrNull())

            // 3. Local track still never triggers OpenSubsonic traffic
            val localRes = engine.syncTrackStarToServer(localTrack, starred = true)
            assertEquals(false, localRes.getOrNull())
            assertTrue(calls.isEmpty())

            // 4. OpenSubsonic track now fires /rest/star and /rest/unstar cleanly
            val starRes = engine.syncTrackStarToServer(osTrack, starred = true)
            val unstarRes = engine.syncTrackStarToServer(osTrack, starred = false)
            assertEquals(true, starRes.getOrNull())
            assertEquals(true, unstarRes.getOrNull())
            assertEquals(listOf("star" to "song-42", "unstar" to "song-42"), calls)

            // 5. Turning it back OFF restores local-only behavior
            engine.setTwoWayStarSync(source, enabled = false)
            calls.clear()
            assertEquals(false, engine.syncTrackStarToServer(osTrack, starred = true).getOrNull())
            assertTrue(calls.isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun mapSongToTrackEntity_mergesServerStarredOnlyWhenOptedIn() {
        val source = MediaSourceEntity(
            id = "opensubsonic_star_merge",
            type = SourceType.OPENSUBSONIC,
            name = "Neon Archive",
            rootUri = "https://neon.example.com"
        )
        val starredSong = OpenSubsonicSong(
            id = "s-star-1",
            title = "Starred On Server",
            album = "Vault Album",
            artist = "Artist",
            suffix = "flac",
            isStarred = true
        )
        val unstarredSong = starredSong.copy(id = "s-star-2", isStarred = false)

        // Default OFF: server star does not alter local isFavorite
        val mappedDefault = OpenSubsonicTrackMapper.mapSongToTrackEntity(
            source = source,
            song = starredSong,
            prior = null,
            mergeServerStarred = false
        )
        assertFalse(mappedDefault.isFavorite)

        // Opt-in ON: server star activates local favorite
        val mappedOptIn = OpenSubsonicTrackMapper.mapSongToTrackEntity(
            source = source,
            song = starredSong,
            prior = null,
            mergeServerStarred = true
        )
        assertTrue(mappedOptIn.isFavorite)

        // Opt-in ON + prior local favorite: never silently drops existing local favorite
        val priorFav = OpenSubsonicTrackMapper.mapSongToTrackEntity(
            source = source,
            song = unstarredSong,
            prior = null,
            mergeServerStarred = false
        ).copy(isFavorite = true)
        val preservedFav = OpenSubsonicTrackMapper.mapSongToTrackEntity(
            source = source,
            song = unstarredSong,
            prior = priorFav,
            mergeServerStarred = true
        )
        assertTrue(preservedFav.isFavorite)
    }

    @Test
    fun playlistBadgeClassifier_identifiesAndStripsCollectionPrefixCleanly() {
        assertEquals(true to "Audiophile Reference", OpenSubsonicPlaylistBadge.classify("[Collection] Audiophile Reference"))
        assertEquals(true to "Late Night Jazz", OpenSubsonicPlaylistBadge.classify("[collection] - Late Night Jazz"))
        assertEquals(true to "Studio Masters", OpenSubsonicPlaylistBadge.classify("  [COLLECTION]: Studio Masters  "))
        assertEquals(true to "[Collection]", OpenSubsonicPlaylistBadge.classify("[Collection]"))

        assertEquals(false to "Daily Lossless Mix", OpenSubsonicPlaylistBadge.classify("Daily Lossless Mix"))
        assertEquals(false to "Best [Collection] Tracks", OpenSubsonicPlaylistBadge.classify("Best [Collection] Tracks"))
        assertEquals(false to "Untitled Playlist", OpenSubsonicPlaylistBadge.classify("   "))
    }
}
