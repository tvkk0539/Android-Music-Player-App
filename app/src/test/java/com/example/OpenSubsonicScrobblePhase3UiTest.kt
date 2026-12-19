package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.PlaybackStartTracker
import com.example.data.local.DownloadEntity
import com.example.data.local.MediaSourceEntity
import com.example.data.local.PureBitDatabase
import com.example.data.local.SourceType
import com.example.data.local.TrackEntity
import com.example.data.local.TrackOrigin
import com.example.data.local.TrackWithDownload
import com.example.data.prefs.PureBitPreferences
import com.example.data.repo.PureBitRepository
import com.example.source.opensubsonic.OpenSubsonicAuthMode
import com.example.source.opensubsonic.OpenSubsonicClient
import com.example.source.opensubsonic.OpenSubsonicCredentials
import com.example.source.opensubsonic.OpenSubsonicServerInfo
import com.example.source.opensubsonic.OpenSubsonicServerInspection
import com.example.source.opensubsonic.OpenSubsonicSyncEngine
import com.example.source.opensubsonic.PendingOpenSubsonicScrobble
import com.example.source.opensubsonic.PendingOpenSubsonicStar
import com.example.ui.OpenSubsonicInspectorUiState
import com.example.ui.screens.OpenSubsonicInspectorSheet
import com.example.ui.theme.PureBitTheme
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Phase 3 verification suite for OpenSubsonic Play History Scrobble Sync:
 * - Editorial Inspector card, default-OFF switch state, callback wiring, loading guard,
 *   and queued-offline outbox badge rendering in [OpenSubsonicInspectorSheet]
 * - [OpenSubsonicSyncEngine.flushPendingOutboxes] replays both queued stars and queued scrobbles
 *   chronologically without pulling the album catalog
 * - Confirms [PlaybackStartTracker] immediate local history semantics remain untouched
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OpenSubsonicScrobblePhase3UiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun sampleSource(
        id: String = "opensubsonic_phase3_src",
        name: String = "Neon Archive",
        rootUri: String = "https://neon-bridge.trycloudflare.com"
    ) = MediaSourceEntity(
        id = id,
        type = SourceType.OPENSUBSONIC,
        name = name,
        rootUri = rootUri,
        username = "audiophile"
    )

    private fun sampleInspection(
        source: MediaSourceEntity = sampleSource(),
        scrobbleEnabled: Boolean = false,
        pendingScrobbles: Int = 0,
        starSyncEnabled: Boolean = false,
        pendingStars: Int = 0
    ) = OpenSubsonicServerInspection(
        source = source,
        serverInfo = OpenSubsonicServerInfo(
            normalizedBaseUrl = source.rootUri,
            status = "ok",
            serverType = "NeonArchive",
            serverVersion = "2.1.0",
            apiVersion = "1.16.1",
            isOpenSubsonic = true
        ),
        authMode = OpenSubsonicAuthMode.SALTED_TOKEN,
        twoWayStarSyncEnabled = starSyncEnabled,
        pendingStarOutboxCount = pendingStars,
        scrobbleSyncEnabled = scrobbleEnabled,
        pendingScrobbleOutboxCount = pendingScrobbles,
        indexedTrackCount = 120,
        indexedAlbumCount = 10,
        indexedArtistCount = 6,
        hiResTrackCount = 80,
        losslessTrackCount = 120,
        playlists = emptyList()
    )

    @Test
    fun inspectorSheet_scrobbleSwitchDefaultsOff_andInvokesCallbackWithTrue() {
        val toggledValues = mutableListOf<Boolean>()
        val source = sampleSource()
        val uiState = OpenSubsonicInspectorUiState(
            isOpen = true,
            source = source,
            isLoading = false,
            inspection = sampleInspection(
                source = source,
                scrobbleEnabled = false,
                pendingScrobbles = 0
            )
        )

        composeTestRule.setContent {
            PureBitTheme {
                OpenSubsonicInspectorSheet(
                    state = uiState,
                    onDismiss = {},
                    onRefresh = {},
                    onRescanCatalog = {},
                    onUpdateServerUrl = {},
                    onToggleTwoWayStarSync = {},
                    onToggleScrobbleSync = { toggledValues.add(it) },
                    onImportPlaylist = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("inspector_scrobble_sync_card").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Play History Scrobble Sync").assertIsDisplayed()
        composeTestRule.onNodeWithTag("inspector_scrobble_pending_badge").assertDoesNotExist()
        composeTestRule.onNodeWithTag("switch_scrobble_sync")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertIsOff()
            .performClick()

        assertEquals(listOf(true), toggledValues)
    }

    @Test
    fun inspectorSheet_whenScrobbleEnabledWithQueuedOutbox_showsBadgeAndTogglesOff() {
        val toggledValues = mutableListOf<Boolean>()
        val source = sampleSource()
        val uiState = OpenSubsonicInspectorUiState(
            isOpen = true,
            source = source,
            isLoading = false,
            inspection = sampleInspection(
                source = source,
                scrobbleEnabled = true,
                pendingScrobbles = 4
            )
        )

        composeTestRule.setContent {
            PureBitTheme {
                OpenSubsonicInspectorSheet(
                    state = uiState,
                    onDismiss = {},
                    onRefresh = {},
                    onRescanCatalog = {},
                    onUpdateServerUrl = {},
                    onToggleTwoWayStarSync = {},
                    onToggleScrobbleSync = { toggledValues.add(it) },
                    onImportPlaylist = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("inspector_scrobble_pending_badge")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("4 QUEUED OFFLINE · AUTO-SYNCS").assertIsDisplayed()
        composeTestRule.onNodeWithTag("switch_scrobble_sync")
            .assertIsOn()
            .assertIsEnabled()
            .performClick()

        assertEquals(listOf(false), toggledValues)
    }

    @Test
    fun inspectorSheet_disablesScrobbleSwitchWhileUpdatingPreference() {
        val source = sampleSource()
        val uiState = OpenSubsonicInspectorUiState(
            isOpen = true,
            source = source,
            isLoading = false,
            isUpdatingScrobbleSync = true,
            inspection = sampleInspection(
                source = source,
                scrobbleEnabled = false,
                pendingScrobbles = 2
            )
        )

        composeTestRule.setContent {
            PureBitTheme {
                OpenSubsonicInspectorSheet(
                    state = uiState,
                    onDismiss = {},
                    onRefresh = {},
                    onRescanCatalog = {},
                    onUpdateServerUrl = {},
                    onToggleTwoWayStarSync = {},
                    onToggleScrobbleSync = {},
                    onImportPlaylist = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("inspector_scrobble_sync_card").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("inspector_scrobble_pending_badge").assertIsDisplayed()
        composeTestRule.onNodeWithTag("switch_scrobble_sync").assertIsNotEnabled()
    }

    @Test
    fun flushPendingOutboxes_replaysStarsAndScrobblesChronologicallyWithoutCatalogPull() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, PureBitDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val prefs = PureBitPreferences(context)
            val repo = PureBitRepository(db, prefs)
            val source = sampleSource(id = "opensubsonic_flush_src")
            val creds = OpenSubsonicCredentials(
                baseUrl = source.rootUri,
                username = "audiophile",
                secret = "secret-pass",
                authMode = OpenSubsonicAuthMode.SALTED_TOKEN,
                twoWayStarSyncEnabled = true,
                scrobbleSyncEnabled = true
            )
            repo.upsertSource(source)
            prefs.saveOpenSubsonicCredentials(creds)
            prefs.enqueuePendingOpenSubsonicStar(
                PendingOpenSubsonicStar(sourceId = source.id, songId = "s-star-1", starred = true)
            )
            prefs.enqueuePendingOpenSubsonicScrobble(
                PendingOpenSubsonicScrobble(sourceId = source.id, songId = "s-2", playedAtMs = 2_000_000L)
            )
            prefs.enqueuePendingOpenSubsonicScrobble(
                PendingOpenSubsonicScrobble(sourceId = source.id, songId = "s-1", playedAtMs = 1_000_000L)
            )

            val recordedCalls = CopyOnWriteArrayList<String>()
            val okBody = """{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""
            val client = OpenSubsonicClient(
                OkHttpClient.Builder()
                    .addInterceptor(Interceptor { chain ->
                        val url = chain.request().url
                        val endpoint = url.pathSegments.lastOrNull().orEmpty()
                        val id = url.queryParameter("id").orEmpty()
                        val time = url.queryParameter("time").orEmpty()
                        recordedCalls.add("$endpoint:$id:$time")
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(okBody.toResponseBody("application/json".toMediaType()))
                            .build()
                    })
                    .build()
            )

            val engine = OpenSubsonicSyncEngine(client, repo)
            val result = engine.flushPendingOutboxes(source).getOrThrow()

            assertEquals(1, result.first.replayedCount)
            assertEquals(2, result.second.replayedCount)
            assertEquals(0, prefs.getPendingOpenSubsonicStarCount(source.id))
            assertEquals(0, prefs.getPendingOpenSubsonicScrobbleCount(source.id))
            assertEquals(
                listOf(
                    "star:s-star-1:",
                    "scrobble:s-1:1000000",
                    "scrobble:s-2:2000000"
                ),
                recordedCalls
            )
            assertFalse(recordedCalls.any { it.startsWith("getAlbumList") })
        } finally {
            db.close()
        }
    }

    @Test
    fun playbackStartTracker_remainsImmediateAndIndependentOfScrobbleThresholds() {
        val tracker = PlaybackStartTracker()
        val track = TrackWithDownload(
            track = TrackEntity(
                id = "trk_local_1",
                sourceId = "local_src",
                sourceType = TrackOrigin.LOCAL,
                streamUri = "content://local/1.flac",
                title = "Immediate Local Track",
                artist = "Artist",
                album = "Album",
                durationMs = 240_000L
            ),
            download = null as DownloadEntity?
        )
        assertTrue(tracker.onQueueApplied(track, index = 0, autoPlay = true))
    }
}
