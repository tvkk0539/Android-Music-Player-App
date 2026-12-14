# PureBit Neon Archive OpenSubsonic Bridge Upgrades — Architecture Blueprint

> **Status:** Complete (4 of 4 Phases Complete)  
> **Owner:** PureBit Architecture  
> **Charter:** Governed by root `/AGENTS.md`  
> **Builds On:** `/docs/OPENSUBSONIC_BLUEPRINT.md` (5/5 Phases Complete)  
> **Scope:** Upgrade PureBit's universal OpenSubsonic 1.16.1 integration for Neon Archive's server bridge—adding in-place rotating URL updates (with optional private Discovery JSON resolution) that preserve `sourceId` and offline downloads, `Semaphore(4)` bounded concurrent album syncing, optional `replayGain` & `neonForensics` telemetry in `TrackDetailsSheet`, and opt-in two-way star sync with `[Collection]` playlist distinction—while keeping 100% backward compatibility with Navidrome, Gonic, classic Subsonic, and offline-first invariants.

---

## 1. Problem Statement & Core Vision

- **User Problem:**
  1. **Rotating Tunnel URLs Break Continuity:** Neon Archive's OpenSubsonic 1.16.1 bridge runs on 6-hour GitHub Actions sessions behind rotating `trycloudflare.com` URLs. Because `OpenSubsonicTrackMapper.sourceIdFor(normalizedBaseUrl)` currently hashes the initial URL, re-adding a rotated URL creates a duplicate `MediaSourceEntity`, generates brand-new `TrackEntity.id`s, orphans existing offline lossless downloads (`DownloadEntity`), breaks Library playlist entries, and forces a full re-index.
  2. **Sequential Album Sync Latency:** `OpenSubsonicClient.fetchViaAlbumList2` currently fetches `/rest/getAlbum` sequentially one album at a time, adding avoidable round-trip latency over Cloudflare tunnels or remote WAN links.
  3. **Missing Forensic & Loudness Telemetry:** Neon Archive enriches OpenSubsonic song payloads with standard `replayGain` (`trackGain`, `trackPeak`, `albumGain`, `albumPeak`) and optional `neonForensics` (`masteringGrade`, `drScore`, `lufs`, `truePeakDbtp`, `transcodeVerdict`, `authenticityBadge`, `nyquistKhz`), which PureBit currently ignores during JSON parsing and in `TrackDetailsSheet`.
  4. **One-Way Favorites & Flat Playlist List:** PureBit favorites are currently local-only with no optional `/rest/star` / `/rest/unstar` sync back to the server, and `[Collection]`-prefixed server playlists render identically to regular playlists inside `OpenSubsonicInspectorSheet`.

- **Core Solution:**
  1. **In-Place URL Rotation + Optional Discovery JSON URL:** Validate `/rest/ping` on the new URL first (or auto-resolve `{"web_url": "https://..."}` from a user-configured private Discovery JSON URL / Gist), then atomically update `MediaSourceEntity.rootUri`, rewrite only the scheme/host/port/base-path of existing `TrackEntity.streamUri` and `artworkPath` rows for that `sourceId`, and migrate cached credentials in `PureBitPreferences`—leaving `sourceId`, all `TrackEntity.id`s, `DownloadEntity` files, `PlaylistTrackCrossRef` entries, `VaultTrackLinkEntity` links, and cached server lyrics 100% intact.
  2. **Bounded Concurrent Album Fetching:** Upgrade `fetchViaAlbumList2` to `suspend` with `Semaphore(4)` on `Dispatchers.IO`, merging results in deterministic album order with monotonic thread-safe `ScanProgress` callbacks.
  3. **Optional `replayGain` & `neonForensics` Telemetry:** Parse both optional JSON objects safely in `OpenSubsonicJsonParser.parseSongObject`, persist nullable columns on `TrackEntity` via a non-destructive `purebit_library.db` `MIGRATION_3_4` (leaving `purebit_vault.db` v2 untouched), and display dedicated editorial sections in `TrackDetailsSheet` only when values are present.
  4. **Opt-In Two-Way Star Sync & `[Collection]` Distinction:** Add `/rest/star` and `/rest/unstar` in `OpenSubsonicClient`, add a per-server opt-in toggle (`twoWayStarSyncEnabled`, **default OFF**) inside `OpenSubsonicInspectorSheet`, and render crisp Champagne Gold `COLLECTION` badges for `[Collection]`-prefixed playlists.

