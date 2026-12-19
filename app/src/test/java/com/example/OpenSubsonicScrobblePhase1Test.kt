package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.MediaSourceEntity
import com.example.data.local.PureBitDatabase
import com.example.data.local.SourceType
import com.example.data.prefs.PureBitPreferences
import com.example.data.repo.PureBitRepository
import com.example.source.opensubsonic.OpenSubsonicAuthMode
import com.example.source.opensubsonic.OpenSubsonicClient
import com.example.source.opensubsonic.OpenSubsonicCredentials
import com.example.source.opensubsonic.OpenSubsonicException
import com.example.source.opensubsonic.PendingOpenSubsonicScrobble
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Phase 1 verification suite for OpenSubsonic Play History / Scrobble Sync (`/rest/scrobble`):
 * - `OpenSubsonicCredentials.scrobbleSyncEnabled` (`"sc"`) defaults to `false`, round-trips cleanly,
 *   and survives in-place URL migration independently of `twoWayStarSyncEnabled`.
 * - Chronological DataStore pending scrobble outbox keyed by immutable `sourceId`:
 *   exact & 15s-window deduplication, repeat-play preservation, 500-entry oldest-pruning cap,
 *   targeted exact-timestamp removal, URL-rotation survival, and `deleteSource` cleanup.
 * - `OpenSubsonicClient.scrobble` exact `/rest/scrobble` query parameters, auth signing,
 *   envelope error propagation, blank-ID validation, and credential-redacted error reporting.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OpenSubsonicScrobblePhase1Test {

    private data class RecordedRequest(
        val endpoint: String,
        val id: String?,
        val submission: String?,
        val time: String?,
        val format: String?,
        val hasToken: Boolean,
        val hasSalt: Boolean,
        val hasApiKey: Boolean
    )

    private fun jsonResponse(request: okhttp3.Request, body: String, code: Int = 200): Response {
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "Error")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()
    }

    @Test
    fun credentials_scrobbleFlagDefaultsFalse_roundTripsAndSurvivesUrlMigration() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PureBitPreferences(context)

        val defaultCreds = OpenSubsonicCredentials(
            baseUrl = "https://scrobble-default.example.com",
            username = "listener",
            secret = "pw-123"
        )
        assertFalse(defaultCreds.scrobbleSyncEnabled)

        prefs.saveOpenSubsonicCredentials(defaultCreds)
        prefs.preloadAuthCache()
        val loadedDefault = prefs.getCachedOpenSubsonicCredentialsByBaseUrl(defaultCreds.baseUrl)
        assertNotNull(loadedDefault)
        assertFalse(loadedDefault!!.scrobbleSyncEnabled)
        assertFalse(loadedDefault.twoWayStarSyncEnabled)

        val enabledCreds = defaultCreds.copy(
            twoWayStarSyncEnabled = false,
            scrobbleSyncEnabled = true
        )
        prefs.saveOpenSubsonicCredentials(enabledCreds)
        prefs.preloadAuthCache()
        val loadedEnabled = prefs.getCachedOpenSubsonicCredentialsByBaseUrl(defaultCreds.baseUrl)
        assertNotNull(loadedEnabled)
        assertTrue(loadedEnabled!!.scrobbleSyncEnabled)
        assertFalse(loadedEnabled.twoWayStarSyncEnabled)

        val rotatedUrl = "https://scrobble-rotated.trycloudflare.com"
        prefs.migrateOpenSubsonicCredentials(
            oldBaseUrl = defaultCreds.baseUrl,
            newCredentials = loadedEnabled.copy(baseUrl = rotatedUrl)
        )
        prefs.preloadAuthCache()
        val loadedRotated = prefs.getCachedOpenSubsonicCredentialsByBaseUrl(rotatedUrl)
        assertNotNull(loadedRotated)
        assertTrue(loadedRotated!!.scrobbleSyncEnabled)
        assertFalse(loadedRotated.twoWayStarSyncEnabled)

        // Cleanup
        prefs.removeOpenSubsonicCredentials(rotatedUrl)
    }

    @Test
    fun scrobbleOutbox_dedupesWithin15Seconds_preservesRepeatsAndSortsChronologically() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PureBitPreferences(context)
        val srcA = "opensubsonic_sc_dedupe_a"
        val srcB = "opensubsonic_sc_dedupe_b"
        prefs.clearPendingOpenSubsonicScrobblesForSource(srcA)
        prefs.clearPendingOpenSubsonicScrobblesForSource(srcB)

        val t0 = 1_760_000_000_000L
        try {
            // Blank entries safely ignored
            prefs.enqueuePendingOpenSubsonicScrobble(PendingOpenSubsonicScrobble("  ", "song-1", t0))
            prefs.enqueuePendingOpenSubsonicScrobble(PendingOpenSubsonicScrobble(srcA, "", t0))

            // Base play
            prefs.enqueuePendingOpenSubsonicScrobble(PendingOpenSubsonicScrobble(srcA, "song-1", t0))
            // Exact duplicate -> ignored
            prefs.enqueuePendingOpenSubsonicScrobble(PendingOpenSubsonicScrobble(srcA, "song-1", t0))
            // Within +15s boundary -> ignored
            prefs.enqueuePendingOpenSubsonicScrobble(PendingOpenSubsonicScrobble(srcA, "song-1", t0 + 15_000L))
            // Within -15s boundary -> ignored
            prefs.enqueuePendingOpenSubsonicScrobble(PendingOpenSubsonicScrobble(srcA, "song-1", t0 - 15_000L))
            // Different song within 15s -> preserved (inserted earlier to verify chronological sort)
            prefs.enqueuePendingOpenSubsonicScrobble(PendingOpenSubsonicScrobble(srcA, "song-2", t0 - 5_000L))
            // Different source same song same timestamp -> preserved
            prefs.enqueuePendingOpenSubsonicScrobble(PendingOpenSubsonicScrobble(srcB, "song-1", t0))
            // Just outside 15s window -> legitimate repeat preserved
            prefs.enqueuePendingOpenSubsonicScrobble(PendingOpenSubsonicScrobble(srcA, "song-1", t0 + 15_001L))
            // Repeat listen minutes later -> preserved
            prefs.enqueuePendingOpenSubsonicScrobble(PendingOpenSubsonicScrobble(srcA, "song-1", t0 + 240_000L))

            val listA = prefs.getPendingOpenSubsonicScrobbles(srcA)
            assertEquals(4, listA.size)
            assertEquals(4, prefs.getPendingOpenSubsonicScrobbleCount(srcA))
            assertEquals(
                listOf(
                    PendingOpenSubsonicScrobble(srcA, "song-2", t0 - 5_000L),
                    PendingOpenSubsonicScrobble(srcA, "song-1", t0),
                    PendingOpenSubsonicScrobble(srcA, "song-1", t0 + 15_001L),
                    PendingOpenSubsonicScrobble(srcA, "song-1", t0 + 240_000L)
                ),
                listA
            )

            // Targeted removal removes ONLY exact (sourceId, songId, playedAtMs)
            prefs.removePendingOpenSubsonicScrobble(srcA, "song-1", t0)
            val afterRemove = prefs.getPendingOpenSubsonicScrobbles(srcA)
            assertEquals(3, afterRemove.size)
            assertTrue(afterRemove.any { it.songId == "song-1" && it.playedAtMs == t0 + 15_001L })
            assertTrue(afterRemove.any { it.songId == "song-1" && it.playedAtMs == t0 + 240_000L })

            // Other source untouched
            assertEquals(listOf(PendingOpenSubsonicScrobble(srcB, "song-1", t0)), prefs.getPendingOpenSubsonicScrobbles(srcB))
        } finally {
            prefs.clearPendingOpenSubsonicScrobblesForSource(srcA)
            prefs.clearPendingOpenSubsonicScrobblesForSource(srcB)
        }
    }

    @Test
    fun scrobbleOutbox_enforces500CapByPruningOldestEntries() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PureBitPreferences(context)
        val sourceId = "opensubsonic_sc_cap_500"
        prefs.clearPendingOpenSubsonicScrobblesForSource(sourceId)

        val baseTs = 1_760_001_000_000L
        try {
            // Insert 520 unique plays spaced 60s apart
            for (i in 0 until 520) {
                prefs.enqueuePendingOpenSubsonicScrobble(
                    PendingOpenSubsonicScrobble(
                        sourceId = sourceId,
                        songId = "song-$i",
                        playedAtMs = baseTs + i * 60_000L
                    )
                )
            }

            val stored = prefs.getPendingOpenSubsonicScrobbles(sourceId)
            assertEquals(500, stored.size)
            // Oldest 20 (song-0..song-19) pruned, newest 500 (song-20..song-519) preserved chronologically
            assertEquals("song-20", stored.first().songId)
            assertEquals(baseTs + 20 * 60_000L, stored.first().playedAtMs)
            assertEquals("song-519", stored.last().songId)
            assertEquals(baseTs + 519 * 60_000L, stored.last().playedAtMs)
        } finally {
            prefs.clearPendingOpenSubsonicScrobblesForSource(sourceId)
        }
    }

    @Test
    fun scrobbleOutbox_survivesUrlRotation_andIsClearedByDeleteSource() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, PureBitDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefs = PureBitPreferences(context)
        val repo = PureBitRepository(db, prefs)

        val oldUrl = "https://old-scrobble.trycloudflare.com"
        val newUrl = "https://new-scrobble.trycloudflare.com"
        val deletedSourceId = "opensubsonic_sc_del_a"
        val survivingSourceId = "opensubsonic_sc_del_b"
        prefs.clearPendingOpenSubsonicScrobblesForSource(deletedSourceId)
        prefs.clearPendingOpenSubsonicScrobblesForSource(survivingSourceId)

        try {
            val sourceA = MediaSourceEntity(
                id = deletedSourceId,
                type = SourceType.OPENSUBSONIC,
                name = "Neon Archive A",
                rootUri = oldUrl
            )
            repo.upsertSource(sourceA)
            prefs.saveOpenSubsonicCredentials(
                OpenSubsonicCredentials(
                    baseUrl = oldUrl,
                    username = "u",
                    secret = "p",
                    scrobbleSyncEnabled = true
                )
            )
            val entryA = PendingOpenSubsonicScrobble(deletedSourceId, "s-a", 1_760_002_000_000L)
            val entryB = PendingOpenSubsonicScrobble(survivingSourceId, "s-b", 1_760_002_060_000L)
            prefs.enqueuePendingOpenSubsonicScrobble(entryA)
            prefs.enqueuePendingOpenSubsonicScrobble(entryB)

            // Rotating URL preserves queued scrobbles keyed by immutable sourceId
            prefs.migrateOpenSubsonicCredentials(
                oldBaseUrl = oldUrl,
                newCredentials = OpenSubsonicCredentials(
                    baseUrl = newUrl,
                    username = "u",
                    secret = "p",
                    scrobbleSyncEnabled = true
                )
            )
            assertEquals(listOf(entryA), prefs.getPendingOpenSubsonicScrobbles(deletedSourceId))

            // Deleting source A clears its queued scrobbles without touching source B
            repo.deleteSource(sourceA.copy(rootUri = newUrl))
            assertEquals(0, prefs.getPendingOpenSubsonicScrobbleCount(deletedSourceId))
            assertEquals(listOf(entryB), prefs.getPendingOpenSubsonicScrobbles(survivingSourceId))
        } finally {
            prefs.clearPendingOpenSubsonicScrobblesForSource(deletedSourceId)
            prefs.clearPendingOpenSubsonicScrobblesForSource(survivingSourceId)
            prefs.removeOpenSubsonicCredentials(oldUrl)
            prefs.removeOpenSubsonicCredentials(newUrl)
            db.close()
        }
    }

    @Test
    fun clientScrobble_sendsExactQueryParams_validatesBlankId_andPreservesErrorCodes() = runBlocking {
        val recorded = CopyOnWriteArrayList<RecordedRequest>()
        var nextBody = """{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""
        var shouldThrowIo = false

        val interceptor = Interceptor { chain ->
            val req = chain.request()
            val url = req.url
            recorded.add(
                RecordedRequest(
                    endpoint = url.pathSegments.lastOrNull().orEmpty(),
                    id = url.queryParameter("id"),
                    submission = url.queryParameter("submission"),
                    time = url.queryParameter("time"),
                    format = url.queryParameter("f"),
                    hasToken = !url.queryParameter("t").isNullOrBlank(),
                    hasSalt = !url.queryParameter("s").isNullOrBlank(),
                    hasApiKey = !url.queryParameter("apiKey").isNullOrBlank()
                )
            )
            if (shouldThrowIo) {
                throw IOException("Connection reset while calling ${url}")
            }
            jsonResponse(req, nextBody)
        }

        val client = OpenSubsonicClient(OkHttpClient.Builder().addInterceptor(interceptor).build())
        val creds = OpenSubsonicCredentials(
            baseUrl = "https://neon.example.com/",
            username = "audiophile",
            secret = "super-secret-pw",
            authMode = OpenSubsonicAuthMode.SALTED_TOKEN,
            scrobbleSyncEnabled = true
        )

        // 1. Completed submission with UTC epoch timeMs
        val playedAt = 1_760_005_123_456L
        client.scrobble(creds, "  song-42  ", submission = true, timeMs = playedAt)

        // 2. Now Playing ping without timeMs
        client.scrobble(creds, "song-42", submission = false, timeMs = null)

        // 3. Non-positive timeMs omitted cleanly
        client.scrobble(creds, "song-43", submission = true, timeMs = 0L)

        assertEquals(3, recorded.size)
        assertEquals("scrobble", recorded[0].endpoint)
        assertEquals("song-42", recorded[0].id)
        assertEquals("true", recorded[0].submission)
        assertEquals(playedAt.toString(), recorded[0].time)
        assertEquals("json", recorded[0].format)
        assertTrue(recorded[0].hasToken && recorded[0].hasSalt)

        assertEquals("scrobble", recorded[1].endpoint)
        assertEquals("song-42", recorded[1].id)
        assertEquals("false", recorded[1].submission)
        assertEquals(null, recorded[1].time)

        assertEquals("scrobble", recorded[2].endpoint)
        assertEquals("song-43", recorded[2].id)
        assertEquals("true", recorded[2].submission)
        assertEquals(null, recorded[2].time)

        // 4. Blank song ID rejected before network call
        try {
            client.scrobble(creds, "   ", submission = true, timeMs = playedAt)
            fail("Expected IllegalArgumentException for blank songId")
        } catch (_: IllegalArgumentException) {
            assertEquals(3, recorded.size)
        }

        // 5. Protocol error code preserved (e.g., 70 = item not found)
        nextBody = """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":70,"message":"Song not found"}}}"""
        try {
            client.scrobble(creds, "missing-99", submission = true, timeMs = playedAt)
            fail("Expected OpenSubsonicException for Subsonic error code 70")
        } catch (e: OpenSubsonicException) {
            assertEquals(70, e.subsonicCode)
        }

        // 6. Transport failure redacts tokens/salts from message
        shouldThrowIo = true
        try {
            client.scrobble(creds, "song-offline", submission = true, timeMs = playedAt)
            fail("Expected OpenSubsonicException on IOException")
        } catch (e: OpenSubsonicException) {
            val msg = e.message.orEmpty()
            assertFalse("Secret/token leaked in error: $msg", msg.contains("super-secret-pw"))
            assertFalse("Salt param leaked in error: $msg", msg.contains("&s="))
        }
    }
}
