# PureBit Multi-Source ReplayGain Identity, Priority Routing & Guarded Analysis — Architecture Blueprint

> **Status:** Complete (4 of 4 Phases Complete)  
> **Owner:** PureBit Architecture  
> **Charter:** Governed by root `/AGENTS.md`  
> **Companion Blueprints:**  
> - `/docs/REPLAYGAIN_PLAYBACK_BLUEPRINT.md` (3/3 Phases Complete)  
> - `/docs/REPLAYGAIN_R128_ENGINE_BLUEPRINT.md` (4/4 Phases Complete + Sync Polish)  
> - `/docs/NEON_ARCHIVE_OPENSUBSONIC_BLUEPRINT.md` (4/4 Phases Complete)  
> **Scope:** Independent three-identity ReplayGain persistence (`Embedded File Tag`, `Neon Archive / Server Tag`, `PureBit R128 Engine`) in `purebit_library.db` (v7), strict Embedded-first playback priority resolution with a Neon-Archive-scoped `Neon Archive vs. Local R128` Audio Engine setting (leaving Navidrome/Gonic unaffected), automatic post-download embedded tag extraction, pre-analysis confirmation warning dialogs to prevent accidental redundant scans, and side-by-side active provenance visibility in Track Details & Signal Path.

---

## 1. Problem Statement & Core Vision

- **User Problem:**
  1. Right now `purebit_library.db` stores only a **single shared ReplayGain slot** (`rg_track_gain`, `rg_track_peak`, `rg_album_gain`, `rg_album_peak` + one `rg_source` tag). Running PureBit's on-device EBU R128 engine overwrites any pre-existing **Neon Archive / Server** or **Embedded File Tag** ReplayGain values stored for that track.
  2. Listeners who stream and download offline tracks from **Neon Archive** (which already ships rich `neonForensics` telemetry + server ReplayGain) want:
     - **Immediate streaming & offline ReplayGain playback** using Neon Archive's metadata without needing manual R128 analysis.
     - **Strict Embedded Priority:** Whenever an audio file carries real `EMBEDDED_TAG` ReplayGain inside its own header, playback **must always prefer the Embedded File Tag**—even if Neon Archive and PureBit Local R128 values also exist.
     - **Neon Archive vs. Local R128 Setting:** When no Embedded tag exists and both Neon Archive and PureBit Local R128 profiles are present, users need an explicit Audio Engine switch choosing whether **Neon Archive** (default) or **Local PureBit R128** governs playback—scoped strictly to Neon Archive tracks so standard **Navidrome, Gonic, Airsonic, and other OpenSubsonic servers remain completely unaffected**.
     - **Accidental Re-Analysis Protection:** Tapping *Analyze ReplayGain* on a track or album that **already** has ReplayGain (from Neon Archive, Embedded File Tags, or PureBit R128) should warn the user and ask for confirmation before running, while untagged tracks start immediately.
     - **Zero-Confusion Track Info:** Track Details should clearly show *which* ReplayGain identity is **`[ACTIVE]`** for playback alongside any other stored ReplayGain identities on that track.

- **Core Solution:**
  Upgrade `purebit_library.db` (`v6 → v7`) with **three isolated ReplayGain identity slots** per track (`embedded_rg_*`, `server_rg_*`, `r128_rg_*`) alongside cached active projection columns (`rg_*`, `rg_source`), extract embedded ReplayGain headers cleanly on offline download completion (`OfflineDownloadService`), introduce a DataStore setting `ReplayGainNeonPriority` (`PREFER_NEON_SERVER` vs. `PREFER_LOCAL_R128`) scoped to `track.hasNeonForensics` inside `ReplayGainResolver`, gate manual re-analysis behind smart `ReplayGainOverwriteWarningDialog` / `ReplayGainAlbumWarningDialog` prompts, and render full multi-source attribution in `TrackDetailsSheet` and `SignalPathBottomSheet`.

