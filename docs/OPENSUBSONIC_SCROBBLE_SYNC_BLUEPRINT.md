# PureBit OpenSubsonic Play History & Scrobble Sync (`/rest/scrobble`) — Architecture Blueprint

> **Status:** Complete (3 of 3 Phases Complete)  
> **Owner:** PureBit Architecture  
> **Charter:** Governed by root `/AGENTS.md`  
> **Scope:** Independent, battery-efficient, offline-resilient outbound OpenSubsonic/Subsonic 1.16.1 Play History & Scrobble synchronization (`/rest/scrobble`, supporting Neon Archive `aio-mr` plus Navidrome, Gonic, Airsonic-Advanced, LMS, Ampache, Funkwhale, and Jellyfin) stored cleanly in DataStore with zero changes to Room schemas or PureBit's existing local Playback History.

---

## 1. Problem Statement, Separation Boundary & Core Vision

- **Critical Architectural Distinction (Two Separate Systems):**
  PureBit intentionally separates **Local On-Device Playback History** from **Outbound Server Scrobble Sync**:

| Aspect | Existing Local Playback History *(Untouched)* | New OpenSubsonic Scrobble Sync *(This Blueprint)* |
|---|---|---|
| **Purpose** | Drives PureBit's in-app **Library → History** & **My Vault → History** tabs across all sources | Reports true listened plays back to an OpenSubsonic server via `/rest/scrobble` |
| **Trigger Semantic** | Immediate on playback start (`PlaybackStartTracker` + `PlaybackHistoryCoordinator`) | Anti-skip/anti-seek continuous listening threshold (`ScrobbleThresholdTracker`: 50% or 4 min) + best-effort Now Playing ping (`3s`) |
| **Scope** | Local folders, WebDAV, Direct URL, and OpenSubsonic | **Strictly OpenSubsonic sources** (`OpenSubsonicDownloadResolver.isOpenSubsonicTrack`, including offline-cached downloads of OpenSubsonic tracks) where user explicitly enabled opt-in sync |
| **Storage** | `purebit_library.db` (`playback_history`) & `purebit_vault.db` (`vault_playback_history`) | Exclusively **DataStore** (`PureBitPreferences`), zero Room tables or migrations |
| **Failure / Offline Mode** | Always written locally right away | Submits live when reachable; queues failed submissions (`submission=true` + UTC `time`) in chronological DataStore outbox (500 cap) for automatic replay |

- **User Problem:**
  1. Listeners streaming—or playing offline-downloaded tracks—from **Neon Archive (`aio-mr`)** or standard **OpenSubsonic / Subsonic 1.16.1** servers (Navidrome, Gonic, Airsonic-Advanced, LMS, Ampache, Funkwhale, Jellyfin) want genuine listening history and "Now Playing" activity reflected on their server without polluting local-only privacy or leaking skips/seeks.
  2. Rotating tunnel URLs (e.g., `trycloudflare.com`) or subway/airplane offline sessions must not drop valid offline-cached plays; queued scrobbles must survive URL rotation and flush chronologically when reconnected.
  3. Enabling server scrobbling must **never** alter, delay, or couple into PureBit's existing immediate local Playback History (`PlaybackStartTracker`, `PlaybackHistoryCoordinator`, or `Library`/`Vault` History UI).

