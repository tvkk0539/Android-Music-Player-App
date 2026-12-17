# PureBit On-Device EBU R128 ReplayGain Engine & Provenance — Architecture Blueprint

> **Status:** Complete (4 of 4 Phases Complete)  
> **Owner:** PureBit Architecture  
> **Charter:** Governed by root `/AGENTS.md`  
> **Companion Blueprint:** `/docs/REPLAYGAIN_PLAYBACK_BLUEPRINT.md` (3/3 Phases Complete)  
> **Scope:** Non-destructive, faster-than-real-time ITU-R BS.1770-4 / EBU R128 loudness & peak measurement engine for offline tracks and albums, provenance-aware Dual-DB persistence (`purebit_library.db` v6 + curated `purebit_vault.db` v4 mirror), three-dot triggers in Now Playing, Track rows, and Album views, and clear provenance differentiation in Track Info and Signal Path telemetry.

---

## 1. Problem Statement & Core Vision

- **User Problem:**
  1. Many offline FLAC, ALAC, WAV, AIFF, and MP3 tracks—and offline-downloaded OpenSubsonic albums whose servers did not run loudness scanning—lack embedded `REPLAYGAIN_*` tags, forcing ReplayGain playback to remain at `0.0 dB` unity.
  2. Users who curate tracks or albums in **My Vault** need an in-app way to measure missing ReplayGain values and preserve those analyzed measurements inside Vault without altering or re-encoding original audio files.
  3. Because streams from servers such as **Neon Archive** also carry server-supplied `replayGain` values alongside locally embedded tags and engine-calculated measurements, listeners need **Track Details** and **Signal Path** to distinguish *where* a track's ReplayGain numbers originated.

- **Core Solution:**
  Build a pure-Kotlin, non-destructive **ITU-R BS.1770-4 / EBU R128** loudness & peak engine fed by a faster-than-real-time offline PCM decoder (`MediaExtractor` + `MediaCodec`, plus direct PCM readers for WAV/AIFF). Measured values and their provenance (`PUREBIT_R128_ENGINE`, `EMBEDDED_TAG`, `OPENSUBSONIC_SERVER`) persist directly into **`purebit_library.db` (v6)** and mirror automatically into **`purebit_vault.db` (v4)** whenever the track is curated in My Vault—leaving every original audio file on disk bit-for-bit untouched.

- **Locked Architectural Decisions:**
  1. **Hybrid Dual-DB Persistence (`Library DB` Always + `Vault DB` When Curated):** Calculated ReplayGain values and provenance (`rg_source`) always save to `purebit_library.db`. Whenever a track or album is curated in My Vault, the values and provenance mirror into `purebit_vault.db` (`vault_tracks`), keeping Vault strictly free of file paths, URIs, or audio blobs.
  2. **Strict Offline-Only Execution Scope:** Audio decoding and loudness analysis run exclusively on physically available offline files (SAF `content://` local folders and completed in-app offline cache `file://` downloads). Remote-only streams never trigger silent audio downloads.
  3. **Always-Available Three-Dot Triggers (Missing-First Album Priority):** All three-dot menus (**Now Playing**, **Track rows**, **Album views** in both Library and Vault) expose ReplayGain Engine analysis for offline items. Album-wide runs automatically prioritize untagged offline tracks first, while allowing an explicit full-album recalculation pass for consistent EBU R128 Album Gain.
  4. **Provenance Transparency Across Now Playing Info & Signal Path:** `TrackDetailsSheet`, clipboard **Copy Info**, and `SignalPathBottomSheet` display clear source attribution distinguishing **PureBit R128 Engine**, **Neon Archive / Server Tag**, and **Embedded File Tag**, plus Vault persistence status.
  5. **Album Gain Completeness Gate:** Single-track runs compute and store `Track Gain` + `Track Peak`. Album runs compute and commit true multi-track `Album Gain` + `Album Peak` only when 100% of that album's tracks are present offline on disk—preventing skewed album loudness from partial downloads.

