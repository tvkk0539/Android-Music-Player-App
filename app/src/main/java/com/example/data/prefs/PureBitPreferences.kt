package com.example.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.source.opensubsonic.OpenSubsonicAuthMode
import com.example.source.opensubsonic.OpenSubsonicAuthSigner
import com.example.source.opensubsonic.OpenSubsonicCredentials
import com.example.source.opensubsonic.PendingOpenSubsonicScrobble
import com.example.source.opensubsonic.PendingOpenSubsonicStar
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import okhttp3.HttpUrl
import org.json.JSONArray
import org.json.JSONObject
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

enum class ReplayGainMode(
    val label: String,
    val shortLabel: String,
    val subtitle: String
) {
    OFF(
        label = "Off",
        shortLabel = "OFF",
        subtitle = "Zero digital attenuation or boost. Unity 0.0 dB bit-accurate output."
    ),
    TRACK(
        label = "Track Gain",
        shortLabel = "TRACK",
        subtitle = "Normalizes every song independently to -18 LUFS reference loudness."
    ),
    ALBUM(
        label = "Album Gain",
        shortLabel = "ALBUM",
        subtitle = "Applies shared album offset so quiet interludes and climaxes keep original dynamics."
    ),
    AUTO_SMART(
        label = "Auto-Smart",
        shortLabel = "AUTO",
        subtitle = "Album Gain during sequential album playback; Track Gain for shuffled or mixed queues."
    );

    companion object {
        fun fromName(name: String?): ReplayGainMode =
            entries.firstOrNull { it.name == name } ?: OFF
    }
}