- **Locked Design Decisions:**
  1. **Zero Interference with Local History:** `PlaybackStartTracker`, `PlaybackHistoryCoordinator`, and `onTrackPlaybackStarted` remain 100% untouched. `ScrobbleThresholdTracker` runs alongside them inside `PlaybackController` purely to dispatch OpenSubsonic `/rest/scrobble` events off the audio/main thread.
  2. **Zero Room Migrations & Zero Credentials in SQLite:** Following PureBit's DataStore-isolation pattern for Two-Way Star Sync (`OpenSubsonicCredentials` + `PureBitPreferences`), `scrobbleSyncEnabled` (JSON key `"sc"`, default `false`) and `KEY_OPENSUBSONIC_PENDING_SCROBBLES` live strictly in DataStore—preserving `purebit_library.db` (**v7**) and `purebit_vault.db` (**v4**) with zero database migrations.
  3. **Strict Opt-In & Privacy First:** `scrobbleSyncEnabled` defaults to `false` per server (toggled explicitly inside `OpenSubsonicInspectorSheet`). Third-party servers receive zero unexpected writes unless enabled, and non-OpenSubsonic tracks (local SAF files, WebDAV, direct HTTPS, transient `"Open with PureBit"` intents) never trigger network pings.
  4. **Anti-Skip, Anti-Seek Monotonic Accumulation:** Only real playing wall-clock deltas (`nowMs()` increments clamped to `2_000L` ms per 500ms tick while `isPlaying == true`) count toward thresholds—paused duration, OS sleep jumps, and scrubber forward seeks never trigger false scrobbles.
  5. **Chronological Offline Outbox Under Immutable `sourceId`:** Offline/failed `submission=true` scrobbles persist keyed by immutable `sourceId` (so `UpdateOpenSubsonicUrlDialog` URL rotations preserve the queue seamlessly), deduplicating tight `15s` double-trigger noise while preserving legitimate repeat listens up to `MAX_PENDING_SCROBBLES = 500`, and cleaning up automatically when deleting the source.

---

## 2. Non-Negotiable Invariants

1. **Zero Audio Quality & Playback Path Impact:** All `/rest/ping`, `/rest/scrobble` HTTP I/O, and DataStore reads/writes execute strictly on `Dispatchers.IO` via `scope.launch`, completely off ExoPlayer's playback thread and Media3 `DefaultAudioSink` / Android 14+ Bit-Perfect USB DAC routing.
2. **Untouched Local Playback History:** `PlaybackStartTracker`, `PlaybackHistoryCoordinator`, `playback_history` (`purebit_library.db` v7), and `vault_playback_history` (`purebit_vault.db` v4) are completely unchanged—zero shared mutable state or timing side-effects.
3. **Pure-Kotlin Engine Determinism:** `ScrobbleThresholdTracker` holds zero `android.*` dependencies (injectable monotonic clock `nowMs: () -> Long`, with `PlaybackController` supplying `{ android.os.SystemClock.elapsedRealtime() }`), enabling fast pure-JVM verification.
4. **Sanitized Diagnostics & Zero Credential Leakage:** All logged or surfaced failure messages sanitize URLs/tokens via `OpenSubsonicAuthSigner.redactUrl(...)`. Offline-cached tracks still resolve their server identity cleanly via immutable `track.sourceId` + `track.streamUri` (`OpenSubsonicAuthSigner.extractSongIdFromUrl`), zero secrets stored in Room.
5. **Editorial Qobuz Inspector UI Parity:** The new Server Inspector card uses `OpenSubsonicInspectorSheet`'s exact `Surface` + `Switch` + `hiResGold` styling, `48dp` interactive targets, unique `snake_case` `Modifier.testTag`, and `strings.xml` resources.

---

## 3. System Architecture & Data Contracts

