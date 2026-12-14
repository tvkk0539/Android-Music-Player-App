# PureBit Universal OpenSubsonic Integration — Architecture Blueprint

> **Status:** Complete (5 of 5 Phases Complete)  
> **Owner:** PureBit Architecture  
> **Charter:** Governed by root `/AGENTS.md`  
> **Scope:** Add a universal, server-agnostic **OpenSubsonic / Subsonic 1.16.1** integration to PureBit supporting Navidrome, Gonic, Airsonic-Advanced, LMS, Ampache, Funkwhale, Jellyfin plugins, and custom self-hosted servers—delivering raw bit-perfect lossless streaming (`format=raw`), fast rich-metadata indexing, authenticated cover art caching, bit-identical offline downloads, unified Library + Source filtering, Lifetime Vault auto-reconciliation, and strictly optional on-demand server lyrics.

---

## 1. Problem Statement & Core Vision

- **User Problem:**
  1. PureBit currently supports local SAF folders, WebDAV directories, and direct HTTPS/M3U URLs. While WebDAV works for raw file trees, it requires slow directory crawling and HTTP byte-range binary header sniffing for metadata.
  2. Self-hosted audiophile music servers standardized on **OpenSubsonic / Subsonic** (Navidrome, Gonic, Airsonic-Advanced, LMS, Ampache, Funkwhale, and custom servers) expose rich structured music catalogs, cover art, lossless raw streams, playlists, and optional synced lyrics over a clean REST API.
  3. Users need universal compatibility across *all* OpenSubsonic/Subsonic server implementations (including custom personal servers) without bloating the bottom navigation bar or sacrificing PureBit's offline-first, bit-perfect, and privacy guarantees.

- **Core Solution:**
  - Introduce `SourceType.OPENSUBSONIC = "OPENSUBSONIC"` as a first-class personal cloud source managed inside **`Menu → Sources`** (alongside Local Folders, WebDAV, and Direct HTTPS).
  - Sync all OpenSubsonic albums and tracks into PureBit's unified **`Library`** (with an unobtrusive 1-tap **Source Filter** inside `Library` so users can view all sources together or focus on a single server—keeping the 2 reserved bottom navigation slots untouched!).
  - Stream original untouched lossless audio via `/rest/stream?id=<songId>&format=raw` and download bit-identical offline copies via `/rest/download?id=<songId>` (with automatic `/rest/stream?format=raw` fallback) through PureBit's existing **Media3 `OkHttpDataSource`** + **Android 14+ Bit-Perfect USB DAC** pipeline.
  - Keep **server lyrics strictly optional and user-controlled**—never auto-fetching or overwriting local sidecar or embedded audio lyrics.

- **Locked Design Decisions:**
  1. **Universal Server-Agnostic Protocol:** Probe `/rest/ping` and `/rest/getOpenSubsonicExtensions` on connect to auto-detect modern OpenSubsonic capabilities while gracefully falling back to classic Subsonic 1.16.1 endpoints (including folder-based `/rest/getIndexes` fallback if `/rest/getAlbumList2` is unavailable on a custom server).
  2. **Flexible Auth & Networking:** Support standard **Salted MD5 Token** (`u`, `t = md5(password + salt)`, `s`, default), OpenSubsonic **API Key** (`apiKey`), and an opt-in **Legacy Hex Password** (`enc:...`) fallback for older/custom Subsonic forks; support both public HTTPS and local LAN / Tailscale HTTP URLs with custom ports and base subpaths.
  3. **Zero Credentials in SQLite (Dynamic Interceptor Signing):** Store only clean, unsigned logical URLs inside `purebit_library.db` (`stream_uri` and `artwork_path`)—never `u`, `t`, `s`, `p`, or `apiKey`. Sign every outgoing request dynamically via a central `OpenSubsonicAuthInterceptor` attached to `PureBitApplication.okHttpClient`, shared seamlessly by Media3, OfflineDownloadService, and Coil `ImageLoaderFactory`.
  4. **Unified Library + Source Filter (No Extra Bottom Tab):** OpenSubsonic servers are added/managed inside `Menu → Sources` and appear seamlessly inside `Library` (with a 1-tap Source filter chip in Library), leaving the bottom bar clean for future primary tabs.
  5. **Strictly Optional Server Lyrics:** Preserve PureBit's offline-first lyrics precedence (**Attached → Local Sidecar → Embedded Tags**) 100% untouched. Server lyrics (`/rest/getLyricsBySongId` + `/rest/getLyrics` fallback) are **never** fetched automatically by default—only on manual user request ("Fetch Lyrics from Server") when no local/embedded lyrics exist, or when explicitly opted in.

