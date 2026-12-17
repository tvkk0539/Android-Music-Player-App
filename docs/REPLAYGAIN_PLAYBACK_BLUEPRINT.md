# PureBit ReplayGain Loudness Normalization — Architecture Blueprint

> **Status:** Complete (3 of 3 Phases Complete)  
> **Owner:** PureBit Architecture  
> **Charter:** Governed by root `/AGENTS.md`  
> **Scope:** End-to-end ReplayGain loudness normalization across local tag scanning (FLAC/ID3v2/MP4), OpenSubsonic metadata, DataStore user controls, a linear Media3 `AudioProcessor` DSP stage with Android 14+ Bit-Perfect USB DAC auto-bypass, and live Signal Path telemetry.

---

## 1. Problem Statement & Core Vision

- **User Problem:** PureBit already ingests OpenSubsonic `replayGain` tags into `purebit_library.db` (`rg_track_gain`, `rg_track_peak`, `rg_album_gain`, `rg_album_peak`) and displays them inside `TrackDetailsSheet`, yet playback applies `0.0 dB` unity gain on all tracks and local files do not extract `REPLAYGAIN_*` tags during library scans.
- **Core Solution:** Wire an audiophile-grade linear ReplayGain DSP stage into Media3's `DefaultAudioSink`, expand `AudioTagInspector` + `LocalFolderScanner` to parse embedded `REPLAYGAIN_*` tags from FLAC, MP3/AIFF, and ALAC/M4A files, add mode/preamp/clipping controls to Audio Engine, and expose live gain/bypass status in Signal Path telemetry.
- **Locked Design Decisions:**
  1. **Normalization Modes:** Support **Off**, **Track**, **Album**, and **Auto-Smart** (Album Gain for contiguous album queues when shuffle is off; Track Gain for shuffled or mixed queues).
  2. **Bit-Perfect USB DAC Auto-Bypass:** Automatically force `0.0 dB` zero-copy pass-through whenever `BitPerfectStatus.BIT_PERFECT_LOCKED` is active so external DAC PCM frames remain bit-for-bit untouched.
  3. **Peak Clipping Protection + Preamp:** Provide an adjustable `-6.0 dB` to `+6.0 dB` preamp slider (`0.5 dB` step, `0.0 dB` default) paired with automatic peak limiting (`appliedLinear <= 1.0 / peak`) enabled by default.
  4. **Local + Cloud Tag Coverage:** Scan both OpenSubsonic server tags and local FLAC (Vorbis Comment), MP3/AIFF (ID3v2 `TXXX`), and ALAC/M4A (MP4 `----` freeform atom) ReplayGain tags using the existing `PureBitDatabase` v5 columns with **zero** database schema migration.

---

## 2. Non-Negotiable Invariants

1. **Zero Audio Quality Regression:** When ReplayGain mode is `OFF`, when `BIT_PERFECT_LOCKED` is active, when a track lacks tags, or when effective target gain is `0.0 dB`, `ReplayGainAudioProcessor.isActive()` returns `false` so `DefaultAudioSink` skips processing with zero sample mutation.
2. **Linear Gain Math Only (No DRC):** Never use Android `LoudnessEnhancer` (which adds dynamic range compression). Compute linear `Double` gain (`10^(dB / 20)`) supporting both negative attenuation and positive boost on 16-bit, 24-bit, 32-bit, and Float PCM, with short sample-accurate gain ramping on live UI changes to prevent zipper noise.
3. **Strict Thread Isolation:** All binary file scanning and Room writes run on `Dispatchers.IO`. Audio DSP runs on Media3's audio sink thread with lock-free atomic gain parameters.
4. **Dual-Database Purity:** ReplayGain tags stay strictly in `purebit_library.db` (`tracks` table, existing v4+ columns); `purebit_vault.db` remains untouched and portable.
5. **Editorial Visual Cohesion:** Audio Engine ReplayGain cards and Signal Path stage telemetry adhere strictly to PureBit's Editorial Slate tokens (`StudioCobalt`, `SignalEmerald`, `hiResGold`, `JetBrains Mono` readouts, and `48.dp+` touch targets).

---

## 3. System Architecture & Data Contracts

```text
┌──────────────────────────────┐     ┌──────────────────────────────────┐
│ OpenSubsonic replayGain JSON │     │ PureBitPreferences (DataStore)   │
│ + Local FLAC / ID3v2 / MP4   │     │ • ReplayGainMode (Off/Track/     │
│   REPLAYGAIN_* Binary Tags   │     │   Album/AutoSmart)               │
└──────────────┬───────────────┘     │ • Preamp: -6.0 .. +6.0 dB        │
               │                     │ • Prevent Clipping: true/false   │
               ▼                     └────────────────┬─────────────────┘
┌──────────────────────────────┐                      │
│  purebit_library.db (v5)     │                      │
│  rg_track_gain / _peak       │                      │
│  rg_album_gain / _peak       │                      │
└──────────────┬───────────────┘                      │
               │                                      ▼
               │                     ┌──────────────────────────────────┐
               └────────────────────►│      ReplayGainResolver          │
                                     │ • Resolves Auto-Smart vs Queue   │
┌──────────────────────────────┐     │ • Computes Gain + Preamp + Peak  │
│    UsbDacAudioController     ├────►│ • Auto-bypass if BIT_PERFECT     │
│  BitPerfectStatus & Signal   │     └────────────────┬─────────────────┘
│       Path StateFlow         │                      │
└──────────────┬───────────────┘                      ├─────────────────────┐
               ▲                                      ▼                     ▼
               │                     ┌──────────────────────────┐  ┌─────────────────┐
               └─────────────────────┤ ReplayGainAudioProcessor │  │ AudioEngineScreen│
                 Stage 03 Telemetry  │  (Media3 BaseAudioProc)  │  │ + SignalPathSheet│
                                     └──────────────────────────┘  └─────────────────┘
```

