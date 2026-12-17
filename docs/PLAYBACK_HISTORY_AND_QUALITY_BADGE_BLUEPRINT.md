# PureBit Dual-Database Playback History & `qualityBadge` — Architecture Blueprint

> **Status:** Complete (4 of 4 Phases Complete)  
> **Owner:** PureBit Architecture  
> **Charter:** Governed by root `/AGENTS.md`  
> **Builds On:** `/docs/VAULT_BLUEPRINT.md`, `/docs/NEON_ARCHIVE_OPENSUBSONIC_BLUEPRINT.md`, `/docs/NEON_ARCHIVE_QOL_BLUEPRINT.md`  
> **Consolidates:** `/docs/NEON_ARCHIVE_QUALITY_BADGE_BLUEPRINT.md` (combines both DB schema updates into a single clean v4→v5 / v2→v3 upgrade)  
> **Scope:** Combine (1) `neonForensics.qualityBadge` persistence & Track Details rendering into `purebit_library.db` v5, and (2) immediate play-start 200-track Playback History across both `purebit_library.db` (v5) and `purebit_vault.db` (v3) with dedicated `History` tabs in both Library and My Vault—zero data loss, zero file paths in Vault, and zero impact on Bit-Perfect playback.

---

## 1. Problem Statement & Core Vision

- **User Problem:**
  1. **Ephemeral Discovery Plays Get Lost:** When listening across large OpenSubsonic (`Neon Archive`), WebDAV, or local libraries—especially on shuffle or long queues—a listener may hear a great track without catching its title, album, or artist in the moment. Without a dedicated recently-played log, it is hard to find that track again to Favorite it, add it to a Playlist, or save it into My Vault.
  2. **Vault Listening Needs Its Own Portable History:** Tracks curated into My Vault can be played across OpenSubsonic streams or offline downloads, and should have their own clean, portable 200-track Vault history inside `purebit_vault.db` (restorable across devices via Google Drive / SAF backups) separate from the Library discovery index.
  3. **Missing `qualityBadge` Persistence in Track Details:** Neon Archive sends `neonForensics.qualityBadge` (e.g. `"🔊 E-AC-3 (2-Channel Surround)"`) which is parsed during Sync to classify codecs accurately, but is not yet persisted in `purebit_library.db` or displayed in `TrackDetailsSheet`.

- **Core Solution:**
  1. **Single Clean Upgrade for Both Databases:**
     - `purebit_library.db` (**v4 → v5** via non-destructive `MIGRATION_4_5`): Adds `forensics_quality_badge` to `tracks` and creates `playback_history` (200-track cap).
     - `purebit_vault.db` (**v2 → v3** via non-destructive `MIGRATION_2_3`, `SCHEMA_TAG = "purebit_vault_v3"`): Creates `vault_playback_history` (200-track cap, zero file paths or URLs).
  2. **Immediate Play-Start Recording (Streaming-App Feel):** Record tracks the moment active playback begins (on `playQueue` with `autoPlay = true`, auto-advance, user skip, or first active play of a restored session)—never waiting for an artificial 5-second timer, never double-logging pause/resume, and never logging cold-start passive session restores or transient external `"Open with PureBit"` files.
  3. **Move-to-Top Deduplication & 200-Track Rolling Cap:** Replaying a track moves it cleanly to the top with a fresh `played_at` timestamp (incrementing `play_count`) while keeping all 200 slots dedicated to 200 distinct recently played tracks; entries beyond 200 are pruned atomically inside the same Room `@Transaction`.
  4. **Dedicated `History` Tabs in Library & My Vault:** Add `History` to both `LibraryScreen` and `VaultWorkspaceView` `ScrollableTabRow`s with live playback, 1-tap Favorite, Save to Vault, Add to Playlist, Track Details, and Clear History actions.

