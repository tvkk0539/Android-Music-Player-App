# PureBit

**PureBit** is a clean, audiophile-focused hybrid Android music player built with Kotlin, Jetpack Compose, Jetpack Media3 (ExoPlayer), and Room SQLite. It unifies local lossless folder playback with personal cloud raw streaming (**WebDAV** and **Direct HTTPS URLs / `.m3u` / JSON catalogs**), seamless in-app offline downloads, and transparent high-resolution audio routing—all offline-first with no mandatory sign-in.

> For full system diagrams, Room SQLite schema details, and audio engineering trade-offs, see **[Architecture & Design (`docs/ARCHITECTURE.md`)](docs/ARCHITECTURE.md)**.

---

## Core Features

- **Local Lossless Playback (SAF Scoped Storage)**
  - Grant persistent access to one or more local music folders via Android's Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE`)—requiring zero broad storage permissions.
  - Parses raw binary **FLAC (`STREAMINFO`)** and **WAV (`RIFF/fmt`)** headers to extract genuine sample rate, bit depth, channels, and bitrate, alongside `MediaMetadataRetriever` tag extraction.
  - Pure-Kotlin embedded artwork extraction for **FLAC (`METADATA_BLOCK_PICTURE`)**, **ID3v2 (`APIC`)**, and **MP4/M4A/ALAC (`covr`)**, plus folder-level cover image fallback (`cover.jpg`, `folder.jpg`, `front.png`, etc.).
- **Personal Cloud Raw Lossless Streaming**
  - **WebDAV over HTTPS**: Connect to Nextcloud, Synology/QNAP NAS, Koofr, rclone (`rclone serve webdav`), or Caddy/Nginx with Basic Auth, test connections live via `PROPFIND`, browse remote directories interactively, and stream raw unmodified files with HTTP `206 Partial Content` byte-range seeking.
  - **Direct HTTPS URLs & Catalogs**: Add individual raw audio HTTPS links or import hosted `.m3u`/`.m3u8` playlists and `.json` track catalogs with automatic header probing.
- **In-App Offline Downloads**
  - Foreground `dataSync` download service (`OfflineDownloadService`) with pause, resume (`Range` header), cancel, retry, and atomic `.part` file commits into app-private `offline_audio/` storage (isolated with `.nomedia`).
  - Playback automatically resolves downloaded cloud tracks to their bit-identical local offline copy with zero network usage.
- **High-Resolution Audio Engine & Signal Path**
  - Built on **Jetpack Media3 (`ExoPlayer` + `MediaSessionService`)** with gapless playback, `C.WAKE_MODE_NETWORK`, configurable streaming buffer profiles, and high-precision float PCM `DefaultAudioSink` output.
  - **Android 14+ (API 34+) Native USB DAC Bit-Perfect Output**: Monitors USB DAC connections via `AudioDeviceCallback` and negotiates `AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT` when supported by the attached DAC and device Audio HAL.
  - Live interactive **Signal Path Inspector** displaying the active chain (`Source → Media3 Decoder → Audio Sink → Output Hardware`) and real-time Bit-Perfect vs. OS Mixer status.
- **Local Room SQLite Library**
  - Fast, normalized 7-table Room database (`media_sources`, `tracks`, `downloads`, `playlists`, `playlist_tracks`, `playback_session`, `playback_queue_items`) with instant search, quality filters (*Hi-Res 24-bit*, *Lossless*, *Local*, *Cloud*, *Offline Ready*), playlists, favorites, and exact playback queue/position restoration.
- **First-Launch Readiness & Background Stability Checklist**
  - Guided setup (always re-accessible from **Audio → Permissions & Background Stability**) checking Android 13+ notification permissions, persistent SAF folder grants, live **Unrestricted Battery** status via `PowerManager`, and live audio output / USB DAC readiness.

---

## Tech Stack

| Layer | Technology |
| :--- | :--- |
| Language & UI | Kotlin, Jetpack Compose, Material 3 (Editorial Deep Slate theme) |
| Audio Engine | Jetpack Media3 (`media3-exoplayer`, `media3-session`, `media3-datasource-okhttp`) |
| USB Audio (API 34+) | Android `AudioManager.getSupportedMixerAttributes` / `setPreferredMixerAttributes` (`MIXER_BEHAVIOR_BIT_PERFECT`) |
| Persistence | Room SQLite (KSP) + Jetpack DataStore Preferences |
| Networking & Imaging | OkHttp (WebDAV `PROPFIND` + `Range` streaming), Coil |
| Min / Target SDK | Android 7.0 (`minSdk 24`) / Android 16 (`compileSdk 36.1`, `targetSdk 36`) |

---

## Building & Installing the Release APK

### Option 1: Automated Build via GitHub Actions (No PC Required)
This repository includes `.github/workflows/build-apk.yml`, which automatically builds, aligns, signs (v1 + v2 + v3), and verifies **`PureBit-release.apk`** on every push to `main`/`master` or via manual **Run workflow**.

1. Open the **Actions** tab and wait for **Build PureBit Release APK** to complete.
2. Open the **Releases** tab on your Android phone and tap **`PureBit-release.apk`** under **PureBit Release APK** to download and install directly.

*(Optional)* To sign releases with your own persistent keystore across updates, add these repository secrets under **Settings → Secrets and variables → Actions**:
- `RELEASE_KEYSTORE_BASE64`: Base64-encoded `.jks` keystore containing key alias `upload`
- `STORE_PASSWORD`: Keystore password
- `KEY_PASSWORD`: Key password

### Option 2: Local Gradle Build
```bash
# Debug APK
./gradlew :app:assembleDebug

# Release APK (requires upload keystore env vars)
KEYSTORE_PATH=/path/to/my-upload-key.jks \
STORE_PASSWORD=your_store_password \
KEY_PASSWORD=your_key_password \
./gradlew :app:assembleRelease
```

---

## Personal Cloud JSON Catalog Format

When importing a `.json` catalog URL from **Sources → Add Direct HTTPS Stream or Catalog**, use either a root JSON array or an object with a `tracks` array:

```json
{
  "tracks": [
    {
      "title": "Nocturne in E-flat Major",
      "artist": "Studio Master Ensemble",
      "album": "Late Night Sessions",
      "trackNumber": 1,
      "url": "https://your-server.example.com/audio/01-nocturne.flac",
      "codec": "FLAC",
      "bitDepth": 24,
      "sampleRateHz": 96000,
      "isLossless": true
    }
  ]
}
```
