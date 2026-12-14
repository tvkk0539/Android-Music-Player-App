# PureBit Neon Archive Quality-of-Life Enhancements — Architecture Blueprint

> **Status:** Complete (2 of 2 Phases Complete)  
> **Owner:** PureBit Architecture  
> **Charter:** Governed by root `/AGENTS.md`  
> **Builds On:** `/docs/NEON_ARCHIVE_OPENSUBSONIC_BLUEPRINT.md` (4/4 Phases Complete)  
> **Scope:** Add two optional quality-of-life upgrades for Neon Archive OpenSubsonic sources—(1) a persistent Offline Pending Star Outbox that replays missed `/rest/star` and `/rest/unstar` changes before catalog pulls during Sync, and (2) clean `[Provider · Quality]` edition pill rendering on Library Album cards and Album drilldowns—while preserving 100% compatibility with Navidrome, Gonic, classic Subsonic, offline-first guarantees, and zero database migrations.

---

## 1. Problem Statement & Core Vision

- **User Problem:**
  1. **Offline / Expired-Tunnel Favorites Don't Catch Up on Sync:** When `twoWayStarSyncEnabled` is ON and the user favorites or unfavorites a Neon Archive track while offline (or while a 6-hour `trycloudflare.com` tunnel session has expired), the immediate `/rest/star` or `/rest/unstar` call fails gracefully and saves locally—but those missed outbound changes are never replayed when the user later reconnects/rotates the URL and taps **Sync**.
  2. **Long Bracketed Edition Tags Clutter Album Cards:** Neon Archive disambiguates multi-platform and multi-quality releases using trailing album title suffixes like `[Qobuz · 24B/96kHz FLAC]`, `[Amazon · 24B/48kHz FLAC]`, `[Apple · E-AC-3]`, `[Tidal · 16B/44.1kHz FLAC]`, or `[Deezer · 16B/44.1kHz FLAC]`. On compact 2-column album cards (`maxLines = 1`), long album names truncate before the edition tag is visible, hiding which master/provider each card represents.

- **Core Solution:**
  1. **Coalescing Pending Star Outbox in `PureBitPreferences` (DataStore) + Replay-Before-Pull Sync:** Queue failed outbound `(sourceId, songId, starred)` operations in a lightweight, per-song coalescing outbox inside `PureBitPreferences` (zero Room schema changes). At the start of `OpenSubsonicSyncEngine.syncExistingSource`, replay queued operations for that `sourceId` first—dropping succeeded items immediately and preserving still-offline items—before pulling server catalog updates.
  2. **Presentation-Layer `AlbumEditionBadgeParser` + Editorial Mono Edition Pill:** Parse recognized trailing `[<Provider> · <Quality>]` suffixes strictly at the UI presentation layer in `LibraryScreen` (Album Grid cards and Album Drilldown header), displaying the clean base album title alongside a subtle `JetBrains Mono` pill badge while keeping raw `TrackEntity.album` grouping keys 100% intact so multi-platform & multi-quality editions never merge.

- **Locked Design Decisions:**
  1. **Store the Pending Star Outbox in `PureBitPreferences` (DataStore) — Zero Database Migrations:** Both `purebit_library.db` (v4) and `purebit_vault.db` (v2) remain untouched. Keeping the outbox in `PureBitPreferences` alongside `OpenSubsonicCredentials` avoids schema churn, cleans up atomically on `deleteSource`, and stays fast and tiny.
  2. **Key Outbox Entries by Immutable `(sourceId, songId)` (Not `rootUri`):** If a user stars tracks while offline, rotates the Neon Archive `trycloudflare.com` URL in place via "Update Server URL", and taps **Sync**, the outbox seamlessly replays against the newly rotated URL because `sourceId` never changes.
  3. **Idempotent Last-Write-Wins Coalescing:** Toggling star → unstar → star on the same song while offline coalesces into a single entry (`starred = true`) rather than replaying redundant historical transitions.
  4. **Strict Opt-In Default-OFF & Unstar Protection on Replay Failure:**
     - When `twoWayStarSyncEnabled == false`, PureBit never writes to the outbox and never replays `/rest/star` or `/rest/unstar`.
     - During `syncExistingSource`, if a queued `unstar` fails to reach the server due to a transient error, its `songId` is excluded from inbound `song.isStarred` merging during that sync pass so the server's stale star never resurrects a locally unfavorited track.
     - If the server responds with Subsonic error `code == 70` (track deleted/not found on server), the dead outbox item is pruned cleanly instead of retrying forever.
  5. **Strict Provider-Allowlisted Edition Parsing (Never Mutate DB Grouping Keys):** `AlbumEditionBadgeParser` only extracts trailing `[<Provider> · <Quality>]` tags whose provider prefix matches a known streaming/mastering provider (e.g., `Qobuz`, `Tidal`, `Amazon`, `Apple`, `Deezer`, `Bandcamp`, `HDtracks`, `Beatport`, `7digital`, `Presto`, `Mora`, `OTOTOY`, `Spotify`, `YouTube`, `SoundCloud`, `SACD`, `Vinyl`, `CD`, `WEB`) separated by `·` (or `•` / `|`) from a non-empty quality string. Standard Navidrome/Gonic/local brackets like `Abbey Road [2019 Mix]` or `Kind of Blue [Remastered]` remain 100% untouched. Raw `AlbumSummary.album` stays the canonical grouping, grid key, search, and drilldown filter key so distinct editions never merge.