---

## 2. Non-Negotiable Invariants

1. **Zero Audio Quality Regression:** OpenSubsonic streams request `format=raw` exclusively so servers never transcode FLAC/ALAC/WAV/AIFF to lossy MP3/Opus. Playback routes through Media3 `DefaultAudioSink` with float PCM, gapless transitions, and Android 14+ Bit-Perfect USB DAC negotiation unchanged.
2. **Dual-Database Purity & Zero Schema Breakage:**
   - `purebit_library.db` (`v3`): Reuses existing `MediaSourceEntity` (`type = SourceType.OPENSUBSONIC`) and `TrackEntity` (`source_type = SourceType.OPENSUBSONIC`, `TrackOrigin.CLOUD`, `bit_depth`, `sample_rate_hz`, `channel_count`, `composer`, `disc_number`, `year`, `album_artist`, `genre`) with **zero destructive migrations**.
   - `purebit_vault.db` (`v2`): Remains 100% pure with **zero** server URLs, song IDs, or credentials. `VaultReconciliationEngine` automatically links Vault tracks to synced OpenSubsonic tracks by musical fingerprint/metadata.
3. **Credential Hygiene & Redaction:** Never persist raw passwords, MD5 tokens, salts, or API keys in Room SQLite, crash reports, or snackbars. Always sanitize sensitive query params (`t`, `s`, `p`, `apiKey`) before logging or displaying URLs in `TrackDetailsSheet`.
4. **Offline-First & Play Policy Compliance:** Zero new Android permissions required (`INTERNET` and `ACCESS_NETWORK_STATE` are already declared; zero broad storage permissions).
5. **Editorial Visual Cohesion:** All new dialogs, source cards, Library source filter chips, and optional lyrics controls strictly follow PureBit's Editorial Qobuz M3 tokens, typography (`Playfair Display`, `Plus Jakarta Sans`, `JetBrains Mono`), `48.dp` touch targets, `strings.xml`, and `testTag` conventions.

---

## 3. System Architecture & Data Contracts

```text
┌──────────────────────────────────────────────────────────────────────────────┐
│                          PureBit OpenSubsonic Flow                           │
│                                                                              │
│  [ Menu -> Sources ]                                                         │
│    AddOpenSubsonicDialog ──▶ OpenSubsonicClient.pingAndProbeCapabilities()   │
│                                │                                             │
│                                ├─ Credentials ──▶ PureBitPreferences (cache) │
│                                └─ Server row  ──▶ purebit_library.db         │
│                                                                              │
│  [ OpenSubsonicSyncEngine (Dispatchers.IO) ]                                 │
│    /rest/getAlbumList2 (paginated) + /rest/getAlbum (or /rest/getIndexes)    │
│      ──▶ Maps bitDepth, samplingRate, channelCount, composer, disc, coverArt │
│      ──▶ Writes unsigned stream_uri & artwork_path to purebit_library.db     │
│      ──▶ Triggers VaultReconciliationEngine (auto-links Lifetime Vault)      │
│                                                                              │
│  [ PureBitApplication.okHttpClient + OpenSubsonicAuthInterceptor ]           │
│    Intercepts unsigned /rest/* requests ──▶ injects fresh (u, t=md5(p+s), s) │
│      ├──▶ Media3 OkHttpDataSource  (/rest/stream?id=...&format=raw)          │
│      ├──▶ OfflineDownloadService   (/rest/download?id=... -> raw fallback)   │
│      ├──▶ Coil ImageLoaderFactory  (/rest/getCoverArt?id=...&size=600)       │
│      └──▶ Optional Lyrics Fetcher  (/rest/getLyricsBySongId — manual/opt-in) │
└──────────────────────────────────────────────────────────────────────────────┘
```

### Core Data Contracts & URL Formats
- **Unsigned Logical Stream URL (stored in `TrackEntity.streamUri`):**
  `{normalizedBaseUrl}/rest/stream?id={songId}&format=raw&v=1.16.1&c=PureBit`
- **Unsigned Logical Cover Art URL (stored in `TrackEntity.artworkPath`):**
  `{normalizedBaseUrl}/rest/getCoverArt?id={coverArtId}&size=600&v=1.16.1&c=PureBit`
