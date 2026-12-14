# PureBit Menu Hub & Bottom Navigation Restructuring — Architecture Blueprint

> **Status:** Complete (4 of 4 Phases Complete)  
> **Owner:** PureBit Architecture  
> **Charter:** Governed by root `/AGENTS.md`  
> **Scope:** Restructure PureBit's bottom navigation to a minimal, future-ready foundation (`Library` · `Menu`, purposefully clearing 2 prime slots for upcoming primary tabs to form the golden 4-tab layout) and introduce an editorial, extensible **Menu Command Center** with 5 dedicated full-screen drill-down sub-screens: `Sources`, `Downloads`, `Audio Engine`, `Vault Sync & Backup`, and `System & Diagnostics`.

---

## 1. Problem Statement & Core Vision

- **User Problem:**
  1. PureBit's current 4-tab bottom bar (`Library`, `Sources`, `Downloads`, `Audio`) dedicates 75% of its prime bottom navigation real estate to storage/source management and system configuration rather than daily listening and discovery.
  2. PureBit's product roadmap includes **2 upcoming primary bottom tabs**; leaving `Sources`, `Downloads`, and `Audio` on the bottom bar leaves zero clean room without overcrowding past 4 tabs.
  3. `SettingsScreen.kt` (`Audio` tab) has grown into a monolithic 614-line vertical scroll mixing unrelated domains (Live USB DAC telemetry, Cloud Buffer Profiles, Background Permissions, Crash Reports, Lifetime Vault Backup/Google Drive, and Room Catalog stats).
  4. Lifetime Vault Backup & Google Drive controls are currently duplicated across both `SourcesScreen.kt` and `SettingsScreen.kt`.

- **Core Solution:**
  - Transition the bottom navigation bar to a streamlined, future-proof listening foundation:
    - **Immediate Foundation:** **`Library`** · **`Menu`** (cleanly clearing 2 open slots for upcoming primary listening tabs → target final layout: **`Library` · `Future Tab 1` · `Future Tab 2` · `Menu`**).
    - **`Menu`** — Editorial PureBit Control Center with glanceable live status, active download badge telemetry, and clean full-screen drill-down utilities.
  - Consolidate all media-management, offline storage, audio hardware, vault backup, and diagnostic surfaces into **5 focused, single-responsibility sub-screens** inside `Menu`:
    1. **Sources & Cloud Servers** (`SourcesScreen`) — under *Media & Storage*
    2. **Offline Downloads & Storage** (`DownloadsScreen`) — under *Media & Storage*
    3. **Audio Engine & USB DAC** (`AudioEngineScreen`) — under *Audio & Playback*
    4. **Lifetime Vault & Backup** (`VaultBackupScreen`) — under *Lifetime Vault*
    5. **System & Diagnostics** (`SystemDiagnosticsScreen`) — under *System & Diagnostics*