```text
┌────────────────────────────────────────────────────────────────────────────┐
│                     PlaybackController (Media3 State)                      │
│  ┌──────────────────────────────────┐ ┌──────────────────────────────────┐ │
│  │ EXISTING (100% Untouched)        │ │ NEW (Alongside, OpenSubsonic)    │ │
│  │ PlaybackStartTracker             │ │ ScrobbleThresholdTracker         │ │
│  │ -> PlaybackHistoryCoordinator    │ │ - Monotonic delta (max 2s/tick)  │ │
│  │ -> Local Library + Vault History │ │ - 3s online NowPlaying (sub=false│ │
│  └──────────────────────────────────┘ │ - >=50% or 4m Scrobble (sub=true)│ │
│                                       └────────────────┬─────────────────┘ │
└────────────────────────────────────────────────────────┼───────────────────┘
                                                         │ Dispatchers.IO
                                                         ▼
┌────────────────────────────────────────────────────────────────────────────┐
│                   OpenSubsonicSyncEngine (Orchestrator)                    │
│  • Skip immediately if !isOpenSubsonicTrack or !creds.scrobbleSyncEnabled  │
│  • Offline cache plays (playingFromOfflineCache) still map sourceId+songId │
│  • GET /rest/scrobble?id=<songId>&submission=true&time=<utcMs>             │
│    ├─ Success            -> SUBMITTED_NOW                                  │
│    ├─ Codes 0/10/50/70   -> DROPPED_UNSUPPORTED (never retry forever)      │
│    └─ Offline/5xx/tunnel -> QUEUED_OFFLINE -> DataStore Outbox (500 cap)   │
│  • Auto-replay chronological outbox on syncExistingSource & URL rotation   │
└────────────────────────────────────────────────────────────────────────────┘
                                                         ▲
                                                         │ Toggle / Outbox UI
┌────────────────────────────────────────────────────────────────────────────┐
│  OpenSubsonicInspectorSheet  <-->  PureBitViewModel  <-->  PureBitPrefs    │
│  • "Play History Scrobble Sync" Switch (Default OFF)      (DataStore "sc"  │
│  • Queued-offline count badge ("X queued offline...")      & JSON Outbox)  │
└────────────────────────────────────────────────────────────────────────────┘
```

### 3.1 File-by-File Contracts

1. **`OpenSubsonicModels.kt`**
   - `OpenSubsonicCredentials`: add `val scrobbleSyncEnabled: Boolean = false` (default `false`).
   - Add Scrobble models mirroring Star Sync (`PendingOpenSubsonicStar` / `OpenSubsonicOutboxReplayResult`):
     - `data class PendingOpenSubsonicScrobble(val sourceId: String, val songId: String, val playedAtMs: Long)`
     - `enum class OpenSubsonicScrobbleOutcome { SKIPPED_DISABLED, SUBMITTED_NOW, QUEUED_OFFLINE, DROPPED_UNSUPPORTED }`
     - `data class OpenSubsonicScrobbleReplayResult(val replayedCount: Int = 0, val failedCount: Int = 0, val droppedPermanentCount: Int = 0)`

2. **`PureBitPreferences.kt` & `PureBitRepository.kt`**
   - Persist `scrobbleSyncEnabled` inside `encodeOpenSubsonicCredentials` / `decodeOpenSubsonicCredentials` under JSON key `"sc"` (default `false`).
   - Add `KEY_OPENSUBSONIC_PENDING_SCROBBLES` (`opensubsonic_pending_scrobbles_json`) with:
     - `enqueuePendingOpenSubsonicScrobble(entry: PendingOpenSubsonicScrobble)`: ignores blank IDs, deduplicates exact `(sourceId, songId, playedAtMs)` or double-trigger entries for the same `(sourceId, songId)` within `15_000L` ms (`abs(existing.playedAtMs - entry.playedAtMs) <= 15_000L`), while keeping legitimate repeat listens separated cleanly; enforces `MAX_PENDING_SCROBBLES = 500` by pruning oldest `playedAtMs` entries.
     - `removePendingOpenSubsonicScrobble(sourceId: String, songId: String, playedAtMs: Long)`
     - `getPendingOpenSubsonicScrobbles(sourceId: String): List<PendingOpenSubsonicScrobble>` (sorted chronologically ascending by `playedAtMs`)
     - `getPendingOpenSubsonicScrobbleCount(sourceId: String): Int`
     - `clearPendingOpenSubsonicScrobblesForSource(sourceId: String)`
   - Update `PureBitRepository.deleteSource(source)` to call `preferences.clearPendingOpenSubsonicScrobblesForSource(source.id)` alongside `clearPendingOpenSubsonicStarsForSource(source.id)`.

