package com.example.core.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private object OmnikitDataStoreProvider {
    private val stores = ConcurrentHashMap<String, DataStore<Preferences>>()

    fun get(context: Context): DataStore<Preferences> {
        val appContext = context.applicationContext ?: context
        val targetFile = appContext.preferencesDataStoreFile("omnikit_prefs")
        return stores.computeIfAbsent(targetFile.absolutePath) {
            PreferenceDataStoreFactory.create(
                produceFile = { targetFile }
            )
        }
    }
}

enum class ThemeMode {
    SYSTEM, LIGHT, DARK
}

enum class AppLanguage(val code: String, val isRtl: Boolean) {
    ENGLISH("en", false),
    URDU("ur", true)
}

data class UserPreferences(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val language: AppLanguage = AppLanguage.ENGLISH,
    val downloadDirectoryUri: String = "",
    val retentionDays: Int = 90,
    val updateManifestUrl: String = "",
    val analyticsBackendUrl: String = "",
    val installId: String = "",
    val cachedRatesJson: String = "",
    val cachedRatesDate: String = "",
    val cachedRatesFetchedAt: Long = 0L,
    val lastNotifiedUpdateVersionCode: Long = 0L,
    val batteryPromptShown: Boolean = false,
    val serverConfigUrl: String = "",
    val customExtractorServerUrl: String = "",
    val cachedServerConfigJson: String = "",
    val autoResumeAfterUpdate: Boolean = true
)

class UserPreferencesRepository(private val context: Context) {

    private val dataStore: DataStore<Preferences> = OmnikitDataStoreProvider.get(context)

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val LANGUAGE = stringPreferencesKey("language_code")
        val DOWNLOAD_DIR_URI = stringPreferencesKey("download_dir_uri")
        val RETENTION_DAYS = intPreferencesKey("retention_days")
        val UPDATE_MANIFEST_URL = stringPreferencesKey("update_manifest_url")
        val ANALYTICS_BACKEND_URL = stringPreferencesKey("analytics_backend_url")
        val INSTALL_ID = stringPreferencesKey("pseudonymous_install_id")
        val CACHED_RATES_JSON = stringPreferencesKey("cached_rates_json")
        val CACHED_RATES_DATE = stringPreferencesKey("cached_rates_date")
        val CACHED_RATES_FETCHED_AT = longPreferencesKey("cached_rates_fetched_at")
        val LAST_NOTIFIED_UPDATE_VERSION = longPreferencesKey("last_notified_update_version")
        val BATTERY_PROMPT_SHOWN = booleanPreferencesKey("battery_prompt_shown")
        val SERVER_CONFIG_URL = stringPreferencesKey("server_config_url")
        val CUSTOM_EXTRACTOR_SERVER_URL = stringPreferencesKey("custom_extractor_server_url")
        val CACHED_SERVER_CONFIG_JSON = stringPreferencesKey("cached_server_config_json")
        val AUTO_RESUME_AFTER_UPDATE = booleanPreferencesKey("auto_resume_after_update")
    }

    val preferencesFlow: Flow<UserPreferences> = dataStore.data.map { prefs ->
        val themeStr = prefs[Keys.THEME_MODE] ?: ThemeMode.DARK.name
        val langStr = prefs[Keys.LANGUAGE] ?: AppLanguage.ENGLISH.code
        UserPreferences(
            themeMode = ThemeMode.entries.firstOrNull { it.name == themeStr } ?: ThemeMode.DARK,
            language = AppLanguage.entries.firstOrNull { it.code == langStr } ?: AppLanguage.ENGLISH,
            downloadDirectoryUri = prefs[Keys.DOWNLOAD_DIR_URI].orEmpty(),
            retentionDays = prefs[Keys.RETENTION_DAYS] ?: 90,
            updateManifestUrl = prefs[Keys.UPDATE_MANIFEST_URL].orEmpty(),
            analyticsBackendUrl = prefs[Keys.ANALYTICS_BACKEND_URL].orEmpty(),
            installId = prefs[Keys.INSTALL_ID].orEmpty(),
            cachedRatesJson = prefs[Keys.CACHED_RATES_JSON].orEmpty(),
            cachedRatesDate = prefs[Keys.CACHED_RATES_DATE].orEmpty(),
            cachedRatesFetchedAt = prefs[Keys.CACHED_RATES_FETCHED_AT] ?: 0L,
            lastNotifiedUpdateVersionCode = prefs[Keys.LAST_NOTIFIED_UPDATE_VERSION] ?: 0L,
            batteryPromptShown = prefs[Keys.BATTERY_PROMPT_SHOWN] ?: false,
            serverConfigUrl = prefs[Keys.SERVER_CONFIG_URL].orEmpty(),
            customExtractorServerUrl = prefs[Keys.CUSTOM_EXTRACTOR_SERVER_URL].orEmpty(),
            cachedServerConfigJson = prefs[Keys.CACHED_SERVER_CONFIG_JSON].orEmpty(),
            autoResumeAfterUpdate = prefs[Keys.AUTO_RESUME_AFTER_UPDATE] ?: true
        )
    }

    suspend fun getOrCreateInstallId(): String {
        val existing = dataStore.data.first()[Keys.INSTALL_ID]
        if (!existing.isNullOrBlank()) return existing
        val generated = "inst-${UUID.randomUUID()}"
        dataStore.edit { it[Keys.INSTALL_ID] = generated }
        return generated
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setLanguage(language: AppLanguage) {
        dataStore.edit { it[Keys.LANGUAGE] = language.code }
    }

    suspend fun setDownloadDirectoryUri(uri: String) {
        dataStore.edit { it[Keys.DOWNLOAD_DIR_URI] = uri }
    }

    suspend fun setRetentionDays(days: Int) {
        dataStore.edit { it[Keys.RETENTION_DAYS] = days.coerceIn(7, 3650) }
    }

    suspend fun setUpdateManifestUrl(url: String) {
        dataStore.edit { it[Keys.UPDATE_MANIFEST_URL] = url.trim() }
    }

    suspend fun setAnalyticsBackendUrl(url: String) {
        dataStore.edit { it[Keys.ANALYTICS_BACKEND_URL] = url.trim() }
    }

    suspend fun saveCachedCurrencyRates(json: String, rateDate: String, fetchedAt: Long) {
        dataStore.edit {
            it[Keys.CACHED_RATES_JSON] = json
            it[Keys.CACHED_RATES_DATE] = rateDate
            it[Keys.CACHED_RATES_FETCHED_AT] = fetchedAt
        }
    }

    suspend fun setLastNotifiedUpdateVersionCode(versionCode: Long) {
        dataStore.edit { it[Keys.LAST_NOTIFIED_UPDATE_VERSION] = versionCode }
    }

    suspend fun setBatteryPromptShown(shown: Boolean) {
        dataStore.edit { it[Keys.BATTERY_PROMPT_SHOWN] = shown }
    }

    suspend fun setServerConfigUrl(url: String) {
        dataStore.edit { it[Keys.SERVER_CONFIG_URL] = url.trim() }
    }

    suspend fun setCustomExtractorServerUrl(url: String) {
        dataStore.edit { it[Keys.CUSTOM_EXTRACTOR_SERVER_URL] = url.trim() }
    }

    suspend fun saveCachedServerConfigJson(json: String) {
        dataStore.edit { it[Keys.CACHED_SERVER_CONFIG_JSON] = json }
    }

    suspend fun setAutoResumeAfterUpdate(enabled: Boolean) {
        dataStore.edit { it[Keys.AUTO_RESUME_AFTER_UPDATE] = enabled }
    }
}
