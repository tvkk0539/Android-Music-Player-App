# PureBit Universal 16-Bit & 24-Bit ALAC (Local & Streaming) — Future Architecture Blueprint

> **Status:** Future Idea / Pre-Discussion Draft (0 of 3 Phases Complete — **Not Yet Approved for Implementation**)  
> **Owner:** PureBit Architecture  
> **Charter:** Governed by root `/AGENTS.md`  
> **Scope:** Guarantee universal, device-independent 16-bit and 24-bit ALAC (`.m4a` / `.alac`) decoding, instant pre-playback local binary header detection, clean Android 14+ Bit-Perfect USB DAC 24-bit integer alignment, and resilient remote HTTP `Range` stream seeking across local libraries, offline downloads, and OpenSubsonic (`format=raw`) / WebDAV / HTTPS streams.

---

## 1. Current State Audit & Problem Statement

### Where PureBit Stands Today (Verified Baseline)
1. **Modern Android (API 31+ / Android 12+ with AOSP `c2.android.alac.decoder`) Playback:**
   - Both **16-bit** and **24-bit ALAC** decode cleanly through Media3 `ExoPlayer` (`DefaultAudioSink` with `floatPcmEnabled = true` by default) and Android 14+ `UsbDacAudioController` (`MIXER_BEHAVIOR_BIT_PERFECT`).
2. **OpenSubsonic / Cloud Lossless Streaming:**
   - `OpenSubsonicDownloadResolver.ensureRawPlaybackStreamUrl(...)` strictly forces `/rest/stream?id=...&format=raw`, ensuring servers like Neon Archive deliver the untouched original ALAC `.m4a` stream via `OkHttpDataSource` with full HTTP `Range` seeking and bit-identical offline downloads (`/rest/download`).
   - `OpenSubsonicSyncEngine` already identifies ALAC from server mime/suffix/bitDepth/forensics during sync.

### Gaps & Real-World Caveats to Solve Later
1. **System `MediaCodec` Dependency Across Older or OEM-Stripped Android ROMs:**
   - PureBit currently relies solely on the device's built-in Android `MediaCodec` (`audio/alac`) without bundling a software FFmpeg Media3 decoder extension. Older pre-Android 12 phones or stripped custom OEM builds lacking `audio/alac` cannot decode ALAC—and some legacy OEM decoders silently truncate 24-bit ALAC to 16-bit.
2. **Pre-Playback Local `.m4a` Header Classification (`AudioHeaderParser.kt`):**
   - PureBit's fast pure-Kotlin header parser currently parses binary `FLAC` (`fLaC`) and `WAV` (`RIFF WAVE`) headers directly, while `.m4a` files fall back to `M4A` / `isLossless = false` until Android `MediaMetadataRetriever` or ExoPlayer's `onAudioInputFormatChanged` enriches them on first playback.
3. **24-Bit Integer PCM vs. 32-Bit Float PCM on Android 14+ USB DAC Bit-Perfect Mixer:**
   - `DefaultAudioSink` enables `ENCODING_PCM_FLOAT` when `floatPcmEnabled = true`. Many Android 14+ USB DAC HALs advertise `MIXER_BEHAVIOR_BIT_PERFECT` exclusively on integer formats (`ENCODING_PCM_24BIT_PACKED`, `ENCODING_PCM_32BIT`, `ENCODING_PCM_16BIT`), not float PCM—so integer bypass when a Bit-Perfect USB DAC is actively locked can prevent unnecessary float-to-int HAL conversion.
4. **Remote Fragmented `.m4a` Streams Missing `sidx` Boxes:**
   - Progressive `.m4a` files (`moov` atom) and fragmented `.m4a` files with `sidx` seek cleanly over HTTP `Range`. However, `ResilientFragmentedMp4Extractor` (`Mp4FragmentIndexer`) currently builds missing `moof` seek tables only for local `content://` / `file://` URIs, not remote HTTP streams.