- **Locked Design Decisions:**
  1. **Combine All Schema Changes Into One Upgrade (`library v5` / `vault v3`):** Avoid two separate migrations by delivering `forensics_quality_badge` and `playback_history` together in `purebit_library.db` v5, and `vault_playback_history` in `purebit_vault.db` v3.
  2. **Immediate Recording on Active Play Start (No 5-Second Delay):** Match Apple Music / Spotify / YouTube Music responsiveness—the instant a track begins actively playing, log it asynchronously on `Dispatchers.IO`. Guard cleanly against passive cold-start session restores (`autoPlay = false`) and pause/resume of the already-logged active track.
  3. **Last-Played / Move-to-Top Deduplication Capped at 200 Unique Tracks:** Key Library history by `history_key` (`track.id`) and Vault history by `vault_track_id` (`vault_id`). Each replay updates `played_at` and increments `play_count` cleanly in place, keeping up to 200 distinct songs.
  4. **Strict Dual-DB Separation & Zero Paths in `purebit_vault.db`:**
     - `playback_history` (`purebit_library.db`) logs all non-transient Library tracks (`LOCAL`, `OPENSUBSONIC`, `WEBDAV`, `DIRECT_URL`) with a nullable `FOREIGN KEY(track_id) ON DELETE SET NULL` + lightweight metadata snapshot so entries stay readable even if a track is later removed on rescan.
     - `vault_playback_history` (`purebit_vault.db`) logs only tracks that already belong to My Vault (played either directly from My Vault or matched via `vault_track_links` / normalized metadata signature when played from Library/OpenSubsonic). It stores only `vault_track_id`, `played_at`, `play_count`, and safe enum category `delivery_mode` (`"STREAM"`, `"OFFLINE"`, `"LOCAL"`, `"VAULT"`)—**zero URLs, zero `source_id`s, zero file paths**.
  5. **Verbatim `qualityBadge` Storage & Clean Forensics Grid Placement:** Persist trimmed `neonForensics.qualityBadge` in `tracks.forensics_quality_badge`, include it in `TrackEntity.hasNeonForensics`, render it as a `QUALITY BADGE` tile inside `TrackDetailsSheet` Section 3B (**NEON ARCHIVE FORENSICS**) and **Copy Info** without cluttering the top badge row.

---

## 2. Non-Negotiable Invariants

1. **Zero Audio Quality & Playback Latency Regression:** History recording runs strictly asynchronously on `Dispatchers.IO` inside `runCatching` and never blocks Media3 `ExoPlayer`, `DefaultAudioSink`, gapless transitions, raw `format=raw` streaming, or Android 14+ Bit-Perfect USB DAC routing.
2. **Dual-Database Isolation & Backup Compatibility:**
   - `purebit_vault.db` (**v3**) continues to have **zero** `stream_uri`, `source_id`, `relative_path`, or `artwork_path` columns and stays backward-compatible with v1/v2 backup restores via `MIGRATION_1_2` + `MIGRATION_2_3`.
   - `purebit_library.db` (**v5**) upgrades non-destructively via `MIGRATION_4_5` preserving 100% of existing sources, tracks, downloads, playlists, sessions, and Vault links.
3. **Transient External File & Cold-Start Safety:** Files launched via external `ACTION_VIEW` (`ExternalAudioResolver.isTransientExternalTrack`) and passive `restoreLastSavedSession()` calls never write into `playback_history` or `vault_playback_history`.
4. **Universal Server Compatibility:** Standard Navidrome, Gonic, Airsonic, LMS, Ampache, and local libraries keep `forensics_quality_badge = NULL` and continue operating identically.
5. **Editorial Qobuz Design System & Accessibility:** Follow `MaterialTheme.colorScheme`, `LocalPureBitColors.current`, `MonoSpecStyle`, `48.dp` touch targets, `strings.xml` content descriptions, `BackHandler` behavior, and `snake_case` `Modifier.testTag(...)`.

---

## 3. System Architecture & Data Contracts

