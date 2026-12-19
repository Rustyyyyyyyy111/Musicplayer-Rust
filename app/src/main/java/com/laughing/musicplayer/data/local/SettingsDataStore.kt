package com.laughing.musicplayer.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.laughing.musicplayer.core.model.AppLayoutConfig
import com.laughing.musicplayer.core.model.CrossfadeOption
import com.laughing.musicplayer.core.model.EqPreset
import com.laughing.musicplayer.core.model.EqState
import com.laughing.musicplayer.core.model.ProxyConfig
import com.laughing.musicplayer.core.model.ProxyType
import com.laughing.musicplayer.core.model.RepeatMode
import com.laughing.musicplayer.core.model.ThemeMode
import com.laughing.musicplayer.core.util.SecureCredentialStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private object MusicPrefsDataStoreHolder {
    @Volatile
    private var cachedFilesDir: String? = null

    @Volatile
    private var cachedStore: DataStore<Preferences>? = null

    @Volatile
    private var cachedScope: CoroutineScope? = null

    fun get(context: Context): DataStore<Preferences> {
        val appCtx = context.applicationContext
        val filesPath = appCtx.filesDir.absolutePath
        cachedStore?.let { existing ->
            if (cachedFilesDir == filesPath) return existing
        }
        return synchronized(this) {
            val current = cachedStore
            if (current != null && cachedFilesDir == filesPath) {
                current
            } else {
                cachedScope?.cancel()
                val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                val store = PreferenceDataStoreFactory.create(
                    scope = newScope,
                    produceFile = { appCtx.preferencesDataStoreFile("music_player_prefs") }
                )
                cachedScope = newScope
                cachedStore = store
                cachedFilesDir = filesPath
                store
            }
        }
    }
}

data class UserPreferences(
    val themeMode: ThemeMode = ThemeMode.LIQUID_GLASS,
    val crossfadeSeconds: Int = 2,
    val crossfadeOption: CrossfadeOption = CrossfadeOption.TWO_SECONDS,
    val autoPlayNext: Boolean = true,
    val includeVoiceMessages: Boolean = false,
    val autoSyncTelegram: Boolean = true,
    val preloadNextTrack: Boolean = true,
    val cacheLimitBytes: Long = 2L * 1024 * 1024 * 1024,
    val safTreeUri: String? = null,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val shuffleEnabled: Boolean = false,
    val eqState: EqState = EqState(),
    val proxyConfig: ProxyConfig = ProxyConfig(),
    val lastTrackId: String? = null,
    val lastPositionMs: Long = 0L,
    val activeTelegramAccountId: Int = 0,
    val showLyricsOnLockScreen: Boolean = true,
    val isYouTubeLoggedIn: Boolean = false,
    val floodWaitUntilEpochMs: Long = 0L,
    val lastTelegramAutoSyncEpochMs: Long = 0L,
    val sleepFadeOutEnabled: Boolean = true,
    val scannedFolderUris: Set<String> = emptySet(),
    val hasCompletedPermissionsOnboarding: Boolean = false,
    val searchHistory: List<String> = emptyList(),
    val savedQueueTrackIds: List<String> = emptyList(),
    val savedQueueIndex: Int = 0,
    val layoutConfig: AppLayoutConfig = AppLayoutConfig.DEFAULT
)

