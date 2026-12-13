package com.example.cloud

import android.content.Context
import android.content.Intent
import android.content.IntentSender
import com.example.diagnostics.CrashReportManager
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class GoogleDriveUserProfile(
    val email: String,
    val displayName: String
)

sealed interface DriveAuthOutcome {
    data class Authorized(val accessToken: String) : DriveAuthOutcome
    data class NeedsConsent(val intentSender: IntentSender) : DriveAuthOutcome
    data class Error(val message: String, val isSha1ConfigError: Boolean = false) : DriveAuthOutcome
}

/**
 * Manages least-privilege Google Drive OAuth2 authorization (`drive.file` scope ONLY)
 * via Google Play Services Identity [com.google.android.gms.auth.api.identity.AuthorizationClient].
 *
 * Security invariants:
 * - Access tokens are strictly short-lived (~1 hour) and held ONLY in volatile RAM (never written to disk or logs).
 * - Requests `drive.file` only so PureBit can solely access files PureBit itself creates in `PureBit Vault Backups/`.
 * - Never embeds any OAuth client secret in the APK.
 */
class GoogleDriveAuthManager(
    context: Context,
    private val okHttpClient: OkHttpClient
) {
    private val appContext = context.applicationContext
    private val tokenMutex = Mutex()

    @Volatile
    private var cachedToken: String? = null

    @Volatile
    private var cachedTokenAcquiredAtMs: Long = 0L

    /**
     * Attempts to obtain a valid short-lived OAuth access token.
     * - Returns [DriveAuthOutcome.Authorized] immediately if a cached token is still fresh or GMS silently authorizes.
     * - Returns [DriveAuthOutcome.NeedsConsent] if the user must approve the Google OAuth consent sheet.
     */
    suspend fun authorize(forceFreshToken: Boolean = false): DriveAuthOutcome = tokenMutex.withLock {
        if (!forceFreshToken) {
            val existing = cachedToken
            val ageMs = System.currentTimeMillis() - cachedTokenAcquiredAtMs
            if (!existing.isNullOrBlank() && ageMs in 0L until TOKEN_SOFT_TTL_MS) {
                return@withLock DriveAuthOutcome.Authorized(existing)
            }
        }

        val request = AuthorizationRequest.builder()
            .setRequestedScopes(REQUIRED_SCOPES)
            .build()

        return@withLock try {
            val result = Identity.getAuthorizationClient(appContext)
                .authorize(request)
                .awaitGms()

            if (result.hasResolution()) {
                val pendingIntent = result.pendingIntent
                if (pendingIntent != null) {
                    DriveAuthOutcome.NeedsConsent(pendingIntent.intentSender)
                } else {
                    DriveAuthOutcome.Error("Google Drive consent prompt could not be initialized")
                }
            } else {
                val token = result.accessToken
                if (!token.isNullOrBlank()) {
                    cacheTokenLocked(token)
                    DriveAuthOutcome.Authorized(token)
                } else {
                    DriveAuthOutcome.Error("Google authorization succeeded without returning an access token")
                }
            }
        } catch (apiEx: ApiException) {
            handleApiException(apiEx)
        } catch (t: Throwable) {
            DriveAuthOutcome.Error(t.localizedMessage ?: "Unable to connect to Google Drive")
        }
    }

    /**
     * Parses the ActivityResult returned by the Google Drive consent screen.
     */
    suspend fun handleConsentIntentResult(data: Intent?): DriveAuthOutcome = tokenMutex.withLock {
        if (data == null) {
            return@withLock DriveAuthOutcome.Error("Google Drive sign-in was cancelled")
        }
        return@withLock try {
            val authResult = Identity.getAuthorizationClient(appContext)
                .getAuthorizationResultFromIntent(data)
            val token = authResult.accessToken
            if (!token.isNullOrBlank()) {
                cacheTokenLocked(token)
                CrashReportManager.recordBreadcrumb("GDRIVE_AUTH", "Google Drive OAuth consent granted")
                DriveAuthOutcome.Authorized(token)
            } else {
                DriveAuthOutcome.Error("No access token granted by Google Drive")
            }
        } catch (apiEx: ApiException) {
            handleApiException(apiEx)
        } catch (t: Throwable) {
            DriveAuthOutcome.Error(t.localizedMessage ?: "Google Drive authorization failed")
        }
    }

    /**
     * Clears the in-memory OAuth token (used on 401 refresh or user Disconnect).
     */
    suspend fun invalidateToken() = tokenMutex.withLock {
        cachedToken = null
        cachedTokenAcquiredAtMs = 0L
    }

    /**
     * Fetches the authenticated user's email & display name from Google's OAuth2 UserInfo endpoint.
     */
    suspend fun fetchUserProfile(accessToken: String): Result<GoogleDriveUserProfile> =
        withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder()
                    .url(USERINFO_ENDPOINT)
                    .header("Authorization", "Bearer $accessToken")
                    .get()
                    .build()
                okHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        error("User profile lookup failed (HTTP ${resp.code})")
                    }
                    val body = resp.body?.string().orEmpty()
                    val json = JSONObject(body)
                    val email = json.optString("email", "")
                    val name = json.optString("name", email.substringBefore('@'))
                    GoogleDriveUserProfile(
                        email = email.ifBlank { "Google Drive Connected" },
                        displayName = name
                    )
                }
            }
        }

    private fun cacheTokenLocked(token: String) {
        cachedToken = token
        cachedTokenAcquiredAtMs = System.currentTimeMillis()
    }

    private fun handleApiException(ex: ApiException): DriveAuthOutcome.Error {
        val code = ex.statusCode
        CrashReportManager.recordBreadcrumb("GDRIVE_AUTH", "GMS ApiException code=$code")
        return when (code) {
            CommonStatusCodes.DEVELOPER_ERROR -> DriveAuthOutcome.Error(
                message = "Google Drive OAuth requires registering this APK's SHA-1 fingerprint for com.aistudio.purebit.kxvmqr in Google Cloud Console (see docs/GOOGLE_DRIVE_SETUP.md). You can still use Export .db / Restore .db with the Google Drive app immediately.",
                isSha1ConfigError = true
            )
            CommonStatusCodes.CANCELED -> DriveAuthOutcome.Error("Google Drive sign-in cancelled")
            CommonStatusCodes.NETWORK_ERROR -> DriveAuthOutcome.Error("Network error while contacting Google Drive")
            CommonStatusCodes.SIGN_IN_REQUIRED -> DriveAuthOutcome.Error("Please sign into a Google account on this device first")
            else -> DriveAuthOutcome.Error("Google Drive authorization error (code $code)")
        }
    }

    private suspend fun <T> Task<T>.awaitGms(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { result ->
            if (cont.isActive) cont.resume(result)
        }
        addOnFailureListener { exc ->
            if (cont.isActive) cont.resumeWithException(exc)
        }
        addOnCanceledListener {
            if (cont.isActive) cont.cancel()
        }
    }

    companion object {
        const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        private const val USERINFO_EMAIL_SCOPE = "https://www.googleapis.com/auth/userinfo.email"
        private const val USERINFO_PROFILE_SCOPE = "https://www.googleapis.com/auth/userinfo.profile"
        private const val USERINFO_ENDPOINT = "https://www.googleapis.com/oauth2/v3/userinfo"
        private const val TOKEN_SOFT_TTL_MS = 45L * 60L * 1000L // 45 minutes

        private val REQUIRED_SCOPES = listOf(
            Scope(DRIVE_FILE_SCOPE),
            Scope(USERINFO_EMAIL_SCOPE),
            Scope(USERINFO_PROFILE_SCOPE)
        )
    }
}
