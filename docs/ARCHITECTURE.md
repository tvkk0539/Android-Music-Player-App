# PureBit — Architecture & Design Specification

PureBit is an audiophile-grade hybrid Android music player that unifies local lossless folder playback with personal cloud raw streaming (WebDAV and direct HTTPS URLs), seamless in-app offline downloads, and transparent high-resolution audio routing—indexed locally in Room SQLite with zero mandatory sign-in.

---

## 1. Overview & Core Concept

- **What It Does**: PureBit indexes one or more user-approved local music folders alongside personal cloud-hosted raw lossless libraries (WebDAV servers and direct HTTPS streams) inside one unified, instant-loading catalog. Any cloud track can be streamed unmodified with HTTP byte-range seeking or downloaded inside the app for bit-identical offline listening, accompanied by real-time technical specs (`codec`, `bit depth`, `sample rate`, `bitrate`) and a live Audio Signal Path inspector.
- **Target Audience**: Android music listeners who own local FLAC/WAV collections or self-host lossless libraries on a NAS, Nextcloud, Koofr, rclone WebDAV endpoint, or personal web server, and want Qobuz-grade editorial restraint with transparent technical telemetry.
- **Key Value**: Eliminates commercial streaming lock-in and lossy transcoding while addressing Android's common audiophile pain points—opaque audio resampling, fragmented local/cloud libraries, unreliable background playback, and fragile storage/battery permissions.

---

## 2. User Experience & Visual Design

### Core User Flows

1. **First-Launch Readiness & Permissions Checklist (System Health)**:
   - On first open (and always re-accessible via **Audio → Permissions & Background Stability**), PureBit presents a live verification checklist:
     1. **Media & Download Notifications (`POST_NOTIFICATIONS`)**: Enables lock-screen playback controls and foreground download progress notifications on Android 13+.
     2. **Local Music Folders (Storage Access Framework)**: Opens Android's folder picker (`ACTION_OPEN_DOCUMENT_TREE`) to grant persistent read access to one or more folders with zero broad storage permissions.
     3. **Unrestricted Background Battery**: Checks `PowerManager.isIgnoringBatteryOptimizations()` live and deep-links to system App Battery Settings so Android Doze mode does not interrupt high-bitrate playback or downloads.
     4. **Audio Output & USB DAC Check**: Detects Android API level (Android 14+ Bit-Perfect readiness), active audio output route, and supported DAC sample rates in real time.
2. **Unified Library & Audiophile Filtering**:
   - Instant Room-backed browsing across **Tracks**, **Albums**, **Artists**, **Playlists**, and **Favorites**.
   - Live search paired with combinable quality/origin filters: **All**, **Hi-Res (24-bit / >48 kHz)**, **Lossless**, **Local**, **Cloud**, and **Offline Ready**.
3. **Personal Cloud & Local Source Management**:
   - **Local Folders**: Add/remove SAF folder trees, run incremental rescans, parse binary FLAC/WAV headers + embedded cover art (`FLAC PICTURE`, `ID3v2 APIC`, `MP4 covr`) and folder cover art (`cover.jpg`/`folder.jpg`).
   - **WebDAV Servers**: Configure HTTPS Base URL + Basic Auth credentials, test live via `PROPFIND`, interactively browse remote folders, and index audio tracks into Room.
   - **Direct HTTPS URLs / Catalogs**: Add individual raw lossless stream URLs or import `.m3u`/`.m3u8` playlists and `.json` catalogs with remote header probing.
4. **In-App Offline Downloads**:
   - Dedicated foreground `dataSync` download queue supporting pause, resume (`Range` header), cancel, retry, storage footprint summary, and atomic `.part` → final file commits.
5. **Now Playing & Live Signal Path**:
   - Persistent docked **Mini-Player** expanding into an editorial **Now Playing** screen with crisp framed artwork, monospace technical spec badges, precision scrubber, queue sheet, offline download toggle, and tappable **Signal Path** telemetry inspector.

### Visual Identity & Theme

- **Aesthetic Direction**: **Editorial Qobuz Style**—deep architectural slate surfaces, crisp gallery-white typography, hairline borders, and instrumentation-grade clarity for technical specs.
- **Color Palette (Dark-First M3 Tokens)**:
  - **Primary Canvas (`background`)**: Deep Obsidian Slate `#0D1117`
  - **Elevated Surfaces (`surface` / `surfaceContainer`)**: Architectural Slate `#151B23` and `#1C2430` with `1.dp` hairline borders (`#283242`)
  - **Primary Typography (`onBackground` / `onSurface`)**: Crisp Gallery White `#F6F8FA`
  - **Secondary Metadata (`onSurfaceVariant`)**: Muted Silver Slate `#93A1B2`
  - **Primary Accent (`primary`)**: Studio Cobalt `#4B8BF5`
  - **Hi-Res Audio Accent (`tertiary`)**: Champagne Gold `#D8A84E` for genuine Hi-Res (`≥24-bit` or `>48 kHz`) and Bit-Perfect USB locks
  - **Verified / Offline Ready Accent**: Signal Emerald `#3FB97C`