- **Locked Design Decisions:**
  1. **Preserve Immutable `sourceId` Across URL Rotations:** `MediaSourceEntity.id` remains the stable anchor (`opensubsonic_<hash_of_initial_url>`). Because `TrackEntity.id = sha256("$sourceId|os|$songId").take(24)` never incorporates `rootUri`, updating `rootUri` and rewriting track URLs in place guarantees zero broken foreign keys across `downloads`, `playlist_tracks`, `playback_queue_items`, and `vault_track_links`.
  2. **Pre-Flight Ping Before Any Mutation + Zero-Gap Credential Migration:** Never mutate Room or delete old credentials until `/rest/ping` succeeds on the new URL. When migrating credentials in `PureBitPreferences`, insert the new `baseUrl` entry before removing the old one (when changed) inside a single DataStore transaction so in-flight Media3/Coil calls never encounter an unauthenticated gap. Reject updating to a `baseUrl` already owned by another source to prevent credential map collisions.
  3. **Unauthenticated, Size-Capped Discovery JSON Fetch:** Fetching `discoveryUrl` (`{"web_url": "https://..."}`) uses a plain GET without OpenSubsonic auth parameters (so credentials never leak to GitHub Gist or any third-party host), enforces `http://`/`https://` scheme validation, caps response size at 64 KB, and redacts any query secrets before logging/UI display.
  4. **Non-Destructive `purebit_library.db` v3 → v4 Migration Only (`purebit_vault.db` Untouched):** `replayGain` and `neonForensics` live strictly as nullable columns in `purebit_library.db` (`MIGRATION_3_4`, `ALTER TABLE tracks ADD COLUMN ... DEFAULT NULL`) so offline `TrackDetailsSheet` works with zero network latency while `purebit_vault.db` (v2) remains 100% pure and backward-compatible with all existing backups.
  5. **Strict Bit-Perfect Audio & Offline-First Preservation:** `replayGain` is surfaced as read-only audiophile telemetry in `TrackDetailsSheet` (zero DSP gain scaling injected into Media3 `DefaultAudioSink`). Two-way star sync defaults to `OFF` and executes outbound `/rest/star` / `/rest/unstar` strictly asynchronously after local Room favorite persistence succeeds.

---

## 2. Non-Negotiable Invariants

1. **Zero Audio Quality Regression:** Streaming continues using `/rest/stream?id=<songId>&format=raw`, Media3 `DefaultAudioSink` float PCM, gapless playback, and Android 14+ Bit-Perfect USB DAC negotiation remain untouched. `replayGain` values are informational telemetry only and never alter PCM samples.
2. **Dual-Database Purity & Non-Destructive Upgrade:**
   - `purebit_library.db`: Non-destructive `v3 → v4` (`MIGRATION_3_4`) adding 11 nullable columns to `tracks`; zero `INSERT OR REPLACE` on `media_sources` during URL updates (uses explicit SQL `UPDATE` inside `@Transaction` to prevent `ON DELETE CASCADE` wiping tracks/downloads).
   - `purebit_vault.db` (`v2`): Zero schema changes, zero URLs, zero credentials, zero forensic bloat.
3. **Credential Hygiene & Redaction:** Zero passwords, salts, MD5 tokens, API keys, or discovery URLs enter either SQLite database. `discoveryUrl` and `twoWayStarSyncEnabled` live exclusively in `PureBitPreferences` alongside `OpenSubsonicCredentials`. All URLs/errors pass through `OpenSubsonicAuthSigner.redactUrl(...)`.
4. **Universal Server Compatibility:** Navidrome, Gonic, Airsonic-Advanced, LMS, Ampache, Funkwhale, and classic Subsonic 1.16.1 servers continue working identically when `discoveryUrl`, `replayGain`, `neonForensics`, or `[Collection]` prefixes are absent.
5. **Privacy, Play Policy & Editorial Cohesion:** Zero new Android permissions (`INTERNET` / `ACCESS_NETWORK_STATE` already declared). All new dialogs, inspector sections, and Track Details cards follow PureBit's Editorial Qobuz M3 tokens, `48.dp` touch targets, `widthIn(max = ...)` tablet caps, `strings.xml`, and `testTag` conventions.