- **Dynamic Signing Rules (`OpenSubsonicAuthSigner`):**
  - `SALTED_TOKEN` (default): Generates fresh 12-char alphanumeric salt `s`, computes lowercase hex `t = MD5(password + s)`, appends `u`, `t`, `s`, `v=1.16.1`, `c=PureBit`.
  - `API_KEY`: Appends `apiKey`, `v=1.16.1`, `c=PureBit`.
  - `LEGACY_HEX_PASSWORD` (opt-in fallback): Appends `u`, `p=enc:{utf8Hex(password)}`, `v=1.16.1`, `c=PureBit`.
  - Always ensures `f=json` on metadata/REST JSON calls (and omits `f=json` on binary `/rest/stream`, `/rest/download`, `/rest/getCoverArt`).
- **Threading Boundaries:**
  - All HTTP networking, JSON parsing, catalog sync, and Room batch upserts run strictly on `Dispatchers.IO` / `Dispatchers.Default`.
  - UI observes `StateFlow` snapshots only (`sources`, `scanProgress`, `allTracks`, `lyricsState`).

---

## 4. Phased Implementation Plan (One Phase at a Time)

### Phase 1 — Core OpenSubsonic Protocol Engine, Auth Security & Universal Capability Probing
- [x] Add `SourceType.OPENSUBSONIC = "OPENSUBSONIC"` to `Entities.kt`.
- [x] Create `/app/src/main/java/com/example/source/opensubsonic/OpenSubsonicModels.kt` defining immutable auth modes (`SALTED_TOKEN`, `API_KEY`, `LEGACY_HEX_PASSWORD`), credentials, server capability probe results, albums, songs, and structured lyrics DTOs.
- [x] Create `/app/src/main/java/com/example/source/opensubsonic/OpenSubsonicAuthSigner.kt` (pure Kotlin): base URL normalization (preserving custom ports & subpaths), salted MD5 token generation, API key / legacy hex signing, unsigned stream/download/coverArt URL builders, and log-safe URL redaction.
- [x] Create `/app/src/main/java/com/example/source/opensubsonic/OpenSubsonicClient.kt` over `OkHttpClient` + `org.json`:
  - `/rest/ping` + `/rest/getOpenSubsonicExtensions` capability probing.
  - Paginated `/rest/getAlbumList2` + `/rest/getAlbum` catalog fetcher with automatic `/rest/getIndexes` + `/rest/getMusicDirectory` fallback for classic/custom folder-only servers.
  - Rich audiophile metadata extraction (`bitDepth`, `samplingRate`, `channelCount`, `bitRate`, `suffix`, `size`, `duration`, `track`, `discNumber`, `year`, `genre`, `albumArtist`, `composer` from OpenSubsonic `contributors`, `coverArt` ID).
- [x] Extend `PureBitPreferences` with cached OpenSubsonic credential storage (zero credentials in SQLite) and wire `OpenSubsonicAuthInterceptor` into `PureBitApplication.okHttpClient`.
- [x] Add pure JVM unit tests (`OpenSubsonicAuthSignerTest.kt` + `OpenSubsonicParserTest.kt`) covering MD5 signing, URL normalization, credential redaction, Navidrome/Gonic/custom Subsonic JSON parsing, and error payload parsing.
- **Verification Gate:** `compile_applet` + `./gradlew :app:testDebugUnitTest --tests "com.example.OpenSubsonic*"` pass cleanly.

### Phase 2 — Catalog Sync Engine, Authenticated Cover Art & `Menu → Sources` Connection UI
- [x] Create `/app/src/main/java/com/example/source/opensubsonic/OpenSubsonicSyncEngine.kt`:
  - Full catalog sync & rescan emitting real-time `ScanProgress` updates.
  - Batch upserts into `purebit_library.db` with clean unsigned `stream_uri` & `artwork_path`, preserving existing offline download links and local favorites when rescanning.
  - Triggers `VaultReconciliationEngine` after sync so Lifetime Vault tracks automatically match newly indexed OpenSubsonic tracks.
- [x] Implement `coil.ImageLoaderFactory` on `PureBitApplication` backed by `okHttpClient` so Coil automatically loads and disk-caches authenticated `/rest/getCoverArt` artwork everywhere (`LibraryScreen`, `MiniPlayerBar`, `NowPlayingOverlay`, `TrackDetailsSheet`, `FullScreenLyricsOverlay`).
- [x] Wire OpenSubsonic add/test/rescan/delete flows in `PureBitViewModel` and `SourcesScreen.kt`:
  - Add **`Connect OpenSubsonic Server`** action card in `Menu → Sources`.
  - Build editorial `AddOpenSubsonicDialog` with Server Name, Server URL, Auth Mode selector (`Salted Token` default / `API Key` / `Legacy`), Username, Password/API Key, and live **"Test Connection"** feedback showing server name/version & OpenSubsonic status before saving.
  - Show `OPENSUBSONIC` badge, server URL (redacted), track count, rescan, and delete controls on `ConfiguredSourceCard`.