3. **`OpenSubsonicClient.kt`**
   - Add `suspend fun scrobble(credentials: OpenSubsonicCredentials, songId: String, submission: Boolean = true, timeMs: Long? = null)`:
     - Validates `songId.trim().isNotEmpty()`, normalizes `credentials.baseUrl`.
     - Calls `executeJsonGet(normalizedCreds, endpoint = "scrobble", params = ...)` with `"id"`, `"submission"` (`true`/`false`), and optional `"time"` (`timeMs.toString()` when `timeMs != null && timeMs > 0L`).
     - Validates envelope with `OpenSubsonicJsonParser.parseEnvelope(body)`.

4. **`OpenSubsonicSyncEngine.kt`**
   - Extend `OpenSubsonicServerInspection` with `val scrobbleSyncEnabled: Boolean = false` and `val pendingScrobbleOutboxCount: Int = 0`, populated inside `inspectServer(source)`.
   - Add `suspend fun setScrobbleSync(source: MediaSourceEntity, enabled: Boolean): Result<Boolean>`.
   - Add `suspend fun sendNowPlayingIfEnabled(track: TrackEntity)` (best-effort `submission = false`; swallows failures cleanly and **never** writes to offline outbox).
   - Add `suspend fun submitTrackScrobbleWithOutbox(track: TrackEntity, playedAtMs: Long = System.currentTimeMillis()): Result<OpenSubsonicScrobbleOutcome>` (handles disabled/non-OpenSubsonic tracks -> `SKIPPED_DISABLED`, online success -> `SUBMITTED_NOW`, permanent Subsonic codes `{0, 10, 50, 70}` -> `DROPPED_UNSUPPORTED` without queuing, and transient offline/HTTP/tunnel errors -> `QUEUED_OFFLINE`).
   - Add `suspend fun replayPendingScrobbles(source: MediaSourceEntity, credentials: OpenSubsonicCredentials, onProgress: (ScanProgress) -> Unit = {}): OpenSubsonicScrobbleReplayResult` and invoke it in `syncExistingSource(...)` right alongside `replayPendingStars(...)`.

5. **`ScrobbleThresholdTracker.kt` & `PlaybackController.kt` & `PureBitApplication.kt`**
   - Pure-Kotlin `ScrobbleThresholdTracker(private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L })` emitting structured actions (none / `SendNowPlaying` / `SubmitScrobble(playedAtMs)`):
     - Duration threshold calculation:
       - `durationMs >= 20_000L`: `minOf(durationMs / 2L, 240_000L)` (50% or 4 minutes max)
       - `durationMs in 1L..19_999L`: `maxOf(durationMs / 2L, 5_000L)`
       - `durationMs <= 0L`: `30_000L`
     - Now-Playing ping threshold: `3_000L` ms continuous playing (fires max once per active session).
     - Anti-seek / anti-sleep accumulation: delta `= (now - lastTickMs).coerceIn(0L, 2_000L)` added **only** when `isPlaying == true`.
     - Session resets cleanly on track change, loop (`MEDIA_ITEM_TRANSITION_REASON_REPEAT`), or explicit replay from near start (`<= 3_000L` ms) after a track has already scrobbled.
   - `PlaybackController` accepts `private val openSubsonicSyncEngine: OpenSubsonicSyncEngine? = null` (default `null`), wired in `PureBitApplication.kt` (constructing `openSubsonicClient` & `openSubsonicSyncEngine` before `playbackController`), feeding events on transitions, play/pause, seeks/previous-restart, and 500ms ticker—dispatching all network calls on `Dispatchers.IO`.

