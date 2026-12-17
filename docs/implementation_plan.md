# PureBit — ReplayGain Loudness Normalization & Signal Path Telemetry

End-to-end audiophile ReplayGain volume normalization for PureBit, connecting the ReplayGain tags already stored in the library database (and newly scanned from local lossless/lossy files) to a transparent linear gain stage with automatic Bit-Perfect USB DAC bypass and live Signal Path telemetry.

---

## User Review & Critical Decisions

> [!IMPORTANT]
> Your confirmed preferences from Phase 1 are locked into this plan below. One sensible default is noted for your confirmation before execution begins.

- **Confirmed Decision 1 — Normalization Modes (`Off`, `Track`, `Album`, `Auto-Smart`)**:
  Audio Engine will support all four modes, with **Auto-Smart** automatically selecting Album Gain during contiguous album playback and Track Gain during shuffled or mixed-playlist listening.
- **Confirmed Decision 2 — Bit-Perfect USB DAC Protection (`Auto-Bypass`)**:
  Whenever an Android 14+ USB DAC achieves a **Bit-Perfect USB Lock**, ReplayGain processing is automatically bypassed so integer/float PCM frames reach the external DAC completely unaltered, with Signal Path telemetry transparently showing the bypass reason.
- **Confirmed Decision 3 — Clipping Protection & Preamp Control**:
  Automatic peak-limiting protection (`1.0 / peak`) paired with an adjustable **Preamp Slider** (`-6.0 dB` to `+6.0 dB` in `0.5 dB` increments, default `0.0 dB`) is included inside Audio Engine settings.
- **Confirmed Decision 4 — Universal Tag Coverage (`OpenSubsonic + Local Files`)**:
  Local library scanning and metadata inspection will extract embedded ReplayGain tags across FLAC (Vorbis Comments), MP3/AIFF (ID3v2 `TXXX`), and ALAC/M4A (MP4 `----` freeform atoms) without requiring a database schema migration.
- **Default Choice — Untagged Track Handling (`0.0 dB` Unity Fallback)**:
  Tracks without ReplayGain tags remain at `0.0 dB` unity gain by default (bypassing the DSP gain stage cleanly) so untagged tracks do not suffer unexpected volume jumps; a separate untagged fallback preamp can be deferred or kept strictly at `0.0 dB` for clean simplicity.

---

## 1. Overview & Core Concept

- **What It Does**: Eliminates jarring volume jumps between quiet audiophile masterings, dynamic classical/jazz albums, and loudly compressed modern releases by computing exact per-track ReplayGain attenuation or boost—while strictly guaranteeing zero software alteration whenever a USB DAC is running in Bit-Perfect Lock mode.
- **Target Audience & Context**: Listeners mixing personal OpenSubsonic/Neon Archive libraries with local FLAC, ALAC, and MP3 folders on headphones, Bluetooth, phone speakers, or external USB-C DACs.
- **Key Value**: Completes the circle between PureBit's existing ReplayGain metadata pipeline (database + Track Details display) and actual acoustic playback, paired with audiophile-grade transparency in the Signal Path inspector.

---

## 2. User Experience & Visual Design

### Key User Flows

1. **Configuring ReplayGain in Audio Engine**:
   - The listener opens **Menu → Audio Engine** and scrolls to the new **REPLAYGAIN NORMALIZATION** section situated alongside the core audio pipeline switches.
   - Four crisp segmented/radio mode rows (**Off**, **Track**, **Album**, **Auto-Smart**) explain their exact behavior in plain language, paired with a monospace active-mode status pill.
   - Below the mode selector sit two tactile precision controls (gracefully dimmed or annotated when mode is **Off**):
     - **Prevent Peak Clipping** switch (ON by default): caps positive or boosted gain using the track or album peak tag so digital overs cannot occur.
     - **ReplayGain Preamp Slider** (`-6.0 dB` to `+6.0 dB`, `0.5 dB` steps): features a live monospace readout (`0.0 dB`, `+2.5 dB`) and a quick reset pill to `0.0 dB`.