class SettingsDataStore(
    private val context: Context,
    private val credentialStore: SecureCredentialStore
) {
    private val dataStore: DataStore<Preferences>
        get() = MusicPrefsDataStoreHolder.get(context)

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val CROSSFADE_SEC = intPreferencesKey("crossfade_sec")
        val AUTO_PLAY_NEXT = booleanPreferencesKey("auto_play_next")
        val INCLUDE_VOICE = booleanPreferencesKey("include_voice")
        val AUTO_SYNC = booleanPreferencesKey("auto_sync")
        val PRELOAD_NEXT = booleanPreferencesKey("preload_next")
        val CACHE_LIMIT_BYTES = longPreferencesKey("cache_limit_bytes")
        val SAF_TREE_URI = stringPreferencesKey("saf_tree_uri")
        val REPEAT_MODE = stringPreferencesKey("repeat_mode")
        val SHUFFLE_ENABLED = booleanPreferencesKey("shuffle_enabled")
        val EQ_ENABLED = booleanPreferencesKey("eq_enabled")
        val EQ_PRESET = stringPreferencesKey("eq_preset")
        val EQ_BANDS = stringPreferencesKey("eq_bands")
        val EQ_PREAMP = floatPreferencesKey("eq_preamp")
        val EQ_CLIPPING_GUARD = booleanPreferencesKey("eq_clipping_guard")
        val EQ_AUTO_GENRE = booleanPreferencesKey("eq_auto_genre")
        val EQ_LOUDNESS_NORM = booleanPreferencesKey("eq_loudness_norm")
        val PROXY_TYPE = stringPreferencesKey("proxy_type")
        val PROXY_HOST = stringPreferencesKey("proxy_host")
        val PROXY_PORT = intPreferencesKey("proxy_port")
        val PROXY_USER = stringPreferencesKey("proxy_user")
        val LAST_TRACK_ID = stringPreferencesKey("last_track_id")
        val LAST_POSITION_MS = longPreferencesKey("last_position_ms")
        val ACTIVE_TG_ACCOUNT = intPreferencesKey("active_tg_account")
        val SHOW_LYRICS_LOCKSCREEN = booleanPreferencesKey("show_lyrics_lockscreen")
        val YT_LOGGED_IN = booleanPreferencesKey("yt_logged_in")
        val TG_FLOOD_WAIT_UNTIL_MS = longPreferencesKey("tg_flood_wait_until_ms")
        val TG_LAST_AUTO_SYNC_MS = longPreferencesKey("tg_last_auto_sync_ms")
        val SLEEP_FADEOUT_ENABLED = booleanPreferencesKey("sleep_fadeout_enabled")
        val SCANNED_FOLDER_URIS = stringSetPreferencesKey("scanned_folder_uris")
        val PERMISSIONS_ONBOARDING_COMPLETED = booleanPreferencesKey("permissions_onboarding_completed")
        val SEARCH_HISTORY_JSON = stringPreferencesKey("search_history_json")
        val SAVED_QUEUE_TRACK_IDS = stringPreferencesKey("saved_queue_track_ids")
        val SAVED_QUEUE_INDEX = intPreferencesKey("saved_queue_index")
        val LAYOUT_CONFIG_JSON = stringPreferencesKey("layout_config_json")
    }

    @Volatile
    private var cachedProxyPassword: String? = null

    @Volatile
    private var cachedSearchHistoryRaw: String? = null

    @Volatile
    private var cachedSearchHistoryList: List<String> = emptyList()

    @Volatile
    private var cachedSavedQueueRaw: String? = null

    @Volatile
    private var cachedSavedQueueIds: List<String> = emptyList()

    @Volatile
    private var cachedLayoutConfigRaw: String? = null

    @Volatile
    private var cachedLayoutConfig: AppLayoutConfig = AppLayoutConfig.DEFAULT

    private fun readProxyPasswordCached(): String {
        return cachedProxyPassword ?: credentialStore.getSecret("proxy_password").also {
            cachedProxyPassword = it
        }
    }

    private fun parseSearchHistoryCached(raw: String?): List<String> {
        if (raw.isNullOrBlank()) {
            cachedSearchHistoryRaw = raw
            cachedSearchHistoryList = emptyList()
            return emptyList()
        }
        if (raw == cachedSearchHistoryRaw) return cachedSearchHistoryList
        return parseSearchHistoryJson(raw).also {
            cachedSearchHistoryRaw = raw
            cachedSearchHistoryList = it
        }
    }

    private fun parseSavedQueueIdsCached(raw: String?): List<String> {
        if (raw.isNullOrBlank()) {
            cachedSavedQueueRaw = raw
            cachedSavedQueueIds = emptyList()
            return emptyList()
        }
        if (raw == cachedSavedQueueRaw) return cachedSavedQueueIds
        return parseQueueIdsJson(raw).also {
            cachedSavedQueueRaw = raw
            cachedSavedQueueIds = it
        }
    }

    private fun parseLayoutConfigCached(raw: String?): AppLayoutConfig {
        if (raw.isNullOrBlank()) {
            cachedLayoutConfigRaw = raw
            cachedLayoutConfig = AppLayoutConfig.DEFAULT
            return AppLayoutConfig.DEFAULT
        }
        if (raw == cachedLayoutConfigRaw) return cachedLayoutConfig
        return AppLayoutConfig.fromJsonString(raw).also {
            cachedLayoutConfigRaw = raw
            cachedLayoutConfig = it
        }
    }

    private val onboardingPrefs by lazy {
        context.getSharedPreferences("music_onboarding_prefs", Context.MODE_PRIVATE)
    }

    fun isPermissionsOnboardingCompletedSync(): Boolean {
        return onboardingPrefs.getBoolean("permissions_onboarding_completed", false)
    }

    fun markPermissionsOnboardingCompletedSync(completed: Boolean = true) {
        onboardingPrefs.edit().putBoolean("permissions_onboarding_completed", completed).apply()
    }

    val preferencesFlow: Flow<UserPreferences> = dataStore.data.map { prefs ->
        val preset = prefs[Keys.EQ_PRESET]?.let {
            runCatching { EqPreset.valueOf(it) }.getOrNull()
        } ?: EqPreset.FLAT
        val bands = prefs[Keys.EQ_BANDS]?.split(",")?.mapNotNull { it.toFloatOrNull() }
            ?.takeIf { it.size == 10 } ?: preset.gainsDb
        val crossfadeSec = (prefs[Keys.CROSSFADE_SEC] ?: 2).coerceIn(0, 12)
        val crossfade = CrossfadeOption.entries.minByOrNull { kotlin.math.abs(it.seconds - crossfadeSec) }
            ?: CrossfadeOption.TWO_SECONDS

        UserPreferences(
            themeMode = prefs[Keys.THEME_MODE]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() }
                ?: ThemeMode.LIQUID_GLASS,
            crossfadeSeconds = crossfadeSec,
            crossfadeOption = crossfade,
            autoPlayNext = prefs[Keys.AUTO_PLAY_NEXT] ?: true,
            includeVoiceMessages = prefs[Keys.INCLUDE_VOICE] ?: false,
            autoSyncTelegram = prefs[Keys.AUTO_SYNC] ?: true,
            preloadNextTrack = prefs[Keys.PRELOAD_NEXT] ?: true,
            cacheLimitBytes = prefs[Keys.CACHE_LIMIT_BYTES] ?: (2L * 1024 * 1024 * 1024),
            safTreeUri = prefs[Keys.SAF_TREE_URI],
            repeatMode = prefs[Keys.REPEAT_MODE]?.let { runCatching { RepeatMode.valueOf(it) }.getOrNull() }
                ?: RepeatMode.OFF,
            shuffleEnabled = prefs[Keys.SHUFFLE_ENABLED] ?: false,
            eqState = EqState(
                enabled = prefs[Keys.EQ_ENABLED] ?: true,
                preset = preset,
                bandGainsDb = bands,
                preampDb = prefs[Keys.EQ_PREAMP] ?: 0f,
                clippingProtection = prefs[Keys.EQ_CLIPPING_GUARD] ?: true,
                autoEqByGenre = prefs[Keys.EQ_AUTO_GENRE] ?: true,
                loudnessNormalization = prefs[Keys.EQ_LOUDNESS_NORM] ?: true
            ),
            proxyConfig = ProxyConfig(
                type = prefs[Keys.PROXY_TYPE]?.let { runCatching { ProxyType.valueOf(it) }.getOrNull() }
                    ?: ProxyType.NONE,
                host = prefs[Keys.PROXY_HOST].orEmpty(),
                port = prefs[Keys.PROXY_PORT] ?: 1080,
                username = prefs[Keys.PROXY_USER].orEmpty(),
                password = readProxyPasswordCached()
            ),
            lastTrackId = prefs[Keys.LAST_TRACK_ID],
            lastPositionMs = prefs[Keys.LAST_POSITION_MS] ?: 0L,
            activeTelegramAccountId = prefs[Keys.ACTIVE_TG_ACCOUNT] ?: 0,
            showLyricsOnLockScreen = prefs[Keys.SHOW_LYRICS_LOCKSCREEN] ?: true,
            isYouTubeLoggedIn = prefs[Keys.YT_LOGGED_IN] ?: false,
            floodWaitUntilEpochMs = prefs[Keys.TG_FLOOD_WAIT_UNTIL_MS] ?: 0L,
            lastTelegramAutoSyncEpochMs = prefs[Keys.TG_LAST_AUTO_SYNC_MS] ?: 0L,
            sleepFadeOutEnabled = prefs[Keys.SLEEP_FADEOUT_ENABLED] ?: true,
            scannedFolderUris = prefs[Keys.SCANNED_FOLDER_URIS] ?: emptySet(),
            hasCompletedPermissionsOnboarding = prefs[Keys.PERMISSIONS_ONBOARDING_COMPLETED]
                ?: isPermissionsOnboardingCompletedSync(),
            searchHistory = parseSearchHistoryCached(prefs[Keys.SEARCH_HISTORY_JSON]),
            savedQueueTrackIds = parseSavedQueueIdsCached(prefs[Keys.SAVED_QUEUE_TRACK_IDS]),
            savedQueueIndex = (prefs[Keys.SAVED_QUEUE_INDEX] ?: 0).coerceAtLeast(0),
            layoutConfig = parseLayoutConfigCached(prefs[Keys.LAYOUT_CONFIG_JSON])
        )
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setCrossfade(option: CrossfadeOption) {
        dataStore.edit { it[Keys.CROSSFADE_SEC] = option.seconds }
    }

    suspend fun setCrossfadeSeconds(seconds: Int) {
        dataStore.edit { it[Keys.CROSSFADE_SEC] = seconds.coerceIn(0, 12) }
    }

    suspend fun setAutoPlayNext(enabled: Boolean) {
        dataStore.edit { it[Keys.AUTO_PLAY_NEXT] = enabled }
    }

    suspend fun setIncludeVoiceMessages(enabled: Boolean) {
        dataStore.edit { it[Keys.INCLUDE_VOICE] = enabled }
    }

    suspend fun setAutoSyncTelegram(enabled: Boolean) {
        dataStore.edit { it[Keys.AUTO_SYNC] = enabled }
    }

    suspend fun setPreloadNextTrack(enabled: Boolean) {
        dataStore.edit { it[Keys.PRELOAD_NEXT] = enabled }
    }

    suspend fun setCacheLimitBytes(bytes: Long) {
        dataStore.edit { it[Keys.CACHE_LIMIT_BYTES] = bytes }
    }

    suspend fun setSafTreeUri(uri: String?) {
        dataStore.edit {
            if (uri == null) it.remove(Keys.SAF_TREE_URI) else it[Keys.SAF_TREE_URI] = uri
        }
    }

    suspend fun setRepeatAndShuffle(repeatMode: RepeatMode, shuffle: Boolean) {
        dataStore.edit {
            it[Keys.REPEAT_MODE] = repeatMode.name
            it[Keys.SHUFFLE_ENABLED] = shuffle
        }
    }

    suspend fun saveEqState(eq: EqState) {
        dataStore.edit {
            it[Keys.EQ_ENABLED] = eq.enabled
            it[Keys.EQ_PRESET] = eq.preset.name
            it[Keys.EQ_BANDS] = eq.bandGainsDb.joinToString(",")
            it[Keys.EQ_PREAMP] = eq.preampDb
            it[Keys.EQ_CLIPPING_GUARD] = eq.clippingProtection
            it[Keys.EQ_AUTO_GENRE] = eq.autoEqByGenre
            it[Keys.EQ_LOUDNESS_NORM] = eq.loudnessNormalization
        }
    }

    suspend fun saveProxyConfig(config: ProxyConfig) {
        credentialStore.putSecret("proxy_password", config.password)
        cachedProxyPassword = config.password
        dataStore.edit {
            it[Keys.PROXY_TYPE] = config.type.name
            it[Keys.PROXY_HOST] = config.host
            it[Keys.PROXY_PORT] = config.port
            it[Keys.PROXY_USER] = config.username
        }
    }

    suspend fun savePlaybackCheckpoint(trackId: String?, positionMs: Long) {
        dataStore.edit {
            if (trackId != null) it[Keys.LAST_TRACK_ID] = trackId
            it[Keys.LAST_POSITION_MS] = positionMs
        }
    }

    suspend fun setActiveTelegramAccount(accountId: Int) {
        dataStore.edit { it[Keys.ACTIVE_TG_ACCOUNT] = accountId }
    }

    suspend fun setShowLyricsOnLockScreen(enabled: Boolean) {
        dataStore.edit { it[Keys.SHOW_LYRICS_LOCKSCREEN] = enabled }
    }

    suspend fun setYouTubeLoggedIn(loggedIn: Boolean) {
        dataStore.edit { it[Keys.YT_LOGGED_IN] = loggedIn }
    }

    suspend fun setTelegramFloodWaitUntil(untilEpochMs: Long) {
        dataStore.edit { it[Keys.TG_FLOOD_WAIT_UNTIL_MS] = untilEpochMs }
    }

    suspend fun setLastTelegramAutoSyncEpochMs(epochMs: Long) {
        dataStore.edit { it[Keys.TG_LAST_AUTO_SYNC_MS] = epochMs }
    }

    suspend fun setSleepFadeOutEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.SLEEP_FADEOUT_ENABLED] = enabled }
    }

    suspend fun addScannedFolderUri(uri: String) {
        dataStore.edit { prefs ->
            val current = prefs[Keys.SCANNED_FOLDER_URIS] ?: emptySet()
            prefs[Keys.SCANNED_FOLDER_URIS] = current + uri
        }
    }

    suspend fun removeScannedFolderUri(uri: String) {
        dataStore.edit { prefs ->
            val current = prefs[Keys.SCANNED_FOLDER_URIS] ?: emptySet()
            prefs[Keys.SCANNED_FOLDER_URIS] = current - uri
        }
    }

    suspend fun setPermissionsOnboardingCompleted(completed: Boolean) {
        markPermissionsOnboardingCompletedSync(completed)
        dataStore.edit {
            it[Keys.PERMISSIONS_ONBOARDING_COMPLETED] = completed
        }
    }

    suspend fun recordSearchQuery(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        dataStore.edit { prefs ->
            val current = parseSearchHistoryJson(prefs[Keys.SEARCH_HISTORY_JSON])
            val updated = addSearchHistoryEntry(current, trimmed, MAX_SEARCH_HISTORY)
            prefs[Keys.SEARCH_HISTORY_JSON] = serializeSearchHistoryJson(updated)
        }
    }

    suspend fun removeSearchHistoryItem(query: String) {
        dataStore.edit { prefs ->
            val current = parseSearchHistoryJson(prefs[Keys.SEARCH_HISTORY_JSON])
            val updated = removeSearchHistoryEntry(current, query)
            if (updated.isEmpty()) {
                prefs.remove(Keys.SEARCH_HISTORY_JSON)
            } else {
                prefs[Keys.SEARCH_HISTORY_JSON] = serializeSearchHistoryJson(updated)
            }
        }
    }

    suspend fun clearSearchHistory() {
        dataStore.edit { prefs ->
            prefs.remove(Keys.SEARCH_HISTORY_JSON)
        }
    }

    suspend fun saveQueueSnapshot(trackIds: List<String>, currentIndex: Int) {
        val capped = trackIds.filter { it.isNotBlank() }.take(MAX_SAVED_QUEUE_IDS)
        val safeIdx = if (capped.isEmpty()) 0 else currentIndex.coerceIn(0, capped.lastIndex)
        dataStore.edit { prefs ->
            if (capped.isEmpty()) {
                prefs.remove(Keys.SAVED_QUEUE_TRACK_IDS)
                prefs[Keys.SAVED_QUEUE_INDEX] = 0
            } else {
                prefs[Keys.SAVED_QUEUE_TRACK_IDS] = serializeQueueIdsJson(capped)
                prefs[Keys.SAVED_QUEUE_INDEX] = safeIdx
            }
        }
    }

    suspend fun saveLayoutConfig(config: AppLayoutConfig) {
        val json = config.sanitized().toJsonString()
        dataStore.edit { prefs ->
            prefs[Keys.LAYOUT_CONFIG_JSON] = json
        }
    }

    suspend fun resetLayoutConfig() {
        dataStore.edit { prefs ->
            prefs.remove(Keys.LAYOUT_CONFIG_JSON)
        }
    }

    companion object {
        const val MAX_SEARCH_HISTORY = 20
        const val MAX_SAVED_QUEUE_IDS = 200

        internal fun addSearchHistoryEntry(
            current: List<String>,
            rawQuery: String,
            maxEntries: Int = MAX_SEARCH_HISTORY
        ): List<String> {
            val trimmed = rawQuery.trim()
            if (trimmed.isEmpty()) return current
            val filtered = current.filterNot { it.equals(trimmed, ignoreCase = true) }
            return (listOf(trimmed) + filtered).take(maxEntries)
        }

        internal fun removeSearchHistoryEntry(
            current: List<String>,
            rawQuery: String
        ): List<String> {
            val trimmed = rawQuery.trim()
            if (trimmed.isEmpty()) return current
            return current.filterNot { it.equals(trimmed, ignoreCase = true) }
        }

        internal fun parseSearchHistoryJson(raw: String?): List<String> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = org.json.JSONArray(raw)
                val seen = HashSet<String>()
                buildList {
                    for (i in 0 until arr.length()) {
                        val item = arr.optString(i).trim()
                        if (item.isNotEmpty() && seen.add(item.lowercase())) {
                            add(item)
                        }
                        if (size >= MAX_SEARCH_HISTORY) break
                    }
                }
            }.getOrDefault(emptyList())
        }

        internal fun serializeSearchHistoryJson(entries: List<String>): String {
            val arr = org.json.JSONArray()
            entries.take(MAX_SEARCH_HISTORY).forEach { arr.put(it) }
            return arr.toString()
        }

        internal fun parseQueueIdsJson(raw: String?): List<String> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = org.json.JSONArray(raw)
                buildList {
                    for (i in 0 until arr.length()) {
                        val id = arr.optString(i).trim()
                        if (id.isNotEmpty()) {
                            add(id)
                        }
                        if (size >= MAX_SAVED_QUEUE_IDS) break
                    }
                }
            }.getOrDefault(emptyList())
        }

        internal fun serializeQueueIdsJson(trackIds: List<String>): String {
            val arr = org.json.JSONArray()
            trackIds.filter { it.isNotBlank() }.take(MAX_SAVED_QUEUE_IDS).forEach { arr.put(it) }
            return arr.toString()
        }
    }
}