- **Locked Architectural Decisions:**
  1. **Three Isolated ReplayGain Identities in `purebit_library.db` (v7):** Each track preserves `EMBEDDED_TAG`, `OPENSUBSONIC_SERVER`, and `PUREBIT_R128_ENGINE` in separate column groups so no source ever erases another.
  2. **Lean `purebit_vault.db` Preserved (Zero Vault Schema Bloat):** `purebit_vault.db` stays at **`v4`** (`SCHEMA_TAG = "purebit_vault_v4"`), continuing to store the curated/effective portable ReplayGain profile (`rg_*`, `rg_source`) so all existing Google Drive / SAF backups remain 100% compatible. On restore, `VaultReplayGainHydrator` routes Vault values into the matching identity column (`r128_rg_*`, `server_rg_*`, or `embedded_rg_*`) cleanly without clobbering other identities.
  3. **Strict Playback Precedence Contract:**
     - **Rule 1 (Always):** `EMBEDDED_TAG` always takes #1 priority whenever present on any track.
     - **Rule 2 (Neon Archive tracks — `hasNeonForensics == true`, when `EMBEDDED_TAG` absent):**
       - `PREFER_NEON_SERVER` (Default): `OPENSUBSONIC_SERVER` → `PUREBIT_R128_ENGINE`
       - `PREFER_LOCAL_R128`: `PUREBIT_R128_ENGINE` → `OPENSUBSONIC_SERVER`
     - **Rule 3 (Standard Navidrome / Gonic / WebDAV / Local tracks — `hasNeonForensics == false`, when `EMBEDDED_TAG` absent):**
       - Completely unaffected by the Neon setting: `PUREBIT_R128_ENGINE` → `OPENSUBSONIC_SERVER`.
  4. **Neon Forensics Derived ReplayGain Fallback (`OpenSubsonicTrackMapper`):** If a Neon Archive payload carries `song.replayGain`, store it directly in `server_rg_*`. If `song.replayGain` is absent/incomplete while `neonForensics.lufs` is finite, automatically derive `server_rg_track_gain = (-18.0 - forensics.lufs).coerceIn(-30.0, 24.0)` and `server_rg_track_peak = 10^(truePeakDbtp / 20.0)` into `server_rg_*` so every Neon Archive forensically-scanned stream/download is immediately ReplayGain-ready.
  5. **Pre-Analysis Warning Guard:** Whenever a target track (or one or more tracks in a target album) already holds ReplayGain in *any* identity (`EMBEDDED_TAG`, `OPENSUBSONIC_SERVER`, or `PUREBIT_R128_ENGINE`), show a warning confirmation dialog before invoking `ReplayGainAnalysisCoordinator`. Tracks/albums with zero ReplayGain launch without prompting.

---

## 2. Non-Negotiable Invariants

1. **Zero Source Audio Mutation & Bit-Perfect USB Protection:** Original SAF audio files and offline cache files remain bit-exact untouched. Bit-Perfect USB DAC locks (`BitPerfectStatus.BIT_PERFECT_LOCKED`) still bypass ReplayGain DSP unconditionally regardless of which source identity won resolution.
2. **Thread & Pipeline Isolation:** Offline tag inspection (`OfflineDownloadService` / `AudioTagInspector`), Room migrations, multi-source resolution, and R128 decoding never run on the Main thread.
3. **Navidrome / Standard OpenSubsonic Non-Interference Law:** Standard OpenSubsonic servers (`hasNeonForensics == false`) never expose Neon-only badges or get routed by `ReplayGainNeonPriority`. Their server tags, embedded file tags, and manual R128 runs work independently.
4. **Non-Destructive Database Upgrades:** `PureBitDatabase` `MIGRATION_6_7` must migrate 100% of existing `v6` rows safely in SQL, preserving every existing `rg_*` measurement inside its corresponding source identity columns (`embedded_rg_*`, `server_rg_*`, or `r128_rg_*`) alongside all `forensics_*` telemetry.
5. **Vault Purity & Zero Dead-End UI:** Zero URIs/paths/blobs enter `purebit_vault.db`. All new toggles, warning dialogs, and comparison badges feature `48.dp` minimum touch targets, `strings.xml` accessibility copy, `BackHandler`-clean dismissal, and `snake_case` `testTag`s.