---

## 2. Non-Negotiable Invariants

1. **Zero Audio Quality Regression:** Neither enhancement touches Media3 `ExoPlayer`, `DefaultAudioSink`, gapless transitions, raw `format=raw` streaming, or Android 14+ Bit-Perfect USB DAC routing.
2. **Dual-Database Purity (Zero Schema Changes):**
   - `purebit_library.db` stays **v4** (no migration required; `TrackEntity.album` retains exact server edition strings so grouping keys stay distinct).
   - `purebit_vault.db` stays **v2** (100% untouched; zero URLs, zero outbox entries, zero breaking backup changes).
3. **Offline-First & Credential Hygiene:** Local Room favorites always persist instantaneously before any network I/O. Outbox entries store only `(sourceId, songId, starred, updatedAtMs)`—zero passwords, salts, tokens, or URLs. All error logs pass through `OpenSubsonicAuthSigner.redactUrl(...)`.
4. **Universal Server Compatibility:** Navidrome, Gonic, Airsonic-Advanced, LMS, Ampache, and classic Subsonic 1.16.1 libraries continue working identically with zero UI clutter when Two-Way Star Sync is OFF or album titles lack Neon Archive edition tags.
5. **Editorial Visual Cohesion:** Edition pills use PureBit's Editorial Qobuz dark-first M3 tokens (`MonoSpecStyle`, `LocalPureBitColors.current`, subtle hairline borders, zero raw hex strings in Composables, `testTag` annotations, and `strings.xml` resources).

---

## 3. System Architecture & Data Contracts

```text
┌────────────────────────────────────────────────────────────────────────────────────────┐
│                    Neon Archive QoL Enhancements Architecture                          │
│                                                                                        │
│  [ Enhancement 1: Offline Pending Star Outbox & Replay-Before-Sync ]                   │
│    User toggles Favorite (Library / Now Playing)                                       │
│      ├─ 1. Immediate local Room update (instant UI + offline-first)                    │
│      └─ 2. OpenSubsonicSyncEngine.syncTrackStarToServer(track, starred)                │
│             ├─ twoWayStarSyncEnabled == false ──▶ NO-OP (0 I/O, 0 outbox writes)       │
│             └─ twoWayStarSyncEnabled == true                                           │
│                  ├─ Try immediate /rest/star or /rest/unstar                           │
│                  ├─ Success ──▶ clear any stale outbox entry for (sourceId, songId)    │
│                  └─ Failure (offline / tunnel expired / 5xx)                           │
│                       └─▶ PureBitPreferences.enqueuePendingStar(sourceId, songId, *)   │
│                                                                                        │
│    User taps Sync (OpenSubsonicSyncEngine.syncExistingSource)                          │
│      ├─ Step A: If twoWayStarSyncEnabled == true, replay pending outbox for sourceId   │
│      │    ├─ Success or Subsonic code 70 ──▶ remove entry from DataStore outbox        │
│      │    └─ Transient failure ──▶ keep entry queued; guard unstar against pull merge  │
│      └─ Step B: Pull catalog via fetchAllCatalogSongs & upsert into Room               │
│                                                                                        │
│  [ Enhancement 2: Clean Provider & Edition Pill Rendering in Library Albums ]          │
│    Room TrackEntity.album (raw, untouched — guarantees separate edition groups)        │
│      └─ AlbumSummary.album ──▶ AlbumEditionBadgeParser.parse(album.album)              │
│           ├─ Matches "[Qobuz · 24B/96kHz FLAC]" ──▶ baseTitle + mono edition pill      │
│           └─ Normal title "[2019 Remaster]"     ──▶ unchanged title, no pill           │
│                └─ Rendered in LibraryScreen (Albums Grid Card + Album Drilldown)       │
└────────────────────────────────────────────────────────────────────────────────────────┘
```

### Key Data Contracts & Signatures

