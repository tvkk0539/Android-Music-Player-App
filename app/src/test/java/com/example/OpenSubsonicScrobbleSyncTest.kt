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
import com.example.source.opensubsonic.OpenSubsonicScrobbleOutcome
import com.example.source.opensubsonic.OpenSubsonicSyncEngine
import com.example.source.opensubsonic.OpenSubsonicTrackMapper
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Phase 2 Robolectric verification suite for [OpenSubsonicSyncEngine] scrobble orchestration:
 * - Default-OFF opt-in safety & non-OpenSubsonic track skip
 * - Offline-cache OpenSubsonic track ID extraction & live submission
 * - Transient failure offline queueing preserving `playedAtMs`
 * - Permanent Subsonic error codes (`0`, `10`, `50`, `70`) dropped without queuing forever
 * - Best-effort `sendNowPlayingIfEnabled` NEVER enqueues into the offline outbox on failure
 * - Chronological `replayPendingScrobbles` (inside `syncExistingSource` & directly) surviving URL rotation
 * - `inspectServer` populates `scrobbleSyncEnabled` & `pendingScrobbleOutboxCount`
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OpenSubsonicScrobbleSyncTest {

    private data class ScrobbleCall(
        val host: String,
        val endpoint: String,
        val songId: String?,
        val submission: String?,
        val timeMs: String?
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

    private fun openSubsonicTrack(
        sourceId: String,
        baseUrl: String,
        songId: String,
        title: String = "Track $songId"
    ) = TrackEntity(
        id = OpenSubsonicTrackMapper.trackIdFor(sourceId, songId),
        sourceId = sourceId,
        sourceType = TrackOrigin.CLOUD,
        streamUri = "$baseUrl/rest/stream?id=$songId&format=raw",
        title = title,
        artist = "Artist",
        album = "Album",
        codec = "FLAC",
        isLossless = true
    )

    @Test
    fun submitAndNowPlaying_respectOptInFlagAndIgnoreNonOpenSubsonicTracks() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, PureBitDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefs = PureBitPreferences(context)
        val sourceId = "opensubsonic_sc_p2_optin"
        val baseUrl = "https://sc-optin.example.com"
        try {
            prefs.clearPendingOpenSubsonicScrobblesForSource(sourceId)
            val repo = PureBitRepository(db, prefs)
            val calls = CopyOnWriteArrayList<ScrobbleCall>()
            val client = OpenSubsonicClient(
                OkHttpClient.Builder().addInterceptor { chain ->
                    val req = chain.request()
                    calls.add(
                        ScrobbleCall(
                            host = req.url.host,
                            endpoint = req.url.pathSegments.lastOrNull().orEmpty(),
                            songId = req.url.queryParameter("id"),
                            submission = req.url.queryParameter("submission"),
                            timeMs = req.url.queryParameter("time")
                        )
                    )
                    jsonResponse(req, """{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")
                }.build()
            )
            val engine = OpenSubsonicSyncEngine(client, repo)

            val source = MediaSourceEntity(
                id = sourceId,
                type = SourceType.OPENSUBSONIC,
                name = "Neon Archive",
                rootUri = baseUrl
            )
            repo.upsertSource(source)
            prefs.saveOpenSubsonicCredentials(
                OpenSubsonicCredentials(
                    baseUrl = baseUrl,
                    username = "u",
                    secret = "p",
                    scrobbleSyncEnabled = false
                )
            )

            val osTrack = openSubsonicTrack(sourceId, baseUrl, "song-101")
            val localTrack = TrackEntity(
                id = "local_only_1",
                sourceId = "local_src",
                sourceType = TrackOrigin.LOCAL,
                streamUri = "content://local/music/1.flac",
                title = "Local FLAC",
                artist = "Local Artist",
                album = "Local Album"
            )

            // Default OFF -> skipped, zero network calls, zero outbox entries
            assertEquals(
                OpenSubsonicScrobbleOutcome.SKIPPED_DISABLED,
                engine.submitTrackScrobbleWithOutbox(osTrack, 1_760_010_000_000L).getOrThrow()
            )
            engine.sendNowPlayingIfEnabled(osTrack)
            assertTrue(calls.isEmpty())
            assertEquals(0, prefs.getPendingOpenSubsonicScrobbleCount(sourceId))

            // Enable via setScrobbleSync -> local track still skipped, OpenSubsonic track succeeds
            assertTrue(engine.setScrobbleSync(source, true).getOrThrow())
            assertEquals(
                OpenSubsonicScrobbleOutcome.SKIPPED_DISABLED,
                engine.submitTrackScrobbleWithOutbox(localTrack, 1_760_010_010_000L).getOrThrow()
            )
            engine.sendNowPlayingIfEnabled(localTrack)
            assertTrue(calls.isEmpty())

            engine.sendNowPlayingIfEnabled(osTrack)
            assertEquals(
                OpenSubsonicScrobbleOutcome.SUBMITTED_NOW,
                engine.submitTrackScrobbleWithOutbox(osTrack, 1_760_010_020_000L).getOrThrow()
            )
            assertEquals(
                listOf(
                    ScrobbleCall("sc-optin.example.com", "scrobble", "song-101", "false", null),
                    ScrobbleCall("sc-optin.example.com", "scrobble", "song-101", "true", "1760010020000")
                ),
                calls
            )
        } finally {
            prefs.clearPendingOpenSubsonicScrobblesForSource(sourceId)
            prefs.removeOpenSubsonicCredentials(baseUrl)
            db.close()
        }
    }

    @Test
    fun offlineFailureQueuesSubmission_neverQueuesNowPlaying_andDropsPermanentErrorCodes() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, PureBitDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefs = PureBitPreferences(context)
        val sourceId = "opensubsonic_sc_p2_errs"
        val baseUrl = "https://sc-errs.example.com"
        try {
            prefs.clearPendingOpenSubsonicScrobblesForSource(sourceId)
            val repo = PureBitRepository(db, prefs)
            var nextErrorCode: Int? = null
            var throwNetwork = true

            val client = OpenSubsonicClient(
                OkHttpClient.Builder().addInterceptor { chain ->
                    val req = chain.request()
                    if (throwNetwork) {
                        throw IOException("Server offline")
                    }
                    val code = nextErrorCode
                    if (code != null) {
                        jsonResponse(
                            req,
                            """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"err"}}}"""
                        )
                    } else {
                        jsonResponse(req, """{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")
                    }
                }.build()
            )
            val engine = OpenSubsonicSyncEngine(client, repo)
            val source = MediaSourceEntity(
                id = sourceId,
                type = SourceType.OPENSUBSONIC,
                name = "Neon Archive",
                rootUri = baseUrl
            )
            repo.upsertSource(source)
            prefs.saveOpenSubsonicCredentials(
                OpenSubsonicCredentials(
                    baseUrl = baseUrl,
                    username = "u",
                    secret = "p",
                    scrobbleSyncEnabled = true
                )
            )

            val track = openSubsonicTrack(sourceId, baseUrl, "song-offline-1")
            val tOffline = 1_760_020_000_000L

            // Now Playing ping when offline MUST NOT queue into outbox
            engine.sendNowPlayingIfEnabled(track)
            assertEquals(0, prefs.getPendingOpenSubsonicScrobbleCount(sourceId))

            // Completed scrobble when offline queues with exact playedAtMs
            assertEquals(
                OpenSubsonicScrobbleOutcome.QUEUED_OFFLINE,
                engine.submitTrackScrobbleWithOutbox(track, tOffline).getOrThrow()
            )
            assertEquals(
                listOf(PendingOpenSubsonicScrobble(sourceId, "song-offline-1", tOffline)),
                prefs.getPendingOpenSubsonicScrobbles(sourceId)
            )

            // Permanent protocol errors (0, 10, 50, 70) drop cleanly WITHOUT adding to outbox
            throwNetwork = false
            for ((idx, errCode) in listOf(0, 10, 50, 70).withIndex()) {
                nextErrorCode = errCode
                val outcome = engine.submitTrackScrobbleWithOutbox(
                    openSubsonicTrack(sourceId, baseUrl, "song-perm-$errCode"),
                    tOffline + (idx + 1) * 60_000L
                ).getOrThrow()
                assertEquals("Expected DROPPED_UNSUPPORTED for code $errCode", OpenSubsonicScrobbleOutcome.DROPPED_UNSUPPORTED, outcome)
            }
            // Outbox still contains ONLY the single transient offline entry
            assertEquals(1, prefs.getPendingOpenSubsonicScrobbleCount(sourceId))
        } finally {
            prefs.clearPendingOpenSubsonicScrobblesForSource(sourceId)
            prefs.removeOpenSubsonicCredentials(baseUrl)
            db.close()
        }
    }

    @Test
    fun replayPendingScrobbles_replaysChronologicallyAcrossUrlRotation_andPopulatesInspector() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, PureBitDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefs = PureBitPreferences(context)
        val sourceId = "opensubsonic_sc_p2_replay"
        val oldUrl = "https://old-sc.trycloudflare.com"
        val newUrl = "https://new-sc.trycloudflare.com"
        try {
            prefs.clearPendingOpenSubsonicScrobblesForSource(sourceId)
            val repo = PureBitRepository(db, prefs)
            val online = AtomicBoolean(true)
            val calls = CopyOnWriteArrayList<ScrobbleCall>()

            val interceptor = Interceptor { chain ->
                val req = chain.request()
                val endpoint = req.url.pathSegments.lastOrNull().orEmpty()
                if (!online.get()) throw IOException("Offline")

                when (endpoint) {
                    "ping" -> jsonResponse(
                        req,
                        """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"Neon Archive","openSubsonic":true}}"""
                    )
                    "getOpenSubsonicExtensions" -> jsonResponse(
                        req,
                        """{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonicExtensions":[]}}"""
                    )
                    "getPlaylists" -> jsonResponse(
                        req,
                        """{"subsonic-response":{"status":"ok","version":"1.16.1","playlists":{"playlist":[]}}}"""
                    )
                    "getAlbumList2" -> jsonResponse(
                        req,
                        """{"subsonic-response":{"status":"ok","version":"1.16.1","albumList2":{"album":[]}}}"""
                    )
                    "getIndexes" -> jsonResponse(
                        req,
                        """{"subsonic-response":{"status":"ok","version":"1.16.1","indexes":{"index":[]}}}"""
                    )
                    "scrobble" -> {
                        val id = req.url.queryParameter("id")
                        calls.add(
                            ScrobbleCall(
                                host = req.url.host,
                                endpoint = endpoint,
                                songId = id,
                                submission = req.url.queryParameter("submission"),
                                timeMs = req.url.queryParameter("time")
                            )
                        )
                        when (id) {
                            "song-dead-70" -> jsonResponse(
                                req,
                                """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":70,"message":"Deleted"}}}"""
                            )
                            "song-transient" -> jsonResponse(req, "Bad Gateway", code = 502)
                            else -> jsonResponse(req, """{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")
                        }
                    }
                    else -> jsonResponse(req, """{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")
                }
            }

            val client = OpenSubsonicClient(OkHttpClient.Builder().addInterceptor(interceptor).build())
            val engine = OpenSubsonicSyncEngine(client, repo)
            val source = MediaSourceEntity(
                id = sourceId,
                type = SourceType.OPENSUBSONIC,
                name = "Neon Archive",
                rootUri = oldUrl
            )
            repo.upsertSource(source)
            val initialCreds = OpenSubsonicCredentials(
                baseUrl = oldUrl,
                username = "u",
                secret = "p",
                authMode = OpenSubsonicAuthMode.SALTED_TOKEN,
                scrobbleSyncEnabled = true
            )
            prefs.saveOpenSubsonicCredentials(initialCreds)

            // Queue 4 entries out of chronological order
            val t0 = 1_760_030_000_000L
            prefs.enqueuePendingOpenSubsonicScrobble(PendingOpenSubsonicScrobble(sourceId, "song-ok-2", t0 + 180_000L))
            prefs.enqueuePendingOpenSubsonicScrobble(PendingOpenSubsonicScrobble(sourceId, "song-dead-70", t0 + 60_000L))
            prefs.enqueuePendingOpenSubsonicScrobble(PendingOpenSubsonicScrobble(sourceId, "song-ok-1", t0))
            prefs.enqueuePendingOpenSubsonicScrobble(PendingOpenSubsonicScrobble(sourceId, "song-transient", t0 + 120_000L))

            // Inspect reflects flag & queued count
            val beforeInspection = engine.inspectServer(source).getOrThrow()
            assertTrue(beforeInspection.scrobbleSyncEnabled)
            assertEquals(4, beforeInspection.pendingScrobbleOutboxCount)

            // Rotate URL in place -> queued scrobbles survive and replay against newUrl
            val updateResult = engine.updateServerUrl(source, newUrl).getOrThrow()
            val rotatedCreds = initialCreds.copy(baseUrl = newUrl)

            val replayResult = engine.replayPendingScrobbles(updateResult.updatedSource, rotatedCreds)
            assertEquals(2, replayResult.replayedCount)
            assertEquals(1, replayResult.droppedPermanentCount)
            assertEquals(1, replayResult.failedCount)

            // Verified strict chronological replay order against rotated host
            assertEquals(
                listOf("song-ok-1", "song-dead-70", "song-transient", "song-ok-2"),
                calls.map { it.songId }
            )
            assertTrue(calls.all { it.host == "new-sc.trycloudflare.com" && it.submission == "true" })
            assertEquals(
                listOf(t0, t0 + 60_000L, t0 + 120_000L, t0 + 180_000L).map { it.toString() },
                calls.map { it.timeMs }
            )

            // Only the transient failure remains queued
            val remaining = prefs.getPendingOpenSubsonicScrobbles(sourceId)
            assertEquals(listOf(PendingOpenSubsonicScrobble(sourceId, "song-transient", t0 + 120_000L)), remaining)

            // syncExistingSource automatically replays remaining pending scrobbles
            calls.clear()
            engine.syncExistingSource(updateResult.updatedSource).getOrThrow()
            assertEquals(listOf("song-transient"), calls.map { it.songId })
            assertFalse(calls.isEmpty())
        } finally {
            prefs.clearPendingOpenSubsonicScrobblesForSource(sourceId)
            prefs.removeOpenSubsonicCredentials(oldUrl)
            prefs.removeOpenSubsonicCredentials(newUrl)
            db.close()
        }
    }
}