---

## 3. System Architecture & Data Contracts

```text
┌──────────────────────────────────────────────────────────────────────────────────────┐
│                   Neon Archive OpenSubsonic Bridge Architecture                      │
│                                                                                      │
│  [ Upgrade 1: In-Place URL Rotation & Optional Discovery JSON ]                      │
│    SourcesScreen / OpenSubsonicInspectorSheet ──▶ "Update Server URL" Dialog         │
│      ├─ (Optional) Discovery JSON URL ──▶ Plain GET (64KB cap) ──▶ {"web_url": ...}  │
│      ├─ Pre-flight /rest/ping on newBaseUrl (aborts cleanly if unreachable)          │
│      ├─ PureBitPreferences.migrateOpenSubsonicCredentials(oldBase -> newCreds)       │
│      └─ Room @Transaction:                                                           │
│           1. UPDATE media_sources SET root_uri = newBase WHERE id = sourceId         │
│           2. Rewrite scheme/host/port/basePath of tracks.stream_uri & artwork_path   │
│              (sourceId, TrackEntity.id, DownloadEntity, Playlists, Vault = INTACT)   │
│                                                                                      │
│  [ Upgrade 2: Bounded Concurrent Album Sync ]                                        │
│    OpenSubsonicClient.fetchViaAlbumList2                                             │
│      └─ Paginated getAlbumList2 ──▶ coroutineScope + Semaphore(4) on Dispatchers.IO  │
│           └─ Deterministic index-ordered merge + AtomicInteger monotonic progress    │
│                                                                                      │
│  [ Upgrade 3: Optional ReplayGain & Neon Forensics ]                                 │
│    OpenSubsonicJsonParser.parseSongObject                                            │
│      ├─ optJSONObject("replayGain")    ──▶ OpenSubsonicReplayGain?                   │
│      └─ optJSONObject("neonForensics") ──▶ NeonForensicsMetadata?                    │
│           └─ purebit_library.db (v4, MIGRATION_3_4 nullable cols)                    │
│                └─ TrackDetailsSheet (renders sections ONLY when data present)        │
│                                                                                      │
│  [ Upgrade 4: Opt-In Two-Way Star Sync & Collection Distinction ]                    │
│    OpenSubsonicInspectorSheet                                                        │
│      ├─ Per-server toggle: twoWayStarSyncEnabled (default OFF, DataStore)            │
│      │    └─ Favorite toggle ──▶ Local Room first ──▶ async /rest/star or /unstar    │
│      └─ Server Playlists: "[Collection] ..." ──▶ Gold COLLECTION badge + clean name  │
└──────────────────────────────────────────────────────────────────────────────────────┘
```

### Key Data Contracts & Signatures

1. **Updated `OpenSubsonicCredentials` (`OpenSubsonicModels.kt`):**
   ```kotlin
   data class OpenSubsonicCredentials(
       val baseUrl: String,
       val username: String,
       val secret: String,
       val authMode: OpenSubsonicAuthMode = OpenSubsonicAuthMode.SALTED_TOKEN,
       val discoveryUrl: String = "",
       val twoWayStarSyncEnabled: Boolean = false
   )
   ```
   - Persisted in `PureBitPreferences` JSON under keys `"u"`, `"s"`, `"m"`, optional `"d"` (`discoveryUrl`), optional `"tw"` (`twoWayStarSyncEnabled`). Existing records without `"d"` / `"tw"` decode seamlessly to `""` / `false`.

2. **URL Rewriter (`OpenSubsonicAuthSigner.kt`):**
   ```kotlin
   fun rewriteEndpointBaseUrl(
       existingUrl: String,
       oldBaseUrl: String,
       newBaseUrl: String
   ): String
   ```
   - Rewrites `existingUrl` only if it matches `oldBaseUrl`'s origin + base-path `/rest/...` boundary (via `matchesServerRestEndpoint`).
   - Preserves `/rest/<endpoint>` path segments and non-secret query parameters (`id`, `format=raw`, `size`, `v`, `c`), strips any stray auth params, and swaps in `newBaseUrl`'s scheme, host, port, and base-path segments.
   - Leaves local `file://` / `content://` or unrelated external artwork URLs completely untouched.