1. **Pending Star Outbox Model (`OpenSubsonicModels.kt`):**
   ```kotlin
   data class PendingOpenSubsonicStar(
       val sourceId: String,
       val songId: String,
       val starred: Boolean,
       val updatedAtMs: Long = System.currentTimeMillis()
   )

   data class OpenSubsonicOutboxReplayResult(
       val replayedCount: Int = 0,
       val failedCount: Int = 0,
       val droppedDeadCount: Int = 0,
       val failedUnstarSongIds: Set<String> = emptySet()
   )
   ```

2. **DataStore Outbox Persistence (`PureBitPreferences.kt`):**
   - Stored under a single lightweight JSON map preference key (`KEY_OPENSUBSONIC_PENDING_STARS = stringPreferencesKey("opensubsonic_pending_stars_json")`) keyed by `"$sourceId|$songId"` for O(1) last-write-wins coalescing:
     - `suspend fun enqueuePendingOpenSubsonicStar(entry: PendingOpenSubsonicStar)`
     - `suspend fun removePendingOpenSubsonicStar(sourceId: String, songId: String)`
     - `suspend fun getPendingOpenSubsonicStars(sourceId: String): List<PendingOpenSubsonicStar>` (sorted oldest-first by `updatedAtMs`)
     - `suspend fun clearPendingOpenSubsonicStarsForSource(sourceId: String)` (invoked when a source is deleted)

3. **Star Sync Result & Engine Replay (`OpenSubsonicSyncEngine.kt`):**
   - Add `enum class OpenSubsonicStarSyncOutcome { SKIPPED_DISABLED, SYNCED_NOW, QUEUED_OFFLINE }`
   - `syncTrackStarToServer(track, starred): Result<OpenSubsonicStarSyncOutcome>`:
     - Attempts immediate `/rest/star` or `/rest/unstar` when enabled; on transient failure, persists to outbox and returns `Result.success(QUEUED_OFFLINE)` so the ViewModel can display a crisp snackbar: `"Saved locally · queued to sync on next server Sync"`.
   - `replayPendingStars(source, credentials): OpenSubsonicOutboxReplayResult`:
     - Invoked at the start of `syncExistingSource` before `client.fetchAllCatalogSongs(...)` whenever `credentials.twoWayStarSyncEnabled` is `true`.
     - Reports progress via `onProgress` (`"Replaying N pending favorite changes…"`).
     - Passes `excludedInboundStarSongIds = replayResult.failedUnstarSongIds` into `OpenSubsonicTrackMapper.mapSongToTrackEntity(...)` so a failed offline unstar is never reverted by a stale server flag.
   - Add `val pendingStarOutboxCount: Int = 0` to `OpenSubsonicServerInspection` so `OpenSubsonicInspectorSheet` displays a subtle status pill on the Two-Way Star Sync card whenever offline changes are queued (`"N queued for next Sync"`).

4. **Album Edition Parser (`AlbumEditionBadgeParser.kt` in `ui/screens/` or `source/opensubsonic/`):**
   ```kotlin
   data class ParsedAlbumEdition(
       val baseTitle: String,
       val provider: String? = null,
       val qualitySpec: String? = null
   ) {
       val hasEditionTag: Boolean
           get() = !provider.isNullOrBlank() && !qualitySpec.isNullOrBlank()

       val pillLabel: String?
           get() = if (hasEditionTag) "$provider · $qualitySpec" else null
   }
   ```
   - Recognizes trailing `[Provider · Quality]` tags (e.g. `[Qobuz · 24B/96kHz FLAC]`, `[Amazon · 24B/48kHz FLAC]`, `[Apple · E-AC-3]`, `[Tidal · 16B/44.1kHz FLAC]`, `[Deezer · 16B/44.1kHz FLAC]`), normalizing spacing cleanly while keeping standard non-provider brackets completely untouched.

- **Threading Boundaries:**
  - All DataStore outbox reads/writes and `/rest/star` / `/rest/unstar` replay calls execute strictly on `Dispatchers.IO`.
  - `AlbumEditionBadgeParser.parse(...)` is pure, allocation-light, and memoized via `remember(album.album)` inside Compose.

---

## 4. Phased Implementation Plan (One Phase at a Time)