---

## 2. Non-Negotiable Invariants

1. **Zero Source Audio Mutation:** PureBit **MUST NEVER** write back, rewrite headers, or re-mux user `.flac`, `.m4a`, `.wav`, `.aiff`, or `.mp3` files on disk or inside offline caches. Original SHA-256 checksums stay bit-exact.
2. **Zero Playback & Bit-Perfect Pipeline Interference:** Offline analysis runs completely outside Media3 `ExoPlayer` and `ReplayGainAudioProcessor` on bounded `Dispatchers.IO` / `Dispatchers.Default` workers. Once an active track finishes analyzing, only a lightweight atomic `ReplayGainDecision` recalculation updates the live DSP multiplier cleanly.
3. **Rescan & Sync Protection Law:** Existing folder re-scans (`LocalFolderScanner`) and server syncs (`OpenSubsonicSyncEngine`) **MUST NOT** erase `PUREBIT_R128_ENGINE` values saved in `purebit_library.db`. Higher-authority tags discovered later (`EMBEDDED_TAG` or `OPENSUBSONIC_SERVER`) may upgrade a row only if the user hasn't explicitly pinned an engine override, or following strict provenance rules documented in Section 3.
4. **Dual-Database Purity & Non-Destructive Upgrades:**
   - `purebit_library.db` upgrades cleanly via `MIGRATION_5_6` (`v5 → v6`).
   - `purebit_vault.db` upgrades cleanly via `MIGRATION_3_4` (`v3 → v4`, `SCHEMA_TAG = "purebit_vault_v4"`) adding only tiny numeric/enum columns—never URIs, source IDs, file paths, or binary payloads.
5. **Battery, Memory & Cancellation Safety:** Analysis processes one track at a time (or capped concurrency = `1`), holds only compact `100 ms` block-energy arrays (`DoubleArray`) in memory rather than raw PCM buffers, honors coroutine cancellation cleanly on track/album cancellation or app shutdown, and guards against malformed/zero-duration streams.

---

## 3. System Architecture & Data Contracts

### 3.1 End-to-End Component Diagram

```text
┌─────────────────────────────────────────────────────────────────────────────────┐
│                          Three-Dot Action Entry Points                          │
│  Now Playing MoreVert  │  Library / Vault Track Row  │  Library / Vault Album   │
└────────────┬───────────┴──────────────┬──────────────┴─────────────┬────────────┘
             └──────────────────────────┼────────────────────────────┘
                                        ▼
┌─────────────────────────────────────────────────────────────────────────────────┐
│              ReplayGainAnalysisCoordinator (Application Singleton)              │
│  • Filters target to offline-ready tracks (SAF content:// or downloaded file://)│
│  • Album Queue Planner: prioritizes rg_source == NONE tracks first              │
│  • Enforces Album Completeness Gate before writing Album Gain / Album Peak      │
│  • Exposes ReplayGainAnalysisUiState (progress, current title, cancel handle)   │
└────────────┬───────────────────────────────────────────────────────┬────────────┘
             │ Decodes 1 track at a time (Dispatchers.IO)            │
             ▼                                                       ▼
┌──────────────────────────────────────┐       ┌──────────────────────────────────┐
│ OfflinePcmStreamDecoder              │       │ EbuR128LoudnessAnalyzer          │
│ • Direct PCM path: WAV / AIFF        │ PCM   │ • Dynamic BS.1770 K-Weighting    │
│ • Codec path: MediaExtractor +       ├──────►│   biquads for any sampleRateHz   │
│   MediaCodec (FLAC/ALAC/MP3/AAC/OGG) │Frames │ • 400ms blocks (100ms overlap)   │
│ • Emits normalized Double channels   │       │ • Abs (-70 LKFS) & Rel (-10 LU)  │
│   + exact samplePeak tracking        │       │ • Track LUFS + Combined Album    │
└──────────────────────────────────────┘       └─────────────────┬────────────────┘
                                                                 │
                    ┌────────────────────────────────────────────┴────────────────┐
                    ▼                                                             ▼
┌──────────────────────────────────────┐       ┌──────────────────────────────────┐
│ PureBitDatabase (v6 — Library DB)    │       │ PureBitVaultDatabase (v4)        │
│ • tracks.rg_track_gain / _peak       │Mirror │ • vault_tracks.rg_track_gain     │
│ • tracks.rg_album_gain / _peak       ├──────►│ • vault_tracks.rg_album_gain     │
│ • tracks.rg_source = PUREBIT_R128    │ When  │ • vault_tracks.rg_source         │
│ • tracks.rg_analyzed_at (epoch ms)   │Curated│ • Zero URIs / paths / blobs      │
└──────────────────┬───────────────────┘       └──────────────────────────────────┘
                   │
                   ▼ Triggers live hot-reload if active track changed
┌──────────────────────────────────────┐       ┌──────────────────────────────────┐
│ PlaybackController & Resolver        │       │ TrackDetailsSheet & SignalPath   │
│ • ReplayGainResolver recomputes gain │──────►│ • Shows gain/peak + explicit     │
│ • Updates ReplayGainAudioProcessor   │       │   Provenance Badge & Vault state │
└──────────────────────────────────────┘       └──────────────────────────────────┘
```