2. **Real-Time Playback & Bit-Perfect USB Plug-In**:
   - On wired headphones, Bluetooth, or internal speakers, transitioning from a `-9.2 dB` modern master to a `+2.1 dB` dynamic jazz recording seamlessly balances perceived loudness at track boundaries.
   - Plugging in an Android 14+ USB DAC that locks Bit-Perfect immediately switches the ReplayGain processor into hard bypass (`0.0 dB` pass-through), preserving bit-for-bit integrity without toggling user settings. Unplugging the USB DAC restores ReplayGain seamlessly.
3. **Inspecting Live Decisions in Signal Path**:
   - Tapping the Signal Path pill in Now Playing or Library opens the **Signal Path Bottom Sheet**, where a dedicated **03 · REPLAYGAIN DSP** stage sits between Media3 Decoder and Android Audio Sink:
     - *Active*: Shows selected source tag, applied dB, preamp, and peak-clamp indicator (e.g., `Album Gain · -5.4 dB (Peak Clamped)`).
     - *USB Bypassed*: Highlighted in Champagne Gold with `Bypassed · Bit-Perfect USB Lock Active`.
     - *Untagged / Off*: Calmly reports `Bypassed · Unity 0.0 dB (Off)` or `No ReplayGain Tags`.
4. **Local Library Indexing & Verification**:
   - Scanning a local folder (or opening Track Details on a local/downloaded track) populates the `REPLAYGAIN LOUDNESS` grid in Track Details just like OpenSubsonic tracks, making local and server loudness telemetry unified.

### Visual Identity & Theme

- **Aesthetic Direction**: *Editorial Audiophile Command Center* — dark, calibrated hardware studio posture with crisp hairline dividers and disciplined signal color coding (no flashy equalizer bars or neon clutter).
- **Color Tokens**: Uses PureBit's established Editorial Slate scheme (`ObsidianSlate` background `#0D1117`, `ArchitecturalSlate` surface cards `#151B23` with `1.dp` `HairlineSlate` borders `#283242`). `StudioCobalt` (`#4B8BF5`) highlights active switches and slider tracks; `SignalEmerald` (`#3FB97C`) indicates active protective ReplayGain normalization on system outputs; `ChampagneGold` (`#D8A84E`) is reserved strictly for Bit-Perfect USB Lock bypass transparency and peak-protection advisories.
- **Typography & Hierarchy**: Monospace technical labels (`JetBrains Mono`, `11.sp`, tracked uppercase) for section eyebrows (`REPLAYGAIN NORMALIZATION`), gain deltas (`-4.8 dB`), and Signal Path stages; `Plus Jakarta Sans` for crisp setting titles and explanations.
- **Touch & Motion Ergonomics**: Minimum `48.dp` vertical/horizontal touch targets on every mode row, slider thumb, reset pill, and switch, with gentle animated state badges and immediate haptic-free monospace feedback as the preamp slider moves.

---

## 3. Key Product Decisions & Trade-Offs

- **Decision 1 — Custom Linear PCM Audio Processor vs. Player Volume Control**
  - *Chosen Approach*: Implement a dedicated linear gain stage inside Media3's `DefaultAudioSink` `AudioProcessor` pipeline (`ReplayGainAudioProcessor`) operating in 64-bit `Double` / 32-bit `Float` math across 16-bit, 24-bit, 32-bit, and Float PCM, paired with exact pass-through (`isActive() == false`) when unity/bypassed.
  - *Why*: Android's `MediaPlayer`/`ExoPlayer.volume` is capped at `[0.0f, 1.0f]` (`0.0 dB` maximum), which makes it physically impossible to apply positive gain (`+1.5 dB` to `+6.0 dB`) to quiet classical or dynamic audiophile masters, whereas Android's `LoudnessEnhancer` introduces unwanted dynamic range compression. A pure linear multiplier provides both boost and attenuation with zero coloration, and a tiny smoothing ramp during live slider adjustments eliminates zipper clicks.
  - *Alternatives Considered*: Using `player.volume` (cannot boost positive ReplayGain values) or subtracting an arbitrary `-12 dB` global headroom everywhere (would cut volume in half even on untagged tracks and hurt SNR on mobile outputs).