### Open Discussion Points (Discuss Together Before Phase 1)
1. **Bundled FFmpeg Extension vs. APK Size Trade-off:** Do we want to bundle a lightweight ALAC-only (or lossless-focused) Media3 FFmpeg decoder AAR/native `.so` for guaranteed 24-bit ALAC on 100% of Android devices, and which ABIs (`arm64-v8a`, `armeabi-v7a`) should be included?
2. **Decoder Priority Preference:** Should FFmpeg software decoding only act as a fallback when `audio/alac` `MediaCodec` is missing/16-bit-capped, or be preferred for 24-bit ALAC consistency (`PlaybackService.kt` already sets `EXTENSION_RENDERER_MODE_PREFER`)?
3. **Auto Integer Bypass for Bit-Perfect USB DAC:** Should `bitPerfectUsbEnabled` automatically prefer matching integer `16-bit`/`24-bit` PCM output over `ENCODING_PCM_FLOAT` whenever an Android 14+ bit-perfect USB DAC is locked?
4. **Instant Local `.m4a` Scan Depth:** Should `AudioHeaderParser` perform a fast streaming ISO BMFF `ftyp`/`moov`/`stsd`/`alac` atom scan during local folder indexing?

---

## 2. Non-Negotiable Invariants

1. **Zero Audio Quality Regression:** Never downsample, force 16-bit truncation, or inject lossy transcoding into FLAC, WAV, AIFF, or ALAC pipelines. Always keep `format=raw` on OpenSubsonic streams and `/rest/download` for offline caching.
2. **Dual-Database Purity & Zero Unneeded Migrations:** Existing `purebit_library.db` (v5) and `purebit_vault.db` (v3) already carry `codec`, `bit_depth`, `sample_rate_hz`, `channels`, `is_lossless`, and `is_hi_res`. Zero schema changes or Vault DB modifications are required.
3. **Play Policy & Memory Safety:** All binary ISO BMFF atom parsing (`alac` magic cookie, `mvhd`, `mdhd`) must enforce strict bounds checks, cap atom read sizes, run strictly on `Dispatchers.IO`, and never use Dynamic Code Loading (`.so` libraries, if added, must be standard APK-packaged `jniLibs`).
4. **Transparent Signal Path Reporting:** Clearly display actual decoded depth (`16-bit` vs `24-bit` vs `32-bit Float`) and active decoder path in **Audio Engine** / **Signal Path** without inflated or misleading labels.

---

## 3. Proposed System Architecture & Data Contracts