---

## 3. System Architecture & Data Contracts

### 3.1 Multi-Source Storage & Resolution Pipeline

```text
┌────────────────────────────────────────────────────────────────────────────────────────┐
│                       Independent Ingestion Writers (Library DB v7)                    │
├───────────────────────────┬─────────────────────────────┬──────────────────────────────┤
│ LocalFolderScanner        │ OpenSubsonicTrackMapper     │ ReplayGainAnalysisCoordinator│
│ OfflineDownloadService    │ (Neon Archive / Subsonic)   │ (EBU R128 On-Device Engine)  │
│ PlaybackService (file tag)│ • server_rg_*               │ • r128_rg_* + rg_analyzed_at │
│ • embedded_rg_*           │ • (+ forensics.lufs fallback│ • Mirror active → Vault DB   │
└─────────────┬─────────────┴──────────────┬──────────────┴───────────────┬──────────────┘
              │                            │                              │
              ▼                            ▼                              ▼
┌────────────────────────────────────────────────────────────────────────────────────────┐
│                  TrackEntity (purebit_library.db v7 — 3 Isolated Slots)                │
│  [1] embedded_rg_track_gain / _peak / _album_gain / _album_peak                        │
│  [2] server_rg_track_gain   / _peak / _album_gain / _album_peak   (+ forensics_*)      │
│  [3] r128_rg_track_gain     / _peak / _album_gain / _album_peak   (+ rg_analyzed_at)   │
│  [+] Cached active view: rg_track_gain / _peak / _album_gain / _album_peak / rg_source │
└──────────────────────────────────────────┬─────────────────────────────────────────────┘
                                           │ Read by AudioEngineSettings + Track
                                           ▼
┌────────────────────────────────────────────────────────────────────────────────────────┐
│                    ReplayGainResolver (Strict Multi-Source Priority)                   │
│                                                                                        │
│  1. Embedded File Tag present? ───────────────────► USE EMBEDDED_TAG (Always Wins)     │
│  2. No Embedded Tag:                                                                   │
│     ├─ Neon Archive Track (hasNeonForensics == true):                                  │
│     │    ├─ PREFER_NEON_SERVER (Default) ─────────► OPENSUBSONIC_SERVER → R128_ENGINE  │
│     │    └─ PREFER_LOCAL_R128 ────────────────────► R128_ENGINE → OPENSUBSONIC_SERVER  │
│     └─ Standard / Navidrome / Local Track (hasNeonForensics == false):                 │
│          └─ R128_ENGINE → OPENSUBSONIC_SERVER → Vault Fallback                         │
└──────────────────────────────────────────┬─────────────────────────────────────────────┘
                                           │ Emits active ReplayGainDecision
                                           ▼
┌──────────────────────────────────────────┴─────────────────────────────────────────────┐
│  ReplayGainAudioProcessor (Live DSP) │ TrackDetailsSheet (Active + Stored Comparison)  │
│  SignalPathBottomSheet (Active Stage)│ Overwrite Warning Dialogs (Before Manual Run)   │
└────────────────────────────────────────────────────────────────────────────────────────┘
```

---

### 3.2 Dual-Database Schema & Migration Contracts

#### Database 1: `purebit_library.db` (`PureBitDatabase` v6 → **v7**)
Retain existing active-view columns (`rg_track_gain`, `rg_track_peak`, `rg_album_gain`, `rg_album_peak`, `rg_source`, `rg_analyzed_at`) for compatibility with existing queries, and add **12 source-isolated columns** on `tracks`:

| Identity Group | Columns Added (`REAL DEFAULT NULL`) | Writer Authority |
|---|---|---|
| **Embedded File Tag** | `embedded_rg_track_gain`, `embedded_rg_track_peak`, `embedded_rg_album_gain`, `embedded_rg_album_peak` | `LocalFolderScanner`, `OfflineDownloadService`, `PlaybackService` |
| **Server / Neon Archive** | `server_rg_track_gain`, `server_rg_track_peak`, `server_rg_album_gain`, `server_rg_album_peak` | `OpenSubsonicTrackMapper` / `OpenSubsonicSyncEngine` |
| **PureBit R128 Engine** | `r128_rg_track_gain`, `r128_rg_track_peak`, `r128_rg_album_gain`, `r128_rg_album_peak` | `ReplayGainAnalysisCoordinator` (`saveEngineReplayGain`, `saveAlbumEngineReplayGain`) |

**Non-Destructive `MIGRATION_6_7`:**
1. Executes `ALTER TABLE tracks ADD COLUMN ...` for all 12 columns (`REAL DEFAULT NULL`).
2. Atomically backfills existing `v6` rows into their matching isolated slots without losing a single value:
   - Where `rg_source = 'EMBEDDED_TAG'` → copies `rg_*` into `embedded_rg_*`.
   - Where `rg_source = 'OPENSUBSONIC_SERVER'` → copies `rg_*` into `server_rg_*`.
   - Where `rg_source = 'PUREBIT_R128_ENGINE'` → copies `rg_*` into `r128_rg_*`.
   - Where `rg_source = 'NONE'` but numeric `rg_*` values exist → infers `server_rg_*` if `source_type = 'CLOUD'`, else `embedded_rg_*`.

**Active Projection Helper (`TrackEntity.withActiveProjection(neonPriority)` / Domain Model):**
- Keeps `rg_track_gain`, `rg_track_peak`, `rg_album_gain`, `rg_album_peak`, and `rg_source` synchronized with whichever profile is active under the current `ReplayGainNeonPriority` setting whenever any slot updates or `neonPriority` changes, while `ReplayGainResolver.resolve(...)` always evaluates the live identity slots directly from the active `settings.replayGainNeonPriority` so preference toggles take effect instantaneously with zero extra DB writes required!

#### Database 2: `purebit_vault.db` (**Remains at `v4`**, Zero Breaking Schema Changes)
- Continues storing the portable active/curated ReplayGain tuple (`rg_track_gain`, `rg_track_peak`, `rg_album_gain`, `rg_album_peak`, `rg_source`).
- **Reverse-Hydration Update (`VaultReplayGainHydrator`):**
  - Instead of blindly overwriting `tracks.rg_*`, `hydrateReplayGainFromVaultBatch` writes into the **exact slot corresponding to `vaultTrack.replayGainSourceEnum`**:
    - `PUREBIT_R128_ENGINE` → hydrates `r128_rg_*` (preserving existing `embedded_rg_*` and `server_rg_*`).
    - `OPENSUBSONIC_SERVER` → hydrates `server_rg_*` (preserving existing `embedded_rg_*` and `r128_rg_*`).
    - `EMBEDDED_TAG` → hydrates `embedded_rg_*` (preserving existing `server_rg_*` and `r128_rg_*`).
- **Curated Mirroring Rule (`VaultRepository`):**
  - Mirrors the user's explicit `PUREBIT_R128_ENGINE` measurement—or effective curated ReplayGain—to `purebit_vault.db` safely while preserving Vault's zero-path portability invariant.

---

### 3.3 Post-Download & Sync Guarantees

1. **Offline Download Header Inspection (`OfflineDownloadService`):**
   - Right after raw download verification and `AudioHeaderParser.parseStreamHeader(...)`, inspect the downloaded offline file via `AudioTagInspector.parseStreamTags(...)` (and `MediaMetadataRetriever` fallback) on `Dispatchers.IO`.
   - Any embedded `REPLAYGAIN_*` headers found in the downloaded file are persisted cleanly into `embedded_rg_*` **only**—leaving Neon Archive's `server_rg_*` and `forensics_*` untouched in their own columns!
   - Consequence: If a downloaded Neon Archive FLAC contains embedded ReplayGain tags inside the file, **`EMBEDDED_TAG`** automatically becomes available and takes strict #1 playback priority as requested.