- **Locked Design Decisions:**
  1. **Bottom Tab Name (`Menu`):** Short 4-letter label (`Menu`) paired with `Library` (and future tabs)—universally clear, never truncates on compact screens, and visually balanced across both `NavigationBar` and tablet `NavigationRail`.
  2. **Move `Downloads` into `Menu` Immediately:** `Sources` and `Downloads` are natural sibling utilities under **Media & Storage**. Downloaded tracks already play seamlessly offline from `Library` (with their emerald Offline Verified badge), and live download counts bubble cleanly onto the `Menu` tab badge + `Downloads` Menu card so users never lose download visibility.
  3. **Drill-Down Hub Over Nested Sub-Tabs:** Inside `Menu`, utilities are presented as categorized Editorial Command Center rows/cards that push into full-screen sub-screens with top Back navigation (`←`) and Android system `BackHandler` support—never cramped nested tabs.
  4. **Zero Lost Functionality & Deep-Link Continuity:** Every existing feature from `Sources`, `Downloads`, and `Audio` remains 100% intact. Existing cross-tab entry points (such as `LibraryScreen`'s empty-state `"Add Music Sources"` button) route seamlessly to `Menu → Sources`.
  5. **Smart Tab Re-Tap:** Tapping `Menu` while already inside any `Menu` sub-screen pops immediately back to `Menu` root.
  6. **Single Source of Truth for Vault Backup:** Remove the duplicated Vault Backup section from `SourcesScreen` once `Menu → Vault Sync & Backup` is live so each utility owns one clear domain.

---

## 2. Non-Negotiable Invariants

1. **Zero Audio Quality Regression:** Purely UI & navigation architecture refactoring—zero modifications to Media3 `ExoPlayer`, `PlaybackService`, `DefaultAudioSink`, gapless playback, or Android 14+ Bit-Perfect USB DAC audio routing.
2. **Dual-Database Purity:** Zero schema changes to `purebit_library.db` (v3) or `purebit_vault.db` (v2). All Vault reconciliation, Google Drive snapshot sync, download queue management, and SAF export/restore flows remain untouched in their repositories and ViewModel contracts.
3. **Privacy & Play Policy:** Preserve 100% SAF-based folder/file pickers (`OpenDocumentTree`, `OpenDocument`, `CreateDocument`) and zero broad storage permissions.
4. **Editorial Visual Cohesion:** Strictly adhere to PureBit's Editorial Qobuz dark-first M3 tokens (`LocalPureBitColors`, `MaterialTheme.colorScheme`), typography (`Playfair Display`, `Plus Jakarta Sans`, `JetBrains Mono`), `48.dp` minimum touch targets, `strings.xml` resources, `snake_case` `testTag`s, and adaptive `widthIn(max = ...)` constraints for tablets/foldables.
5. **Modularity:** Replace the monolithic 614-line `SettingsScreen.kt` with clean, focused files each well under 400 lines.

---

## 3. System Architecture & Navigation Contracts

```text
┌─────────────────────────────────────────────────────────────────────────┐
│                          PureBitAppShell                                │
│  Bottom NavigationBar (Compact) / NavigationRail (>= 600dp)             │
│                                                                         │
│     [ Library ]    ··· (2 Reserved Future Slots) ···     [ Menu (●) ]   │
│          │                                                     │        │
│          ▼                                                     ▼        │
│    LibraryScreen                                         MenuHubHost    │
│    (onOpenSources ──────────────────────────────┐    ┌─────────┴──────┐ │
│     deep-links directly to Menu -> Sources)     └───▶│  MenuSection   │ │
│                                                      ├────────────────┤ │
│                                                      │ ROOT           │ │
│                                                      │  ├─ Live Output│ │
│                                                      │  ├─ Sources  ──┼─▶ SourcesScreen (←)
│                                                      │  ├─ Downloads ─┼─▶ DownloadsScreen (←)
│                                                      │  ├─ Audio    ──┼─▶ AudioEngineScreen (←)
│                                                      │  ├─ Vault    ──┼─▶ VaultBackupScreen (←)
│                                                      │  └─ System   ──┼─▶ SystemDiagnosticsScreen (←)
│                                                      └────────────────┘ │
│                                                                         │
│  Persistent Overlays: MiniPlayerBar · FullNowPlayingOverlay ·           │
│  FullScreenLyricsOverlay · SignalPathSheet · QueueSheet · Modals        │
└─────────────────────────────────────────────────────────────────────────┘
```

### State & Navigation Contracts
- **Top-Level Destinations (`PureBitDestination`):**
  - `LIBRARY("library", R.string.nav_library, Icons.Filled.LibraryMusic, Icons.Outlined.LibraryMusic)`
  - `MENU("menu", R.string.nav_menu, Icons.Filled.GridView, Icons.Outlined.GridView)`
  - *(Cleanly extensible enum: inserting the 2 future tabs between `LIBRARY` and `MENU` requires zero Menu Hub refactoring.)*
- **Menu Sub-Screen State (`MenuSection`):**
  ```kotlin
  enum class MenuSection {
      ROOT,
      SOURCES,
      DOWNLOADS,
      AUDIO_ENGINE,
      VAULT_BACKUP,
      SYSTEM_DIAGNOSTICS
  }
  ```
- **Pure Navigation Controller Helper (`MenuNavigationState`):**
  - Encapsulate tab selection, Menu re-tap root reset, system Back pop handling, and cross-tab deep-link routing (`openMenuSection(MenuSection.SOURCES)` / `openMenuSection(MenuSection.DOWNLOADS)`) in a pure, unit-testable Kotlin state helper verified on the JVM.
- **Back Navigation & Lifecycle:**
  - `BackHandler(enabled = activeTab == PureBitDestination.MENU && activeMenuSection != MenuSection.ROOT)` pops `activeMenuSection` back to `MenuSection.ROOT`.
  - Higher-priority overlays (`FullNowPlayingOverlay`, `FullScreenLyricsOverlay`, bottom sheets) continue intercepting Back first.
  - Navigation state survives configuration changes via `rememberSaveable`.
- **Glanceable Status Telemetry & Badge Roll-Up on `Menu`:**
  - **Bottom Bar `Menu` Tab Badge:** Shows live numeric count when `activeDownloadCount > 0` (so active cloud downloads remain 100% visible at a glance even after moving `Downloads` into `Menu`), or a subtle attention dot when `vaultSummary.reviewNeededCount > 0` or `crashReports.isNotEmpty()`.
  - **Live Output Status Banner (top of `Menu`):** Active output device name/type + Bit-Perfect gold badge (tapping opens `SignalPathBottomSheet`).
  - **Media & Storage Group:**
    - *Sources & Cloud Servers:* Local folder count + cloud source count + live scanning status + quick `"Scan"` action when sources exist.
    - *Offline Downloads & Storage:* Completed offline track count + formatted storage footprint (e.g., `1.4 GB`) + live emerald/cobalt badge when `activeDownloadCount > 0`.
  - **Audio & Playback Group:**
    - *Audio Engine & USB DAC:* Current Bit-Perfect / USB DAC status + active Cloud Buffer profile label.
  - **Lifetime Vault Group:**
    - *Vault Sync & Backup:* Curated tracks & playlists count + gold attention badge when `vaultSummary.reviewNeededCount > 0` + Google Drive / last backup summary.
  - **System & Diagnostics Group:**
    - *Stability, Permissions & Logs:* Permissions/battery status summary + attention badge when permissions need action or `crashReports.isNotEmpty()`.

---

## 4. Phased Implementation Plan (One Phase at a Time)

### Phase 1 — Bottom Navigation Restructuring & Editorial Menu Hub Foundation
- [x] Add pure, unit-testable navigation state helper (`MenuNavigationState` / `MenuSection`) handling tab switches, Menu re-tap root pop, system Back pop, and `onOpenSources` / `onOpenDownloads` cross-tab deep-linking.
- [x] Update `PureBitDestination` in `MainActivity.kt` (and `res/values/strings.xml`) to the future-ready foundation (`Library` · `Menu`, preserving `NavigationRail` parity on tablets) with live `activeDownloadCount` / attention badge roll-up on the `Menu` tab.
- [x] Build `MenuHubScreen.kt` (Editorial Qobuz Command Center) with Live Output Status Banner, categorized utility cards (`Media & Storage` → Sources + Downloads, `Audio & Playback`, `Lifetime Vault`, `System & Diagnostics`), live telemetry subtitles, attention badges, and reusable `MenuSubScreenHeader` (`←` back button + eyebrow + title).
- [x] Wire `MenuHubHost` in `MainActivity.kt` with `BackHandler`, deep-link continuity (`LibraryScreen.onOpenSources` → `Menu → Sources`), and seamless routing to `SourcesScreen`, `DownloadsScreen` (with `MenuSubScreenHeader`), and existing settings sections so zero dead-end controls exist at the end of Phase 1.
- [x] Add unit tests (`MenuNavigationTest.kt`) covering all navigation transitions, re-tap root reset, Back pop behavior, badge roll-up logic, and cross-tab deep links.
- **Verification Gate:** `compile_applet` + `./gradlew :app:testDebugUnitTest --tests "com.example.MenuNavigationTest"` pass cleanly.

### Phase 2 — Dedicated `Audio Engine` & `Vault Sync & Backup` Sub-Screens
- [x] Create focused `AudioEngineScreen.kt` extracted cleanly from `SettingsScreen.kt`:
  - `MenuSubScreenHeader` (`PLAYBACK ENGINE & HARDWARE` / `Audio Engine`)
  - Live Audio Signal Path & USB DAC Hardware Card (including available USB sample rates)
  - Bit-Perfect USB DAC & Output configuration toggles
  - Cloud Streaming Buffer Profile selector
- [x] Create focused `VaultBackupScreen.kt` as the single authoritative hub for Lifetime Vault operations:
  - `MenuSubScreenHeader` (`LIFETIME VAULT · PUREBIT_VAULT.DB` / `Vault Sync & Backup`)
  - Vault Inventory & Bridge Reconciliation Card (track/album/playlist counts, linked/review/missing counters, `Review Matches` & `Re-link Library` actions)
  - Google Drive Cloud Backup & Snapshots section (`GoogleDriveConnectSection`)
  - Instant SAF File Picker Export & Restore section (`VaultBackupControlsSection`)
- [x] Wire `MenuSection.AUDIO_ENGINE` and `MenuSection.VAULT_BACKUP` directly to these new dedicated screens.
- **Verification Gate:** `compile_applet` + regression JVM unit tests (`Vault*`, `GoogleDrive*`, `MenuNavigationTest`) pass cleanly.

### Phase 3 — Dedicated `System & Diagnostics` Sub-Screen, `Sources` & `Downloads` Integration & Legacy Cleanup
- [x] Create focused `SystemDiagnosticsScreen.kt`:
  - `MenuSubScreenHeader` (`SYSTEM HEALTH & STORAGE` / `System & Diagnostics`)
  - Permissions & Background Stability card (Notifications + Battery Unrestricted)
  - Crash Reports & Diagnostics card (live crash report badge + diagnostics sheet launch)
  - Room SQLite Catalog Overview card (`purebit_library.db` track/folder/cloud counts)
  - Compact PureBit App & Engine Info footer card (version, dual-DB architecture summary)
- [x] Polish `SourcesScreen.kt` and `DownloadsScreen.kt` inside `Menu`:
  - Integrate `MenuSubScreenHeader` cleanly on both screens (removing duplicate top titles so headers are uniform and crisp).
  - Remove the duplicated Lifetime Vault Backup & Google Drive card from `SourcesScreen.kt` (now owned exclusively by `Menu → Vault Sync & Backup`) so Sources stays laser-focused on Local Folders, WebDAV Cloud Servers, Direct HTTPS/M3U links, and live scanning.
- [x] Remove the retired monolithic `SettingsScreen.kt` once all 3 extracted sub-screens are completely verified and wired.
- **Verification Gate:** `compile_applet` + regression JVM unit tests pass cleanly.

### Phase 4 — Adaptive Tablet Polish, Transitions, Accessibility & Final Verification
- [x] Add smooth, deterministic transitions between `MenuSection.ROOT` and all 5 sub-screens (keeping sizing deterministic and zero frame drops during playback).
- [x] Audit adaptive tablet/foldable ergonomics (`Modifier.widthIn(max = 840.dp)` applied *before* `.fillMaxWidth()`, `NavigationRail` parity, `MiniPlayerBar` bottom clearance across every Menu sub-screen).
- [x] Audit accessibility & testability: verify all user-facing strings live in `res/values/strings.xml`, every interactive control has `>= 48.dp` touch target, meaningful `contentDescription`, and unique `snake_case` `Modifier.testTag(...)`.
- [x] Update `/AGENTS.md` and this blueprint's status header to `Complete (4 of 4 Phases Complete)`.
- **Verification Gate:** Full `compile_applet` + full JVM unit test suite pass cleanly.

---

## 5. Progress Log

| Date | Phase | Status | Notes |
| :--- | :--- | :--- | :--- |
| 2026-12-14 | Blueprint | Approved | Locked initial Menu Hub & 4-phase plan. |
| 2026-12-14 | Blueprint | Updated | Updated plan to also move `Downloads` into `Menu` (under *Media & Storage* with live active-download badge roll-up on the `Menu` tab), reserving 2 clean bottom bar slots for future primary tabs (`Library` · `Future 1` · `Future 2` · `Menu`). |
| 2026-12-14 | Phase 1 | Complete | Built pure `MenuNavigation` engine + badge roll-up, Editorial `MenuHubScreen` & `MenuSubScreenHeader`, restructured bottom bar & tablet rail to `Library` · `Menu`, wired `BackHandler` & `onOpenSources` deep-linking, and passed `compile_applet` + `MenuNavigationTest` + full regression JVM suite. |
| 2026-12-14 | Phase 2 | Complete | Built dedicated `AudioEngineScreen.kt` (live signal path hero, USB DAC hardware sample rate chips, audiophile switches, buffer profiles) and `VaultBackupScreen.kt` (3-stat curated inventory strip, reconciliation progress & actions, dedicated Google Drive and SAF portable backup cards), wired directly into `MenuSection.AUDIO_ENGINE` & `MenuSection.VAULT_BACKUP`, and passed `compile_applet` + full regression JVM suite. |
| 2026-12-14 | Phase 3 | Complete | Built dedicated `SystemDiagnosticsScreen.kt` (permissions/stability, crash reports, 3-stat SQLite catalog + rescan, PureBit runtime/dual-DB footer), removed duplicate top headers & Vault Backup block from `SourcesScreen` and `DownloadsScreen`, deleted retired monolithic `SettingsScreen.kt`, and passed `compile_applet` + full regression JVM suite. |
| 2026-12-14 | Phase 4 | Complete | Added directional shared-axis `AnimatedContent` drill-down transitions inside `Menu`, aligned `MenuSubScreenHeader` to the `840dp` tablet column, matched Editorial `NavigationRail` colors + hairline divider, audited `>= 48dp` touch targets & zero raw hex colors, and verified `compile_applet` + all 7 PureBit JVM test suites (31/31 tests passing). |