- **Decision 2 — Deterministic Auto-Smart Selection Heuristic**
  - *Chosen Approach*: Pure decision engine resolves `Auto-Smart` to **Album Gain** only when shuffle is OFF, the queue contains consecutive/matching tracks sharing the same album & album artist, and an album gain tag is present; otherwise it selects **Track Gain** (falling back cleanly to whichever tag exists).
  - *Why*: Preserves the mastering engineer's track-to-track dynamics when listening through an album front-to-back, while automatically equalizing jarring loudness differences when shuffling playlists or queuing singles.
  - *Alternatives Considered*: Always defaulting to Track Gain (ruins quiet-intro/loud-finale album dynamics).
- **Decision 3 — Zero-Rescan-Blocker Local Tag Extraction**
  - *Chosen Approach*: Expand the pure-Kotlin binary tag parser to decode Vorbis Comments (`REPLAYGAIN_*`), ID3v2 `TXXX` frames (UTF-8 / UTF-16 / ISO-8859-1), and MP4/M4A `----` (`com.apple.iTunes`) atoms, and ensure local folder scans inspect binary tags even when basic `MediaMetadataRetriever` fields like composer/year are already populated.
  - *Why*: Android's built-in `MediaMetadataRetriever` completely strips ReplayGain tags from FLAC, ALAC, and MP3 files, and PureBit's existing `purebit_library.db` schema already stores all four `rg_*` columns—so full local support requires zero database migration.
  - *Alternatives Considered*: Scanning ReplayGain lazily only during playback (causes the first second or Track Details view of newly scanned albums to miss ReplayGain).
- **Decision 4 — True Bit-Perfect USB DAC Safeguard**
  - *Chosen Approach*: Combine live USB DAC `BitPerfectStatus` with user ReplayGain settings inside a unified gain resolution coordinator: whenever `BIT_PERFECT_LOCKED` is active, target gain collapses immediately to `0.0 dB` and marks the DSP stage inactive (zero-copy bypass).
  - *Why*: Guarantees Bit-Perfect certification isn't silently compromised by software volume scaling while keeping the listener informed inside Signal Path.
  - *Alternatives Considered*: Letting software gain modify samples over a Bit-Perfect USB transport (contradicts Bit-Perfect guarantees).

---

## 4. Technical Architecture & Data Strategy

### Architecture & Signal Flow Diagram

```text
┌───────────────────────────────┐     ┌──────────────────────────────────┐
│  Media Sources & Tag Inputs   │     │      User Audio Preferences      │
│ • OpenSubsonic replayGain JSON│     │ • Mode: Off/Track/Album/AutoSmart│
│ • Local FLAC/ID3v2/MP4 Binary │     │ • Preamp: -6.0 .. +6.0 dB        │
└───────────────┬───────────────┘     │ • Prevent Clipping: On / Off     │
                │                     └────────────────┬─────────────────┘
                ▼                                      │
┌───────────────────────────────┐                      │
│   purebit_library.db (v5)     │                      │
│ Existing rg_track_* / album_* │                      │
└───────────────┬───────────────┘                      │
                │                                      ▼
                │                     ┌──────────────────────────────────┐
                └────────────────────►│   ReplayGain Resolver Engine     │
                                      │ • Evaluates Auto-Smart vs Queue  │
                                      │ • Computes Gain + Preamp + Peak  │
┌───────────────────────────────┐     │ • Checks Bit-Perfect USB Lock    │
│   UsbDacAudioController       ├────►│   (Forces Unity Bypass if Locked)│
│ • BitPerfectStatus Monitor    │     └────────────────┬─────────────────┘
└───────────────┬───────────────┘                      │
                │                                      ├──────────────────────┐
                ▼                                      ▼                      ▼
┌───────────────────────────────┐     ┌───────────────────────────┐  ┌───────────────────┐
│   Signal Path Telemetry       │◄────┤ ReplayGainAudioProcessor  │  │  Audio Engine UI  │
│ • Stage 03: Active / Clamped  │     │ (Media3 DefaultAudioSink) │  │ • Mode Selector   │
│   or Bit-Perfect USB Bypassed │     │ • Zero-copy pass-through  │  │ • Clipping Switch │
└───────────────────────────────┘     │   when 0 dB or bypassed   │  │ • Preamp Slider   │
                                      │ • Linear Float/Double DSP │  └───────────────────┘
                                      └─────────────┬─────────────┘
                                                    ▼
                                      ┌───────────────────────────┐
                                      │  Android AudioTrack / DAC │
                                      └───────────────────────────┘
```

