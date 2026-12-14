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
import com.example.source.opensubsonic.OpenSubsonicStarSyncOutcome
import com.example.source.opensubsonic.OpenSubsonicSyncEngine
import com.example.source.opensubsonic.OpenSubsonicTrackMapper
import com.example.source.opensubsonic.PendingOpenSubsonicStar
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
 * Phase 1 QoL verification suite for Neon Archive OpenSubsonic Offline Pending Star Outbox:
 * - Last-write-wins coalescing per `(sourceId, songId)` in `PureBitPreferences`
 * - Strict default-OFF zero-outbox invariant
 * - Offline queueing on transport/5xx failure + replay-before-catalog-fetch on Sync
 * - Survival across rotating `trycloudflare.com` URL updates via immutable `sourceId`
 * - Subsonic code 70 dead-entry pruning & unstar protection when replay transiently fails
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OpenSubsonicNeonQolPhase1Test {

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
    fun offlineToggle_coalescesInOutboxAndReplaysBeforeCatalogPullAfterUrlRotation() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, PureBitDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefs = PureBitPreferences(context)
        val sourceId = "opensubsonic_qol_p1_rot"
        try {
            prefs.clearPendingOpenSubsonicStarsForSource(sourceId)
            val repo = PureBitRepository(db, prefs)

            val serverOnline = AtomicBoolean(false)
            val callSequence = CopyOnWriteArrayList<String>()

            val interceptor = Interceptor { chain ->
                val req = chain.request()
                val endpoint = req.url.pathSegments.lastOrNull().orEmpty()
                val idParam = req.url.queryParameter("id")
                val host = req.url.host
                callSequence.add("$host:$endpoint:${idParam.orEmpty()}")

                if (!serverOnline.get()) {
                    throw IOException("Tunnel expired (offline)")
                }

                when (endpoint) {
                    "ping" -> jsonResponse(
                        req,
                        """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"Neon Archive","openSubsonic":true}}"""
                    )
                    "getOpenSubsonicExtensions" -> jsonResponse(
                        req,
                        """{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonicExtensions":[]}}"""
                    )
                    "star", "unstar" -> jsonResponse(
                        req,
                        """{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""
                    )
                    "getAlbumList2" -> jsonResponse(
                        req,
                        """
                        {
                          "subsonic-response": {
                            "status": "ok",
                            "version": "1.16.1",
                            "albumList2": {
                              "album": [
                                {"id": "alb-1", "name": "Test Session", "artist": "Quartet"}
                              ]
                            }
                          }
                        }
                        """.trimIndent()
                    )
                    "getAlbum" -> jsonResponse(
                        req,
                        """
                        {
                          "subsonic-response": {
                            "status": "ok",
                            "version": "1.16.1",
                            "album": {
                              "id": "alb-1",
                              "name": "Test Session",
                              "artist": "Quartet",
                              "song": [
                                {
                                  "id": "song-A",
                                  "title": "Track A",
                                  "album": "Test Session",
                                  "artist": "Quartet",
                                  "suffix": "flac",
                                  "starred": "2026-12-14T07:00:00Z"
                                },
                                {
                                  "id": "song-B",
                                  "title": "Track B",
                                  "album": "Test Session",
                                  "artist": "Quartet",
                                  "suffix": "flac"
                                }
                              ]
                            }
                          }
                        }
                        """.trimIndent()
                    )
                    else -> jsonResponse(req, """{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")
                }
            }

            val client = OpenSubsonicClient(OkHttpClient.Builder().addInterceptor(interceptor).build())
            val engine = OpenSubsonicSyncEngine(client, repo)

            val oldUrl = "https://old-tunnel.trycloudflare.com"
            val newUrl = "https://new-tunnel.trycloudflare.com"
            val source = MediaSourceEntity(
                id = sourceId,
                type = SourceType.OPENSUBSONIC,
                name = "Neon Archive",
                rootUri = oldUrl
            )
            repo.upsertSource(source)
            prefs.saveOpenSubsonicCredentials(
                OpenSubsonicCredentials(
                    baseUrl = oldUrl,
                    username = "listener",
                    secret = "pass123",
                    authMode = OpenSubsonicAuthMode.SALTED_TOKEN,
                    twoWayStarSyncEnabled = true
                )
            )

            val trackA = TrackEntity(
                id = OpenSubsonicTrackMapper.trackIdFor(sourceId, "song-A"),
                sourceId = sourceId,
                sourceType = TrackOrigin.CLOUD,
                streamUri = "$oldUrl/rest/stream?id=song-A&format=raw",
                title = "Track A",
                artist = "Quartet",
                album = "Test Session",
                isFavorite = true
            )
            val trackB = TrackEntity(
                id = OpenSubsonicTrackMapper.trackIdFor(sourceId, "song-B"),
                sourceId = sourceId,
                sourceType = TrackOrigin.CLOUD,
                streamUri = "$oldUrl/rest/stream?id=song-B&format=raw",
                title = "Track B",
                artist = "Quartet",
                album = "Test Session",
                isFavorite = false
            )
            repo.upsertTracks(listOf(trackA, trackB))

            // Offline toggles: star -> unstar -> star on song-A (coalesces to starred=true),
            // plus unstar on song-B (starred=false)
            assertEquals(
                OpenSubsonicStarSyncOutcome.QUEUED_OFFLINE,
                engine.syncTrackStarWithOutbox(trackA, starred = true).getOrThrow()
            )
            assertEquals(
                OpenSubsonicStarSyncOutcome.QUEUED_OFFLINE,
                engine.syncTrackStarWithOutbox(trackA, starred = false).getOrThrow()
            )
            assertEquals(
                OpenSubsonicStarSyncOutcome.QUEUED_OFFLINE,
                engine.syncTrackStarWithOutbox(trackA, starred = true).getOrThrow()
            )
            assertEquals(
                OpenSubsonicStarSyncOutcome.QUEUED_OFFLINE,
                engine.syncTrackStarWithOutbox(trackB, starred = false).getOrThrow()
            )

            val queued = prefs.getPendingOpenSubsonicStars(sourceId)
            assertEquals("Coalesced outbox should contain 2 entries", 2, queued.size)
            assertEquals(true, queued.first { it.songId == "song-A" }.starred)
            assertEquals(false, queued.first { it.songId == "song-B" }.starred)

            // Server comes back online on a rotated trycloudflare.com URL!
            serverOnline.set(true)
            val rotated = engine.updateServerUrl(source, newUrl).getOrThrow()
            callSequence.clear()

            // Now run Sync: outbox MUST replay against new-tunnel BEFORE getAlbumList2!
            val syncedCount = engine.syncExistingSource(rotated.updatedSource).getOrThrow()
            assertEquals(2, syncedCount)
            assertEquals(0, prefs.getPendingOpenSubsonicStarCount(sourceId))

            val starIdx = callSequence.indexOf("new-tunnel.trycloudflare.com:star:song-A")
            val unstarIdx = callSequence.indexOf("new-tunnel.trycloudflare.com:unstar:song-B")
            val albumListIdx = callSequence.indexOf("new-tunnel.trycloudflare.com:getAlbumList2:")
            assertTrue("Expected star replay on new tunnel", starIdx >= 0)
            assertTrue("Expected unstar replay on new tunnel", unstarIdx >= 0)
            assertTrue("Expected getAlbumList2 after replay", albumListIdx > starIdx && albumListIdx > unstarIdx)
        } finally {
            prefs.clearPendingOpenSubsonicStarsForSource(sourceId)
            db.close()
        }
    }

    @Test
    fun defaultOffServer_neverEnqueuesOutboxEvenWhenOffline() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, PureBitDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefs = PureBitPreferences(context)
        val sourceId = "opensubsonic_qol_p1_off"
        try {
            prefs.clearPendingOpenSubsonicStarsForSource(sourceId)
            val repo = PureBitRepository(db, prefs)
            val baseUrl = "https://navidrome-off.example.com"
            val source = MediaSourceEntity(
                id = sourceId,
                type = SourceType.OPENSUBSONIC,
                name = "Navidrome Default Off",
                rootUri = baseUrl
            )
            repo.upsertSource(source)
            prefs.saveOpenSubsonicCredentials(
                OpenSubsonicCredentials(
                    baseUrl = baseUrl,
                    username = "user",
                    secret = "pass",
                    twoWayStarSyncEnabled = false
                )
            )
            val client = OpenSubsonicClient(
                OkHttpClient.Builder().addInterceptor { throw IOException("Offline") }.build()
            )
            val engine = OpenSubsonicSyncEngine(client, repo)
            val track = TrackEntity(
                id = OpenSubsonicTrackMapper.trackIdFor(sourceId, "s-1"),
                sourceId = sourceId,
                sourceType = TrackOrigin.CLOUD,
                streamUri = "$baseUrl/rest/stream?id=s-1&format=raw",
                title = "Off Track",
                artist = "Artist",
                album = "Album"
            )

            val outcome = engine.syncTrackStarWithOutbox(track, starred = true).getOrThrow()
            assertEquals(OpenSubsonicStarSyncOutcome.SKIPPED_DISABLED, outcome)
            assertEquals(0, prefs.getPendingOpenSubsonicStarCount(sourceId))
        } finally {
            prefs.clearPendingOpenSubsonicStarsForSource(sourceId)
            db.close()
        }
    }

    @Test
    fun replayPendingStars_prunesCode70AndProtectsFailedUnstarFromStaleServerPull() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, PureBitDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefs = PureBitPreferences(context)
        val sourceId = "opensubsonic_qol_p1_partial"
        try {
            prefs.clearPendingOpenSubsonicStarsForSource(sourceId)
            val repo = PureBitRepository(db, prefs)
            val baseUrl = "https://partial-replay.trycloudflare.com"
            val source = MediaSourceEntity(
                id = sourceId,
                type = SourceType.OPENSUBSONIC,
                name = "Neon Partial",
                rootUri = baseUrl
            )
            repo.upsertSource(source)
            val creds = OpenSubsonicCredentials(
                baseUrl = baseUrl,
                username = "user",
                secret = "pass",
                twoWayStarSyncEnabled = true
            )
            prefs.saveOpenSubsonicCredentials(creds)

            // Local Room has song-C unfavorited (isFavorite = false)
            val trackC = TrackEntity(
                id = OpenSubsonicTrackMapper.trackIdFor(sourceId, "song-C"),
                sourceId = sourceId,
                sourceType = TrackOrigin.CLOUD,
                streamUri = "$baseUrl/rest/stream?id=song-C&format=raw",
                title = "Track C",
                artist = "Artist",
                album = "Album",
                isFavorite = false
            )
            repo.upsertTracks(listOf(trackC))

            prefs.enqueuePendingOpenSubsonicStar(PendingOpenSubsonicStar(sourceId, "song-A", starred = true, updatedAtMs = 1L))
            prefs.enqueuePendingOpenSubsonicStar(PendingOpenSubsonicStar(sourceId, "song-B", starred = true, updatedAtMs = 2L))
            prefs.enqueuePendingOpenSubsonicStar(PendingOpenSubsonicStar(sourceId, "song-C", starred = false, updatedAtMs = 3L))

            val interceptor = Interceptor { chain ->
                val req = chain.request()
                val endpoint = req.url.pathSegments.lastOrNull().orEmpty()
                val idParam = req.url.queryParameter("id")
                when {
                    endpoint == "star" && idParam == "song-A" ->
                        jsonResponse(req, """{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")
                    endpoint == "star" && idParam == "song-B" ->
                        jsonResponse(
                            req,
                            """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":70,"message":"Song not found"}}}"""
                        )
                    endpoint == "unstar" && idParam == "song-C" ->
                        jsonResponse(req, """{"error":"temporary"}""", code = 503)
                    endpoint == "getAlbumList2" ->
                        jsonResponse(
                            req,
                            """{"subsonic-response":{"status":"ok","version":"1.16.1","albumList2":{"album":[{"id":"alb-1","name":"Album","artist":"Artist"}]}}}"""
                        )
                    endpoint == "getAlbum" ->
                        jsonResponse(
                            req,
                            """
                            {
                              "subsonic-response": {
                                "status": "ok",
                                "version": "1.16.1",
                                "album": {
                                  "id": "alb-1",
                                  "name": "Album",
                                  "artist": "Artist",
                                  "song": [
                                    {
                                      "id": "song-C",
                                      "title": "Track C",
                                      "album": "Album",
                                      "artist": "Artist",
                                      "suffix": "flac",
                                      "starred": "2026-12-14T01:00:00Z"
                                    }
                                  ]
                                }
                              }
                            }
                            """.trimIndent()
                        )
                    else -> jsonResponse(req, """{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")
                }
            }

            val client = OpenSubsonicClient(OkHttpClient.Builder().addInterceptor(interceptor).build())
            val engine = OpenSubsonicSyncEngine(client, repo)

            // Sync replays A (ok), B (code 70 dropped), C (503 kept queued & protected from stale server star!)
            val syncedCount = engine.syncExistingSource(source).getOrThrow()
            assertEquals(1, syncedCount)

            val remaining = prefs.getPendingOpenSubsonicStars(sourceId)
            assertEquals(1, remaining.size)
            assertEquals("song-C", remaining.single().songId)
            assertFalse(remaining.single().starred)

            // Critical invariant: stale server `starred` timestamp MUST NOT resurrect song-C's favorite!
            val storedC = repo.getTracksBySource(sourceId).single()
            assertFalse("Failed offline unstar must stay unfavorited locally", storedC.isFavorite)

            // Deleting source clears remaining outbox entries cleanly
            repo.deleteSource(source)
            assertEquals(0, prefs.getPendingOpenSubsonicStarCount(sourceId))
        } finally {
            prefs.clearPendingOpenSubsonicStarsForSource(sourceId)
            db.close()
        }
    }
}