- **Verification Gate:** `compile_applet` + regression JVM unit tests pass cleanly.

### Phase 3 — Raw Lossless Playback, Bit-Identical Offline Downloads & Library Source Filtering
- [x] Verify and harden **Media3** playback for `SourceType.OPENSUBSONIC`:
  - Ensure `PlaybackService` / `PlaybackController` streams via `OkHttpDataSource` with `format=raw`, smooth HTTP byte-range seeking, gapless transitions, and accurate `SignalPathState` labels.
- [x] Harden **`OfflineDownloadService`** for `SourceType.OPENSUBSONIC`:
  - Prefer `/rest/download?id=<songId>` with automatic graceful fallback to `/rest/stream?id=<songId>&format=raw` if a custom server blocks `/rest/download`, saving the bit-identical file with its true lossless extension so playback automatically promotes to `Offline Verified`.
- [x] Add clean **Source Filter** selector inside `LibraryScreen.kt` (`All Sources` · `Local` · `<Server Name>`) so users can browse all libraries unified or filter to any specific OpenSubsonic server in 1 tap without consuming a bottom navigation tab.
- [x] Update `TrackDetailsSheet.kt` to label OpenSubsonic origin cleanly (`OpenSubsonic Server`) and display sanitized server URLs with zero auth leakage.
- **Verification Gate:** `compile_applet` + unit tests for download URL resolution & URL sanitization pass cleanly.