---

### 3.2 ITU-R BS.1770-4 / EBU R128 Mathematical Specification

To match industry-standard ReplayGain 2.0 tools (`rsgain`, `loudgain`, `foobar2000`) within `±0.1 dB`, the analyzer implements full floating-point `Double` BS.1770-4 loudness integration rather than naive RMS or peak heuristics:

1. **Sample Normalization (`[-1.0, +1.0]` `Double`):**
   - `16-bit signed`: `sample / 32768.0`
   - `24-bit packed signed`: `sample / 8388608.0`
   - `32-bit signed`: `sample / 2147483648.0`
   - `IEEE Float`: raw float sample directly (`Double`), preserving unclipped inter-sample peaks (`> 1.0` if present).
   - **Sample Peak Tracking:** `samplePeak = max(samplePeak, abs(normalizedSample))` updated continuously across all channels before filtering.

2. **Sample-Rate-Adaptive K-Weighting Filter (`Stage 1 High-Shelf` → `Stage 2 High-Pass`):**
   - Unlike naive implementations that hardcode 48 kHz biquad constants (which corrupt loudness readings on `44.1 kHz` CD audio and `96/192 kHz` Hi-Res masters), PureBit computes exact bilinear-transform biquad coefficients dynamically for the stream's `sampleRateHz`:
     - **Stage 1 (Acoustic Head Shelf):** `f0 = 1681.974450955533 Hz`, `G = +3.999843853973347 dB`, `Q = 0.7071752369554196`.
     - **Stage 2 (Revised Low-Frequency B-Curve High-Pass):** `f0 = 38.13547087602444 Hz`, `Q = 0.5003270373238773`.
   - Each audio channel maintains independent `Direct Form II Transposed` biquad filter delay state (`z1`, `z2`) to minimize floating-point quantization drift.

