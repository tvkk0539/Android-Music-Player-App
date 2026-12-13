package com.example.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.concurrent.ConcurrentHashMap

private val Context.pureBitDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "purebit_settings"
)

enum class BufferProfile(val label: String, val minBufferMs: Int, val maxBufferMs: Int) {
    BALANCED("Balanced (15s–50s)", 15_000, 50_000),
    HIGH_RES_LARGE("Hi-Res Network Shield (30s–90s)", 30_000, 90_000),
    LOW_LATENCY("Snappy Local (5s–20s)", 5_000, 20_000);

    companion object {
        fun fromName(name: String?): BufferProfile =
            entries.firstOrNull { it.name == name } ?: BALANCED
    }
}

enum class LibraryWorkspaceMode(val label: String) {
    ALL_LIBRARY("All Library"),
    VAULT_ONLY("My Vault");

    companion object {
        fun fromName(name: String?): LibraryWorkspaceMode =
            entries.firstOrNull { it.name == name } ?: ALL_LIBRARY
    }
}

data class AudioEngineSettings(
    val onboardingCompleted: Boolean = false,
    val bitPerfectUsbEnabled: Boolean = true,
    val gaplessEnabled: Boolean = true,
    val floatPcmEnabled: Boolean = true,
    val wifiOnlyDownloads: Boolean = false,
    val bufferProfile: BufferProfile = BufferProfile.HIGH_RES_LARGE,
    val workspaceMode: LibraryWorkspaceMode = LibraryWorkspaceMode.ALL_LIBRARY,
    val lastVaultBackupAt: Long = 0L,
    val lastVaultBackupLabel: String = "",
    val googleDriveEmail: String = "",
    val googleDriveDisplayName: String = ""
)

class PureBitPreferences(private val context: Context) {

    private val authHeaderCache = ConcurrentHashMap<String, String>()

    val settingsFlow: Flow<AudioEngineSettings> = context.pureBitDataStore.data.map { prefs ->
        AudioEngineSettings(
            onboardingCompleted = prefs[KEY_ONBOARDING_COMPLETED] ?: false,
            bitPerfectUsbEnabled = prefs[KEY_BIT_PERFECT_USB] ?: true,
            gaplessEnabled = prefs[KEY_GAPLESS] ?: true,
            floatPcmEnabled = prefs[KEY_FLOAT_PCM] ?: true,
            wifiOnlyDownloads = prefs[KEY_WIFI_ONLY_DOWNLOADS] ?: false,
            bufferProfile = BufferProfile.fromName(prefs[KEY_BUFFER_PROFILE]),
            workspaceMode = LibraryWorkspaceMode.fromName(prefs[KEY_WORKSPACE_MODE]),
            lastVaultBackupAt = prefs[KEY_LAST_VAULT_BACKUP_AT] ?: 0L,
            lastVaultBackupLabel = prefs[KEY_LAST_VAULT_BACKUP_LABEL] ?: "",
            googleDriveEmail = prefs[KEY_GDRIVE_EMAIL] ?: "",
            googleDriveDisplayName = prefs[KEY_GDRIVE_NAME] ?: ""
        )
    }

    suspend fun preloadAuthCache() {
        val prefs = context.pureBitDataStore.data.first()
        prefs.asMap().forEach { (key, value) ->
            if (key.name.startsWith(AUTH_PREFIX) && value is String) {
                val hostKey = key.name.removePrefix(AUTH_PREFIX)
                authHeaderCache[hostKey] = value
            }
        }
    }

    fun getCachedAuthHeaderForUrl(url: String): String? {
        return authHeaderCache.entries.firstOrNull { (prefix, _) ->
            url.startsWith(prefix, ignoreCase = true)
        }?.value
    }

    suspend fun saveAuthHeaderForBaseUrl(baseUrl: String, authHeader: String) {
        val normalized = baseUrl.trimEnd('/')
        authHeaderCache[normalized] = authHeader
        context.pureBitDataStore.edit { prefs ->
            prefs[stringPreferencesKey(AUTH_PREFIX + normalized)] = authHeader
        }
    }

    suspend fun removeAuthHeaderForBaseUrl(baseUrl: String) {
        val normalized = baseUrl.trimEnd('/')
        authHeaderCache.remove(normalized)
        context.pureBitDataStore.edit { prefs ->
            prefs.remove(stringPreferencesKey(AUTH_PREFIX + normalized))
        }
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        context.pureBitDataStore.edit { it[KEY_ONBOARDING_COMPLETED] = completed }
    }

    suspend fun setBitPerfectUsbEnabled(enabled: Boolean) {
        context.pureBitDataStore.edit { it[KEY_BIT_PERFECT_USB] = enabled }
    }

    suspend fun setGaplessEnabled(enabled: Boolean) {
        context.pureBitDataStore.edit { it[KEY_GAPLESS] = enabled }
    }

    suspend fun setFloatPcmEnabled(enabled: Boolean) {
        context.pureBitDataStore.edit { it[KEY_FLOAT_PCM] = enabled }
    }

    suspend fun setWifiOnlyDownloads(enabled: Boolean) {
        context.pureBitDataStore.edit { it[KEY_WIFI_ONLY_DOWNLOADS] = enabled }
    }

    suspend fun setBufferProfile(profile: BufferProfile) {
        context.pureBitDataStore.edit { it[KEY_BUFFER_PROFILE] = profile.name }
    }

    suspend fun setWorkspaceMode(mode: LibraryWorkspaceMode) {
        context.pureBitDataStore.edit { it[KEY_WORKSPACE_MODE] = mode.name }
    }

    suspend fun recordVaultBackup(timestampMs: Long, label: String) {
        context.pureBitDataStore.edit {
            it[KEY_LAST_VAULT_BACKUP_AT] = timestampMs
            it[KEY_LAST_VAULT_BACKUP_LABEL] = label
        }
    }

    suspend fun saveGoogleDriveAccount(email: String, displayName: String) {
        context.pureBitDataStore.edit {
            it[KEY_GDRIVE_EMAIL] = email.trim()
            it[KEY_GDRIVE_NAME] = displayName.trim()
        }
    }

    suspend fun clearGoogleDriveAccount() {
        context.pureBitDataStore.edit {
            it.remove(KEY_GDRIVE_EMAIL)
            it.remove(KEY_GDRIVE_NAME)
        }
    }

    companion object {
        private const val AUTH_PREFIX = "auth_base_"
        private val KEY_ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        private val KEY_BIT_PERFECT_USB = booleanPreferencesKey("bit_perfect_usb_enabled")
        private val KEY_GAPLESS = booleanPreferencesKey("gapless_enabled")
        private val KEY_FLOAT_PCM = booleanPreferencesKey("float_pcm_enabled")
        private val KEY_WIFI_ONLY_DOWNLOADS = booleanPreferencesKey("wifi_only_downloads")
        private val KEY_BUFFER_PROFILE = stringPreferencesKey("buffer_profile")
        private val KEY_WORKSPACE_MODE = stringPreferencesKey("library_workspace_mode")
        private val KEY_LAST_VAULT_BACKUP_AT = longPreferencesKey("last_vault_backup_at")
        private val KEY_LAST_VAULT_BACKUP_LABEL = stringPreferencesKey("last_vault_backup_label")
        private val KEY_GDRIVE_EMAIL = stringPreferencesKey("gdrive_account_email")
        private val KEY_GDRIVE_NAME = stringPreferencesKey("gdrive_account_name")
    }
}
