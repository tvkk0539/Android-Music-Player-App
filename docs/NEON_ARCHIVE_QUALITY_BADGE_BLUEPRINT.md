# PureBit Neon Archive `qualityBadge` Persistence & Track Details — Architecture Blueprint

> **Status:** Consolidated into `/docs/PLAYBACK_HISTORY_AND_QUALITY_BADGE_BLUEPRINT.md` (combines `qualityBadge` + Dual-DB Playback History into one single `library v5` / `vault v3` migration)  
> **Owner:** PureBit Architecture  
> **Charter:** Governed by root `/AGENTS.md`  
> **Scope:** Superseded by `/docs/PLAYBACK_HISTORY_AND_QUALITY_BADGE_BLUEPRINT.md` so all Room schema upgrades happen cleanly in a single step.

---

## 1. Problem Statement & Core Vision

- **User Problem:**
  1. Neon Archive OpenSubsonic payloads now emit an optional `neonForensics.qualityBadge` string (for example `"🔊 E-AC-3 (2-Channel Surround)"`)—sometimes as the *only* key inside `neonForensics`.
  2. While `OpenSubsonicJsonParser` already parses `qualityBadge` and `OpenSubsonicTrackMapper` uses it to avoid misclassifying Dolby `E-AC-3` `.m4a` tracks as `ALAC`, `qualityBadge` is currently discarded after Sync instead of being stored on `TrackEntity`.
  3. Consequently, for tracks where `qualityBadge` is the sole `neonForensics` field, `TrackEntity.hasNeonForensics` evaluates to `false` and the **NEON ARCHIVE FORENSICS** section in `TrackDetailsSheet` does not appear.

- **Core Solution:**
  1. **Non-Destructive `purebit_library.db` Upgrade (v4 → v5):** Add one nullable column `forensics_quality_badge TEXT DEFAULT NULL` to `tracks` via `PureBitDatabase.MIGRATION_4_5` and include `!forensicsQualityBadge.isNullOrBlank()` in `TrackEntity.hasNeonForensics`.
  2. **Sync Persistence (`OpenSubsonicTrackMapper`):** Persist `song.neonForensics?.qualityBadge?.trim()?.takeIf { it.isNotEmpty() }` onto `TrackEntity.forensicsQualityBadge` cleanly (remains `null` for Navidrome, Gonic, Airsonic, and local files).
  3. **Editorial Track Details Integration:** Render `QUALITY BADGE` inside Section 3B (**NEON ARCHIVE FORENSICS**) and include it in `buildTrackDetailsSummary` ("Copy Info") without cluttering the hero badge header or triggering false transcode warnings.

- **Locked Design Decisions (Pending User Confirmation):**
  1. **`purebit_library.db` v4 → v5 Only; `purebit_vault.db` Stays v2:** Server-derived forensic telemetry belongs strictly in the device-local discovery index (`purebit_library.db`), never in the portable Lifetime Vault (`purebit_vault.db`), preserving 100% Google Drive / SAF backup portability.
  2. **Store Verbatim Trimmed String in SQLite (`forensics_quality_badge`):** Persist the exact server-trimmed string (e.g., `"🔊 E-AC-3 (2-Channel Surround)"`) in Room rather than rewriting it at ingest time so no server nuance is lost.
  3. **Show in Forensics Grid + Copy Summary (Avoid Hero Chip Redundancy):** Because the `TrackDetailsSheet` hero `FlowRow` already displays the concise codec badge (`E-AC-3` / `HI-RES`), `OPENSUBSONIC`, `authenticityBadge`, and `masteringGrade`, placing `QUALITY BADGE` in the **NEON ARCHIVE FORENSICS** 2-column telemetry grid + "Copy Info" keeps the hero header crisp and editorial.
  4. **Respect `hiResGold` Restraint:** Style the `QUALITY BADGE` tile with clean editorial neutral/cobalt accent (`MaterialTheme.colorScheme.onSurface` by default, reserving `ext.hiResGold` strictly for genuine Hi-Res / Mastering Grade metrics and `error` strictly for transcode warnings).
  5. **Existing Tracks Self-Refresh on Next Sync:** Existing rows migrated from v4 → v5 start with `forensics_quality_badge = NULL` (zero data loss); tapping **Sync** on the OpenSubsonic server immediately backfills `forensics_quality_badge` via `@Upsert`.