### Data Model & State Strategy

- **Preference Persistence (`AudioEngineSettings`)**: Adds `replayGainMode` (enum: `OFF`, `TRACK`, `ALBUM`, `AUTO_SMART`, default `OFF` until opted-in—or default `AUTO_SMART`? Keeping existing default `OFF` vs `AUTO_SMART`? *Defaulting to `OFF` or `AUTO_SMART` preserves existing user expectations cleanly; setting `AUTO_SMART` or `OFF` with instant toggle in Audio Engine and onboarding safety—let's default `OFF` or `AUTO_SMART` with `OFF` safest for upgrading users, OR `AUTO_SMART` when newly enabled; defaulting to `OFF` ensures zero surprise volume shift on existing installs while exposing 1-tap activation, and clipping protection ON + `0.0 dB` preamp!*), `replayGainPreampDb` (float `-6.0f..+6.0f`, default `0.0f`), and `replayGainPreventClipping` (boolean, default `true`).
- **Library Storage (`purebit_library.db`)**: Reuses existing nullable columns (`rg_track_gain`, `rg_track_peak`, `rg_album_gain`, `rg_album_peak`) on `TrackEntity`. Zero schema version bump or migration needed; `purebit_vault.db` remains untouched.
- **Resolved Runtime DSP Telemetry (`ReplayGainStatus` in `SignalPathState`)**: Holds `mode`, `appliedGainDb`, `preampDb`, `rawTagGainDb`, `peakValue`, `isBypassedForBitPerfect`, `wasPeakLimited`, and a clear human-readable `stageLabel` rendered directly inside Signal Path Bottom Sheet.

### Interactive Component & State Mapping

- **Audio Engine Controls → Live Playback & Signal Path**:
  - Selecting a mode chip/row, toggling **Prevent Clipping**, or dragging the **Preamp Slider** persists immediately to DataStore preferences and triggers reactive recalculation in the playback service coordinator.
  - The coordinator updates `ReplayGainAudioProcessor` target linear gain (smoothly ramped) and updates `SignalPathState` so opening Signal Path reflects the exact live dB value instantaneously.
- **Queue / Track Transitions & USB DAC Plug Events**:
  - Track switches (`onMediaItemTransition`) and queue shuffle toggles pass the active track, queue album context, shuffle state, current preferences, and live `BitPerfectStatus` through the deterministic `ReplayGainResolver`, updating both `ReplayGainAudioProcessor` and `SignalPathState`.
  - Attaching or removing an Android 14+ Bit-Perfect USB DAC triggers `UsbDacAudioController` refresh → immediately recalculates `ReplayGainResolver` → disengages or re-engages linear gain without interrupting playback.
- **Local Folder Scan & Metadata Inspection**:
  - During local SAF folder indexing, binary stream inspection always parses `REPLAYGAIN_*` Vorbis/ID3v2 `TXXX`/MP4 `----` tags alongside artwork and extended credits, populating `TrackEntity` rows on disk and enabling immediate playback normalization plus Track Details telemetry.
- **Phased Blueprint Persistence**:
  - Upon plan approval, work will be organized and tracked cleanly in a dedicated phased blueprint document inside the project's docs directory and delivered phase by phase with full targeted unit tests covering tag parsing, gain math, peak clamping, Auto-Smart heuristics, and Bit-Perfect USB bypass behavior.