3. **Room `MIGRATION_3_4` (`PureBitDatabase.kt`, `Entities.kt`, `Daos.kt`):**
   - `MediaSourceDao`:
     - `@Query("UPDATE media_sources SET root_uri = :newRootUri WHERE id = :sourceId") suspend fun updateRootUri(sourceId: String, newRootUri: String)`
   - `TrackDao`:
     - `@Query("UPDATE tracks SET stream_uri = :streamUri, artwork_path = :artworkPath WHERE id = :trackId") suspend fun updateTrackUris(trackId: String, streamUri: String, artworkPath: String?)`
   - `TrackEntity` nullable columns (all `DEFAULT NULL` in `MIGRATION_3_4`):
     - `rg_track_gain REAL`, `rg_track_peak REAL`, `rg_album_gain REAL`, `rg_album_peak REAL`
     - `forensics_mastering_grade TEXT`, `forensics_dr_score REAL`, `forensics_lufs REAL`, `forensics_true_peak_dbtp REAL`, `forensics_transcode_verdict TEXT`, `forensics_authenticity_badge TEXT`, `forensics_nyquist_khz REAL`

4. **Optional Neon Forensics & ReplayGain Models (`OpenSubsonicModels.kt`):**
   - `OpenSubsonicReplayGain(trackGain, trackPeak, albumGain, albumPeak)` (all `Double? = null`).
   - `NeonForensicsMetadata(masteringGrade, drScore, lufs, truePeakDbtp, transcodeVerdict, authenticityBadge, nyquistKhz)` (all nullable).
   - Attached as optional default-`null` fields on `OpenSubsonicSong` so all existing callers and unit tests compile without modification.

5. **Two-Way Star Sync & Collection Classifier:**
   - `OpenSubsonicClient.starSong(credentials, songId)` (`/rest/star?id=...`) & `unstarSong(credentials, songId)` (`/rest/unstar?id=...`).
   - `OpenSubsonicPlaylistBadge.classify(rawName: String): Pair<Boolean, String>` detecting `[Collection]` prefix (case-insensitive) and returning `(isCollection, cleanDisplayName)`.

- **Threading Boundaries:**
  - All HTTP requests (discovery JSON fetch, `/rest/ping`, `Semaphore(4)` `/rest/getAlbum`, `/rest/star`/`unstar`), JSON parsing, DataStore migrations, and Room transactions execute strictly on `Dispatchers.IO`.
  - Compose UI observes `StateFlow` (`sources`, `openSubsonicInspector`, `allTracks`, `scanProgress`) only.

---

## 4. Phased Implementation Plan (One Phase at a Time)

### Phase 1 — In-Place "Update Server URL" & Optional Discovery JSON URL
- [x] Extend `OpenSubsonicCredentials` with `discoveryUrl: String = ""` and `twoWayStarSyncEnabled: Boolean = false`; upgrade `PureBitPreferences` with backward-compatible encoding/decoding and atomic `migrateOpenSubsonicCredentials(oldBaseUrl, newCredentials)`.
- [x] Add `OpenSubsonicAuthSigner.rewriteEndpointBaseUrl(existingUrl, oldBaseUrl, newBaseUrl)` (pure Kotlin) and `OpenSubsonicJsonParser.parseDiscoveryWebUrl(rawJson)`.
- [x] Add `OpenSubsonicClient.resolveDiscoveryWebUrl(discoveryUrl)` (plain unauthenticated GET, `http`/`https` scheme validation, 64 KB cap, redacted errors).
- [x] Add `MediaSourceDao.updateRootUri`, `TrackDao.updateTrackUris`, and transactional `PureBitRepository.updateOpenSubsonicServerUrlAtomically(...)`.
- [x] Add `OpenSubsonicSyncEngine.updateServerUrl(source, newBaseUrl, discoveryUrl)` (validates `/rest/ping` first, guards against duplicate `baseUrl` collisions, migrates creds, rewrites Room URLs atomically while keeping `sourceId`, `TrackEntity.id`, and `DownloadEntity` intact) + `resolveDiscoveryUrl(...)`.
- [x] Wire ViewModel actions (`updateOpenSubsonicServerUrl`, `resolveOpenSubsonicDiscoveryUrl`) and build the editorial **"Update Server URL"** dialog accessible from both `OpenSubsonicInspectorSheet` and `SourcesScreen`, plus optional Discovery JSON URL field in `AddOpenSubsonicDialog` and the Update URL dialog (with 1-tap **"Fetch from Discovery URL"**).
- [x] Add JVM unit tests covering URL rewriting (stream & artwork, subpaths, custom ports, non-matching URL preservation), discovery JSON parsing & forbidden-scheme rejection, and `sourceId`/`trackId` continuity.
- **Verification Gate:** `compile_applet` + targeted `./gradlew :app:testDebugUnitTest --tests "com.example.OpenSubsonic*"` pass cleanly.