### Phase 1 — Offline Pending Star Outbox & Replay-Before-Sync
- [x] Add `PendingOpenSubsonicStar`, `OpenSubsonicStarSyncOutcome`, and `OpenSubsonicOutboxReplayResult` to `OpenSubsonicModels.kt`.
- [x] Add atomic, coalescing pending-star outbox methods (`enqueuePendingOpenSubsonicStar`, `removePendingOpenSubsonicStar`, `getPendingOpenSubsonicStars`, `clearPendingOpenSubsonicStarsForSource`) to `PureBitPreferences.kt`.
- [x] Update `OpenSubsonicSyncEngine.syncTrackStarToServer` to clear stale outbox entries on immediate success and enqueue on offline/transient failure (strictly gated behind `twoWayStarSyncEnabled == true`).
- [x] Update `OpenSubsonicSyncEngine.syncExistingSource` to replay queued `/rest/star` & `/rest/unstar` entries first before pulling the server catalog (handling Subsonic error `code == 70` pruning and protecting failed unstars from inbound merge).
- [x] Update `PureBitViewModel` (`syncOpenSubsonicFavoriteAsync` snackbar copy, `deleteSource` outbox cleanup) and show subtle pending count badge on the Two-Way Star Sync card in `OpenSubsonicInspectorSheet` when `pendingStarOutboxCount > 0`.
- [x] Add JVM/Robolectric unit tests (`OpenSubsonicNeonQolPhase1Test.kt`) covering outbox coalescing (star→unstar→star), replay-before-catalog-fetch ordering, mid-replay partial failure retention, Subsonic code 70 dead-entry pruning, rotating URL continuity via immutable `sourceId`, and default-OFF zero-outbox invariant.
- **Verification Gate:** `compile_applet` + targeted `./gradlew :app:testDebugUnitTest --tests "com.example.OpenSubsonic*"` pass cleanly.

### Phase 2 — Clean Provider & Edition Pill Rendering in Library Albums
- [x] Create pure-Kotlin `AlbumEditionBadgeParser` supporting `[Qobuz · ...]`, `[Amazon · ...]`, `[Apple · ...]`, `[Tidal · ...]`, `[Deezer · ...]` (and standard audiophile provider allowlist) while leaving ordinary bracketed album titles (`[Remastered]`, `[Deluxe Edition]`, `[2019 Mix]`) untouched.
- [x] Update `LibraryScreen.kt` Album Grid cards (`LibraryTab.ALBUMS`) to display `parsed.baseTitle` cleanly and render a subtle editorial `MonoSpecStyle` `[Provider · Quality]` pill badge (`testTag("album_edition_pill_...")`) when present—without altering `AlbumSummary.album` grouping keys, search matching, or multi-edition separation.
- [x] Update `LibraryScreen.kt` `DrilldownView` (`LibraryDrilldown.Album`) header to render `parsed.baseTitle` + the subtle mono edition pill badge while preserving exact edition track filtering.
- [x] Add JVM unit tests (`OpenSubsonicNeonQolPhase2Test.kt`) verifying parsing across all Neon Archive provider/quality variants, non-provider bracket preservation, multi-edition non-merging in `deriveAlbumsFromTracks`, and search compatibility.
- [x] Update `/AGENTS.md` and mark `/docs/NEON_ARCHIVE_QOL_BLUEPRINT.md` `Complete (2 of 2 Phases Complete)`.
- **Verification Gate:** Full `compile_applet` + full PureBit JVM unit test suite pass cleanly.

---

## 5. Progress Log

| Date | Phase | Status | Notes |
| :--- | :--- | :--- | :--- |
| 2026-12-14 | Blueprint | Draft | Inspected `OpenSubsonicSyncEngine.kt`, `PureBitViewModel.kt`, `PureBitDatabase.kt`, `PureBitPreferences.kt`, `PureBitRepository.kt`, `LibrarySourceFilter.kt`, and `LibraryScreen.kt`; locked 2-phase QoL blueprint with zero DB schema changes (`purebit_library.db` stays v4, `purebit_vault.db` stays v2). |
| 2026-12-14 | Phase 1 | Complete | Added coalescing DataStore pending-star outbox keyed by immutable `(sourceId, songId)`, replay-before-catalog-pull in `OpenSubsonicSyncEngine.syncExistingSource` with Subsonic error 70 pruning and failed-unstar inbound protection, queued status snackbar + inspector pending badge, `deleteSource` outbox cleanup, and Robolectric unit test suite (`OpenSubsonicNeonQolPhase1Test`). Verified with `compile_applet` and full OpenSubsonic/PureBit JVM test suite. |
| 2026-12-14 | Phase 2 | Complete | Added pure-Kotlin `AlbumEditionBadgeParser`, editorial `AlbumEditionPill` composable (`EditorialComponents.kt`), clean base title + mono edition pill rendering on `LibraryScreen` Album Grid cards and Album Drilldown header without mutating raw `AlbumSummary.album` grouping keys, and JVM unit test suite (`OpenSubsonicNeonQolPhase2Test`). Verified with `compile_applet` and full PureBit JVM unit test suite. |