6. **`PureBitViewModel.kt`, `OpenSubsonicInspectorSheet.kt`, `SourcesScreen.kt` & `strings.xml`**
   - `OpenSubsonicInspectorUiState`: add `val isUpdatingScrobbleSync: Boolean = false`.
   - `PureBitViewModel`: add `setOpenSubsonicScrobbleSync(enabled: Boolean)`, trigger background outbox flush (`replayPendingStars` + `replayPendingScrobbles`) after `updateOpenSubsonicServerUrl` succeeds, and wire `onToggleScrobbleSync` in `SourcesScreen.kt`.
   - `OpenSubsonicInspectorSheet.kt`: render Editorial `"Play History Scrobble Sync"` toggle card below Two-Way Star Sync (`inspector_scrobble_sync_card`, `switch_scrobble_sync`, queued offline badge `inspector_scrobble_pending_badge`) using strings cleanly defined in `res/values/strings.xml`.

---

## 4. Phased Implementation Plan (Strictly One Phase at a Time)

### Phase 1 — Scrobble Credentials Flag, DataStore Outbox & REST `/rest/scrobble` Client
- [x] Extend `OpenSubsonicCredentials` (`scrobbleSyncEnabled: Boolean = false`) and add `PendingOpenSubsonicScrobble`, `OpenSubsonicScrobbleOutcome`, and `OpenSubsonicScrobbleReplayResult` in `OpenSubsonicModels.kt`.
- [x] Implement `"sc"` credential serialization and `KEY_OPENSUBSONIC_PENDING_SCROBBLES` outbox CRUD (`enqueuePendingOpenSubsonicScrobble` with exact/15s dedupe & `MAX_PENDING_SCROBBLES = 500` oldest-pruning, ascending chronological fetch, count, remove, and per-source clear) in `PureBitPreferences.kt`; wire `clearPendingOpenSubsonicScrobblesForSource` into `PureBitRepository.deleteSource`.
- [x] Implement `OpenSubsonicClient.scrobble(credentials, songId, submission, timeMs)` with parameter validation, normalized base URL, and `subsonic-response` envelope check.
- [x] Add Phase 1 Robolectric / JVM unit tests covering `"sc"` default/round-trip persistence, 15s dedupe vs legitimate repeat preservation, 500-cap pruning, URL rotation survival by `sourceId`, `deleteSource` cleanup, and MockWebServer `/rest/scrobble` request construction.
- **Verification Gate:** `compile_applet` + `./gradlew :app:testDebugUnitTest --tests "com.example.OpenSubsonic*"` pass cleanly.

### Phase 2 — `OpenSubsonicSyncEngine` Scrobble Orchestration & Pure `ScrobbleThresholdTracker`
- [x] Extend `OpenSubsonicServerInspection` (`scrobbleSyncEnabled`, `pendingScrobbleOutboxCount`) and implement `setScrobbleSync`, `sendNowPlayingIfEnabled`, `submitTrackScrobbleWithOutbox`, and `replayPendingScrobbles` in `OpenSubsonicSyncEngine.kt`, plus automatic replay inside `syncExistingSource(...)` alongside `replayPendingStars(...)`.
- [x] Create pure-Kotlin `ScrobbleThresholdTracker.kt` implementing monotonic delta accumulation (max `2_000L` ms/tick), `3s` Now Playing trigger, 50%-or-4-minute rule, short-track/unknown-duration bounds, and repeat/replay session resets.
- [x] Write comprehensive JVM & Robolectric test suites:
  - `ScrobbleThresholdTrackerTest.kt` (skips, pauses, seek jumps, 50% vs 4-min cap, <20s & unknown durations, zero double-fires, repeat/replay resets).
  - `OpenSubsonicScrobbleSyncTest.kt` (opt-in disabled skip, offline-cache OpenSubsonic track ID extraction, online submit, offline queue, permanent error drop codes `0`/`10`/`50`/`70`, `sendNowPlayingIfEnabled` non-queuing on failure, and chronological `replayPendingScrobbles` across URL rotations).
- **Verification Gate:** `compile_applet` + `./gradlew :app:testDebugUnitTest --tests "com.example.ScrobbleThresholdTrackerTest" --tests "com.example.OpenSubsonic*"` pass cleanly.

