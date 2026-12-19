# PureBit — Engineering Charter & Agent Instructions (`AGENTS.md`)

> **App Identity:** PureBit (`applicationId = "com.aistudio.purebit.kxvmqr"`, `namespace = "com.example"`)  
> **Mission:** Audiophile-grade, offline-first hybrid Android music player combining local lossless libraries, personal cloud raw streaming (OpenSubsonic / WebDAV / direct HTTPS), in-app offline downloads, 100% offline syllable/TTML lyrics with optional on-demand server lyrics, Lifetime Vault curation, and transparent Android 14+ Bit-Perfect USB DAC telemetry.

Every engineering session working on PureBit **MUST** follow the non-negotiable invariants, architectural rules, and phased delivery discipline below.

---

## 1. Engineering Mindset & Collaboration Workflow

1. **Architect First, Code Second:** For any non-trivial feature, major UX change, or schema update, discuss trade-offs clearly with the user before editing code. Never guess or silently alter agreed behavior.
2. **Phased Blueprint Discipline (Mandatory for Large Initiatives):**
   - Every major initiative gets a dedicated blueprint in `/docs/<FEATURE>_BLUEPRINT.md` (following `/docs/BLUEPRINT_TEMPLATE.md`, matching `/docs/VAULT_BLUEPRINT.md` and `/docs/LYRICS_BLUEPRINT.md`).
   - Split large initiatives into small, cohesive, independently testable phases.
   - Build **strictly one phase at a time** at full engineering depth—no shortcuts, no half-wired stubs, no mock placeholders.
   - After each phase compiles and passes unit tests, update the blueprint's phase checkboxes (`[ ]` → `[x]`) and status header before requesting sign-off to move to the next phase.
3. **Zero Mock Data & Zero Dead-End Controls:**
   - Never add buttons, menu items, or toggles that don't have complete, working backend/domain logic.
   - Never substitute simulated telemetry, fake API responses, or hardcoded sample tracks for real Android APIs or integrations.

---

## 2. Hard Audio Engine Invariants (CRITICAL — NEVER REGRESS)

1. **Bit-Perfect & Lossless Pipeline Protection:**
   - Playback is powered by **Jetpack Media3** (`ExoPlayer` + `MediaSessionService` in `PlaybackService.kt`) with `DefaultAudioSink` configured for high-precision/float PCM output, gapless transitions, `C.WAKE_MODE_NETWORK`, and Android 14+ (API 34+) `UsbDacAudioController` (`MIXER_BEHAVIOR_BIT_PERFECT` + `AudioDeviceCallback`).
   - **NEVER** inject software resampling, lossy transcoding, unwanted DSP coloration, or main-thread blocking into the audio pipeline unless explicitly requested as an opt-in, bit-perfect-bypassable feature.
2. **Strict Thread Isolation:**
   - All binary audio header parsing (`AudioHeaderParser`), embedded tag inspection (`AudioTagInspector`), embedded cover art extraction (`EmbeddedArtworkExtractor`), lyrics resolution/parsing (`OfflineLyricsRepository`, `EmbeddedLyricsReader`, `LyricsParserEngine`), and disk/network I/O **MUST** run on `Dispatchers.IO` or `Dispatchers.Default`.
   - UI overlays (Now Playing, Inline/Full-Screen Lyrics, Track Details) must remain passive observers of `PlaybackController.state` and `SignalPathState` without touching `ExoPlayer` internals or causing frame drops.
3. **Playback Priority Order:**
   - Always resolve playback URIs in strict reliability order:
     1. Completed in-app offline download file (`file://` in app-private storage)
     2. Persisted local SAF `content://` URI (or external `ACTION_VIEW` URI)
     3. Authenticated remote OpenSubsonic (`format=raw`) / WebDAV / HTTPS stream URL via Media3 `OkHttpDataSource` with full HTTP `Range` seeking.
4. **Cold-Start & Transient External Playback Safety:**
   - Saved session restore (`restoreLastSavedSession()`) must **never** clobber an active or pending playback request (such as cold-start `"Open with PureBit"` `ACTION_VIEW` launches).
   - Transient external tracks (`ExternalAudioResolver.isTransientExternalTrack`) must **never** be persisted into `playback_session` / `playback_queue_items`, `purebit_library.db`, or `purebit_vault.db`.

---

## 3. Dual-Database Architecture & Migration Laws

PureBit enforces a **strict physical separation** between its two Room SQLite databases:

| Aspect | Database 1: Discovery Index (`purebit_library.db`) | Database 2: Lifetime Vault (`purebit_vault.db`) |
|---|---|---|
| **Room Class & Version** | `PureBitDatabase` (**v6**) | `PureBitVaultDatabase` (**v4**, `SCHEMA_TAG = "purebit_vault_v4"`) |
| **Role** | Device-local index of scanned folders, WebDAV shares, downloads, library playlists, active playback session, `playback_history` (200-entry rolling cap), ReplayGain provenance (`rg_source`), and `vault_track_links` bridge | Portable lifetime curated tracks (with optional zero-path ReplayGain fallback/provenance), Vault favorites, Vault playlists, and `vault_playback_history` (200-entry rolling cap)—backed up to Google Drive / SAF and restorable on any phone |
| **File Paths / URIs?** | Allowed (`stream_uri`, `relative_path`, `artwork_path`, `local_file_path`) | **STRICTLY FORBIDDEN.** Zero `stream_uri`, `source_id`, `relative_path`, `artwork_path`, or device-specific IDs |
| **Population** | Automatic local/cloud scanning | **Strictly manual** user curation ("Save to My Vault") |

### Database Rules
1. **Non-Destructive Migrations Only:** Never wipe user data on upgrade. Every schema change requires an explicit Room `Migration` (e.g., `MIGRATION_2_3`, `MIGRATION_3_4`, `MIGRATION_4_5`, `MIGRATION_5_6` on `PureBitDatabase`, `MIGRATION_1_2`, `MIGRATION_2_3`, `MIGRATION_3_4` on `PureBitVaultDatabase`) registered in `addMigrations(...)`.
2. **Metadata Parity Across Both Databases:** Whenever a portable musical metadata field (such as `composer`, `disc_number`, `year`, `album_artist`, `genre`) is added or enriched in `TrackEntity`, evaluate whether it belongs in `VaultTrackEntity` too—and keep `VaultRepository` enrichment + migration backward-compatible so older Vault backups always restore cleanly.
3. **Zero Vault Bloat:** Large binary payloads (cover art JPEGs, audio blobs, raw `.ttml`/`.lrc` lyric payloads) must **never** be stored inside `purebit_vault.db`. Keep the Vault SQLite file tiny, pure, and fast to checkpoint and sync.
4. **Pure-Kotlin Binary Metadata First:** Android's `MediaMetadataRetriever` frequently omits `COMPOSER`, `DISC_NUMBER`, `DATE`, `LABEL`, or embedded art/lyrics on FLAC, ALAC/M4A, and ID3v2.4 files. Always pair retriever extraction with bounds-checked pure-Kotlin binary fallbacks (`AudioTagInspector`, `AudioHeaderParser`, `EmbeddedArtworkExtractor`, `EmbeddedLyricsReader`).

---

## 4. Visual Identity, Jetpack Compose & UI Craft

### Editorial Qobuz Design System
- **Theme Tokens (`Theme.kt` / `LocalPureBitColors`):** Never hardcode raw hex strings in Composables; always read `MaterialTheme.colorScheme` and `LocalPureBitColors.current`.
  - Canvas: Deep Obsidian Slate (`#0D1117`)
  - Surfaces: Architectural Slate (`#151B23` / `#1C2430`) with `1.dp` `hairlineBorder` (`#283242`)
  - Primary Accent: Studio Cobalt (`#4B8BF5`)
  - Hi-Res / Bit-Perfect / Vault / Syllable-Lyrics Accent: Champagne Gold (`hiResGold`, `#D8A84E`) — reserve strictly for genuine high-value audiophile indicators
  - Offline Verified Accent: Signal Emerald (`verifiedEmerald`, `#3FB97C`)
- **Typography (Bundled Local Fonts in `res/font/`):**
  - Display / Editorial Headers: `Playfair Display`
  - UI & Track Copy: `Plus Jakarta Sans`
  - Technical Telemetry, Specs & Timestamps: `JetBrains Mono` (`MonoSpecStyle`, `MonoTimestampStyle`)