3. **Multi-Channel Weighting & `400 ms` Gating Blocks (`100 ms` Hop):**
   - Accumulate sum-of-squares energy per `100 ms` sub-window (`stepSamples = sampleRateHz / 10`) weighted by ITU channel weights:
     - Channels `0, 1, 2` (`L, R, C`): `weight = 1.0`
     - LFE channel (channel `3` in `5.1`/`7.1` layouts): `weight = 0.0` (excluded per BS.1770)
     - Surround channels (`Ls, Rs`): `weight = 1.4125375446227544` (`+1.5 dB`)
   - Slide a 4-subwindow (`400 ms`) accumulator across consecutive `100 ms` sub-windows:
     - Block loudness: `L_j = -0.691 + 10.0 * log10(z_j)` (where `z_j` is the `400 ms` channel-weighted mean-square power).
     - Retain only compact block powers `z_j` where `L_j > -70.0 LKFS` (**Absolute Gate**).
     - Compute ungated average power `z_ungated = mean(z_j_above_abs)` → relative threshold `Gamma_r = -0.691 + 10.0 * log10(z_ungated) - 10.0`.
     - Compute final gated power `z_final = mean(z_j where L_j > Gamma_r)`.
     - Track Integrated Loudness: `integratedLufs = -0.691 + 10.0 * log10(z_final)`.

4. **ReplayGain 2.0 Reference Conversion:**
   - ReplayGain 2.0 defines reference loudness at **`-18.0 LUFS`** (equivalent to 89 dB SPL pink noise):
     - `trackGainDb = -18.0 - integratedLufs` (clamped conservatively to `[-30.0, +24.0]` finite range).
     - **True Album Gain Aggregation:** Instead of averaging per-track `dB` numbers, `EbuR128LoudnessAnalyzer` retains each offline track's compact `DoubleArray` of `100 ms` sub-window energies (`~4.8 KB/minute`, so ~`288 KB` for an entire 60-minute album), runs the exact same BS.1770 `400 ms` Absolute + Relative Dual Gate across the concatenated album blocks, and computes:
       - `albumGainDb = -18.0 - combinedAlbumLufs`
       - `albumPeak = tracks.maxOf { it.trackPeak }`

---

### 3.3 Provenance Taxonomy & Dual-Database Schema Contracts

#### New Provenance Enum: `ReplayGainSource`
```kotlin
enum class ReplayGainSource(
    val dbValue: String,
    val displayLabel: String,
    val shortBadge: String
) {
    NONE("NONE", "None", "No Tags"),
    EMBEDDED_TAG("EMBEDDED_TAG", "Embedded File Tag", "File Tag"),
    OPENSUBSONIC_SERVER("OPENSUBSONIC_SERVER", "Neon Archive / Server Tag", "Server Tag"),
    PUREBIT_R128_ENGINE("PUREBIT_R128_ENGINE", "PureBit R128 Engine", "PureBit R128");
}
```

#### Database 1: `purebit_library.db` (`PureBitDatabase` v5 → **v6**)
Existing `rg_track_gain`, `rg_track_peak`, `rg_album_gain`, and `rg_album_peak` columns on `tracks` are reused without breaking existing queries. Add:
- `rg_source: TEXT NOT NULL DEFAULT 'NONE'` (`ReplayGainSource.dbValue`)
- `rg_analyzed_at: INTEGER DEFAULT NULL` (epoch ms when `PUREBIT_R128_ENGINE` last analyzed the track)

**Non-Destructive `MIGRATION_5_6`:**
- Adds `rg_source` and `rg_analyzed_at`.
- Backfills existing populated ReplayGain rows intelligently in a single SQL pass:
  - Where `(rg_track_gain IS NOT NULL OR rg_album_gain IS NOT NULL)` and `source_type = 'CLOUD'`, sets `rg_source = 'OPENSUBSONIC_SERVER'`.
  - Where `(rg_track_gain IS NOT NULL OR rg_album_gain IS NOT NULL)` and `source_type != 'CLOUD'`, sets `rg_source = 'EMBEDDED_TAG'`.

#### Database 2: `purebit_vault.db` (`PureBitVaultDatabase` v3 → **v4**, `SCHEMA_TAG = "purebit_vault_v4"`)
Maintains 100% **zero-path portability** (zero file URIs, zero source IDs, zero audio blobs). Add 5 tiny metadata primitives to `vault_tracks`:
- `rg_track_gain: REAL DEFAULT NULL`
- `rg_track_peak: REAL DEFAULT NULL`
- `rg_album_gain: REAL DEFAULT NULL`
- `rg_album_peak: REAL DEFAULT NULL`
- `rg_source: TEXT NOT NULL DEFAULT 'NONE'`