### Phase 2 — Bounded Concurrent Album Fetching (`Semaphore(4)`)
- [x] Refactor `OpenSubsonicClient.fetchViaAlbumList2` to `private suspend fun` using `coroutineScope`, `Semaphore(permits = 4)`, and `async(Dispatchers.IO)` per album.
- [x] Preserve deterministic album order via ordered `awaitAll()` merging into `LinkedHashMap<String, OpenSubsonicSong>`, with thread-safe monotonic `AtomicInteger` progress reporting for `ScanProgress`.
- [x] Add JVM unit tests verifying peak concurrency never exceeds 4 in-flight `/rest/getAlbum` calls, deterministic song ordering despite out-of-order network responses, and monotonic progress counts.
- **Verification Gate:** `compile_applet` + `./gradlew :app:testDebugUnitTest --tests "com.example.OpenSubsonic*"` pass cleanly.

### Phase 3 — Optional `replayGain` & `neonForensics` Support (`purebit_library.db` v4 + `TrackDetailsSheet`)
- [x] Add `OpenSubsonicReplayGain` and `NeonForensicsMetadata` to `OpenSubsonicModels.kt` and attach nullable defaulted properties to `OpenSubsonicSong`.
- [x] Parse `replayGain` and `neonForensics` safely in `OpenSubsonicJsonParser.parseSongObject` (finite-number checks, null/absent safe so standard Navidrome/Gonic/Subsonic payloads remain untouched).
- [x] Add the 11 nullable columns to `TrackEntity`, bump `PureBitDatabase` to `version = 4`, register non-destructive `MIGRATION_3_4`, and map fields in `OpenSubsonicTrackMapper.mapSongToTrackEntity` (confirming `purebit_vault.db` v2 stays untouched).
- [x] Update `TrackDetailsSheet.kt` (and `strings.xml`) to render conditional editorial **Neon Archive Forensics** & **ReplayGain Loudness** grids, hero authenticity/grade status chip, and `"Copy Info"` lines only when present on the track.
- [x] Add JVM unit tests verifying Neon Archive song parsing (full & partial payloads), standard Subsonic/Navidrome null safety, `OpenSubsonicTrackMapper` mapping, and `TrackDetailsSheet` formatting helpers.
- **Verification Gate:** `compile_applet` + `./gradlew :app:testDebugUnitTest --tests "com.example.OpenSubsonic*"` pass cleanly.

### Phase 4 — Opt-In Two-Way Star Sync, `[Collection]` Distinction & Final Audit
- [x] Add `starSong(credentials, songId)` (`/rest/star`) and `unstarSong(credentials, songId)` (`/rest/unstar`) to `OpenSubsonicClient`.
- [x] Expose per-server `twoWayStarSyncEnabled` (default `OFF`) in `OpenSubsonicServerInspection`, `OpenSubsonicSyncEngine` (`setTwoWayStarSync`, `syncTrackStarToServer`, and opt-in inbound merge during rescan), and `PureBitViewModel` (non-blocking async outbound sync hooked into `toggleFavorite` / `confirmRemoveFavorite`).
- [x] Add the per-server **Two-Way Star Sync** toggle card inside `OpenSubsonicInspectorSheet`.
- [x] Add `OpenSubsonicPlaylistBadge` classifier and Champagne Gold **`COLLECTION`** visual badge + clean title display for `[Collection]`-prefixed playlists inside `OpenSubsonicInspectorSheet` (preserving seamless 1-tap import into Library Playlists).
- [x] Add JVM unit tests covering `/rest/star` & `/rest/unstar` execution, opt-in default-OFF guard, inbound favorite merge rules, and `[Collection]` classification; run full regression suite and update `/AGENTS.md` + blueprint status to `Complete (4 of 4 Phases Complete)`.
- **Verification Gate:** Full `compile_applet` + full PureBit JVM unit test suite pass cleanly.

