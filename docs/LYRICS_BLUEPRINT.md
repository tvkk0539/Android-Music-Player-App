# PureBit 100% Offline Syllable & TTML Lyrics Engine — Architecture Blueprint

> **Status:** All 3 Phases Complete · Verified  
> **Owner:** PureBit Architecture  
> **Scope:** 100% Offline Lyrics Extraction (Sidecar `.ttml`/`.lrc`/`.txt`, Embedded FLAC/M4A/MP3/AIFF Tags, Manual SAF Attach), Unified Syllable/Word-Synced Parser, 60fps Frame-Interpolated Rendering, Center `Lyrics` Pill in Now Playing, Inline Lyrics Canvas, and Immersive Full-Screen Cinema Lyrics.

---

## 1. Core Design Invariants
1. **100% Offline & Private:** Zero external lyric API calls or internet dependency. Lyrics come strictly from your own audio files, sibling sidecar files in your music folders, or `.ttml`/`.lrc` files you attach manually.
2. **Zero Audio Quality Impact:** All tag reading and lyric parsing runs on `Dispatchers.IO` / `Dispatchers.Default`. The lyrics UI passively reads playback timestamps from `PlaybackController` without touching Media3's decoder, `DefaultAudioSink`, or Android 14+ Bit-Perfect USB DAC routing.
3. **Zero Vault Bloat:** Raw lyric text/XML is never stored inside `purebit_vault.db`, keeping your lifetime Vault backup tiny and fast for Google Drive. Manual lyric attachments are stored cleanly in app-private storage keyed by portable track signature.

---

## 2. Offline Lyrics Resolution Priority (`OfflineLyricsRepository`)

When a track starts playing (or when the user taps `Lyrics`), PureBit resolves lyrics in strict priority order:

1. **Priority 1 — Manually Attached `.ttml` / `.lrc` / `.txt` File**
   - Stored in `context.filesDir/lyrics_attached/<portableSignatureHash>.(ttml|lrc|txt)` via zero-permission Android SAF picker (`⋮ → Attach .ttml / .lrc Lyrics`).
   - Allows overriding or upgrading any track to syllable-synced TTML without modifying the original audio file.
2. **Priority 2 — Sibling Sidecar File in the Same Folder (Local SAF Tree)**
   - Automatically searches the same folder as the audio file for matching filename stems (case-insensitive):
     - `<track_stem>.ttml` → TTML (syllable-synced, duet agents, background vocals)
     - `<track_stem>.xml` → TTML XML variant
     - `<track_stem>.lrc` → Enhanced LRC (`<mm:ss.xx>`) or Standard LRC (`[mm:ss.xx]`)
     - `<track_stem>.txt` → Plain unsynced lyrics
   - Uses PureBit's already-persisted SAF folder URI permission (zero new Android permissions).
3. **Priority 3 — Embedded Lyrics Tags Inside the Audio File (`EmbeddedLyricsReader`)**
   - Pure-Kotlin binary metadata parser (no heavy native libraries) reading directly from the track's SAF `InputStream` / file handle:
     - **FLAC (`fLaC`):** Parses Vorbis Comment metadata block (Block Type 4) for `LYRICS`, `SYNCEDLYRICS`, `UNSYNCEDLYRICS`, `LYRICS-ENG`, etc. Automatically detects if the embedded payload is TTML XML, Enhanced LRC, Standard LRC, or plain text!
     - **M4A / ALAC / MP4:** Traverses `moov → udta → meta → ilst → ©lyr` atom (`data` box UTF-8 text).
     - **MP3 / AIFF (ID3v2.3 / ID3v2.4):** Parses `USLT` (unsynchronized lyrics / embedded LRC text) and binary `SYLT` (synchronized lyrics timestamp frames, supporting UTF-8, ISO-8859-1, and UTF-16 encodings).

---

## 3. Unified Data Model & Parser Engine (`LyricsModels.kt`, `LyricsParserEngine.kt`)

All lyric formats normalize into one unified immutable model:

- **`LyricsSyncMode`:** `SYLLABLE_TTML`, `SYLLABLE_ELRC`, `LINE_LRC`, `PLAIN_TEXT`
- **`LyricsDocument`:**
  - `sourceLabel: String` (e.g., `"Sidecar .ttml"`, `"Embedded FLAC Tag"`, `"Attached .lrc"`)
  - `syncMode: LyricsSyncMode`
  - `lines: List<LyricsLine>`
  - `hasMultiAgent: Boolean` (true when duet / multi-singer TTML agents are present)
- **`LyricsLine`:**
  - `startMs: Long`
  - `endMs: Long`
  - `fullText: String`
  - `syllables: List<LyricsSyllable>` (empty for line-only LRC or plain text)
  - `backgroundVocals: List<LyricsLine>` (TTML `ttm:role="x-bg"` secondary vocal spans)
  - `alignment: LyricsLineAlignment` (`START` for lead/Singer 1, `END` for duet Singer 2)
- **`LyricsSyllable`:**
  - `text: String`
  - `startMs: Long`
  - `endMs: Long`

### Supported Syntax Details
- **TTML (`.ttml` / `.xml`):** Full Apple Music & W3C TTML support (`<p begin="..." end="..." ttm:agent="...">`, nested syllable `<span>` elements, background vocal `<span ttm:role="x-bg">`, clock formats `HH:MM:SS.mmm`, `MM:SS.mmm`, `SS.mmm`, `123.45s`, and `12345ms`).
- **Enhanced LRC (`.lrc`):** Line timestamp `[mm:ss.xx]` plus inline `<mm:ss.xx>` or `<mm:ss.xxx>` word/syllable timestamps + `[offset:+/-ms]`.
- **Standard LRC (`.lrc`):** Single or repeated chorus timestamps (`[00:32.10][01:48.50]Line`) + `[offset:+/-ms]`, automatically computing each line's `endMs` from the next line's `startMs`.
- **Plain Text:** Clean static scrollable fallback when no timing data is present.