```text
┌───────────────────────────────────────────────────────────────────────────────────────────┐
│               Dual-Database Playback History & `qualityBadge` Architecture                 │
│                                                                                           │
│  [ 1. Immediate Play-Start Signal (Dispatchers.Main → Dispatchers.IO) ]                   │
│    PlaybackController (user playQueue / active skip / auto-advance / unpause restored)    │
│      ├─ Skip if isTransientExternalTrack(track) or cold-start restoreLastSavedSession()   │
│      ├─ Skip if same track already logged in current continuous play segment              │
│      └─ Async Dispatchers.IO callback ──▶ PlaybackHistoryCoordinator                      │
│           ├─▶ PureBitRepository.recordPlaybackHistory(track) ──▶ purebit_library.db (v5)  │
│           │     └─ @Transaction: upsert `playback_history` (move-to-top) + trim > 200     │
│           └─▶ If matched in Vault (VaultLink or signature)                                │
│                 └─ VaultRepository.recordVaultPlaybackHistory(vaultId, deliveryMode)      │
│                      └─ @Transaction: upsert `vault_playback_history` (zero paths, ≤200) │
│                                                                                           │
│  [ 2. Neon Archive `qualityBadge` Pipeline ]                                              │
│    OpenSubsonicJsonParser ──▶ OpenSubsonicTrackMapper ──▶ tracks.forensics_quality_badge  │
│      └─ TrackEntity.hasNeonForensics == true ──▶ TrackDetailsSheet Section 3B & Copy Info │
│                                                                                           │
│  [ 3. Editorial UI Tabs ]                                                                 │
│    LibraryScreen: [Tracks | Albums | Artists | Playlists | Favorites | History]           │
│    VaultWorkspaceView: [Tracks | Albums | Artists | Playlists | Favorites | History]      │
└───────────────────────────────────────────────────────────────────────────────────────────┘
```

### Key Schema & Data Contracts

1. **`purebit_library.db` (v5) Additions (`Entities.kt`, `Daos.kt`, `PureBitDatabase.kt`):**
   - `TrackEntity`:
     - Add `@ColumnInfo(name = "forensics_quality_badge") val forensicsQualityBadge: String? = null`
     - Include `!forensicsQualityBadge.isNullOrBlank()` in `hasNeonForensics`.
   - New Entity `PlaybackHistoryEntity` (`tableName = "playback_history"`):
     - `@PrimaryKey @ColumnInfo(name = "history_key") val historyKey: String` (`track.id` for Library tracks)
     - `@ColumnInfo(name = "track_id") val trackId: String?` (`FOREIGN KEY` → `tracks(id)` `ON DELETE SET NULL`)
     - `@ColumnInfo(name = "played_at") val playedAt: Long` (indexed descending / queried `ORDER BY played_at DESC`)
     - `@ColumnInfo(name = "play_count") val playCount: Int = 1`
     - Snapshot fallback fields: `title`, `artist`, `album`, `codec`, `sample_rate_hz`, `bit_depth`, `bitrate_kbps`, `is_lossless`, `is_hi_res`, `duration_ms`, `artwork_path`
   - Relation POJO `PlaybackHistoryItem`:
     - `@Embedded val entry: PlaybackHistoryEntity`
     - `@Relation(parentColumn = "track_id", entityColumn = "id", entity = TrackEntity::class) val liveTrack: TrackWithDownload?`
   - `PlaybackHistoryDao`:
     - `observeHistory(limit = 200): Flow<List<PlaybackHistoryItem>>`
     - `@Transaction suspend fun recordAndTrim(entry: PlaybackHistoryEntity, maxEntries: Int = 200)` (preserves & increments prior `play_count` if `history_key` exists, updates `played_at` & snapshot, then trims oldest rows beyond `maxEntries`)
     - `deleteByKey(historyKey: String)` & `clearAll()`
   - `PureBitDatabase.MIGRATION_4_5`:
     - `ALTER TABLE tracks ADD COLUMN forensics_quality_badge TEXT DEFAULT NULL`
     - `CREATE TABLE IF NOT EXISTS playback_history (...)` + indices on `track_id` and `played_at`