```text
┌────────────────────────────────────────────────────────────────────────────────────────┐
│               Universal 16-Bit & 24-Bit ALAC Pipeline (Future Target)                  │
│                                                                                        │
│  [ 1. Pre-Playback Binary Scanner (Dispatchers.IO) ]                                   │
│    AudioHeaderParser.parseStreamHeader()                                               │
│      └─ ISO BMFF `ftyp` → `moov` → `trak`/`stsd` → `alac` Magic Cookie (36 bytes)      │
│           ├─ Exact codec: `ALAC` (lossless=true) vs `AAC` / `E-AC-3` (lossy)          │
│           └─ Exact `bitDepth` (16 / 24), `sampleRateHz`, `channels`, `durationMs`      │
│                                                                                        │
│  [ 2. Streaming & Seeking Layer (ResilientAudioExtractorsFactory) ]                    │
│    OpenSubsonic (`format=raw`) / WebDAV / SAF `content://`                             │
│      ├─ Progressive `.m4a` (`moov`) ──▶ Native Mp4Extractor + HTTP Range               │
│      └─ Fragmented `.m4a` (`moof`) ───▶ `sidx` native or Local Mp4FragmentIndexer      │
│                                                                                        │
│  [ 3. Bit-Exact Decoding & USB DAC Handoff (PlaybackService + UsbDacAudioController) ] │
│    System `c2.android.alac.decoder` (Primary on Android 12+ if 24-bit clean)           │
│      └─ Fallback / Universal Renderer: Media3 FFmpeg ALAC Extension (16/24-bit)        │
│           └─ DefaultAudioSink + UsbDacAudioController                                  │
│                ├─ Built-in / BT: Float PCM headroom (`floatPcmEnabled`)                │
│                └─ Android 14+ Bit-Perfect USB DAC: Match exact 16/24-bit integer HAL │
└────────────────────────────────────────────────────────────────────────────────────────┘
```

### Key Technical Contracts to Verify & Design
1. **ALAC Magic Cookie Binary Format (`alac` atom inside `stsd`):**
   - Inside an MP4/M4A file (`ftyp`), walk `moov` → `trak` → `mdia` → `minf` → `stbl` → `stsd` (skipping `mdat` safely when `mdat` precedes `moov` on unoptimized files!).
   - Locate `alac` sample entry + `alac` configuration box (24-byte `ALACSpecificConfig`):
     - Byte offset `5` (`bitDepth`): exact `16` or `24` (or `32`).
     - Byte offset `9` (`numChannels`): exact `1` / `2` / multi-channel.
     - Bytes `20..23` (`sampleRate`): exact `44100`, `48000`, `88200`, `96000`, `192000`, etc.
   - Pair with `mvhd` / `mdhd` (`timescale` + `duration`) for instant exact `durationMs` and bitrate calculation before playback.
2. **Decoder & AudioSink Telemetry:**
   - Expose active decoder name/type (`System MediaCodec ALAC` vs `FFmpeg Software ALAC`) in `SignalPathState` so audiophiles can verify lossless 16-bit and 24-bit ALAC decoding in real time.

---

## 4. Candidate Phased Implementation Plan (One Phase at a Time When Started)

### Phase 1 — Pure-Kotlin ISO BMFF `alac` Binary Header Parser (`AudioHeaderParser`)
- [ ] Extend `AudioHeaderParser` with bounds-checked ISO BMFF (`ftyp`) `moov`/`stsd`/`alac` atom inspection (safely skipping `mdat` without buffering audio payloads into memory).
- [ ] Accurately distinguish `ALAC` (`isLossless = true`, exact 16-bit/24-bit `bitDepth`, `sampleRateHz`, `channels`, `durationMs`) from `AAC` / `E-AC-3` inside `.m4a` containers during initial local folder and WebDAV scans.
- [ ] Add comprehensive unit tests with synthesized 16-bit/44.1kHz ALAC, 24-bit/96kHz Hi-Res ALAC, AAC-LC `.m4a`, and malformed/truncated atom fixtures.
- **Verification Gate:** `compile_applet` + targeted `./gradlew :app:testDebugUnitTest --tests "com.example.Audio*"` pass cleanly.

### Phase 2 — Universal Software ALAC Decoder Fallback & Signal Path Reporting
- [ ] Evaluate and integrate a Play-Policy-compliant Media3 FFmpeg ALAC extension renderer (or verified ALAC software decoder module) as automatic fallback when device `MediaCodec` lacks `audio/alac` or truncates 24-bit output.
- [ ] Surface active ALAC decoder engine (`MediaCodec` vs `FFmpeg Lossless`) and verified bit-depth in `SignalPathState` / **Audio Engine** UI.
- [ ] Add unit tests verifying decoder selection logic and `PlaybackService.normalizeMimeToCodec` / `resolveLosslessFlag` invariants across 16-bit and 24-bit ALAC formats.
- **Verification Gate:** `compile_applet` + targeted audio/service tests pass cleanly.

### Phase 3 — 24-Bit USB DAC Integer Alignment & Fragmented `.m4a` Stream Seeking
- [ ] Audit & refine `DefaultAudioSink` + `UsbDacAudioController` handshake so 24-bit ALAC & FLAC tracks lock cleanly onto Android 14+ `MIXER_BEHAVIOR_BIT_PERFECT` integer HAL profiles when a Bit-Perfect USB DAC is attached.
- [ ] Audit remote OpenSubsonic `format=raw` fragmented `.m4a` seeking telemetry (explicitly handling missing `sidx` boxes gracefully without false seeking).
- [ ] Run full regression suite across all PureBit tests and update `/AGENTS.md` + blueprint completion status.
- **Verification Gate:** Full `compile_applet` + full PureBit JVM unit test suite pass cleanly.

---

## 5. Progress Log

| Date | Phase | Status | Notes |
| :--- | :--- | :--- | :--- |
| 2026-12-16 | Blueprint | Future Draft | Captured full ALAC 16-bit/24-bit local & streaming audit findings, open architectural discussion questions, and a 3-phase future roadmap inside `/docs/future_development/` so no ideas are lost prior to discussion. |