2. **OpenSubsonic / Neon Archive Re-Sync (`OpenSubsonicTrackMapper`):**
   - Updates `server_rg_*` and `forensics_*` strictly from the server payload (`song.replayGain`, with `-18.0 - forensics.lufs` fallback only if `song.replayGain` is missing and `neonForensics.lufs != null`).
   - Preserves `embedded_rg_*`, `r128_rg_*`, and `rg_analyzed_at` **100% untouched** across every server sync.
3. **Local Folder Re-Scan (`LocalFolderScanner`):**
   - Updates `embedded_rg_*` from disk headers and **always preserves** `r128_rg_*`, `rg_analyzed_at`, and any hydrated `server_rg_*` untouched across every rescan.

---

### 3.4 DataStore Settings Contract (`PureBitPreferences`)

```kotlin
enum class ReplayGainNeonPriority(
    val label: String,
    val shortLabel: String,
    val subtitle: String
) {
    PREFER_NEON_SERVER(
        label = "Neon Archive / Forensics",
        shortLabel = "NEON",
        subtitle = "When Embedded tags are absent, prefer Neon Archive ReplayGain over local PureBit R128 scans."
    ),
    PREFER_LOCAL_R128(
        label = "Local PureBit R128 Engine",
        shortLabel = "LOCAL R128",
        subtitle = "When Embedded tags are absent, prefer on-device PureBit R128 scans over Neon Archive ReplayGain."
    );
}
```
- Persisted under DataStore key `rg_neon_priority` (default `ReplayGainNeonPriority.PREFER_NEON_SERVER`), exposed on `AudioEngineSettings.replayGainNeonPriority`.
- Wired into `PureBitApplication`'s reactive `combine(settingsFlow, playbackController.state, ...)` collector so toggling the setting in `AudioEngineScreen` immediately updates DSP gain and `SignalPathState` mid-playback.

---

### 3.5 Pre-Analysis Confirmation Dialog UX & Edge Cases

Before invoking `ReplayGainAnalysisCoordinator`, three-dot triggers and Track Details inline actions route through a centralized pre-flight check (`MainViewModel` / UI state holder `PendingReplayGainRequest`):

| Target Scope | Condition | Behavior |
|---|---|---|
| **Single Track** | Track has **no** ReplayGain in `embedded_rg_*`, `server_rg_*`, or `r128_rg_*` | Launches `analyzeSingleTrack` / `analyzeVaultTrack` immediately (zero extra tap). |
| **Single Track** | Track **already** has ReplayGain in `server_rg_*` (Neon Archive + Forensics), `embedded_rg_*`, or `r128_rg_*` | Opens `ReplayGainOverwriteWarningDialog` stating which sources already have measurements (e.g., *"Already has Neon Archive (+ Forensics): Track -7.4 dB · Album -8.1 dB"*), clarifying re-analysis is unnecessary, and offering **Cancel** or **Analyze Anyway (Save Separate R128 Profile)**. |
| **Album** | 0 offline tracks have existing ReplayGain | Launches `analyzeAlbum` / `analyzeVaultAlbum` immediately. |
| **Album (Partial)** | Mix of missing (`missingCount > 0`) and already-tagged (`existingCount > 0`) offline tracks | Opens `ReplayGainAlbumWarningDialog` showing exact counts (*"10 tracks already have Neon/Embedded ReplayGain · 2 tracks missing"*) with 3 crisp choices: **Analyze Missing Only (2)** (Recommended), **Analyze Full Album (12)**, or **Cancel**. |
| **Album (All Tagged)** | 100% of offline tracks already have ReplayGain | Opens `ReplayGainAlbumWarningDialog` warning that all tracks already carry Neon Archive / Embedded / R128 measurements, offering **Cancel** or **Re-analyze Full Album Anyway**. |