2. **`purebit_vault.db` (v3) Additions (`VaultEntities.kt`, `VaultDaos.kt`, `PureBitVaultDatabase.kt`):**
   - `PureBitVaultDatabase`: `version = 3`, `SCHEMA_TAG = "purebit_vault_v3"`, add `MIGRATION_2_3`.
   - New Entity `VaultPlaybackHistoryEntity` (`tableName = "vault_playback_history"`):
     - `@PrimaryKey @ColumnInfo(name = "vault_track_id") val vaultTrackId: String` (`FOREIGN KEY` → `vault_tracks(vault_id)` `ON DELETE CASCADE`)
     - `@ColumnInfo(name = "played_at") val playedAt: Long`
     - `@ColumnInfo(name = "play_count") val playCount: Int = 1`
     - `@ColumnInfo(name = "delivery_mode") val deliveryMode: String = ""` (strictly enum-like tag: `"STREAM"`, `"OFFLINE"`, `"LOCAL"`, `"VAULT"` — zero URLs/paths)
   - Relation POJO `VaultHistoryEntryWithTrack`:
     - `@Embedded val history: VaultPlaybackHistoryEntity`
     - `@Relation(parentColumn = "vault_track_id", entityColumn = "vault_id") val vaultTrack: VaultTrackEntity`
   - `VaultHistoryDao`:
     - `observeVaultHistory(limit = 200): Flow<List<VaultHistoryEntryWithTrack>>`
     - `@Transaction suspend fun recordAndTrim(vaultTrackId: String, playedAt: Long, deliveryMode: String, maxEntries: Int = 200)`
     - `deleteEntry(vaultTrackId: String)` & `clearAll()`
   - `PureBitVaultDatabase.MIGRATION_2_3`:
     - `CREATE TABLE IF NOT EXISTS vault_playback_history (...)` + index on `played_at`
     - `INSERT OR REPLACE INTO vault_meta (key, value) VALUES ('schema_tag', 'purebit_vault_v3')`

3. **Playback Trigger Contract (`PlaybackController.kt` & `PureBitViewModel.kt`):**
   - Inject a lightweight callback `onTrackPlaybackStarted: (TrackWithDownload) -> Unit` (or expose from `PlaybackController`) triggered strictly when active audio playback begins on a non-transient track:
     - Triggered inside `applyQueueAndPlay(..., autoPlay = true, persistSession = true)` for the initial track.
     - Triggered inside `onMediaItemTransition(mediaItem, reason)` when playback is active (`sessionPlaybackActivated || controller.playWhenReady`) for `AUTO`, `SEEK`, or `REPEAT` transitions.
     - Triggered inside `onIsPlayingChanged(true)` if `!sessionPlaybackActivated` (e.g., user hits Play on a cold-start restored session) and deduplicated by `lastRecordedHistoryTrackId` so pausing/resuming the same track never re-triggers.
   - `PureBitViewModel` handles `onTrackPlaybackStarted` on `viewModelScope.launch(Dispatchers.IO)`:
     1. Calls `repository.recordPlaybackHistory(item)` (`purebit_library.db`).
     2. Checks Vault resolution (via `vaultLinks` cache or `vaultRepository.findVaultTrackIdForLocalTrack(item.track)`), and if matched, resolves safe `deliveryMode` (`"OFFLINE"` if downloaded cloud file, `"STREAM"` if online cloud track, `"LOCAL"` if local SAF file) and calls `vaultRepository.recordVaultPlaybackHistory(vaultId, deliveryMode)` (`purebit_vault.db`).

---

## 4. Phased Implementation Plan (One Phase at a Time)