---

## 2. Non-Negotiable Invariants

1. **Zero Audio Quality Regression:** Neither the v4 → v5 Room migration nor forensics UI rendering touches Media3 `ExoPlayer`, `DefaultAudioSink`, gapless transitions, raw `format=raw` streaming, or Android 14+ Bit-Perfect USB DAC routing.
2. **Dual-Database Isolation & Non-Destructive Upgrades:**
   - `purebit_library.db` upgrades non-destructively from **v4 → v5** via `MIGRATION_4_5` registered alongside `MIGRATION_1_2`, `MIGRATION_2_3`, and `MIGRATION_3_4`. Zero user tracks, downloads, playlists, sessions, or Vault links are ever wiped.
   - `purebit_vault.db` stays **v2** (`SCHEMA_TAG = "purebit_vault_v2"`) with zero schema changes.
3. **Zero Credential Exposure & Thread Safety:** All Room migrations/writes and OpenSubsonic sync operations run strictly on `Dispatchers.IO`; `TrackDetailsSheet` remains a pure passive observer of `TrackWithDownload`.
4. **Universal Server Compatibility:** Standard Navidrome, Gonic, Airsonic, LMS, Ampache, and local-only tracks have `forensicsQualityBadge = null`, keeping `hasNeonForensics = false` and their Track Details layout 100% unchanged.

---

## 3. System Architecture & Data Contracts

```text
┌─────────────────────────────────────────────────────────────────────────────────────────┐
│             Neon Archive `qualityBadge` Persistence & Display Pipeline                  │
│                                                                                         │
│  OpenSubsonic JSON (`neonForensics.qualityBadge`)                                       │
│    └─▶ OpenSubsonicJsonParser.parseNeonForensics                                        │
│          └─▶ NeonForensicsMetadata.qualityBadge (already parsed in memory)              │
│                ├─▶ OpenSubsonicTrackMapper.inferCodecAndLossless(..., qualityHint)      │
│                └─▶ TrackEntity.forensicsQualityBadge ("forensics_quality_badge" col)    │
│                      └─▶ purebit_library.db (Room v5 · MIGRATION_4_5)                   │
│                            └─▶ TrackEntity.hasNeonForensics == true                     │
│                                  └─▶ TrackDetailsSheet                                  │
│                                        ├─ Section 3B: "QUALITY BADGE" tile              │
│                                        └─ Copy Info: included in Forensics summary line │
└─────────────────────────────────────────────────────────────────────────────────────────┘
```

- **Database Schema Contract (`Entities.kt` & `PureBitDatabase.kt`):**
  - `TrackEntity` adds:
    ```kotlin
    @ColumnInfo(name = "forensics_quality_badge") val forensicsQualityBadge: String? = null
    ```
  - `TrackEntity.hasNeonForensics` updates to include:
    ```kotlin
    !forensicsQualityBadge.isNullOrBlank()
    ```
  - `PureBitDatabase` bumps `@Database(..., version = 5, exportSchema = false)` and registers:
    ```kotlin
    val MIGRATION_4_5: Migration = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `tracks` ADD COLUMN `forensics_quality_badge` TEXT DEFAULT NULL")
        }
    }
    ```
- **Mapper Contract (`OpenSubsonicSyncEngine.kt`):**
  - `OpenSubsonicTrackMapper.mapSongToTrackEntity(...)` maps:
    ```kotlin
    forensicsQualityBadge = song.neonForensics?.qualityBadge?.trim()?.takeIf { it.isNotEmpty() }
    ```