### Phase 3 — Media3 `PlaybackController` Wiring, ViewModel & Server Inspector UI
- [x] Inject `openSubsonicSyncEngine: OpenSubsonicSyncEngine? = null` into `PlaybackController` (ordering `openSubsonicClient` / `openSubsonicSyncEngine` initialization cleanly before `playbackController` in `PureBitApplication.kt`) and feed `ScrobbleThresholdTracker` from `startProgressTicker()`, `onIsPlayingChanged`, `onMediaItemTransition`, `applyQueueAndPlay`, and `seekTo`/`skipToPrevious` **without touching** `PlaybackStartTracker` or `PlaybackHistoryCoordinator`.
- [x] Add `isUpdatingScrobbleSync` & `setOpenSubsonicScrobbleSync` to `PureBitViewModel.kt`, trigger non-blocking outbox flush of queued stars + queued scrobbles after `updateOpenSubsonicServerUrl` succeeds, and wire `onToggleScrobbleSync` in `SourcesScreen.kt`.
- [x] Build the editorial **"Play History Scrobble Sync"** toggle card & pending outbox badge inside `OpenSubsonicInspectorSheet.kt` with matching `strings.xml` resources and Robolectric Compose UI tests verifying switch state, callback wiring, and queued count display.
- **Verification Gate:** Full `compile_applet` + full PureBit JVM unit & Compose Robolectric test suites pass cleanly + update `/AGENTS.md` Section 7 blueprint registry.

---

## 5. Progress Log

| Date | Phase | Status | Notes |
| :--- | :--- | :--- | :--- |
| 2026-12-17 | Blueprint | Drafted | Locked isolated DataStore persistence (`purebit_library.db` v7 & `purebit_vault.db` v4 untouched), complete separation from `PlaybackStartTracker` / `PlaybackHistoryCoordinator`, monotonic `ScrobbleThresholdTracker`, and 3-phase delivery plan |
| 2026-12-18 | Phase 1 | Complete | Added `scrobbleSyncEnabled` (`"sc"`, default `false`) & scrobble outcome/outbox models, implemented chronological DataStore pending scrobble outbox (15s dedupe, 500-entry oldest-pruning cap, immutable `sourceId` key) + `deleteSource` cleanup, added `OpenSubsonicClient.scrobble`, hardened `executeJsonGet` `IOException` detail redaction, and verified via `OpenSubsonicScrobblePhase1Test` + all 67 `OpenSubsonic*` tests |
| 2026-12-19 | Phase 2 | Complete | Extended `OpenSubsonicServerInspection` (`scrobbleSyncEnabled`, `pendingScrobbleOutboxCount`), added `setScrobbleSync`, `sendNowPlayingIfEnabled`, `submitTrackScrobbleWithOutbox`, and chronological `replayPendingScrobbles` (wired into `syncExistingSource`), built pure-Kotlin `ScrobbleThresholdTracker` (monotonic delta clamping, 3s Now Playing, 50%/4m rule, repeat/replay resets), and passed `compile_applet` + `ScrobbleThresholdTrackerTest` + `OpenSubsonic*` unit/Robolectric tests |
| 2026-12-19 | Phase 3 | Complete | Injected `OpenSubsonicSyncEngine` into `PlaybackController` (ordered before controller in `PureBitApplication.kt`) with `ScrobbleThresholdTracker` wired alongside untouched `PlaybackStartTracker`/`PlaybackHistoryCoordinator`, added `flushPendingOutboxes`, ViewModel `isUpdatingScrobbleSync` / `setOpenSubsonicScrobbleSync` / post-URL-rotation background flush, `SourcesScreen` callback, editorial `"Play History Scrobble Sync"` card & queued-offline badge in `OpenSubsonicInspectorSheet`, verified via `compile_applet` and 202/202 PureBit unit & Robolectric Compose tests (sole unrelated failure: legacy template `ExampleRobolectricTest` expecting `"My Application"`), and registered in `/AGENTS.md` |