---

## 4. 60fps Timing Engine & 2-Stage Now Playing UI

### 4.1 60fps Smooth Local Clock Interpolator
- Instead of choppy 500ms jumps, while Inline or Full-Screen Lyrics is visible and `playback.isPlaying == true`, Compose runs a lightweight `withFrameNanos` interpolator anchored to Media3's latest `(positionMs, acquiredSystemTimeMs)` snapshot.
- Resyncs immediately on seek, pause, buffer, or track change — delivering buttery-smooth 60fps liquid-gold syllable fill with zero IPC load on Media3.

### 4.2 Dedicated Row Center `Lyrics` Pill (`FullNowPlayingOverlay`)
```
              ┌───────────────────────┐
              │     ALBUM ARTWORK     │
              └───────────────────────┘

[ ⬇ Save ]              [ 💬 • ]             [ 🔖 VAULT ] [ ♥ ] [ ⋮ ]
   (Left)          (Compact Lyrics Pill)               (Right)
```
- **Center Compact Lyrics Pill:** Always centered in the dedicated utility row below album artwork as a sleek icon-only capsule with a subtle **Hi-Res Gold dot** when offline lyrics are available for the active track.
- **`⋮` Menu Addition:** `Attach .ttml / .lrc Lyrics` (and `Clear Attached Lyrics` when a manual attachment is active).

### 4.3 Stage 1 — Inline Live Lyrics Card (1 Tap on `Lyrics`)
- Smoothly cross-fades the Album Artwork square into a framed live scrolling lyrics viewport while keeping Title, Scrubber, and Play/Pause visible below.
- Floating top corners inside the card:
  - **Top-left:** Sync tier pill (`TTML · SYLLABLE`, `LRC · SYLLABLE`, `LRC · SYNCED`, `PLAIN TEXT`).
  - **Top-right:** Crisp **`⤢` Full-Screen Expand** button.
- If no lyrics exist for the track, displays a friendly empty card with a 1-tap **"Attach .ttml / .lrc File"** button.

### 4.4 Stage 2 — Full-Screen Cinema Lyrics Mode (1 Tap on `⤢`)
- **Atmospheric Blurred Album Art Backdrop** with deep editorial scrim for high text legibility.
- **Sticky Compact Top Bar:** 40dp Album Art + Title/Artist + **`⤡` Collapse** button (Android Back gesture also collapses cleanly).
- **75% Edge-to-Edge 60fps Syllable Canvas:**
  - Large editorial typography (`26sp–30sp` bold) with soft top/bottom fade edges.
  - Smooth horizontal **Hi-Res Gold → luminous white** sweep across active syllables, subtle active-line scale lift, dimmed past/upcoming lines, duet left/right alignment, softer background vocals, and animated **`• • •`** breathing dots during long instrumental breaks (> 5 seconds).
  - **Tap any line** to seek immediately to `line.startMs`.
  - **Manual scroll lock:** Scrolling manually pauses auto-scroll and floats a **"Resume Sync"** gold pill.
- **Slim Floating Bottom Transport Dock:** Hairline scrubber + timestamps + compact `⏮  ▶/⏸  ⏭` controls (edge-to-edge `navigationBarsPadding()`).

---

## 5. Three-Phase Execution Roadmap

- [x] **Phase 1 — 100% Offline Lyrics Tag Reader, Sidecar Scanner, Attach Store & TTML/LRC Parsers**
  - Create `LyricsModels.kt`, `LyricsParserEngine.kt`, `EmbeddedLyricsReader.kt`, `OfflineLyricsRepository.kt`.
  - Support FLAC Vorbis, M4A `©lyr`, MP3/AIFF ID3v2 (`USLT`/`SYLT`), sibling `.ttml`/`.xml`/`.lrc`/`.txt` sidecars, and SAF manual attachment.
  - Write unit tests (`LyricsParserEngineTest.kt`) verifying TTML syllables, duets, background vocals, Enhanced LRC, Standard LRC multi-timestamps, offsets, and binary FLAC/M4A/MP3 tag extraction.

- [x] **Phase 2 — 60fps Syllable Sweep Renderer, Center `Lyrics` Pill & Inline Lyrics Card**
  - Build `LyricsCanvasComponents.kt` (60fps frame clock interpolator, liquid-gold syllable fill renderer, duet & background vocal layout, tap-to-seek, instrumental breathing dots, manual-scroll `"Resume Sync"` pill).
  - Add centered **`Lyrics`** pill to Now Playing's dedicated row + smooth Artwork ↔ Inline Lyrics switcher + **`⤢`** Expand button + SAF `Attach .ttml / .lrc` inside `⋮` menu.

- [x] **Phase 3 — Immersive Full-Screen Cinema Lyrics Overlay**
  - Build `FullScreenLyricsOverlay.kt` with blurred artwork backdrop, sticky compact header, edge-to-edge 60fps syllable canvas, and slim bottom transport dock.
  - Wire seamless transition from Inline **`⤢`** → Full-Screen Cinema → **`⤡`** / Back gesture, including automatic live lyrics reload when skipping tracks inside Full-Screen mode.