### Compose & Rendering Reliability Rules
1. **Deterministic Sizing in Animated Overlays:** Never place `aspectRatio()` inside `AnimatedContent` inside `verticalScroll` inside `AnimatedVisibility`. Compute concrete dimensions via `BoxWithConstraints` (e.g., `Modifier.size(artworkSide)`) and use `Crossfade` inside an explicitly sized container.
2. **Durable Artwork Storage & Safe Coil Loading:**
   - Persist extracted cover art in `context.filesDir` (never `context.cacheDir`), always verify parent directories (`if (!dir.exists()) mkdirs()`) before writing, write atomically (`.tmp` → `renameTo`), and isolate artwork I/O inside `runCatching` so image errors can never block playback.
   - Load local artwork files with memoized Coil `ImageRequest` (`crossfade(false)`, `allowHardware(false)`, checking `file.exists() && file.length() > 0L`).
3. **Edge-to-Edge, Adaptive & Accessible UI:**
   - Maintain `enableEdgeToEdge()`, proper `statusBarsPadding()` / `navigationBarsPadding()`, and adaptive `NavigationBar` ↔ `NavigationRail` (`>= 600.dp`) layouts.
   - All interactive controls must provide at least `48.dp` touch targets, meaningful `contentDescription` (in `res/values/strings.xml`), and unique `snake_case` `Modifier.testTag(...)`.
   - Every secondary overlay or sheet must handle system Back navigation cleanly (`BackHandler`).
   - Use `Modifier.widthIn(max = ...)` **before** `.fillMaxWidth()` / `.fillMaxSize()` so max-width caps actually take effect on tablets.

---

## 5. Android Platform, Play Policy & Build Guardrails

1. **Zero Broad Storage Permissions:** Never add `READ_EXTERNAL_STORAGE`, `READ_MEDIA_AUDIO`, `READ_MEDIA_IMAGES`, or `MANAGE_EXTERNAL_STORAGE`. Use Android Storage Access Framework (`OpenDocumentTree`, `OpenDocument`, `CreateDocument`) and `ACTION_VIEW` URI grants exclusively.
2. **Protected Build & Signing Files:**
   - Never modify `namespace = "com.example"`, `applicationId`, `signingConfigs`, `buildTypes` signing assignments, `debug.keystore`, or `debug.keystore.base64`.
   - Never create or edit `local.properties`.
   - Keep Gradle/AGP/Kotlin/Room/Media3/Compose versions aligned; do not bump toolchain versions unless strictly necessary.
   - Never run `./gradlew clean` unless explicitly required as a last resort.
3. **Modularity:** Keep new Kotlin source files clean, single-purpose, and ideally under 500 lines. Proactively split new sheets, parsers, engines, and screens into dedicated files rather than inflating existing large files.

---

## 6. Verification & Testing Gate (Mandatory Before Finishing Any Phase)

Before marking any code change or blueprint phase complete:
1. **Compile cleanly** via `compile_applet` (zero Kotlin/Compose/KSP/resource errors).
2. **Run local JVM / Robolectric unit tests** whenever business logic, parsers, databases, Vault reconciliation, or lyrics engines are added or touched:
   ```bash
   ./gradlew :app:testDebugUnitTest --tests "com.example.AudioTagInspectorTest" --tests "com.example.Lyrics*" --tests "com.example.Vault*" --tests "com.example.GoogleDrive*"
   ```
   *(Never write or attempt `androidTest/` instrumented tests or `adb` commands—there is no emulator/ADB in the build environment.)*
3. **Add targeted unit tests** for every new parser, state engine, matching algorithm, or migration introduced in a phase.
4. **Update the active blueprint** in `/docs/` to check off completed phases and record any locked architectural decisions.

---

## 7. Existing Reference Blueprints in `/docs/`