**Strict Coordinator Rules for `"Missing Only"` vs `"Full Album"`:**
- Add `ReplayGainAlbumPassMode.MISSING_ONLY_SKIP_EXISTING` alongside `MISSING_FIRST_PRIORITIZED` and `FULL_ALBUM_RECALCULATE`:
  - `MISSING_ONLY_SKIP_EXISTING` analyzes **only** tracks with zero existing ReplayGain (`!hasAnyStoredReplayGain`), committing Track Gain + Peak per missing track without wasting CPU on already-tagged Neon/Embedded tracks (and leaving Album Gain untouched unless all tracks in the album were measured by R128 in the full pass).

---

### 3.6 Editorial UI Enhancements (`AudioEngineScreen`, `TrackDetailsSheet`, `SignalPathBottomSheet`)

1. **`AudioEngineScreen` (`ReplayGainNormalizationSection`):**
   - Adds a compact segmented/radio block **`NEON ARCHIVE SOURCE PRIORITY`** right beneath ReplayGain Preamp / Clipping Protection:
     - Shows active priority chain chip cleanly (e.g. `Embedded > Neon Archive > Local R128` vs `Embedded > Local R128 > Neon Archive`).
     - Explicit reassurance note: *"Embedded file tags always take #1 priority when present. Standard Navidrome, Gonic, and non-Neon streams are unaffected."*
2. **`TrackDetailsSheet` (`REPLAYGAIN LOUDNESS`):**
   - Displays the winning source prominently with an **`[ACTIVE]`** pill (`Embedded File Tag [ACTIVE]`, `Neon Archive / Server Tag [ACTIVE]`, or `PureBit R128 Engine [ACTIVE]`) and exact reason subtitle (e.g., `"Active via Embedded Priority"` / `"Active via Neon Archive Setting"` / `"Active fallback · Measured offline"`).
   - If the track stores additional ReplayGain identities (`embedded_rg_*`, `server_rg_*`, or `r128_rg_*` besides the active one), renders a clean compact **`ALL STORED REPLAYGAIN IDENTITIES`** comparison card listing each present identity's Track & Album Gain/Peak side-by-side (`Embedded File Tag`, `Neon Archive Tag`, `PureBit R128 Engine`).
   - Appends active + stored profile details cleanly to clipboard **Copy Info**.
3. **`SignalPathBottomSheet` (`03 · REPLAYGAIN DSP`):**
   - Continues displaying active gain, peak protection, and active provenance badge (`File Tag` / `Server Tag` / `PureBit R128`) consistent with the winning identity.

---

## 4. Phased Implementation Plan (Strictly One Phase at a Time)

### Phase 1 — Three-Identity Schema (`purebit_library.db` v7), Non-Destructive Migration & Source-Isolated Writers
- [x] Extend `TrackEntity` with the 12 isolated ReplayGain columns (`embedded_rg_*`, `server_rg_*`, `r128_rg_*`), slot helpers (`hasEmbeddedReplayGain`, `hasServerReplayGain`, `hasR128ReplayGain`, `hasAnyReplayGain`), and explicit `TrackEntity` priority resolution helper.
- [x] Implement `PureBitDatabase.MIGRATION_6_7` (`v6 → v7`) with full SQL backfill from `v6` rows into `embedded_rg_*`, `server_rg_*`, or `r128_rg_*` with zero loss of ReplayGain or `forensics_*` columns.
- [x] Update `TrackDao` and `PureBitRepository` with slot-specific writers:
  - `updateEmbeddedReplayGainTags(...)` (writes `embedded_rg_*` only)
  - `saveEngineReplayGain(...)` & `saveAlbumEngineReplayGain(...)` (writes `r128_rg_*` + `rg_analyzed_at` only)
  - `hydrateReplayGainFromVaultBatch(...)` (writes into the matching slot for `vaultTrack.replayGainSourceEnum`)