### Phase 4 — Strictly Optional On-Demand OpenSubsonic Lyrics Integration
- [x] Add `fetchLyricsBySongId(source, songId, artist, title)` to `OpenSubsonicClient`:
  - Supports OpenSubsonic `/rest/getLyricsBySongId` (structured synced lyrics mapped cleanly to PureBit's `LyricsDocument` with millisecond timestamps) with graceful fallback to classic `/rest/getLyrics`.
- [x] Enforce strict **Offline-First Priority & Opt-In Policy**:
  - Offline priority remains untouched: **1. Attached file → 2. Same-folder sidecar → 3. Embedded audio tags**.
  - Add an opt-in preference toggle in `AudioEngineScreen` (`Allow OpenSubsonic Server Lyrics Fallback`, **default `OFF`**).
  - In the Now Playing Lyrics view & Track Options menu (for OpenSubsonic tracks when no local/embedded lyrics are found), provide an explicit manual **"Fetch Lyrics from Server"** action.
  - Cache fetched server lyrics in app-private storage (indexed by track ID) so they remain available offline—never overwriting user-attached or embedded lyrics.
- [x] Add pure JVM unit tests (`OpenSubsonicLyricsMapperTest.kt`) verifying structured synced lyrics conversion, plain fallback, and strict priority protection.
- **Verification Gate:** `compile_applet` + `./gradlew :app:testDebugUnitTest --tests "com.example.OpenSubsonic*" --tests "com.example.Lyrics*"` pass cleanly.

### Phase 5 — Server Inspector, Playlist Import, Security Audit & Final Verification
- [x] Add an editorial **OpenSubsonic Server Inspector** sheet (accessible by tapping a connected OpenSubsonic server in `Menu → Sources`):
  - Displays server implementation/version, supported OpenSubsonic extensions, album/track counts, and **Server Playlists** (`/rest/getPlaylists` + `/rest/getPlaylist?id=...`) with 1-tap **"Import into Library Playlists"** action.
- [x] Complete end-to-end **Security & Reliability Audit**:
  - Confirm zero credentials/tokens stored in `purebit_library.db` or `purebit_vault.db`.
  - Confirm `CrashReportManager`, `TrackDetailsSheet`, and snackbars redact all sensitive query params.
  - Confirm adaptive tablet layouts, `48.dp` touch targets, `strings.xml`, and `testTag` coverage.
- [x] Update `/AGENTS.md` and mark this blueprint `Complete (5 of 5 Phases Complete)`.
- **Verification Gate:** Full `compile_applet` + full PureBit JVM unit test suite pass cleanly.

---

## 5. Progress Log

| Date | Phase | Status | Notes |
| :--- | :--- | :--- | :--- |
| 2026-12-14 | Blueprint | Approved | Locked universal OpenSubsonic/Subsonic 1.16.1 architecture: dynamic OkHttp salted-token signing (zero creds in SQLite), `format=raw` lossless streaming, Coil authenticated artwork, unified Library + Source filter (preserving 2 reserved bottom tabs), strictly optional on-demand server lyrics, and 5-phase delivery plan. |
| 2026-12-14 | Phase 1 | Complete | Added `SourceType.OPENSUBSONIC`, `OpenSubsonicModels`, `OpenSubsonicAuthSigner` (SecureRandom salted MD5 + strict origin & `/rest/` path boundary matching + log redaction), resilient `OpenSubsonicJsonParser`, universal `OpenSubsonicClient` (`getAlbumList2` + `getIndexes` folder fallback), `OpenSubsonicAuthInterceptor` wired in `PureBitApplication`, `PureBitPreferences` credential cache, and verified via `compile_applet` + `OpenSubsonicAuthSignerTest` + `OpenSubsonicParserTest` + full regression suite. |
| 2026-12-14 | Phase 2 | Complete | Built `OpenSubsonicSyncEngine` & `OpenSubsonicTrackMapper`, upgraded Room `TrackDao`/`MediaSourceDao` to `@Upsert` + chunked batching & SQLite >900-ID pruning guard (preserving offline downloads, playlists, and local favorites across rescans) + credential cleanup on source delete, implemented Coil `ImageLoaderFactory` on `PureBitApplication` + unified `rememberPureBitArtworkRequest` (supporting authenticated remote `/rest/getCoverArt` across Library, Now Playing, Track Details, and Cinema Lyrics), added `Connect OpenSubsonic Server` card & editorial `AddOpenSubsonicDialog` with live server probe in `Menu → Sources`, and verified via `compile_applet` + `OpenSubsonicSyncMapperTest` + 47/47 passing tests. |
| 2026-12-14 | Phase 3 | Complete | Hardened Media3 playback & `OfflineDownloadService` with `OpenSubsonicDownloadResolver` (`format=raw` enforcement, `/rest/download` primary with automatic `/rest/stream?format=raw` fallback on HTTP or Subsonic JSON/XML error payloads, allowlisted lossless extensions, cold-start auth cache hydration in `OpenSubsonicAuthInterceptor`, accurate lossless codec labels in `PlaybackService` `SignalPathState`, and redacted playback/download errors), added 1-tap `LibrarySourceFilter` in `LibraryScreen` scoping Tracks/Albums/Artists/Favorites/Drilldowns without adding a bottom tab, updated `TrackDetailsSheet` with `OPENSUBSONIC` badge, server origin label, and redacted server/file URLs, and verified via `compile_applet` + `OpenSubsonicPhase3Test` + full PureBit JVM test suite. |
| 2026-12-14 | Phase 4 | Complete | Implemented strictly optional on-demand OpenSubsonic lyrics: added `fetchLyricsBySongId` with 2 MB response cap in `OpenSubsonicClient`, `LyricsSourceType.SERVER_CACHE`, `OpenSubsonicLyricsMapper` (structured synced ms conversion, enhanced LRC syllable upgrade, classic `/rest/getLyrics` fallback, lossless LRC offline cache serialization, and strict 4-tier offline-first priority), isolated app-private `lyrics_opensubsonic/` SHA-256 cache & opt-in preference (`openSubsonicServerLyricsFallback`, default `OFF`) in `PureBitPreferences` & `OfflineLyricsRepository`, wired Audio Engine toggle + manual "Fetch Lyrics from Server" & "Clear Cached Server Lyrics" controls in Now Playing inline lyrics, Track Options menu, and Full-Screen Cinema Lyrics, and verified via `compile_applet` + `OpenSubsonicLyricsMapperTest` + 60/60 passing tests. |
| 2026-12-14 | Phase 5 | Complete | Built the editorial `OpenSubsonicInspectorSheet` accessible from `Menu → Sources` (live server engine/API telemetry, indexed track/album/artist/Hi-Res/lossless counts, supported OpenSubsonic extension chips, quick catalog rescan, and Server Playlists with 1-tap "Import into Library Playlists" backed by `OpenSubsonicSyncEngine.inspectServer`, `importServerPlaylist`, and deterministic `planPlaylistImport`), completed end-to-end security & reliability audit (upgraded `OpenSubsonicAuthSigner.redactUrl` to scrub embedded URLs, URL userinfo, `u`/`t`/`s`/`p`/`apiKey`/`password` params, and `Authorization` headers in freeform messages; hardened `CrashReportManager` breadcrumbs, summaries, live context, and stack traces; confirmed zero credentials in `purebit_library.db` and `purebit_vault.db`, zero broad storage permissions, `48.dp` targets, adaptive width caps, `strings.xml`, and `testTag` coverage), added `OpenSubsonicPhase5Test`, and verified cleanly with `compile_applet` + full PureBit JVM unit test suite. |
