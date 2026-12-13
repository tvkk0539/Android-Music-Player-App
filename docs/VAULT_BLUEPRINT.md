# PureBit Lifetime Vault & Google Drive Sync — Architecture Blueprint

> **Status:** All 6 Phases Complete  
> **Owner:** PureBit Architecture  
> **Scope:** Dual-Database Lifetime Curation (`purebit_vault.db` ↔ `purebit_library.db`), Cross-DB Smart Reconciliation Engine, Vault Mode Switcher, Atomic SQLite Backup/Restore, and Native Google Drive Connect (`PureBit Vault Backups/`).

---

## 1. Core Architectural Vision & Invariants

Traditional offline music players tie favorites, curated albums, and playlists directly to device-specific file URIs (`content://...` or `/storage/emulated/0/...`). Reinstalling the app, switching phones, or reorganizing folders destroys years of curation.

PureBit solves this permanently with a **Dual-Database Architecture**:

| Aspect | Database 1: Discovery Index (`purebit_library.db`) | Database 2: Lifetime Vault (`purebit_vault.db`) |
|---|---|---|
| **Purpose** | Raw index of *all* scanned local folders, WebDAV shares, and HTTPS streams | Your hand-curated lifetime library (selected songs, albums, favorites, playlists) |
| **Population** | Automatic folder / WebDAV scanning | **Strictly manual** ("Add to My Vault" from player, song, album, or playlist) |
| **Contains File Paths / URIs?** | Yes (`stream_uri`, `relative_path`, `artwork_path`) | **NEVER.** Zero file paths, zero SAF URIs, zero device-specific IDs |
| **Device Lifespan** | Ephemeral / regenerable on any phone | **Lifetime portable** — backed up to Google Drive & restorable forever |
| **Cross-DB Bridge** | Holds device-local `vault_track_links` table | Completely unaware of device paths; stays tiny, pure, and portable |

### Locked Design Decisions
1. **Google Drive Backup Style:** Visible folder in Google Drive (`PureBit Vault Backups/purebit_vault.db` via `drive.file` scope) **+** instant Android SAF document picker export/import (works immediately with Google Drive app, local storage, or SD card even before OAuth setup).
2. **Unmatched Tracks in Vault Mode:** Always shown dimmed with a crisp **`MISSING`** badge so your lifetime collection remains 100% visible and nothing ever feels lost.
3. **Reconciliation Matching Policy:** Auto-link high-confidence matches automatically after every scan or restore, and surface uncertain candidates or unmatched tracks in a dedicated **Review & Link** panel with 1-tap manual linking.

---

## 2. Database Schemas & Migration Safety

### 2.1 New Separate Database: `purebit_vault.db` (`PureBitVaultDatabase`, Version 1)
Stored in `context.getDatabasePath("purebit_vault.db")` — completely isolated from `purebit_library.db`.

#### Table: `vault_tracks`
Portable identity + audiophile metadata (explicitly **zero** `stream_uri`, `source_id`, `relative_path`, or `artwork_path`):
- `vault_id: String` (PK — deterministic portable SHA-256 of normalized identity or UUID)
- `title: String`
- `artist: String`
- `album: String`
- `album_artist: String`
- `track_number: Int`
- `disc_number: Int`
- `year: Int`
- `genre: String`
- `duration_ms: Long`
- `codec: String` (e.g., `FLAC`, `M4A`, `WAV`, `MP3`)
- `sample_rate_hz: Int`
- `bit_depth: Int`
- `bitrate_kbps: Int`
- `channels: Int`
- `file_size_bytes: Long`
- `is_lossless: Boolean`
- `is_hi_res: Boolean`
- `is_favorite: Boolean`
- `norm_title: String` (indexed — lowercase, punctuation/bracket/edition stripped)
- `norm_artist: String` (indexed — lowercase, normalized)
- `norm_album: String` (indexed — lowercase, normalized)
- `signature_hash: String` (indexed — SHA-256 of `norm_title|norm_artist|norm_album`)
- `curated_at: Long`
- `updated_at: Long`
- `notes: String` (optional user/collector note)

#### Table: `vault_playlists`
- `id: String` (PK — UUID)
- `name: String`
- `description: String`
- `created_at: Long`
- `updated_at: Long`

#### Table: `vault_playlist_tracks`
- `playlist_id: String` (FK → `vault_playlists.id` CASCADE)
- `vault_track_id: String` (FK → `vault_tracks.vault_id` CASCADE)
- `position: Int`
- `added_at: Long`
- Composite PK: `(playlist_id, vault_track_id)`