- **Typography (Locally Bundled Google Fonts)**:
  - **Editorial Headers**: `Playfair Display`
  - **Primary UI & Track Copy**: `Plus Jakarta Sans`
  - **Technical Specs & Timestamps**: `JetBrains Mono`

---

## 3. Architectural Decisions & Trade-Offs

### Decision 1 — Audio Engine & Android 14+ Native Bit-Perfect USB DAC
- **Chosen Approach**: Jetpack Media3 (`ExoPlayer` + `MediaSessionService`) with `DefaultAudioSink` configured for high-precision/float PCM output, gapless transitions, `C.WAKE_MODE_NETWORK`, and an Android 14+ (API 34+) `UsbDacAudioController` using `AudioManager.getSupportedMixerAttributes()` / `setPreferredMixerAttributes()` (`MIXER_BEHAVIOR_BIT_PERFECT`) + `AudioDeviceCallback`.
- **Rationale**: Provides genuine gapless lossless playback, system lock-screen/Bluetooth media session support, and OS-sanctioned bit-perfect USB DAC routing without breaking phone calls or alarms.
- **Alternative Considered**: Custom C/C++ `libusb` user-space UAC2 USB driver (high hardware fragility and breaks concurrent OS audio routing).

### Decision 2 — Personal Cloud Streaming (WebDAV + Direct HTTPS)
- **Chosen Approach**: OkHttp WebDAV client (`PROPFIND` XML parser + Basic Auth) paired with Direct HTTPS URL / `.m3u` / JSON manifest import, feeding Media3's `OkHttpDataSource.Factory` with full HTTP `Range` seeking.
- **Rationale**: Works reliably across NAS devices, Nextcloud, Koofr, rclone (`rclone serve webdav` bridging Google Drive/OneDrive/S3), and static HTTPS hosts with zero external OAuth consent barriers or large-file HTML interstitial redirects.

### Decision 3 — Local-Only Room SQLite Persistence
- **Chosen Approach**: Single normalized 7-table Room SQLite database with KSP code generation, reactive `Flow` DAOs, and `DataStore Preferences` for engine settings and credentials.
- **Rationale**: Zero-latency library startup, complete offline capability, zero mandatory login gate, and clean storage of device-specific SAF `content://` URIs and local offline paths.

### Decision 4 — Play-Policy Compliant Permissions & Background Stability
- **Chosen Approach**: Scoped folder access via Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE` + persistable URI permissions), runtime `POST_NOTIFICATIONS` on API 33+, explicit `foregroundServiceType="mediaPlayback"` and `foregroundServiceType="dataSync"`, and deep-linked Battery Settings verified via `PowerManager.isIgnoringBatteryOptimizations()`.
- **Rationale**: Keeps long lossless sessions and large FLAC downloads resilient against Android Doze mode while avoiding restricted broad storage or battery-whitelist permissions.

### Decision 5 — Pure-Kotlin Header & Artwork Parsing
- **Chosen Approach**: Direct binary parsing for FLAC (`STREAMINFO` + `METADATA_BLOCK_PICTURE`), WAV (`RIFF/fmt`), ID3v2 (`APIC`), and MP4/ALAC (`covr`), paired with folder cover art caching (`cover.jpg`/`folder.jpg`).
- **Rationale**: Extracts genuine bit depth/sample rate metadata and embedded artwork reliably without triggering native `MediaMetadataRetrieverJNI` error logs on untagged or lossless formats.

---

## 4. Technical Architecture & Data Strategy

### System Architecture Diagram

```text
┌──────────────────────────────────────────────────────────────────────────────┐
│                     JETPACK COMPOSE UI (Editorial Qobuz M3)                  │
│  ┌──────────────┐ ┌──────────────┐ ┌──────────────┐ ┌──────────────────────┐ │
│  │  Onboarding  │ │   Library    │ │   Sources    │ │ Downloads & Settings │ │
│  │ & Sys Health │ │ (Tracks/Alb) │ │(SAF/WebDAV)  │ │ (Signal Path / DAC)  │ │
│  └──────┬───────┘ └──────┬───────┘ └──────┬───────┘ └──────────┬───────────┘ │
│         └────────────────┴────────────────┴────────────────────┘             │
│                                     │                                        │
│         ┌───────────────────────────┴──────────────────────────┐             │
│         │   Persistent Mini-Player  ◀──▶  Now Playing Sheet    │             │
│         └───────────────────────────┬──────────────────────────┘             │
└─────────────────────────────────────┼────────────────────────────────────────┘
                                      │ StateFlow / Events