**Non-Destructive `MIGRATION_3_4`:**
- Executes `ALTER TABLE vault_tracks ADD COLUMN ...` cleanly for all 5 columns and updates `vault_meta['schema_tag'] = 'purebit_vault_v4'`.
- Preserves backward-compatibility with v1/v2/v3 Google Drive & SAF Vault backups cleanly.

#### Sync & Resolution Precedence Rules
1. **Local Folder Re-Scan (`LocalFolderScanner`) & Playback Backfill:**
   - If the track already has `rg_source == PUREBIT_R128_ENGINE`, re-scans and passive `PlaybackService` file inspections **preserve** the `PUREBIT_R128_ENGINE` values and provenance even if the audio file on disk contains older `EMBEDDED_TAG` headers.
   - If the audio file carries **no** embedded ReplayGain tags and `tracks.rg_source` was previously populated (e.g., Vault-hydrated `OPENSUBSONIC_SERVER` or `EMBEDDED_TAG`), re-scans preserve those existing ReplayGain values cleanly.
   - Otherwise, if no R128 override exists and the audio file carries embedded `REPLAYGAIN_*` tags, save them with `rg_source = EMBEDDED_TAG`.
2. **OpenSubsonic / Neon Archive Sync (`OpenSubsonicSyncEngine`):**
   - `neonForensics` (`forensics_*`) and ReplayGain (`rg_*`, `rg_source`) occupy completely separate schema columns—running the local R128 engine **never** mutates Neon Archive forensics metadata.
   - If the server payload provides `replayGain`, write `rg_source = OPENSUBSONIC_SERVER` unless the track already holds `PUREBIT_R128_ENGINE` (or offline-extracted `EMBEDDED_TAG` when the server omits ReplayGain); subsequent server re-syncs always preserve `PUREBIT_R128_ENGINE`.
3. **Vault → Library Reverse-Hydration & Runtime Fallback:**
   - During `VaultReconciliationEngine.reconcileAll`, `approveCandidate`, `approveAllCandidates`, `pinManualLink`, and Vault restore (`VaultBackupManager`), matched Vault tracks holding ReplayGain (`VaultReplayGainHydrator`) automatically hydrate `purebit_library.db` (`TrackEntity`) whenever Library lacks ReplayGain or whenever Vault holds a `PUREBIT_R128_ENGINE` override over non-R128 server/file tags—triggering immediate live `PlaybackController` refresh without touching `forensics_*` columns.
   - `ReplayGainResolver` and `TrackDetailsSheet` also keep a live Vault read fallback (`vaultFallback`) for unlinked or mid-transition playback contexts.
4. **Curated Vault Mirroring Rule:**
   - Whenever `PUREBIT_R128_ENGINE` finishes writing to a `TrackEntity` (or when saving an already-analyzed track/album to My Vault), automatically mirror `rg_track_gain`, `rg_track_peak`, `rg_album_gain`, `rg_album_peak`, and `rg_source` to any matching `VaultTrackEntity` (via `vault_track_links` or normalized track signature), updating `vault_meta['last_modified_ms']` so Google Drive / SAF auto-backups stay fresh.

---

### 3.4 Three-Dot UI Entry Points & Provenance UX

