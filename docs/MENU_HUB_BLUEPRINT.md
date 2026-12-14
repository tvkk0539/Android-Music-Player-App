# PureBit Menu Hub & Bottom Navigation Restructuring — Architecture Blueprint

> **Status:** Approved Blueprint — Ready for Phase 1 (0 of 4 Phases Complete)  
> **Owner:** PureBit Architecture  
> **Charter:** Governed by root `/AGENTS.md`  
> **Scope:** Restructure PureBit's bottom navigation to a clean, listening-first 3-tab bar (`Library` · `Downloads` · `Menu`) and introduce an editorial, extensible **Menu Command Center** with dedicated full-screen drill-down sub-screens for `Sources`, `Audio Engine`, `Vault Sync & Backup`, and `System & Diagnostics`.

---

## 1. Problem Statement & Core Vision

- **User Problem:**
  1. PureBit's current 4-tab bottom bar (`Library`, `Sources`, `Downloads`, `Audio`) dedicates 50% of its prime daily-listening real estate to setup and configuration utilities (`Sources` and `Audio`).
  2. `SettingsScreen.kt` (`Audio` tab) has grown into a monolithic 614-line vertical scroll mixing unrelated domains (Live USB DAC telemetry, Cloud Buffer Profiles, Background Permissions, Crash Reports, Lifetime Vault Backup/Google Drive, and Room Catalog stats).
  3. Lifetime Vault Backup & Google Drive controls are currently duplicated across both `SourcesScreen.kt` and `SettingsScreen.kt`.
  4. Adding future listening tabs (e.g., `Home`, dedicated `Vault`, or `Search`) or future utilities (e.g., ReplayGain, Sleep Timer, Playback Behavior, Appearance, Tag Tools) has no scalable home without overcrowding the UI.

- **Core Solution:**
  - Transition the bottom navigation bar to a streamlined, future-proof **3-tab listening foundation**:
    - **`Library`** — Daily music browsing, albums, artists, playlists, and Vault workspace
    - **`Downloads`** — Offline download queue, verified local cache, and storage management
    - **`Menu`** — Editorial PureBit Control Center with glanceable live status and clean full-screen drill-down utilities
  - Decompose configuration and media-management surfaces into **4 focused, single-responsibility sub-screens** inside `Menu`:
    1. **Sources & Cloud Servers** (`SourcesScreen`)
    2. **Audio Engine & USB DAC** (`AudioEngineScreen`)
    3. **Lifetime Vault & Backup** (`VaultBackupScreen`)
    4. **System & Diagnostics** (`SystemDiagnosticsScreen`)

