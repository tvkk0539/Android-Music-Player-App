package com.example

import com.example.source.opensubsonic.OpenSubsonicAuthMode
import com.example.source.opensubsonic.OpenSubsonicClient
import com.example.source.opensubsonic.OpenSubsonicCredentials
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OpenSubsonicNeonPhase2Test {

    @Test
    fun fetchAllCatalogSongsBoundsConcurrencyToFourPreservesOrderAndMonotonicProgress() = runBlocking {
        val albumCount = 12
        val inFlight = AtomicInteger(0)
        val peakInFlight = AtomicInteger(0)

        val albumListJson = buildString {
            append("""{"subsonic-response":{"status":"ok","version":"1.16.1","albumList2":{"album":[""")
            for (i in 0 until albumCount) {
                if (i > 0) append(',')
                append("""{"id":"alb-$i","name":"Album $i","artist":"Artist $i","songCount":2}""")
            }
            append("""]}}}""")
        }

        val okClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val body = when {
                    path.endsWith("/rest/getAlbumList2") -> albumListJson
                    path.endsWith("/rest/getAlbum") -> {
                        val albumId = req.url.queryParameter("id").orEmpty()
                        val idx = albumId.removePrefix("alb-").toInt()
                        val active = inFlight.incrementAndGet()
                        peakInFlight.updateAndGet { prev -> maxOf(prev, active) }
                        try {
                            // Reverse delay so higher-indexed albums finish BEFORE lower-indexed albums
                            Thread.sleep(((albumCount - idx) * 12L).coerceAtLeast(15L))
                            """
                            {
                              "subsonic-response": {
                                "status": "ok",
                                "version": "1.16.1",
                                "album": {
                                  "id": "alb-$idx",
                                  "name": "Album $idx",
                                  "artist": "Artist $idx",
                                  "song": [
                                    {"id": "song-$idx-1", "title": "Track 1", "album": "Album $idx", "artist": "Artist $idx", "track": 1, "suffix": "flac"},
                                    {"id": "song-$idx-2", "title": "Track 2", "album": "Album $idx", "artist": "Artist $idx", "track": 2, "suffix": "flac"}
                                  ]
                                }
                              }
                            }
                            """.trimIndent()
                        } finally {
                            inFlight.decrementAndGet()
                        }
                    }
                    else -> """{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val progressEvents = CopyOnWriteArrayList<Pair<Int, Int>>()
        val client = OpenSubsonicClient(okClient)
        val creds = OpenSubsonicCredentials(
            baseUrl = "https://neon-bridge.trycloudflare.com",
            username = "tester",
            secret = "pass123",
            authMode = OpenSubsonicAuthMode.SALTED_TOKEN
        )

        val songs = client.fetchAllCatalogSongs(creds) { scannedAlbums, scannedSongs, _ ->
            progressEvents.add(scannedAlbums to scannedSongs)
        }

        // 1. Concurrency genuinely ran in parallel (> 1) AND never exceeded Semaphore(4)
        assertTrue("Expected concurrent execution (>1), peak was ${peakInFlight.get()}", peakInFlight.get() > 1)
        assertTrue(
            "Expected peak concurrency <= ${OpenSubsonicClient.ALBUM_FETCH_CONCURRENCY}, was ${peakInFlight.get()}",
            peakInFlight.get() <= OpenSubsonicClient.ALBUM_FETCH_CONCURRENCY
        )

        // 2. Deterministic album order preserved despite reverse completion latency
        val expectedIds = (0 until albumCount).flatMap { idx ->
            listOf("song-$idx-1", "song-$idx-2")
        }
        assertEquals(expectedIds, songs.map { it.id })

        // 3. Strictly monotonic progress callbacks
        assertEquals(albumCount, progressEvents.size)
        assertEquals((1..albumCount).toList(), progressEvents.map { it.first })
        val songCounts = progressEvents.map { it.second }
        for (i in 1 until songCounts.size) {
            assertTrue("Song progress must be monotonically non-decreasing", songCounts[i] >= songCounts[i - 1])
        }
        assertEquals(albumCount * 2, songCounts.last())
    }
}
