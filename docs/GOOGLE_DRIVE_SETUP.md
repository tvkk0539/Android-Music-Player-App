# PureBit Native Google Drive Setup Guide (SHA-1 OAuth Configuration)

PureBit uses Google Play Services Identity (`AuthorizationClient`) with the least-privilege **`https://www.googleapis.com/auth/drive.file`** scope to back up and restore `purebit_vault.db` inside a visible **`PureBit Vault Backups/`** folder in your Google Drive.

Because Android OAuth verifies your app's signing certificate cryptographically (no OAuth client secret is ever embedded in the APK), you must register the **SHA-1 fingerprint** of the keystore that signs your APK in Google Cloud Console once.

> **Instant Backup Fallback:** Even before registering SHA-1, PureBit's **Export .db** / **Restore .db** buttons work immediately with the Google Drive app, local storage, or SD card via Android's zero-permission file picker.

---

## Step 1 — Get Your APK Signing Keystore SHA-1 Fingerprint

### Option A: From a local or GitHub Actions keystore (`.jks` / `.keystore`)
Run `keytool` on your signing keystore:
```bash
keytool -list -v -keystore your-release-keystore.jks -alias your-key-alias
```
Copy the **`SHA1:`** line (format: `AA:BB:CC:...:FF`).

### Option B: From an already-built APK (e.g., downloaded from GitHub Actions)
```bash
keytool -printcert -jarfile app-release.apk
```
or with `apksigner`:
```bash
apksigner verify --print-certs app-release.apk
```
Copy the **`SHA-1 digest`** value.

---

## Step 2 — Enable Google Drive API in Google Cloud Console

1. Open [Google Cloud Console](https://console.cloud.google.com/) and select or create a project (e.g. `PureBit Personal`).
2. Go to **APIs & Services → Library**.
3. Search for **Google Drive API** and click **Enable**.

---

## Step 3 — Configure the OAuth Consent Screen

1. Go to **APIs & Services → OAuth consent screen** (or **Google Auth Platform → Branding / Audience**).
2. Choose **External** user type (for personal Gmail accounts).
3. Fill in:
   - **App name:** `PureBit`
   - **User support email:** your Gmail address
   - **Developer contact email:** your Gmail address
4. Under **Scopes / Data Access**, add:
   - `https://www.googleapis.com/auth/drive.file`
   - `https://www.googleapis.com/auth/userinfo.email`
   - `https://www.googleapis.com/auth/userinfo.profile`
5. Under **Test users** (while Publishing Status is *Testing*), add your own Google account email(s). *(Personal apps in Testing mode work indefinitely for listed test users without needing Google app verification.)*

---

## Step 4 — Create an Android OAuth 2.0 Client ID

1. Go to **APIs & Services → Credentials → + Create Credentials → OAuth client ID**.
2. Select **Application type:** **Android**.
3. Enter the exact values:
   - **Package name:** `com.aistudio.purebit.kxvmqr`
   - **SHA-1 certificate fingerprint:** paste the SHA-1 from Step 1
4. Click **Create**.

*(If you use both a debug APK and a release APK signed with different keystores, simply create two Android OAuth Client IDs with the same package name `com.aistudio.purebit.kxvmqr` and each keystore's SHA-1.)*

---

## Step 5 — Connect Inside PureBit

1. Wait ~2–5 minutes for Google Cloud Console to propagate the Android OAuth client.
2. Open **PureBit → Sources** (or **Audio Engine → Lifetime Vault**).
3. Tap **Connect Google Drive**, choose your Google account, and approve access to files created by PureBit (`drive.file`).
4. Tap **Backup to Drive** — PureBit will create **`PureBit Vault Backups/`** in your Google Drive root and upload your verified `purebit_vault_YYYYMMDD_HHMMSS.db` snapshot!

---

## Security & Privacy Notes
- PureBit requests **`drive.file` only** — it can **never** see, read, or modify any other files or folders in your Google Drive.
- Short-lived OAuth access tokens are kept strictly in volatile RAM and are **never** written to disk, DataStore, or diagnostic logs.
- Every cloud restore is downloaded to a temporary staging file, validated with `PRAGMA integrity_check` and Vault schema verification, and previewed in a confirmation dialog before atomically replacing `purebit_vault.db` (with `.pre_restore.bak` rollback protection).