#### Table: `vault_meta`
- `key: String` (PK — e.g. `schema_tag`, `vault_uuid`, `last_modified_ms`, `app_version`)
- `value: String`

---

### 2.2 Non-Destructive Upgrade to `purebit_library.db` (Version 1 → Version 2)
We add a real `MIGRATION_1_2` (never wiping the user's existing library!) creating **one** device-local bridge table:

#### Table: `vault_track_links`
Maps each portable `vault_track_id` to a live playable `tracks.id` on the current device:
- `vault_track_id: String` (PK)
- `local_track_id: String?` (FK → `tracks.id` `ON DELETE SET NULL`)
- `match_status: String` (`MATCHED`, `REVIEW_NEEDED`, `UNMATCHED`)
- `match_tier: String` (`EXACT`, `METADATA`, `FUZZY`, `MANUAL`, `NONE`)
- `confidence: Int` (`0..100`)
- `candidate_track_id: String?` (suggested best match when `match_status == REVIEW_NEEDED`)
- `candidate_confidence: Int`
- `is_manual_pin: Boolean` (manual user links are NEVER overwritten by auto-reconciliation unless the target local track is deleted)
- `linked_at: Long`

---

## 3. Cross-DB Smart Reconciliation Engine (`VaultReconciliationEngine`)

Runs automatically (on `Dispatchers.Default` / `Dispatchers.IO`) after:
1. Any folder or WebDAV scan finishes
2. Any Vault restore/import completes
3. Manual "Re-Match Vault Now" trigger

### 3.1 Text Normalization Pipeline (`TrackMetadataNormalizer`)
- Lowercase, Unicode NFKD diacritic stripping (`é → e`), unify `&` / `and`, strip leading track numbers (`01 - `, `02.`), strip noisy brackets/editions (`(Remastered 2024)`, `[24-96 FLAC]`, `[Official Audio]`, `feat. ...`), collapse whitespace.
- Produces both clean normalized strings (`normTitle`, `normArtist`, `normAlbum`) and token sets for fast Dice/Jaccard similarity.

### 3.2 Multi-Tier Scoring Matrix (0–100)
When reconciling a `VaultTrackEntity` against all indexed `TrackEntity` rows in `purebit_library.db`:
- **Pin Guard:** If `vault_track_links.is_manual_pin == true` and `local_track_id` still exists in `tracks`, preserve it immediately (`MANUAL`, score `100`).
- **Pre-Indexing for Speed:** Build in-memory hash maps of local tracks by `signatureHash` and `normTitle` so matching 5,000 tracks completes in **< 100 ms**.
- **Scoring Rules:**
  - **Tier 1 — Exact Signature (`95–100`, Auto-Link):**
    - `signatureHash` matches (`normTitle + normArtist + normAlbum`) AND duration within ±3,000 ms (or either duration unknown).
    - Tie-breaker bonus: exact `fileSizeBytes` (+3), exact `codec` & `sampleRateHz` (+2), preferring Hi-Res / local lossless copy over lossy duplicate!
  - **Tier 2 — Re-Tagged / Re-Encoded Identity (`85–94`, Auto-Link):**
    - `normTitle` exact match + (`normArtist` exact/substring match OR `normAlbum` exact match) + duration within ±3,500 ms.
    - Catches files moved to different folders, renamed albums, or converted formats (e.g., WAV → FLAC).
  - **Tier 3 — Fuzzy Candidate (`60–84`, Review Needed):**
    - Token Dice similarity on title ≥ 0.72 + duration within ±5,000 ms (or matching `normTitle` with completely unknown/missing artist tag `"Unknown Artist"`).
    - Stored as `REVIEW_NEEDED` with `candidate_track_id` so the user can approve in 1 tap!
  - **Tier 4 — Unmatched (`< 60`, Missing):**
    - Stored as `UNMATCHED`. Shown dimmed with **`MISSING`** badge in Vault Mode; tapping it offers **"Link Manually"** to pick any local track from `purebit_library.db`.

---

## 4. Atomic SQLite Backup & Restore Protocol (`VaultBackupManager`)

SQLite runs in WAL (Write-Ahead Logging) mode by default on Room—simply copying `purebit_vault.db` while open can produce a half-written/corrupt file! PureBit enforces a strict atomic protocol:

### Export / Backup Pipeline
1. Acquire `vaultMutex` (suspends concurrent Vault writes briefly).
2. Run `PRAGMA wal_checkpoint(TRUNCATE)` on `PureBitVaultDatabase` so 100% of data is flushed into the single `.db` file.
3. Copy `purebit_vault.db` to an internal staging file `staging_export.db`.
4. Validate `PRAGMA integrity_check` == `"ok"` on the staged copy before uploading to Google Drive or streaming to SAF `OutputStream`.

### Import / Restore Pipeline
1. Download/read backup bytes into an isolated temp file `staging_restore.db` (never touching live DB until verified!).
2. Verify SQLite magic header (`"SQLite format 3\u0000"`).
3. Open read-only with Android `SQLiteDatabase.openDatabase(..., OPEN_READONLY)` and verify:
   - `PRAGMA integrity_check` returns `"ok"`
   - Required tables (`vault_tracks`, `vault_playlists`, `vault_playlist_tracks`) exist.
4. Acquire `vaultMutex`, close live `PureBitVaultDatabase` instance cleanly, remove stale `-wal`/`-shm` files, atomically replace `purebit_vault.db` (keeping an automatic `.pre_restore.bak` rollback copy in case anything fails!), and re-open `PureBitVaultDatabase`.
5. Immediately invoke `VaultReconciliationEngine.reconcileAll()` so restored Vault tracks automatically link to whatever scattered folders are scanned on this phone!

---

## 5. Google Drive Connect Architecture (Phase 5)

- **Scope:** `https://www.googleapis.com/auth/drive.file` (strict least-privilege, Google Play compliant—PureBit can ONLY see files PureBit itself created inside your visible **`PureBit Vault Backups/`** folder, never your other Drive files!).
- **Auth Engine:** Google Play Services Identity `AuthorizationClient` (`play-services-auth`) with secure OAuth access token retrieval + sign-out/disconnect cleanly handled.
- **Drive REST v3 Client (OkHttp — zero heavy Drive SDK bloat!):**
  - Find or create visible folder `PureBit Vault Backups` (`mimeType = 'application/vnd.google-apps.folder'`).
  - Upload versioned backups (`purebit_vault_YYYYMMDD_HHmmss.db` with `appProperties`: `trackCount`, `playlistCount`, `deviceModel`, `appVersion`) via multipart upload.
  - List all cloud Vault snapshots (newest first) with date, track/playlist count, size, and 1-tap **Restore** or **Delete**.
- **GitHub Actions Release APK Note:** Direct Google Drive OAuth requires registering PureBit's `applicationId` (`com.aistudio.purebit.kxvmqr`) + your release keystore's SHA-1 fingerprint once in Google Cloud Console. Because Phase 4 also includes **SAF Document Export/Import**, you can already save/restore directly to/from your Google Drive app immediately even before doing the OAuth SHA-1 step!

---

## 6. Five-Phase Execution Roadmap

Each phase is built, compile-verified, and ready to test on your phone independently:

- [x] **Phase 1 — Separate Vault Database (`purebit_vault.db`) & Manual Curation** *(Completed)*
  - Create `VaultEntities.kt`, `VaultDaos.kt`, `PureBitVaultDatabase.kt`, `TrackMetadataNormalizer.kt`, `VaultRepository.kt`.
  - Add manual **"Add to My Vault"** actions (Song menu, Album header, Playlist header, and Now Playing screen) + **"Already in Vault"** indicator badge.
  - Strictly zero file paths stored in `purebit_vault.db`.

- [x] **Phase 2 — Cross-DB Reconciliation Engine ("Vault Bridge") & Review Queue** *(Completed)*
  - Non-destructive `MIGRATION_1_2` on `purebit_library.db` adding `vault_track_links` + `VaultLinkDao`.
  - Implement `VaultReconciliationEngine.kt` (Exact → Metadata → Fuzzy → Manual Pin).
  - Auto-run reconciliation after every local/WebDAV scan and Vault addition.
  - Add **Review & Link** sheet to approve uncertain candidates or manually pick a local track for any `MISSING` Vault track.

- [x] **Phase 3 — Peaceful "Vault Mode" Switcher & Seamless Cross-DB Playback** *(Completed)*
  - Persist workspace mode (`ALL_LIBRARY` vs. `VAULT_ONLY`) in DataStore preferences.
  - Add crisp top-bar segmented switcher in `LibraryScreen` (**All Library** ↔ **My Vault**).
  - In Vault Mode: display exclusively Vault Songs, Vault Albums, Vault Artists, and Vault Playlists; show unmatched tracks dimmed with **`MISSING`** badge; play matched tracks/albums/playlists seamlessly by resolving live `TrackWithDownload` from `purebit_library.db`.

- [x] **Phase 4 — Atomic SQLite Backup & Universal Export/Import (SAF + Drive App)** *(Completed)*
  - Implement `VaultBackupManager.kt` (`wal_checkpoint(TRUNCATE)`, `integrity_check`, atomic swap with `.pre_restore.bak` rollback, automatic post-restore reconciliation).
  - Add **Lifetime Vault Backup & Restore** card in **Audio (Settings)** & **Sources** with 1-tap **Export Vault File** (saves `purebit_vault.db` directly to Google Drive app / Local / SD card) and **Restore Vault File**.

- [x] **Phase 5 — Native Google Drive Connect (`PureBit Vault Backups/`)** *(Completed)*
  - Add `GoogleDriveAuthManager.kt` + `GoogleDriveVaultClient.kt` (OkHttp Drive REST v3, `drive.file` scope, visible `PureBit Vault Backups/` folder, versioned snapshots list, 1-tap Cloud Backup & Cloud Restore).
  - Add **Google Drive Connect** UI in **Sources** and **Audio (Settings)** + clear step-by-step SHA-1 setup guide in `/docs/GOOGLE_DRIVE_SETUP.md` for GitHub Actions release APKs.

---

## 7. Phase 6 Blueprint — Now Playing Dedicated Utility Row, Passive Badges & Strict Dual-DB Isolation *(Completed)*

### 7.1 Visual Layout & Future-Proof Dedicated Utility Row (`FullNowPlayingOverlay`)
- **Dedicated Action & Badge Row (directly under Album Artwork):**
  - **Left Slot (Stream / Offline Action & Status):**
    - On **Cloud / WebDAV / HTTPS streaming tracks**: displays a compact **`⬇ Download`** button when not downloaded, and transitions to a compact emerald **`✓ OFFLINE`** badge once saved locally (replaces the bulky bottom download card below Play/Pause, saving vertical space!).
    - On **Local device tracks**: stays clean and open for future audiophile utilities (Lyrics, EQ, etc.).
  - **Right Slot (Passive Status Badges + Single `⋮` Menu):**
    - Passive gold **`VAULT`** pill badge — visible **only** when the playing song exists in `purebit_vault.db` (non-interactive; zero accidental adds/removes).
    - Passive gold **`♥`** heart badge — visible **only** when the playing song is favorited in its active database scope (Vault Favorite if in Vault; All Library Favorite if not in Vault; non-interactive).
    - Single 48dp **`⋮` (MoreVert)** button matching the Tracks tab interaction model.
- **Full-Width Title Row:** Track title and `Artist — Album` receive 100% edge-to-edge horizontal width with zero icon crowding.
- **Pure Audio Spec Telemetry Strip (below Artist — Album):** Dedicated exclusively to technical format telemetry (`FLAC · 24-bit · 96kHz`).

### 7.2 Strict Dual-Database Isolation in Now Playing `⋮` Menu
- **Case A — Playing track IS ALREADY in My Lifetime Vault (`purebit_vault.db`):**
  - **Add to Vault Playlist:** Opens the Vault playlist organizer (with inline "+ New Vault Playlist") directly over Now Playing.
  - **Add to Vault Favorites / Remove from Vault Favorites:** Toggles `vault_tracks.is_favorite` **exclusively in `purebit_vault.db`** (never touches or pollutes `purebit_library.db` All Library favorites).
  - **Add to Library Playlist:** Clearly labeled secondary option for All Library playlists.
  - **Download Offline:** Shown only for Cloud tracks not yet downloaded.
  - **Remove from My Vault...:** Opens the 2-step removal confirmation dialog with Vault playlist-impact warning.
- **Case B — Playing track is NOT in My Lifetime Vault (`purebit_library.db` only):**
  - **Save to My Vault:** Copies portable metadata (zero file paths) into `purebit_vault.db`.
  - **Add to Favorites / Remove from Favorites:** Toggles `tracks.is_favorite` **exclusively in `purebit_library.db`** (does not auto-add to My Vault).
  - **Add to Playlist:** Opens the All Library playlist picker (with inline "+ New Playlist") directly over Now Playing.
  - **Download Offline:** Shown only for Cloud tracks not yet downloaded.
- **Universal Favorite-Removal Confirmation Guard:** Adding a favorite stays instant (1 tap), while removing **any** Favorite (Vault Favorites or All Library Favorites, across Now Playing, Library, and My Vault) always shows a lightweight confirmation dialog before unmarking it.

- [x] **Phase 6 — Now Playing Dedicated Utility Row, Passive Badges & Strict Dual-DB Isolation** *(Completed)*