- [x] Update `LocalFolderScanner`, `OpenSubsonicTrackMapper` (including optional `neonForensics.lufs` fallback when `song.replayGain == null`), `PlaybackService`, and `OfflineDownloadService` (post-download embedded tag extraction into `embedded_rg_*`) so all 3 writers stay strictly isolated.
- [x] Write Robolectric migration & writer isolation tests (`PureBitDatabase MIGRATION_6_7` schema/backfill validation, multi-slot coexistence on downloaded Neon tracks, Navidrome non-interference, and Vault slot hydration).
- **Verification Gate:** `compile_applet` + `./gradlew :app:testDebugUnitTest --tests "com.example.*Migration*" --tests "com.example.ReplayGain*" --tests "com.example.Vault*" --tests "com.example.OpenSubsonic*"` pass.

### Phase 2 — Neon Archive Priority Setting & Multi-Source Playback Resolution Engine
- [x] Add `ReplayGainNeonPriority` enum and `rg_neon_priority` DataStore persistence (`PREFER_NEON_SERVER` default / `PREFER_LOCAL_R128`) in `PureBitPreferences`, `PureBitRepository`, and `PureBitViewModel`.
- [x] Refactor `ReplayGainResolver` (and a companion pure `ReplayGainPrioritySelector` helper) to accept `ReplayGainNeonPriority` and resolve deterministically:
  - `Embedded File Tag` always #1 across all tracks
  - When Embedded absent on `hasNeonForensics == true`: obeys `PREFER_NEON_SERVER` vs `PREFER_LOCAL_R128`
  - When Embedded absent on `hasNeonForensics == false`: obeys `PUREBIT_R128_ENGINE` → `OPENSUBSONIC_SERVER` → Vault fallback (leaving Navidrome/Gonic untouched)
- [x] Wire `settings.replayGainNeonPriority` into `PureBitApplication` live DSP collector and add `ReplayGainNeonPrioritySelector` unit tests covering every matrix cell (all 3 present, 2 present combinations, Neon vs Navidrome scope isolation, and Bit-Perfect USB lock override).
- **Verification Gate:** `compile_applet` + `./gradlew :app:testDebugUnitTest --tests "com.example.ReplayGain*"` pass.

### Phase 3 — Pre-Analysis Warning Dialogs & Missing-Only Album Mode
- [x] Add `ReplayGainAlbumPassMode.MISSING_ONLY_SKIP_EXISTING` to `ReplayGainAnalysisCoordinator` so partial albums can cleanly analyze only untagged tracks without re-scanning tagged Neon/Embedded tracks.
- [x] Add pre-flight inspection & confirmation state (`PendingReplayGainAnalysisPrompt` for single track, vault track, library album, and vault album) in `PureBitViewModel`—skipping prompt immediately when tracks have no ReplayGain, and surfacing `ReplayGainOverwriteWarningDialog` / `ReplayGainAlbumWarningDialog` whenever any target track already carries ReplayGain.
- [x] Wire confirmation dialogs in `MainActivity` / `FullNowPlayingOverlay` (covering all 3-dot triggers and `TrackDetailsSheet` inline trigger cleanly with `BackHandler` safety) plus coordinator & ViewModel unit tests verifying skip-prompt vs warn-before-run behavior.
- **Verification Gate:** `compile_applet` + `./gradlew :app:testDebugUnitTest --tests "com.example.ReplayGainAnalysis*"` pass.

### Phase 4 — Audio Engine Priority Control & Side-by-Side Track Details Attribution UI
- [x] Add **`Neon Archive Source Priority`** segmented control and live priority summary inside `AudioEngineScreen` (`ReplayGainNormalizationSection`).
- [x] Enhance `TrackDetailsSheet` (`REPLAYGAIN LOUDNESS`) and clipboard `Copy Info` to display:
  - Prominent **`[ACTIVE]`** provenance badge on the currently playing ReplayGain profile + selection reason
  - Compact **`ALL STORED REPLAYGAIN IDENTITIES`** comparison breakdown whenever 2+ profiles exist on the same track (`Embedded File Tag`, `Neon Archive / Server Tag`, `PureBit R128 Engine`)