---

## 5. Progress Log

| Date | Phase | Status | Notes |
| :--- | :--- | :--- | :--- |
| 2026-12-14 | Blueprint | Draft | Inspected all 8 OpenSubsonic, Preferences, Database, and UI files; designed 4-phase Neon Archive bridge upgrade plan preserving `sourceId`/offline download continuity, Navidrome/Gonic compatibility, `purebit_vault.db` purity, and Bit-Perfect audio invariants. |
| 2026-12-14 | Phase 1 | Complete | Implemented in-place OpenSubsonic server URL rotation and optional Discovery JSON URL (`{"web_url": "..."}`) resolution: extended `OpenSubsonicCredentials` & backward-compatible `PureBitPreferences` with zero-gap `migrateOpenSubsonicCredentials`, added `OpenSubsonicAuthSigner.rewriteEndpointBaseUrl` & `validateDiscoveryUrl`, `OpenSubsonicJsonParser.parseDiscoveryWebUrl`, unauthenticated 64 KB-capped `OpenSubsonicClient.resolveDiscoveryWebUrl`, explicit SQL `UPDATE` Room transaction preserving `sourceId`, `TrackEntity.id`, offline downloads, playlists, and Vault links, wired `UpdateOpenSubsonicUrlDialog` into `SourcesScreen` and `OpenSubsonicInspectorSheet` plus optional Discovery JSON input in `AddOpenSubsonicDialog`, and verified via `compile_applet` + `OpenSubsonicNeonPhase1Test` + full regression suite. |
| 2026-12-14 | Phase 2 | Complete | Upgraded `OpenSubsonicClient.fetchViaAlbumList2` to bounded `Semaphore(4)` concurrency on `Dispatchers.IO` with structured `coroutineScope` cancellation, index-ordered `awaitAll()` merging into `LinkedHashMap`, and lock-guarded monotonic `AtomicInteger` progress callbacks; verified via `compile_applet` + `OpenSubsonicNeonPhase2Test` (proving concurrency >1 and <=4, deterministic order under reverse latency, and monotonic progress) + full regression suite. |
| 2026-12-14 | Phase 3 | Complete | Added optional `replayGain` (`trackGain`, `trackPeak`, `albumGain`, `albumPeak`) and `neonForensics` (`masteringGrade`, `drScore`, `lufs`, `truePeakDbtp`, `transcodeVerdict`, `authenticityBadge`, `nyquistKhz`) parsing in `OpenSubsonicJsonParser`, persisted 11 nullable columns in `purebit_library.db` via non-destructive `MIGRATION_3_4` (leaving `purebit_vault.db` v2 100% untouched), surfaced conditional editorial Forensics & ReplayGain grids, hero chips, and `"Copy Info"` telemetry in `TrackDetailsSheet`, and verified via `compile_applet` + `OpenSubsonicNeonPhase3Test` + full 68-test regression suite. |
| 2026-12-14 | Phase 4 | Complete | Added `/rest/star` & `/rest/unstar` endpoints (`starSong`/`unstarSong` + `star`/`unstar`) in `OpenSubsonicClient`, wired strictly opt-in (default OFF) per-server Two-Way Star Sync in `OpenSubsonicSyncEngine`, `PureBitViewModel`, and `OpenSubsonicInspectorSheet` (non-blocking outbound sync after local Room save + additive inbound merge on rescan), added `OpenSubsonicPlaylistBadge` and Champagne Gold `COLLECTION` badges + clean display names for `[Collection]`-prefixed playlists, updated `/AGENTS.md`, and verified via `compile_applet` + `OpenSubsonicNeonPhase4Test` + full PureBit regression suite. |