- **UI & Export Contract (`TrackDetailsSheet.kt`):**
  - Inside Section 3B (`if (track.hasNeonForensics)`): add `Triple("QUALITY BADGE", badge, badgeAccent)` when `track.forensicsQualityBadge` is non-blank (ordering it cleanly alongside Mastering Grade / Authenticity / Transcode Verdict).
  - Inside `buildTrackDetailsSummary(...)`: append `track.forensicsQualityBadge` to the `Forensics: ...` line when present.
  - Note on formatting: strip no meaningful text; avoid falsely flagging `"🔊 E-AC-3 (2-Channel Surround)"` with `isTranscodeWarningVerdict(...)` (already safe because it contains none of the warning keywords, and `QUALITY BADGE` represents format/channel badge info rather than a transcode error verdict).

---

## 4. Phased Implementation Plan (One Phase at a Time)

### Phase 1 — `purebit_library.db` v5 Schema, `MIGRATION_4_5` & Sync Persistence
- [ ] Add `@ColumnInfo(name = "forensics_quality_badge") val forensicsQualityBadge: String? = null` to `TrackEntity` in `Entities.kt` and update `hasNeonForensics`.
- [ ] Bump `PureBitDatabase` to `version = 5`, define `MIGRATION_4_5`, and register it in `.addMigrations(...)`.
- [ ] Update `OpenSubsonicTrackMapper.mapSongToTrackEntity(...)` in `OpenSubsonicSyncEngine.kt` to persist `forensicsQualityBadge`.
- [ ] Add Robolectric/JVM unit tests (`OpenSubsonicNeonQualityBadgePhase1Test.kt` or extending `OpenSubsonicNeonPhase3Test.kt` / `OpenSubsonicSyncMapperTest.kt`) verifying:
  - Non-destructive `MIGRATION_4_5` preserves all v4 rows + existing 11 ReplayGain/Forensics columns while defaulting `forensics_quality_badge` to `NULL`.
  - Apple `E-AC-3` payload persists `forensicsQualityBadge = "🔊 E-AC-3 (2-Channel Surround)"` and `hasNeonForensics == true`.
  - Standard Navidrome/Gonic/local tracks keep `forensicsQualityBadge == null` and `hasNeonForensics == false`.
- **Verification Gate:** `compile_applet` + targeted `./gradlew :app:testDebugUnitTest --tests "com.example.OpenSubsonic*"` pass cleanly.

### Phase 2 — Track Details UI Rendering, Clipboard Export & Final Verification
- [ ] Update `TrackDetailsSheet.kt` Section 3B (**NEON ARCHIVE FORENSICS**) to render a `QUALITY BADGE` `SpecMetricTile` whenever `track.forensicsQualityBadge` is non-blank (keeping the top hero badge row crisp and free of duplicate codec pills).
- [ ] Update `buildTrackDetailsSummary(...)` in `TrackDetailsSheet.kt` to include `track.forensicsQualityBadge` in the copied text summary.
- [ ] Add unit tests verifying `buildTrackDetailsSummary` output for `qualityBadge`-only tracks (`E-AC-3`) as well as full-forensics Hi-Res FLAC tracks, ensuring zero regression when `qualityBadge == null`.
- [ ] Update `/AGENTS.md` (library DB reference `v4` → `v5` + blueprint list) and mark `/docs/NEON_ARCHIVE_QUALITY_BADGE_BLUEPRINT.md` `Complete (2 of 2 Phases Complete)`.
- **Verification Gate:** Full `compile_applet` + full PureBit JVM unit test suite pass cleanly.

---

## 5. Progress Log

| Date | Phase | Status | Notes |
| :--- | :--- | :--- | :--- |
| 2026-12-16 | Blueprint | Draft | Audited `Entities.kt`, `PureBitDatabase.kt`, `VaultEntities.kt`, `OpenSubsonicSyncEngine.kt`, `TrackDetailsSheet.kt`, and `OpenSubsonicNeonPhase3Test.kt`; locked 2-phase architecture for non-destructive `purebit_library.db` v4 → v5 migration while keeping `purebit_vault.db` untouched at v2. |