- [x] Refine `SignalPathBottomSheet` (`03 · REPLAYGAIN DSP`) active stage label with clear active identity attribution (`File Tag`, `Neon Archive`, `Server Tag`, `PureBit R128`) and add comprehensive Robolectric Compose UI tests covering Audio Engine toggle, warning dialogs, and side-by-side Track Details provenance.
- **Verification Gate:** Full `compile_applet` + full PureBit JVM unit & Compose Robolectric test suite pass + update `/AGENTS.md` Section 7 blueprint registry.

---

## 5. Progress Log

| Date | Phase | Status | Notes |
| :--- | :--- | :--- | :--- |
| 2026-12-17 | Blueprint | Drafted | Locked 3-identity schema (`purebit_library.db` v7 preserving lean `vault` v4), strict `Embedded > Neon/Local` priority with Neon-scoped Audio Engine switch (`Navidrome` unaffected), post-download embedded tag extraction, pre-analysis warning dialogs, and side-by-side Track Details attribution across 4 phases |
| 2026-12-17 | Phase 1 | Complete | Upgraded `PureBitDatabase` `v6 → v7` (`MIGRATION_6_7`), added 12 isolated `embedded_rg_*`/`server_rg_*`/`r128_rg_*` columns and priority resolution helpers on `TrackEntity`, isolated all writers (`LocalFolderScanner`, `ExternalAudioResolver`, `OfflineDownloadService`, `PlaybackService`, `OpenSubsonicTrackMapper` with `neonForensics.lufs` fallback, `PureBitRepository`, `VaultReplayGainHydrator`), and verified cleanly via `ReplayGainMultiSourcePhase1Test` + full regression suite |
| 2026-12-17 | Phase 2 | Complete | Added `ReplayGainNeonPriority` + `rg_neon_priority` DataStore setting across Preferences/Repository/ViewModel, extracted pure `ReplayGainPrioritySelector`, refactored `ReplayGainResolver` + `PureBitApplication` live DSP collector to enforce `Embedded > (Neon Archive vs Local R128 on Neon tracks)` while keeping Navidrome/Gonic unaffected, and verified all matrix cases in `ReplayGainNeonPriorityPhase2Test` |
| 2026-12-17 | Phase 3 | Complete | Added `ReplayGainAlbumPassMode.MISSING_ONLY_SKIP_EXISTING` to `ReplayGainAnalysisCoordinator`, built `ReplayGainPreFlightInspector` + `ReplayGainPromptController` + `PureBitViewModel` prompt gate across Library/Vault/Now Playing/Track Details triggers, created Editorial `ReplayGainOverwriteWarningDialog` & `ReplayGainAlbumWarningDialog` wired in `MainActivity`, and verified coordinator/controller/UI tests in `ReplayGainAnalysisPhase3Test` |
| 2026-12-17 | Phase 4 | Complete | Added segmented `Neon Archive Source Priority` selector (`EMB > NEON > R128` vs `EMB > R128 > NEON`) + reassurance note in `AudioEngineScreen`, upgraded `TrackDetailsSheet` + `Copy Info` with `[ACTIVE]` attribution, selection reasons, and `ALL STORED REPLAYGAIN IDENTITIES` side-by-side card wired across `MainActivity`, `NowPlayingOverlay`, `LibraryScreen`, and `VaultWorkspaceView`, refined `SignalPathBottomSheet` / `ReplayGainResolver` (`Neon Archive` vs `Server Tag`), and verified `compile_applet` + `ReplayGain*`, `Vault*`, `OpenSubsonic*`, `Audio*`, `PureBit*` suites via `ReplayGainMultiSourcePhase4Test` |