enum class ReplayGainNeonPriority(
    val label: String,
    val shortLabel: String,
    val subtitle: String
) {
    PREFER_NEON_SERVER(
        label = "Neon Archive / Forensics",
        shortLabel = "NEON",
        subtitle = "When Embedded tags are absent, prefer Neon Archive ReplayGain over local PureBit R128 scans."
    ),
    PREFER_LOCAL_R128(
        label = "Local PureBit R128 Engine",
        shortLabel = "LOCAL R128",
        subtitle = "When Embedded tags are absent, prefer on-device PureBit R128 scans over Neon Archive ReplayGain."
    );

    companion object {
        fun fromName(name: String?): ReplayGainNeonPriority =
            entries.firstOrNull { it.name == name } ?: PREFER_NEON_SERVER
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
    val googleDriveDisplayName: String = "",
    val openSubsonicServerLyricsFallback: Boolean = false,
    val replayGainMode: ReplayGainMode = ReplayGainMode.OFF,
    val replayGainPreampDb: Float = 0.0f,
    val replayGainPreventClipping: Boolean = true,
    val replayGainNeonPriority: ReplayGainNeonPriority = ReplayGainNeonPriority.PREFER_NEON_SERVER
)

class PureBitPreferences(private val context: Context) {

    private val authHeaderCache = ConcurrentHashMap<String, String>()
    private val openSubsonicCredsCache = ConcurrentHashMap<String, OpenSubsonicCredentials>()

    @Volatile
    var isAuthCacheLoaded: Boolean = false
        private set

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
            googleDriveDisplayName = prefs[KEY_GDRIVE_NAME] ?: "",
            openSubsonicServerLyricsFallback = prefs[KEY_OPENSUBSONIC_LYRICS_FALLBACK] ?: false,
            replayGainMode = ReplayGainMode.fromName(prefs[KEY_REPLAYGAIN_MODE]),
            replayGainPreampDb = (prefs[KEY_REPLAYGAIN_PREAMP_DB] ?: 0.0f).coerceIn(-6.0f, 6.0f),
            replayGainPreventClipping = prefs[KEY_REPLAYGAIN_PREVENT_CLIPPING] ?: true,
            replayGainNeonPriority = ReplayGainNeonPriority.fromName(prefs[KEY_REPLAYGAIN_NEON_PRIORITY])
        )
    }

    suspend fun preloadAuthCache() {
        val prefs = context.pureBitDataStore.data.first()
        prefs.asMap().forEach { (key, value) ->
            if (key.name.startsWith(AUTH_PREFIX) && value is String) {
                val hostKey = key.name.removePrefix(AUTH_PREFIX)
                authHeaderCache[hostKey] = value
            } else if (key.name.startsWith(OPENSUBSONIC_PREFIX) && value is String) {
                val baseKey = key.name.removePrefix(OPENSUBSONIC_PREFIX)
                decodeOpenSubsonicCredentials(baseKey, value)?.let { creds ->
                    openSubsonicCredsCache[creds.baseUrl] = creds
                }
            }
        }
        isAuthCacheLoaded = true
    }

    fun getCachedAuthHeaderForUrl(url: String): String? {
        return authHeaderCache.entries.firstOrNull { (prefix, _) ->
            url.startsWith(prefix, ignoreCase = true)
        }?.value
    }

    fun getCachedOpenSubsonicCredentialsForUrl(requestUrl: HttpUrl): OpenSubsonicCredentials? {
        return openSubsonicCredsCache.entries.firstOrNull { (baseUrl, _) ->
            OpenSubsonicAuthSigner.matchesServerRestEndpoint(requestUrl, baseUrl)
        }?.value
    }

    fun getCachedOpenSubsonicCredentialsByBaseUrl(baseUrl: String): OpenSubsonicCredentials? {
        val normalized = runCatching { OpenSubsonicAuthSigner.normalizeBaseUrl(baseUrl) }
            .getOrElse { baseUrl.trimEnd('/') }
        return openSubsonicCredsCache[normalized]
    }

    suspend fun saveOpenSubsonicCredentials(credentials: OpenSubsonicCredentials) {
        val normalizedBase = OpenSubsonicAuthSigner.normalizeBaseUrl(credentials.baseUrl)
        val normalizedCreds = credentials.copy(
            baseUrl = normalizedBase,
            discoveryUrl = credentials.discoveryUrl.trim()
        )
        openSubsonicCredsCache[normalizedBase] = normalizedCreds
        val encoded = encodeOpenSubsonicCredentials(normalizedCreds)
        context.pureBitDataStore.edit { prefs ->
            prefs[stringPreferencesKey(OPENSUBSONIC_PREFIX + normalizedBase)] = encoded
        }
    }

    /**
     * Atomically migrates saved OpenSubsonic credentials from [oldBaseUrl] to [newCredentials.baseUrl].
     * Inserts the new cache & DataStore entry BEFORE deleting the old key (when changed) so
     * in-flight Coil artwork and Media3 audio requests never encounter an unauthenticated gap.
     */
    suspend fun migrateOpenSubsonicCredentials(
        oldBaseUrl: String,
        newCredentials: OpenSubsonicCredentials
    ) {
        val normalizedOld = runCatching { OpenSubsonicAuthSigner.normalizeBaseUrl(oldBaseUrl) }
            .getOrElse { oldBaseUrl.trimEnd('/') }
        val normalizedNew = OpenSubsonicAuthSigner.normalizeBaseUrl(newCredentials.baseUrl)
        val normalizedCreds = newCredentials.copy(
            baseUrl = normalizedNew,
            discoveryUrl = newCredentials.discoveryUrl.trim()
        )
        val encoded = encodeOpenSubsonicCredentials(normalizedCreds)

        // Populate new cache entry first (zero-gap guarantee)
        openSubsonicCredsCache[normalizedNew] = normalizedCreds
        context.pureBitDataStore.edit { prefs ->
            prefs[stringPreferencesKey(OPENSUBSONIC_PREFIX + normalizedNew)] = encoded
            if (!normalizedOld.equals(normalizedNew, ignoreCase = true)) {
                prefs.remove(stringPreferencesKey(OPENSUBSONIC_PREFIX + normalizedOld))
            }
        }
        if (!normalizedOld.equals(normalizedNew, ignoreCase = true)) {
            openSubsonicCredsCache.remove(normalizedOld)
        }
    }

    suspend fun removeOpenSubsonicCredentials(baseUrl: String) {
        val normalizedBase = runCatching { OpenSubsonicAuthSigner.normalizeBaseUrl(baseUrl) }
            .getOrElse { baseUrl.trimEnd('/') }
        openSubsonicCredsCache.remove(normalizedBase)
        context.pureBitDataStore.edit { prefs ->
            prefs.remove(stringPreferencesKey(OPENSUBSONIC_PREFIX + normalizedBase))
        }
    }

    /**
     * Enqueues or coalesces (last-write-wins) an offline pending star/unstar operation keyed by
     * immutable `(sourceId, songId)` so rotating tunnel URLs never orphan queued changes.
     */
    suspend fun enqueuePendingOpenSubsonicStar(entry: PendingOpenSubsonicStar) {
        val cleanSourceId = entry.sourceId.trim()
        val cleanSongId = entry.songId.trim()
        if (cleanSourceId.isEmpty() || cleanSongId.isEmpty()) return

        context.pureBitDataStore.edit { prefs ->
            val currentMap = decodePendingStarsMap(prefs[KEY_OPENSUBSONIC_PENDING_STARS])
            currentMap[pendingStarKey(cleanSourceId, cleanSongId)] = entry.copy(
                sourceId = cleanSourceId,
                songId = cleanSongId
            )
            // Defensive cap: prune oldest entries if outbox ever exceeds safety limit
            if (currentMap.size > MAX_PENDING_STAR_ENTRIES) {
                val overflow = currentMap.size - MAX_PENDING_STAR_ENTRIES
                currentMap.entries
                    .sortedBy { it.value.updatedAtMs }
                    .take(overflow)
                    .forEach { currentMap.remove(it.key) }
            }
            prefs[KEY_OPENSUBSONIC_PENDING_STARS] = encodePendingStarsMap(currentMap)
        }
    }

    suspend fun removePendingOpenSubsonicStar(sourceId: String, songId: String) {
        val cleanSourceId = sourceId.trim()
        val cleanSongId = songId.trim()
        if (cleanSourceId.isEmpty() || cleanSongId.isEmpty()) return

        context.pureBitDataStore.edit { prefs ->
            val currentMap = decodePendingStarsMap(prefs[KEY_OPENSUBSONIC_PENDING_STARS])
            if (currentMap.remove(pendingStarKey(cleanSourceId, cleanSongId)) != null) {
                if (currentMap.isEmpty()) {
                    prefs.remove(KEY_OPENSUBSONIC_PENDING_STARS)
                } else {
                    prefs[KEY_OPENSUBSONIC_PENDING_STARS] = encodePendingStarsMap(currentMap)
                }
            }
        }
    }

    suspend fun getPendingOpenSubsonicStars(sourceId: String): List<PendingOpenSubsonicStar> {
        val cleanSourceId = sourceId.trim()
        if (cleanSourceId.isEmpty()) return emptyList()
        val prefs = context.pureBitDataStore.data.first()
        return decodePendingStarsMap(prefs[KEY_OPENSUBSONIC_PENDING_STARS])
            .values
            .filter { it.sourceId == cleanSourceId }
            .sortedWith(compareBy<PendingOpenSubsonicStar>({ it.updatedAtMs }, { it.songId }))
    }

    suspend fun getPendingOpenSubsonicStarCount(sourceId: String): Int =
        getPendingOpenSubsonicStars(sourceId).size

    suspend fun clearPendingOpenSubsonicStarsForSource(sourceId: String) {
        val cleanSourceId = sourceId.trim()
        if (cleanSourceId.isEmpty()) return

        context.pureBitDataStore.edit { prefs ->
            val currentMap = decodePendingStarsMap(prefs[KEY_OPENSUBSONIC_PENDING_STARS])
            val keysToRemove = currentMap.entries
                .filter { it.value.sourceId == cleanSourceId }
                .map { it.key }
            if (keysToRemove.isNotEmpty()) {
                keysToRemove.forEach { currentMap.remove(it) }
                if (currentMap.isEmpty()) {
                    prefs.remove(KEY_OPENSUBSONIC_PENDING_STARS)
                } else {
                    prefs[KEY_OPENSUBSONIC_PENDING_STARS] = encodePendingStarsMap(currentMap)
                }
            }
        }
    }

    private fun pendingStarKey(sourceId: String, songId: String): String = "$sourceId|$songId"

    private fun encodePendingStarsMap(map: Map<String, PendingOpenSubsonicStar>): String {
        val root = JSONObject()
        map.forEach { (key, item) ->
            root.put(
                key,
                JSONObject().apply {
                    put("src", item.sourceId)
                    put("id", item.songId)
                    put("st", item.starred)
                    put("ts", item.updatedAtMs)
                }
            )
        }
        return root.toString()
    }

    private fun decodePendingStarsMap(raw: String?): MutableMap<String, PendingOpenSubsonicStar> {
        val result = LinkedHashMap<String, PendingOpenSubsonicStar>()
        if (raw.isNullOrBlank()) return result
        runCatching {
            val root = JSONObject(raw)
            val keys = root.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val obj = root.optJSONObject(key) ?: continue
                val src = obj.optString("src", "").trim()
                val id = obj.optString("id", "").trim()
                if (src.isEmpty() || id.isEmpty()) continue
                val entry = PendingOpenSubsonicStar(
                    sourceId = src,
                    songId = id,
                    starred = obj.optBoolean("st", false),
                    updatedAtMs = obj.optLong("ts", 0L)
                )
                result[pendingStarKey(src, id)] = entry
            }
        }
        return result
    }

    /**
     * Enqueues a completed OpenSubsonic scrobble submission (`submission = true`) into the
     * chronological offline outbox keyed by immutable `sourceId` so rotating tunnel URLs
     * never orphan queued listening history.
     *
     * Deduplicates exact `(sourceId, songId, playedAtMs)` duplicates and tight 15-second
     * double-trigger noise on the same track while preserving legitimate repeat listens.
     * Caps total queued entries at [MAX_PENDING_SCROBBLES] by pruning oldest `playedAtMs` rows.
     */
    suspend fun enqueuePendingOpenSubsonicScrobble(entry: PendingOpenSubsonicScrobble) {
        val cleanSourceId = entry.sourceId.trim()
        val cleanSongId = entry.songId.trim()
        if (cleanSourceId.isEmpty() || cleanSongId.isEmpty()) return

        context.pureBitDataStore.edit { prefs ->
            val currentList = decodePendingScrobblesList(prefs[KEY_OPENSUBSONIC_PENDING_SCROBBLES])
            val isDuplicate = currentList.any { existing ->
                existing.sourceId == cleanSourceId &&
                    existing.songId == cleanSongId &&
                    isWithinMsWindow(existing.playedAtMs, entry.playedAtMs, SCROBBLE_DEDUPE_WINDOW_MS)
            }
            if (isDuplicate) return@edit

            currentList.add(
                PendingOpenSubsonicScrobble(
                    sourceId = cleanSourceId,
                    songId = cleanSongId,
                    playedAtMs = entry.playedAtMs
                )
            )
            val sorted = currentList.sortedWith(
                compareBy<PendingOpenSubsonicScrobble>({ it.playedAtMs }, { it.songId }, { it.sourceId })
            )
            val capped = if (sorted.size > MAX_PENDING_SCROBBLES) {
                sorted.takeLast(MAX_PENDING_SCROBBLES)
            } else {
                sorted
            }
            prefs[KEY_OPENSUBSONIC_PENDING_SCROBBLES] = encodePendingScrobblesList(capped)
        }
    }

    suspend fun removePendingOpenSubsonicScrobble(
        sourceId: String,
        songId: String,
        playedAtMs: Long
    ) {
        val cleanSourceId = sourceId.trim()
        val cleanSongId = songId.trim()
        if (cleanSourceId.isEmpty() || cleanSongId.isEmpty()) return

        context.pureBitDataStore.edit { prefs ->
            val currentList = decodePendingScrobblesList(prefs[KEY_OPENSUBSONIC_PENDING_SCROBBLES])
            val removed = currentList.removeAll { existing ->
                existing.sourceId == cleanSourceId &&
                    existing.songId == cleanSongId &&
                    existing.playedAtMs == playedAtMs
            }
            if (removed) {
                if (currentList.isEmpty()) {
                    prefs.remove(KEY_OPENSUBSONIC_PENDING_SCROBBLES)
                } else {
                    prefs[KEY_OPENSUBSONIC_PENDING_SCROBBLES] = encodePendingScrobblesList(currentList)
                }
            }
        }
    }

    suspend fun getPendingOpenSubsonicScrobbles(sourceId: String): List<PendingOpenSubsonicScrobble> {
        val cleanSourceId = sourceId.trim()
        if (cleanSourceId.isEmpty()) return emptyList()
        val prefs = context.pureBitDataStore.data.first()
        return decodePendingScrobblesList(prefs[KEY_OPENSUBSONIC_PENDING_SCROBBLES])
            .filter { it.sourceId == cleanSourceId }
            .sortedWith(compareBy<PendingOpenSubsonicScrobble>({ it.playedAtMs }, { it.songId }))
    }

    suspend fun getPendingOpenSubsonicScrobbleCount(sourceId: String): Int =
        getPendingOpenSubsonicScrobbles(sourceId).size

    suspend fun clearPendingOpenSubsonicScrobblesForSource(sourceId: String) {
        val cleanSourceId = sourceId.trim()
        if (cleanSourceId.isEmpty()) return

        context.pureBitDataStore.edit { prefs ->
            val currentList = decodePendingScrobblesList(prefs[KEY_OPENSUBSONIC_PENDING_SCROBBLES])
            val removed = currentList.removeAll { it.sourceId == cleanSourceId }
            if (removed) {
                if (currentList.isEmpty()) {
                    prefs.remove(KEY_OPENSUBSONIC_PENDING_SCROBBLES)
                } else {
                    prefs[KEY_OPENSUBSONIC_PENDING_SCROBBLES] = encodePendingScrobblesList(currentList)
                }
            }
        }
    }

    private fun isWithinMsWindow(a: Long, b: Long, windowMs: Long): Boolean {
        val delta = if (a >= b) a - b else b - a
        return delta in 0L..windowMs
    }

    private fun encodePendingScrobblesList(list: List<PendingOpenSubsonicScrobble>): String {
        val array = JSONArray()
        list.forEach { item ->
            array.put(
                JSONObject().apply {
                    put("src", item.sourceId)
                    put("id", item.songId)
                    put("ts", item.playedAtMs)
                }
            )
        }
        return array.toString()
    }

    private fun decodePendingScrobblesList(raw: String?): MutableList<PendingOpenSubsonicScrobble> {
        val result = ArrayList<PendingOpenSubsonicScrobble>()
        if (raw.isNullOrBlank()) return result
        runCatching {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val src = obj.optString("src", "").trim()
                val id = obj.optString("id", "").trim()
                if (src.isEmpty() || id.isEmpty()) continue
                result.add(
                    PendingOpenSubsonicScrobble(
                        sourceId = src,
                        songId = id,
                        playedAtMs = obj.optLong("ts", 0L)
                    )
                )
            }
        }
        return result
    }

    private fun encodeOpenSubsonicCredentials(credentials: OpenSubsonicCredentials): String {
        return JSONObject().apply {
            put("u", credentials.username)
            put("s", credentials.secret)
            put("m", credentials.authMode.name)
            if (credentials.discoveryUrl.isNotBlank()) {
                put("d", credentials.discoveryUrl.trim())
            }
            if (credentials.twoWayStarSyncEnabled) {
                put("tw", true)
            }
            if (credentials.scrobbleSyncEnabled) {
                put("sc", true)
            }
        }.toString()
    }

    private fun decodeOpenSubsonicCredentials(baseUrl: String, encoded: String): OpenSubsonicCredentials? {
        return runCatching {
            val obj = JSONObject(encoded)
            val normalizedBase = OpenSubsonicAuthSigner.normalizeBaseUrl(baseUrl)
            OpenSubsonicCredentials(
                baseUrl = normalizedBase,
                username = obj.optString("u", ""),
                secret = obj.optString("s", ""),
                authMode = OpenSubsonicAuthMode.fromName(obj.optString("m", null)),
                discoveryUrl = obj.optString("d", "").trim(),
                twoWayStarSyncEnabled = obj.optBoolean("tw", false),
                scrobbleSyncEnabled = obj.optBoolean("sc", false)
            )
        }.getOrNull()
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

    suspend fun setOpenSubsonicServerLyricsFallback(enabled: Boolean) {
        context.pureBitDataStore.edit { it[KEY_OPENSUBSONIC_LYRICS_FALLBACK] = enabled }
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

    suspend fun setReplayGainMode(mode: ReplayGainMode) {
        context.pureBitDataStore.edit { it[KEY_REPLAYGAIN_MODE] = mode.name }
    }

    suspend fun setReplayGainPreampDb(preampDb: Float) {
        val clamped = if (preampDb.isFinite()) preampDb.coerceIn(-6.0f, 6.0f) else 0.0f
        context.pureBitDataStore.edit { it[KEY_REPLAYGAIN_PREAMP_DB] = clamped }
    }

    suspend fun setReplayGainPreventClipping(enabled: Boolean) {
        context.pureBitDataStore.edit { it[KEY_REPLAYGAIN_PREVENT_CLIPPING] = enabled }
    }

    suspend fun setReplayGainNeonPriority(priority: ReplayGainNeonPriority) {
        context.pureBitDataStore.edit { it[KEY_REPLAYGAIN_NEON_PRIORITY] = priority.name }
    }

    companion object {
        private const val AUTH_PREFIX = "auth_base_"
        private const val OPENSUBSONIC_PREFIX = "opensubsonic_creds_"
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
        private const val MAX_PENDING_STAR_ENTRIES = 2_000
        private const val MAX_PENDING_SCROBBLES = 500
        private const val SCROBBLE_DEDUPE_WINDOW_MS = 15_000L
        private val KEY_OPENSUBSONIC_LYRICS_FALLBACK = booleanPreferencesKey("opensubsonic_server_lyrics_fallback")
        private val KEY_OPENSUBSONIC_PENDING_STARS = stringPreferencesKey("opensubsonic_pending_stars_json")
        private val KEY_OPENSUBSONIC_PENDING_SCROBBLES = stringPreferencesKey("opensubsonic_pending_scrobbles_json")
        private val KEY_REPLAYGAIN_MODE = stringPreferencesKey("replaygain_mode")
        private val KEY_REPLAYGAIN_PREAMP_DB = floatPreferencesKey("replaygain_preamp_db")
        private val KEY_REPLAYGAIN_PREVENT_CLIPPING = booleanPreferencesKey("replaygain_prevent_clipping")
        private val KEY_REPLAYGAIN_NEON_PRIORITY = stringPreferencesKey("rg_neon_priority")
    }
}