### Phase 1 — Dual-DB Upgrades (`purebit_library.db` v5 + `purebit_vault.db` v3) & `qualityBadge` Persistence
- [x] Add `forensicsQualityBadge` to `TrackEntity` (updating `hasNeonForensics`), add `PlaybackHistoryEntity` + `PlaybackHistoryItem`, and create `PlaybackHistoryDao` with `@Transaction recordAndTrim(..., maxEntries = 200)` in `Entities.kt` / `Daos.kt`.
- [x] Upgrade `PureBitDatabase` to `version = 5` with non-destructive `MIGRATION_4_5` (`forensics_quality_badge` + `playback_history` table/indices), and expose `playbackHistoryFlow` / `recordPlaybackHistory` / `deleteHistoryEntry` / `clearPlaybackHistory` in `PureBitRepository`.
- [x] Add `VaultPlaybackHistoryEntity` + `VaultHistoryEntryWithTrack` + `VaultHistoryDao` (`recordAndTrim` max 200) and upgrade `PureBitVaultDatabase` to `version = 3` (`SCHEMA_TAG = "purebit_vault_v3"`, non-destructive `MIGRATION_2_3`), exposing `vaultHistoryFlow` / `recordVaultPlaybackHistory` / `deleteVaultHistoryEntry` / `clearVaultHistory` in `VaultRepository` (preserving `vaultMutex` + `dbEpoch` hot reload).
- [x] Update `OpenSubsonicTrackMapper.mapSongToTrackEntity(...)` to persist `forensicsQualityBadge`.
- [x] Add Robolectric unit tests verifying `MIGRATION_4_5` (preserving all v4 rows + 11 forensics/RG columns), `MIGRATION_2_3` (preserving v1/v2 Vault tracks & playlists), 200-entry rolling cap trimming, Move-to-Top deduplication + `play_count` increment, and `forensicsQualityBadge` mapping.
- **Verification Gate:** `compile_applet` + targeted `./gradlew :app:testDebugUnitTest --tests "com.example.OpenSubsonic*" --tests "com.example.*History*"` pass cleanly.

### Phase 2 — Track Details `qualityBadge` UI & Immediate Play-Start Recording Engine
- [x] Update `TrackDetailsSheet.kt` Section 3B (**NEON ARCHIVE FORENSICS**) to display a clean `QUALITY BADGE` `SpecMetricTile` and include `forensicsQualityBadge` in `buildTrackDetailsSummary` ("Copy Info") while keeping the hero chip row clean and `Navidrome`/`Gonic` untouched.
- [x] Wire `PlaybackController` immediate play-start callback (handling `playQueue`, active track transitions, unpausing cold-start restored sessions, ignoring passive session restore + pause/resume duplicates + `ExternalAudioResolver.isTransientExternalTrack`) and connect `PureBitViewModel` (`historyItems`, `vaultHistoryItems`, `playFromHistory`, `removeHistoryItem`, `clearLibraryHistory`, `removeVaultHistoryItem`, `clearVaultHistory`).
- [x] Add unit tests verifying `PlaybackHistoryCoordinator` / trigger rules (immediate record, pause/resume non-duplication, transient-track exclusion, Vault link matching + safe `deliveryMode` tags) and `TrackDetailsSheet` summary output with `qualityBadge`.
- **Verification Gate:** `compile_applet` + targeted unit tests pass cleanly.

### Phase 3 — Library `History` Tab UI (Quick Actions for Missed Discoveries)
- [x] Add `HISTORY("History")` to `LibraryTab` inside `LibraryScreen.kt` (`ScrollableTabRow`) with `testTag("library_tab_history")`.
- [x] Render Library History rows showing live/snapshot artwork, Title, Artist · Album, `AudioSpecBadge`, relative/clock `playedAt` timestamp (`MonoSpecStyle`), `playCount` pill (when >1), source indicator (`Local` / `Cloud` / `Offline Ready`), plus 1-tap **Play** (from history queue), **Favorite**, **Save to Vault**, **Add to Playlist**, **Remove from History**, and a top header **"Clear History"** button with confirmation dialog.
- [x] Respect active `LibrarySourceFilter` & `searchQuery` cleanly, and provide an informative editorial empty state when no history exists yet.
- [x] Add Robolectric / JVM tests covering source-filter & search scoping of Library history items and fallback rendering for missing/rescan-removed snapshot rows.
- **Verification Gate:** `compile_applet` + targeted tests pass cleanly.