- `/docs/ARCHITECTURE.md` — Core hybrid player, Media3 audio engine, WebDAV/SAF sources, and theme architecture.
- `/docs/VAULT_BLUEPRINT.md` — Dual-database Lifetime Vault, smart reconciliation engine, and Google Drive / SAF backup & restore (6/6 Phases Complete).
- `/docs/LYRICS_BLUEPRINT.md` — 100% Offline Syllable & TTML Lyrics Engine + 60fps canvas + Inline & Full-Screen Cinema modes (3/3 Phases Complete).
- `/docs/MENU_HUB_BLUEPRINT.md` — Future-ready bottom bar (`Library`, `Menu`, reserving 2 slots for upcoming tabs) & Editorial Menu Command Center with 5 dedicated sub-screens for Sources, Downloads, Audio Engine, Vault Backup, and System Diagnostics (4/4 Phases Complete).
- `/docs/OPENSUBSONIC_BLUEPRINT.md` — Universal OpenSubsonic / Subsonic 1.16.1 integration (Navidrome, Gonic, custom servers) with dynamic salted-token OkHttp signing, raw lossless streaming, authenticated cover art, offline downloads, Library source filtering, strictly optional on-demand server lyrics, Server Inspector, and 1-tap server playlist import (5/5 Phases Complete).
- `/docs/NEON_ARCHIVE_OPENSUBSONIC_BLUEPRINT.md` — Neon Archive OpenSubsonic bridge upgrades: in-place rotating server URL updates with optional private Discovery JSON resolution preserving `sourceId`/offline downloads, `Semaphore(4)` bounded concurrent album syncing, optional `replayGain` & `neonForensics` telemetry (`purebit_library.db` v4 + `TrackDetailsSheet`), and opt-in Two-Way Star Sync with `[Collection]` playlist badges (4/4 Phases Complete).
- `/docs/NEON_ARCHIVE_QOL_BLUEPRINT.md` — Neon Archive OpenSubsonic quality-of-life upgrades: coalescing offline pending-star outbox in `PureBitPreferences` with replay-before-catalog-pull during Sync and presentation-layer `[Provider · Quality]` editorial mono edition pill rendering on Library Album cards and Album drilldowns with zero database migrations (2/2 Phases Complete).
- `/docs/PLAYBACK_HISTORY_AND_QUALITY_BADGE_BLUEPRINT.md` — Dual-database immediate play-start 200-entry Playback History across `purebit_library.db` (v5) and portable `purebit_vault.db` (v3, zero paths), dedicated `History` tabs in both Library & My Vault, and consolidated `neonForensics.qualityBadge` persistence & Track Details rendering (4/4 Phases Complete).
- `/docs/REPLAYGAIN_PLAYBACK_BLUEPRINT.md` — End-to-end ReplayGain loudness normalization (`Off`, `Track`, `Album`, `Auto-Smart`), `-6..+6 dB` Preamp & Peak Limiting, local FLAC/ID3v2/MP4 `REPLAYGAIN_*` tag scanning, Media3 `ReplayGainAudioProcessor`, Bit-Perfect USB DAC auto-bypass, and live Signal Path DSP telemetry (3/3 Phases Complete).
- `/docs/REPLAYGAIN_R128_ENGINE_BLUEPRINT.md` — On-device ITU-R BS.1770-4 / EBU R128 loudness & peak analysis (offline local & downloaded tracks only), provenance tracking (`PUREBIT_R128_ENGINE` vs `OPENSUBSONIC_SERVER` vs `EMBEDDED_TAG`), `Library v6` + curated `Vault v4` mirroring, three-dot triggers in Now Playing / Track / Album views, and Track Details provenance differentiation (4/4 Phases Complete).
- `/docs/REPLAYGAIN_MULTI_SOURCE_PRIORITY_BLUEPRINT.md` — Three-identity ReplayGain storage (`embedded_rg_*`, `server_rg_*`, `r128_rg_*` in `Library v7`), strict Embedded-first routing with Neon-Archive-scoped `Neon Archive vs. Local R128` Audio Engine switch (Navidrome/Gonic unaffected), post-download header extraction, pre-analysis confirmation warning dialogs (`Missing Only` vs `Full Album`), and side-by-side active provenance attribution across Audio Engine, Track Details, and Signal Path (4/4 Phases Complete).
- `/docs/OPENSUBSONIC_SCROBBLE_SYNC_BLUEPRINT.md` — Opt-in outbound OpenSubsonic `/rest/scrobble` Play History & Now Playing sync (`scrobbleSyncEnabled`, default `false`, zero Room migrations via DataStore outbox with 15s dedupe & 500-entry cap under immutable `sourceId`), pure-Kotlin monotonic `ScrobbleThresholdTracker` (3s Now Playing, 50% or 4-min cap, anti-skip/anti-seek) running strictly alongside untouched local `PlaybackStartTracker`/`PlaybackHistoryCoordinator`, automatic replay on sync & URL rotation, and editorial Server Inspector toggle card (3/3 Phases Complete).
- `/docs/future_development/ALAC_LOSSLESS_PLAYBACK_AND_STREAMING_BLUEPRINT.md` — Future architectural draft covering universal 16-bit & 24-bit ALAC binary header inspection, Media3 FFmpeg ALAC fallback, Android 14+ USB DAC integer alignment, and fragmented `.m4a` stream seeking (Draft, 0/3 Phases Complete).
- `/docs/BLUEPRINT_TEMPLATE.md` — Standard template for architecting and tracking all future phased initiatives.