| Surface | Menu Item Label & Behavior | Eligibility / Feedback |
|---|---|---|
| **Now Playing (`MoreVert`)** | `"Analyze ReplayGain (R128)"` if `rg_source == NONE`, or `"Re-analyze with PureBit Engine"` (showing subtitle e.g. `Currently: Neon Archive` / `PureBit R128`) | Enabled when track is offline-ready (`SAF` or completed offline download); disabled with `"Download Offline to Analyze"` subtitle on uncached remote streams |
| **Library Track (`TrackListItem` `MoreVert`)** | `"Analyze ReplayGain (R128)"` / `"Re-analyze ReplayGain"` | Runs single-track R128 analysis on `Dispatchers.IO`, saves to Library DB + mirrors to Vault DB if curated |
| **Vault Track (`VaultTrackListItem` `MoreVert`)** | `"Analyze ReplayGain & Save to Vault"` (prioritized when missing in Vault or missing R128) | Resolves linked offline track (`VaultResolvedTrack.matchedTrack`), computes R128 loudness, saves to both Library DB & `vault_tracks` |
| **Library Album Detail (`MoreVert` / Overflow)** | `"Analyze Album ReplayGain"` (shows missing count badge e.g. `8 missing` or `Full Album Recalc`) | Scans offline tracks prioritizing missing tags first; computes unified `Album Gain` + `Album Peak` when 100% of album tracks are offline; shows non-blocking progress banner |
| **Vault Album Detail (`MoreVert` / Overflow)** | `"Analyze Album ReplayGain to Vault"` | Same missing-first prioritization across all Vault album tracks whose linked library tracks are offline; mirrors both track and album values to `vault_tracks` |

#### Provenance Differentiation inside `TrackDetailsSheet`, `Copy Info` & `SignalPathSheet`
- **`REPLAYGAIN LOUDNESS` Grid (`TrackDetailsSheet`):**
  - Adds a full-width or prominent **REPLAYGAIN SOURCE** tile and provenance badge inside the grid header:
    - **PureBit R128 Engine** (`SignalEmerald` accent, e.g. `PureBit R128 Engine · Saved in Library & Vault`)
    - **Neon Archive / Server Tag** (`StudioCobalt` accent, e.g. `Neon Archive / Server Tag`)
    - **Embedded File Tag** (crisp slate accent, e.g. `Embedded File Tag`)
  - Displays a compact action pill right inside `REPLAYGAIN LOUDNESS` when a track is offline-ready without tags (`"Run R128 Engine"`) so users inspecting empty/missing specs can trigger measurement without backing out.
- **`Copy Info` Clipboard Summary:**
  - Appends `ReplayGain Source: <DisplayLabel> (Vault Synced: Yes/No)` cleanly under the ReplayGain lines.
- **`SignalPathBottomSheet` (`03 · REPLAYGAIN DSP`):**
  - Enriches the active stage summary subtly with origin tag (e.g., `Album Gain · -5.4 dB · PureBit R128` vs `Album Gain · -5.4 dB · Server Tag`) without wrapping overflow lines on narrow screens.

---

## 4. Phased Implementation Plan (Strictly One Phase at a Time)

### Phase 1 — Dual-DB Provenance Schema, Safe Migrations & Rescan Protection
- [x] Add `ReplayGainSource` enum (`NONE`, `EMBEDDED_TAG`, `OPENSUBSONIC_SERVER`, `PUREBIT_R128_ENGINE`) to shared audio/domain models.
- [x] Upgrade `PureBitDatabase` (`v5 → v6`) with `rg_source` + `rg_analyzed_at` on `TrackEntity` and write non-destructive `MIGRATION_5_6` with existing-row provenance backfill.
- [x] Upgrade `PureBitVaultDatabase` (`v3 → v4`, `SCHEMA_TAG = "purebit_vault_v4"`) with nullable `rg_track_gain`, `rg_track_peak`, `rg_album_gain`, `rg_album_peak`, and `rg_source` on `VaultTrackEntity` plus non-destructive `MIGRATION_3_4`.
- [x] Update `LocalFolderScanner`, `OpenSubsonicSyncEngine`, `PlaybackService` backfill, `VaultRepository`, and `ReplayGainResolver` (Vault DB read fallback + `PUREBIT_R128_ENGINE` rescan protection).
- [x] Write Robolectric Room migration tests verifying `v5 → v6` (`purebit_library.db`) and `v3 → v4` (`purebit_vault.db`) zero-data-loss upgrades plus rescan preservation tests.
- **Verification Gate:** `compile_applet` + `./gradlew :app:testDebugUnitTest --tests "com.example.*Migration*" --tests "com.example.Vault*" --tests "com.example.ReplayGain*"` pass.