┌─────────────────────────────────────▼────────────────────────────────────────┐
│                       VIEWMODELS & DOMAIN REPOSITORIES                       │
│  ┌─────────────────────┐  ┌─────────────────────┐  ┌──────────────────────┐  │
│  │  PureBitRepository  │  │  SourceSyncEngine   │  │  DownloadController  │  │
│  │ (Tracks/Playlists)  │  │ (SAF / WebDAV / URL)│  │ (Atomic HTTP Queue)  │  │
│  └──────────┬──────────┘  └──────────┬──────────┘  └──────────┬───────────┘  │
│             └────────────────────────┼────────────────────────┘              │
│                                      ▼                                       │
│             ┌─────────────────────────────────────────────────┐              │
│             │        LOCAL ROOM SQLITE + DATASTORE            │              │
│             │  media_sources • tracks • downloads             │              │
│             │  playlists • playlist_tracks • playback_session │              │
│             └─────────────────────────────────────────────────┘              │
└─────────────────────────────────────┬────────────────────────────────────────┘
                                      │ MediaController Binding
┌─────────────────────────────────────▼────────────────────────────────────────┐
│                     ANDROID FOREGROUND SERVICES LAYER                        │
│  ┌────────────────────────────────────┐  ┌────────────────────────────────┐  │
│  │  PlaybackService                   │  │  OfflineDownloadService        │  │
│  │  (MediaSessionService /            │  │  (Foreground Service /         │  │
│  │   foregroundServiceType:           │  │   foregroundServiceType:       │  │
│  │   mediaPlayback)                   │  │   dataSync)                    │  │
│  │                                    │  │                                │  │
│  │  • Media3 ExoPlayer (Gapless)      │  │  • Resumable OkHttp Streamer   │  │
│  │  • Smart Resolving DataSource      │  │  • Atomic .part -> Final File  │  │
│  │    (Offline -> SAF -> WebDAV/HTTP) │  │  • App-Private offline_audio/  │  │
│  │  • UsbDacAudioController (API 34+  │  │  • Live Progress Notification  │  │
│  │    MIXER_BEHAVIOR_BIT_PERFECT)     │  └────────────────────────────────┘  │
│  │  • Live SignalPath Telemetry       │                                      │
│  └────────────────────────────────────┘                                      │
└──────────────────────────────────────────────────────────────────────────────┘
```

### Room SQLite Schema

| Table | Purpose |
| :--- | :--- |
| `media_sources` | Configured local SAF folder trees (`LOCAL_FOLDER`), WebDAV servers (`WEBDAV`), and Direct HTTPS/catalog sources (`DIRECT_URL`). |
| `tracks` | Unified local & cloud catalog with deterministic SHA-256 IDs, tags, cached artwork paths, and audio specs (`codec`, `sample_rate_hz`, `bit_depth`, `bitrate_kbps`, `channels`, `is_lossless`, `is_hi_res`, `is_favorite`). |
| `downloads` | 1:1 offline download tracking (`QUEUED`, `DOWNLOADING`, `PAUSED`, `COMPLETED`, `FAILED`), byte progress, and local file paths. |
| `playlists` | User-created playlists with metadata and timestamps. |
| `playlist_tracks` | Ordered junction table (`playlist_id`, `track_id`, `position`) supporting mixed local + cloud playlists. |
| `playback_session` | Singleton session state storing current track, index, exact millisecond resume position, shuffle, and repeat mode. |
| `playback_queue_items` | Ordered snapshot of the active playback queue restored cleanly across app restarts. |

### Key Audio & Streaming Sequences

1. **Smart Playback URI Resolution**:
   `User taps Track` → `Completed offline download exists on disk?` → play local `file://` URI → else if `LOCAL`, play persisted SAF `content://` URI → else stream via Media3 `OkHttpDataSource` (attaching stored WebDAV `Authorization` headers dynamically).
2. **Android 14+ Bit-Perfect USB DAC Handshake**:
   `AudioDeviceCallback` detects `TYPE_USB_DEVICE` / `TYPE_USB_HEADSET` → on Media3 `onAudioInputFormatChanged`, query `AudioManager.getSupportedMixerAttributes(usbDevice)` → match `MIXER_BEHAVIOR_BIT_PERFECT` for the track's sample rate, encoding, and channel mask → apply `setPreferredMixerAttributes()` → update live **Signal Path** indicator (`BIT-PERFECT USB LOCK` vs. `USB AUDIO (OS MIXER)`).