- **Data Contracts:**
  - `ReplayGainMode`: `OFF`, `TRACK`, `ALBUM`, `AUTO_SMART` (stored in `AudioEngineSettings`).
  - `ReplayGainDecision`: Immutable resolution snapshot containing `mode`, `tagSource` (`TRACK` / `ALBUM` / `NONE`), `isApplied`, `isBypassedForBitPerfect`, `rawTagGainDb`, `preampDb`, `peakValue`, `requestedGainDb`, `appliedGainDb`, `linearMultiplier`, `wasPeakLimited`, and `signalStageLabel`.
  - `SignalPathState.replayGainDecision`: Holds the live `ReplayGainDecision` driving the `03 · REPLAYGAIN DSP` stage telemetry in `SignalPathBottomSheet`.

---

## 4. Phased Implementation Plan

### Phase 1 — Universal Local File ReplayGain Tag Extraction
- [x] Extend `ExtendedAudioTags` and `AudioTagInspector` to extract `REPLAYGAIN_TRACK_GAIN`, `REPLAYGAIN_TRACK_PEAK`, `REPLAYGAIN_ALBUM_GAIN`, and `REPLAYGAIN_ALBUM_PEAK` across:
  - FLAC Vorbis Comments (Block Type 4)
  - ID3v2.3 / ID3v2.4 `TXXX` frames (UTF-8, UTF-16 BOM, UTF-16BE, ISO-8859-1)
  - MP4 / M4A / ALAC `----` freeform iTunes atoms (`mean` + `name` + `data`)
- [x] Add resilient gain/peak numeric parser (`parseReplayGainDb`, `parseReplayGainPeak`) handling `" dB"`, leading `"+"`, whitespace, and decimal separators cleanly.
- [x] Update `LocalFolderScanner` to always merge `AudioTagInspector.parseStreamTags(...)` so `REPLAYGAIN_*` tags are saved into `TrackEntity.rg_*` even when basic retriever tags exist, and enrich missing `rg_*` columns during `TrackDetailsSheet` inspection / offline playback format inspection.
- [x] Unit tests in `AudioTagInspectorTest` covering FLAC, ID3v2 `TXXX`, and MP4 `----` ReplayGain extraction.
- **Verification Gate:** `compile_applet` + `./gradlew :app:testDebugUnitTest --tests "com.example.AudioTagInspectorTest"` pass.

### Phase 2 — ReplayGain Preferences, Decision Engine & Media3 Linear DSP Processor
- [x] Add `ReplayGainMode`, `replayGainMode`, `replayGainPreampDb`, and `replayGainPreventClipping` to `PureBitPreferences` + `PureBitRepository`.
- [x] Build pure `ReplayGainResolver` (`isAlbumQueueContext` Auto-Smart detection, Track/Album fallback, preamp addition, peak-clamp limiting `0.9999 / peak`, and strict `BitPerfectStatus.BIT_PERFECT_LOCKED` auto-bypass).
- [x] Build Media3 `ReplayGainAudioProcessor` (`BaseAudioProcessor`) supporting 16-bit, 24-bit, 32-bit, and Float PCM with lock-free atomic gain updates, zero-copy bypass when unity/inactive, and smooth sample ramping on live changes.
- [x] Wire `ReplayGainAudioProcessor` into `PlaybackService`'s `DefaultAudioSink` and coordinate live updates from `PlaybackController` / `PlaybackService` / `UsbDacAudioController` (on track transitions, queue/shuffle updates, preference changes, and USB DAC attach/detach events).
- **Verification Gate:** `compile_applet` + unit tests for `ReplayGainResolver` and `ReplayGainAudioProcessor` pass.

### Phase 3 — Audio Engine Controls, Live Signal Path Telemetry & Full Verification
- [x] Add the **REPLAYGAIN NORMALIZATION** card inside `AudioEngineScreen`: 4-mode radio/list selector (`Off`, `Track`, `Album`, `Auto-Smart`), **Prevent Peak Clipping** toggle switch, and tactile **Preamp Slider** (`-6.0 dB` to `+6.0 dB`, `0.5 dB` steps, 1-tap `0.0 dB` reset), plus `PureBitViewModel` handlers.
- [x] Surface live `03 · REPLAYGAIN DSP` stage row in `SignalPathBottomSheet` (renumbering sink & hardware stages cleanly to `04` and `05`), highlighting Bit-Perfect USB bypass in Champagne Gold and active normalization telemetry in Signal Emerald.
- [x] Add localized strings in `res/values/strings.xml`, comprehensive unit/Robolectric tests, update `AGENTS.md` Section 7, and mark all phases complete.
- **Verification Gate:** Full `compile_applet` + targeted & PureBit JVM unit test suites pass.

---

## 5. Progress Log

| Date | Phase | Status | Notes |
| :--- | :--- | :--- | :--- |
| 2026-12-17 | Blueprint | Approved | Locked ReplayGain architecture, Auto-Smart rules, Bit-Perfect USB auto-bypass, and local tag support |
| 2026-12-17 | Phases 1–3 | Complete | Implemented FLAC/ID3v2/MP4 scanning, `ReplayGainResolver` + `ReplayGainAudioProcessor`, Audio Engine UI, and Signal Path stage telemetry; all unit & Robolectric UI tests pass |