### Phase 2 — Pure-Kotlin EBU R128 Analyzer & Faster-Than-Real-Time Offline PCM Decoder
- [x] Implement `EbuR128LoudnessAnalyzer` in pure Kotlin `Double`:
  - Dynamic sample-rate-adaptive K-weighting biquads (`44.1 kHz` through `192 kHz+`)
  - ITU channel weights (excluding LFE, `+1.5 dB` surrounds)
  - `400 ms` blocks (`100 ms` overlap), Absolute (`-70 LKFS`) + Relative (`-10 LU`) gates
  - `-18.0 LUFS` ReplayGain mapping, sample peak tracking, and multi-track combined album block gating
- [x] Implement `OfflineAudioPcmDecoder`:
  - Direct streaming PCM path for uncompressed WAV / AIFF
  - Bounds-safe `MediaExtractor` + `MediaCodec` faster-than-real-time PCM decoder (`16-bit`, `24-bit`, `32-bit`, `Float`) for FLAC, ALAC, MP3, AAC, OGG/Opus with coroutine cancellation & safety timeouts
- [x] Add comprehensive deterministic unit tests:
  - Synthesized `1 kHz` `-18.0 LUFS` full-scale & scaled sine wave calibration (`±0.05 dB` tolerance)
  - Sample-rate invariance across `44.1 kHz`, `48 kHz`, `96 kHz`, and `192 kHz`
  - Gated silence immunity (`-70 LKFS` & `-10 LU` relative gate tests)
  - Combined multi-track Album Gain verification (unequal track durations proving non-simple-average accuracy)
- **Verification Gate:** `compile_applet` + `./gradlew :app:testDebugUnitTest --tests "com.example.EbuR128*"` pass.

### Phase 3 — Analysis Coordinator, Album Priority Queue & Live Playback Hot-Reload
- [x] Build `ReplayGainAnalysisCoordinator` (`StateFlow<ReplayGainAnalysisUiState>`) inside `PureBitApplication`:
  - Strict `isOfflineReady` guard (SAF `content://` + completed `file://` downloads only)
  - Single-track analysis entry point + Missing-First album analysis planner + full-album recalculation option
  - Album completeness gate (`Album Gain` + `Album Peak` written only when all album tracks are offline)
  - Transactional commit to `PureBitDatabase` + automatic mirroring to `PureBitVaultDatabase` when curated (`vault_meta` timestamp update)
  - Immediate hot-reload of `ReplayGainResolver` / `ReplayGainAudioProcessor` / `SignalPathState` if the currently playing track or album updates
- [x] Expose clean actions & UI state flows in `PureBitViewModel`.
- [x] Write coordinator unit tests (missing-first queue ordering, partial-album `Album Gain` gate, Vault mirroring on curated tracks, cancellation safety, and remote-only rejection).
- **Verification Gate:** `compile_applet` + `./gradlew :app:testDebugUnitTest --tests "com.example.ReplayGainAnalysis*"` pass.

### Phase 4 — Three-Dot Menus, Non-Blocking Progress Banner & Provenance UI Differentiation
- [x] Wire ReplayGain Engine options into all requested three-dot menus (respecting `48.dp` touch targets & accessibility `contentDescription` / `testTag`s):
  - Now Playing `MoreVert` menu
  - Library `TrackListItem` `MoreVert` menu
  - Vault `VaultTrackListItem` `MoreVert` menu
  - Library Album header overflow `MoreVert` menu + Album card/header triggers
  - Vault Album header overflow `MoreVert` menu + Album card/header triggers