### Phase 4 — My Vault `History` Tab UI & End-to-End Verification
- [x] Add `HISTORY("History")` to `VaultTab` inside `VaultWorkspaceView.kt` (`testTag("vault_tab_history")`).
- [x] Render portable Vault History entries resolved against live `resolvedTracks` (showing `STREAM` / `OFFLINE` / `LOCAL` delivery badge, `MISSING` dimmed state with 1-tap `Link` when unlinked on a new device, played timestamp, `playCount`, 1-tap **Play**, **Favorite**, **Add to Vault Playlist**, **Track Info**, and **Clear Vault History**).
- [x] Ensure `VaultBackupManager` & Google Drive sync handle `purebit_vault.db` v3 seamlessly (`SCHEMA_TAG = "purebit_vault_v3"`, zero path columns verified).
- [x] Update `/AGENTS.md` (library DB v5, vault DB v3, blueprint registry) and mark `/docs/PLAYBACK_HISTORY_AND_QUALITY_BADGE_BLUEPRINT.md` `Complete (4 of 4 Phases Complete)`.
- **Verification Gate:** Full `compile_applet` + full PureBit JVM unit test suite pass cleanly.

---

## 5. Progress Log

| Date | Phase | Status | Notes |
| :--- | :--- | :--- | :--- |
| 2026-12-16 | Blueprint | Draft | Discussed and locked all 5 user requirements: immediate play-start recording (streaming-app feel), Move-to-Top 200-track rolling cap across both `purebit_library.db` (v5) and `purebit_vault.db` (v3, zero paths), dedicated `History` tabs in Library & My Vault, and consolidated `forensics_quality_badge` persistence + Track Details display. |
| 2026-12-16 | Phase 1 | Complete | Added `forensics_quality_badge` & `playback_history` in `PureBitDatabase` v5 (`MIGRATION_4_5`), `vault_playback_history` (zero path columns) in `PureBitVaultDatabase` v3 (`MIGRATION_2_3`, `SCHEMA_TAG = "purebit_vault_v3"`), repository/mapper wiring, and Room-validated Robolectric migration + 200-cap tests in `PlaybackHistoryPhase1Test`. |
| 2026-12-16 | Phase 2 | Complete | Added `QUALITY BADGE` tile & clipboard summary output in `TrackDetailsSheet`, built deterministic `PlaybackStartTracker` + `PlaybackHistoryCoordinator` for immediate asynchronous dual-DB play-start logging (deduplicating pause/resume, ignoring cold-start restores & external URIs, resolving manual Vault pins & portable `deliveryMode`), exposed `PureBitViewModel` history flows/actions, and verified via `PlaybackHistoryPhase2Test`. |
| 2026-12-16 | Phase 3 | Complete | Added `History` tab to `LibraryScreen`, built modular `PlaybackHistoryComponents` (live + rescan-removed `NOT INDEXED` snapshot fallback rows, relative/clock played timestamps, `playCount` pill, quick Favorite/Vault/Playlist/Download/Details/Remove actions, confirmed Clear History dialog, active source filter & search scoping, and editorial empty states), and verified via Robolectric unit + Compose UI tests in `PlaybackHistoryPhase3Test`. |
| 2026-12-16 | Phase 4 | Complete | Added `History` tab to `VaultWorkspaceView` backed by `VaultHistoryComponents` (`STREAM`/`OFFLINE`/`LOCAL`/`VAULT` delivery pills, `MISSING` + 1-tap `Link`, `REVIEW` handling, timestamps, `playCount` pills, Favorite/Playlist/Track Info/Remove/Clear actions, `VaultPortableTrackInfoSheet` for unlinked tracks), hardened `VaultBackupManager` v3 restore verification, updated `AGENTS.md`, and passed all unit/Compose/backup verification tests in `PlaybackHistoryPhase4Test` and full suite. |