- **Locked Design Decisions:**
  1. **Bottom Tab Name (`Menu`):** Short 4-letter label (`Menu`) paired with `Library` and `Downloads`—universally clear, never truncates on compact screens, and visually balanced across both `NavigationBar` and tablet `NavigationRail`.
  2. **Drill-Down Hub Over Nested Sub-Tabs:** Inside `Menu`, utilities are presented as categorized Editorial Command Center rows/cards that push into full-screen sub-screens with top Back navigation (`←`) and Android system `BackHandler` support—never cramped nested tabs.
  3. **Zero Lost Functionality & Deep-Link Continuity:** Every existing feature from `Sources` and `Audio` remains 100% intact. Existing cross-tab entry points (such as `LibraryScreen`'s empty-state `"Add Music Sources"` button) route seamlessly to `Menu → Sources`.
  4. **Smart Tab Re-Tap:** Tapping `Menu` while already inside a `Menu` sub-screen pops immediately back to `Menu` root.
  5. **Single Source of Truth for Vault Backup:** Once `Menu → Vault Sync & Backup` is established in Phase 2–3, remove the duplicated Vault Backup section from `SourcesScreen` so each utility screen owns one clear domain.

---

## 2. Non-Negotiable Invariants

1. **Zero Audio Quality Regression:** Purely UI & navigation architecture refactoring—zero modifications to Media3 `ExoPlayer`, `PlaybackService`, `DefaultAudioSink`, gapless playback, or Android 14+ Bit-Perfect USB DAC audio routing.
2. **Dual-Database Purity:** Zero schema changes to `purebit_library.db` (v3) or `purebit_vault.db` (v2). All Vault reconciliation, Google Drive snapshot sync, and SAF export/restore flows remain untouched in their repositories and ViewModel contracts.
3. **Privacy & Play Policy:** Preserve 100% SAF-based folder/file pickers (`OpenDocumentTree`, `OpenDocument`, `CreateDocument`) and zero broad storage permissions.
4. **Editorial Visual Cohesion:** Strictly adhere to PureBit's Editorial Qobuz dark-first M3 tokens (`LocalPureBitColors`, `MaterialTheme.colorScheme`), typography (`Playfair Display`, `Plus Jakarta Sans`, `JetBrains Mono`), `48.dp` minimum touch targets, `strings.xml` resources, `snake_case` `testTag`s, and adaptive `widthIn(max = ...)` constraints for tablets/foldables.
5. **Modularity:** Replace the monolithic 614-line `SettingsScreen.kt` with clean, focused files each well under 400 lines.

---

## 3. System Architecture & Navigation Contracts

```text
┌──────────────────────────────────────────────────────────────────────┐
│                        PureBitAppShell                               │
│  Bottom NavigationBar (Compact) / NavigationRail (>= 600dp)          │
│                                                                      │
│    [ Library ]            [ Downloads ]             [ Menu ]         │
│         │                       │                       │            │
│         ▼                       ▼                       ▼            │
│   LibraryScreen          DownloadsScreen          MenuHubHost        │
│   (onOpenSources ───────────────────────────┐   ┌───────┴────────┐   │
│    deep-links directly to Menu -> Sources)  └──▶│ MenuSection    │   │
│                                                 ├────────────────┤   │
│                                                 │ ROOT           │   │
│                                                 │  ├─ Live Output│   │
│                                                 │  ├─ Sources  ──┼─▶ SourcesScreen (←)
│                                                 │  ├─ Audio    ──┼─▶ AudioEngineScreen (←)
│                                                 │  ├─ Vault    ──┼─▶ VaultBackupScreen (←)
│                                                 │  └─ System   ──┼─▶ SystemDiagnosticsScreen (←)
│                                                 └────────────────┘   │
│                                                                      │
│  Persistent Overlays: MiniPlayerBar · FullNowPlayingOverlay ·        │
│  FullScreenLyricsOverlay · SignalPathSheet · QueueSheet · Modals     │
└──────────────────────────────────────────────────────────────────────┘
```

### State & Navigation Contracts
- **Top-Level Destinations (`PureBitDestination`):**
  - `LIBRARY("library", R.string.nav_library, Icons.Filled.LibraryMusic, Icons.Outlined.LibraryMusic)`
  - `DOWNLOADS("downloads", R.string.nav_downloads, Icons.Filled.DownloadForOffline, Icons.Outlined.DownloadForOffline)`
  - `MENU("menu", R.string.nav_menu, Icons.Filled.GridView, Icons.Outlined.GridView)`
- **Menu Sub-Screen State (`MenuSection`):**
  ```kotlin
  enum class MenuSection {
      ROOT,
      SOURCES,
      AUDIO_ENGINE,
      VAULT_BACKUP,
      SYSTEM_DIAGNOSTICS
  }
  ```
- **Pure Navigation Controller Helper (`MenuNavigationLogic`):**
  - Encapsulate tab selection, re-tap root reset, back press handling, and deep-link routing (`openMenuSection(MenuSection.SOURCES)`) in a pure, unit-testable Kotlin state helper so navigation edge cases are verified on the JVM.
- **Back Navigation & Lifecycle:**
  - `BackHandler(enabled = activeTab == PureBitDestination.MENU && activeMenuSection != MenuSection.ROOT)` pops `activeMenuSection` back to `MenuSection.ROOT`.
  - When overlays (`FullNowPlayingOverlay`, `FullScreenLyricsOverlay`, bottom sheets) are open, their higher-priority `BackHandler`s intercept first as before.
  - State survives configuration changes via `rememberSaveable`.
- **Glanceable Status Telemetry on `Menu` Root:**
  - **Live Output Status Banner:** Active output device name/type + Bit-Perfect gold badge (tapping opens `SignalPathBottomSheet`).
  - **Sources & Cloud Servers Row:** Active local folder count + cloud source count + live scanning badge if `scanProgress.isScanning` + quick `"Scan"` action button when sources exist.
  - **Audio Engine & USB DAC Row:** Current Bit-Perfect / USB DAC status + active Cloud Buffer profile label.
  - **Lifetime Vault & Backup Row:** Curated tracks & playlists count + gold attention badge when `vaultSummary.reviewNeededCount > 0` + Google Drive / last backup summary.
  - **System & Diagnostics Row:** Permissions/battery status summary + attention badge when permissions need action or `crashReports.isNotEmpty()`.
  - **Menu Tab Attention Dot (Optional/Subtle):** Clean indicator on the `Menu` nav item only when a real actionable issue exists (e.g., pending crash reports or Vault matches awaiting review)—never noisy.

---

## 4. Phased Implementation Plan (One Phase at a Time)

### Phase 1 — Bottom Navigation Restructuring & Editorial Menu Hub Foundation
- [ ] Add pure, unit-testable navigation state helper (`MenuNavigationState` / `MenuSection`) handling tab switches, Menu re-tap root pop, system Back pop, and `onOpenSources` cross-tab deep-linking.
- [ ] Update `PureBitDestination` in `MainActivity.kt` (and `res/values/strings.xml`) to the clean 3-tab listening foundation: `Library` · `Downloads` · `Menu` (both `NavigationBar` and tablet `NavigationRail`).
- [ ] Build `MenuHubScreen.kt` (Editorial Qobuz Command Center) with Live Output Status Banner, categorized utility cards (`Media & Sources`, `Audio & Playback`, `Lifetime Vault`, `System & Diagnostics`), live status telemetry, attention badges, and reusable `MenuSubScreenHeader` (`←` back button + eyebrow + title).
- [ ] Wire `MenuHubHost` in `MainActivity.kt` with `BackHandler`, deep-link continuity (`LibraryScreen.onOpenSources` → `Menu → Sources`), and seamless routing to `SourcesScreen` + existing settings sections so zero dead-end controls exist at the end of Phase 1.
- [ ] Add unit tests (`MenuNavigationTest.kt`) covering all navigation transitions, re-tap behavior, Back pop behavior, and cross-tab deep links.
- **Verification Gate:** `compile_applet` + `./gradlew :app:testDebugUnitTest --tests "com.example.MenuNavigationTest"` pass cleanly.

### Phase 2 — Dedicated `Audio Engine` & `Vault Sync & Backup` Sub-Screens
- [ ] Create focused `AudioEngineScreen.kt` extracted cleanly from `SettingsScreen.kt`:
  - `MenuSubScreenHeader` (`PLAYBACK ENGINE & HARDWARE` / `Audio Engine`)
  - Live Audio Signal Path & USB DAC Hardware Card (including available USB sample rates)
  - Bit-Perfect USB DAC & Output configuration toggles
  - Cloud Streaming Buffer Profile selector
- [ ] Create focused `VaultBackupScreen.kt` as the single authoritative hub for Lifetime Vault operations:
  - `MenuSubScreenHeader` (`LIFETIME VAULT · PUREBIT_VAULT.DB` / `Vault Sync & Backup`)
  - Vault Inventory & Bridge Reconciliation Card (track/album/playlist counts, linked/review/missing counters, `Review Matches` & `Re-link Library` actions)
  - Google Drive Cloud Backup & Snapshots section (`GoogleDriveConnectSection`)
  - Instant SAF File Picker Export & Restore section (`VaultBackupControlsSection`)
- [ ] Wire `MenuSection.AUDIO_ENGINE` and `MenuSection.VAULT_BACKUP` directly to these new dedicated screens.
- **Verification Gate:** `compile_applet` + regression JVM unit tests (`Vault*`, `GoogleDrive*`, `MenuNavigationTest`) pass cleanly.

### Phase 3 — Dedicated `System & Diagnostics` Sub-Screen, `Sources` De-Duplication & Legacy Cleanup
- [ ] Create focused `SystemDiagnosticsScreen.kt`:
  - `MenuSubScreenHeader` (`SYSTEM HEALTH & STORAGE` / `System & Diagnostics`)
  - Permissions & Background Stability card (Notifications + Battery Unrestricted)
  - Crash Reports & Diagnostics card (live crash report badge + diagnostics sheet launch)
  - Room SQLite Catalog Overview card (`purebit_library.db` track/folder/cloud counts)
  - Compact PureBit App & Engine Info footer card (version, dual-DB architecture summary)
- [ ] Polish `SourcesScreen.kt` for its new home inside `Menu → Sources`:
  - Integrate `MenuSubScreenHeader` (`LOCAL & PERSONAL CLOUD` / `Sources`) cleanly so Back navigation is obvious and consistent.
  - Remove the duplicated Lifetime Vault Backup & Google Drive card from `SourcesScreen.kt` (now owned exclusively by `Menu → Vault Sync & Backup`) so Sources stays laser-focused on Local Folders, WebDAV Cloud Servers, Direct HTTPS/M3U links, and live scanning.
- [ ] Remove the retired monolithic `SettingsScreen.kt` once all 3 extracted sub-screens are completely verified and wired.
- **Verification Gate:** `compile_applet` + regression JVM unit tests pass cleanly.

### Phase 4 — Adaptive Tablet Polish, Transitions, Accessibility & Final Verification
- [ ] Add smooth, deterministic `AnimatedContent` / horizontal slide-fade transitions between `MenuSection.ROOT` and sub-screens (keeping all sizing deterministic and zero frame drops during playback).
- [ ] Audit adaptive tablet/foldable ergonomics (`Modifier.widthIn(max = 840.dp)` applied *before* `.fillMaxWidth()`, `NavigationRail` parity, `MiniPlayerBar` bottom clearance across every Menu sub-screen).
- [ ] Audit accessibility & testability: verify all user-facing strings live in `res/values/strings.xml`, every interactive control has `>= 48.dp` touch target, meaningful `contentDescription`, and unique `snake_case` `Modifier.testTag(...)`.
- [ ] Update `/AGENTS.md` and this blueprint's status header to `Complete (4 of 4 Phases Complete)`.
- **Verification Gate:** Full `compile_applet` + full `./gradlew :app:testDebugUnitTest` suite pass cleanly.

---

## 5. Progress Log

| Date | Phase | Status | Notes |
| :--- | :--- | :--- | :--- |
| 2026-12-14 | Blueprint | Approved | Locked 3-tab bottom bar (`Library`, `Downloads`, `Menu`), editorial drill-down Menu Command Center, 4 focused sub-screens, and 4-phase delivery plan. |