- [x] Render sleek non-blocking analysis progress pill/banner (track progress, count, cancel button, and completion Snackbar confirming Library / Vault save).
- [x] Enhance `TrackDetailsSheet` (`REPLAYGAIN LOUDNESS` section + `REPLAYGAIN SOURCE` provenance badge + inline `"Run R128 Engine"` quick action when untagged offline), clipboard `Copy Info`, and `SignalPathBottomSheet` (`03 · REPLAYGAIN DSP` provenance label).
- [x] Add Robolectric Compose UI tests covering three-dot menu actions, disabled/offline-required state on uncached cloud tracks, and provenance differentiation (`PureBit R128 Engine` vs `Neon Archive / Server Tag` vs `Embedded File Tag`), update `/AGENTS.md`, and mark all phases complete.
- **Verification Gate:** Full `compile_applet` + full PureBit JVM unit test suite pass.

---

## 5. Progress Log

| Date | Phase | Status | Notes |
| :--- | :--- | :--- | :--- |
| 2026-12-17 | Blueprint | Approved | Locked Hybrid Dual-DB storage (`Library v6` + `Vault v4` mirror when curated), Offline-Only decoding scope, Three-Dot triggers with missing-first album priority, ITU-R BS.1770-4 / EBU R128 DSP math, and provenance differentiation spec; ready for Phase 1 approval |
| 2026-12-17 | Phase 1 | Complete | Added `ReplayGainSource`, non-destructive `PureBitDatabase MIGRATION_5_6` (`v6`) and `PureBitVaultDatabase MIGRATION_3_4` (`v4`, zero paths), R128 rescan/sync preservation, curated Vault mirroring, `ReplayGainResolver` Vault fallback, and passing Robolectric migration/provenance tests |
| 2026-12-17 | Phase 2 | Complete | Built pure-Kotlin 64-bit `Double` `EbuR128LoudnessAnalyzer` (dynamic BS.1770-4 K-weighting across 44.1–192 kHz+, ITU channel weighting, dual gating, `-18 LUFS` mapping, pooled multi-track Album Gain), `OfflineAudioPcmDecoder` (direct streaming WAV/AIFF/AIFC PCM + bounds-safe `MediaExtractor`/`MediaCodec` faster-than-real-time decoder + strict offline-only guard), and passing calibration/invariance/decoder tests |
| 2026-12-17 | Phase 3 | Complete | Built `ReplayGainAnalysisCoordinator` (`PureBitApplication` singleton), atomic Library `saveAlbumEngineReplayGain` + batch `mirrorTracksReplayGainToVault` helpers, missing-first album queue planning, 100%-offline Album Gain gate, `PureBitViewModel` flows/actions, immediate playback hot-reload, and passing coordinator Robolectric tests |
| 2026-12-17 | Phase 4 | Complete | Wired ReplayGain track & album three-dot menus across Now Playing, Library, and My Vault; added global non-blocking `ReplayGainAnalysisProgressBanner` (`MainActivity` & `FullNowPlayingOverlay`); differentiated `REPLAYGAIN SOURCE` (`PureBit R128 Engine` vs `Neon Archive / Server Tag` vs `Embedded File Tag`) and inline `"Run R128 Engine"` action in `TrackDetailsSheet`, `Copy Info`, and `SignalPathBottomSheet`; added passing Robolectric Compose UI verification (`ReplayGainPhase4UiAndProvenanceTest`) |
| 2026-12-17 | Sync Polish | Complete | Added `VaultReplayGainHydrator` + `PureBitRepository.hydrateReplayGainFromVaultBatch` for automatic Vault → Library ReplayGain reverse-hydration on reconciliation, restore, candidate approval, and manual pin (preserving `forensics_*` and refreshing active `PlaybackController`); strengthened `LocalFolderScanner.mergeScannedTrackWithPrior` so `PUREBIT_R128_ENGINE` overrides survive local folder rescans even when audio files contain embedded tags |
