package com.privakeyboard.fl.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "privacy_keyboard_settings")

data class AppSettings(
    val federatedEnabled: Boolean = true,
    val localOnly: Boolean = true,
    val chargingWifiOnly: Boolean = true,
    val differentialPrivacy: Boolean = false,
    val autoPeriodicSync: Boolean = true,
    val syncIntervalMinutes: Int = 480,
    val autoSyncOnTypingBurst: Boolean = false,
    val typingSyncWordThreshold: Int = 25,
    val serverUrl: String = "http://10.0.2.2:8000/",
    val authEnabled: Boolean = false,
    val authKeyId: String = "demo-client",
    val authSecret: String = "demo-secret",
    val aggregationProtocol: String = "stream_fedavg_v1",
    val keyboardTheme: String = "ocean",
    val keyboardOverlayImageUri: String = "",
    val appHeaderImageUri: String = "",
)

class SettingsRepository(private val context: Context) {
    private object Keys {
        val federatedEnabled = booleanPreferencesKey("federated_enabled")
        val localOnly = booleanPreferencesKey("local_only")
        val chargingWifiOnly = booleanPreferencesKey("charging_wifi_only")
        val differentialPrivacy = booleanPreferencesKey("differential_privacy")
        val roundIntervalHours = intPreferencesKey("round_interval_hours")
        val autoPeriodicSync = booleanPreferencesKey("auto_periodic_sync")
        val syncIntervalMinutes = intPreferencesKey("sync_interval_minutes")
        val autoSyncOnTypingBurst = booleanPreferencesKey("auto_sync_on_typing_burst")
        val typingSyncWordThreshold = intPreferencesKey("typing_sync_word_threshold")
        val serverUrl = stringPreferencesKey("server_url")
        val authEnabled = booleanPreferencesKey("auth_enabled")
        val authKeyId = stringPreferencesKey("auth_key_id")
        val authSecret = stringPreferencesKey("auth_secret")
        val aggregationProtocol = stringPreferencesKey("aggregation_protocol")
        val keyboardTheme = stringPreferencesKey("keyboard_theme")
        val keyboardOverlayImageUri = stringPreferencesKey("keyboard_overlay_image_uri")
        val appHeaderImageUri = stringPreferencesKey("app_header_image_uri")
    }

    val settingsFlow: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        val legacyHours = (prefs[Keys.roundIntervalHours] ?: 8).coerceIn(1, 24)
        val syncMinutes = (prefs[Keys.syncIntervalMinutes] ?: (legacyHours * 60)).coerceIn(15, 24 * 60)

        AppSettings(
            federatedEnabled = prefs[Keys.federatedEnabled] ?: true,
            localOnly = prefs[Keys.localOnly] ?: true,
            chargingWifiOnly = prefs[Keys.chargingWifiOnly] ?: true,
            differentialPrivacy = prefs[Keys.differentialPrivacy] ?: false,
            autoPeriodicSync = prefs[Keys.autoPeriodicSync] ?: true,
            syncIntervalMinutes = syncMinutes,
            autoSyncOnTypingBurst = prefs[Keys.autoSyncOnTypingBurst] ?: false,
            typingSyncWordThreshold = (prefs[Keys.typingSyncWordThreshold] ?: 25).coerceIn(5, 200),
            serverUrl = normalizeServerUrl(prefs[Keys.serverUrl] ?: "http://10.0.2.2:8000/"),
            authEnabled = prefs[Keys.authEnabled] ?: false,
            authKeyId = (prefs[Keys.authKeyId] ?: "demo-client").trim().ifBlank { "demo-client" },
            authSecret = (prefs[Keys.authSecret] ?: "demo-secret").trim().ifBlank { "demo-secret" },
            aggregationProtocol = normalizeAggregationProtocol(
                prefs[Keys.aggregationProtocol] ?: "stream_fedavg_v1",
            ),
            keyboardTheme = normalizeTheme(prefs[Keys.keyboardTheme] ?: "ocean"),
            keyboardOverlayImageUri = prefs[Keys.keyboardOverlayImageUri] ?: "",
            appHeaderImageUri = prefs[Keys.appHeaderImageUri] ?: "",
        )
    }

    suspend fun getSettings(): AppSettings = settingsFlow.first()

    suspend fun save(settings: AppSettings) {
        context.dataStore.edit { prefs ->
            prefs[Keys.federatedEnabled] = settings.federatedEnabled
            prefs[Keys.localOnly] = settings.localOnly
            prefs[Keys.chargingWifiOnly] = settings.chargingWifiOnly
            prefs[Keys.differentialPrivacy] = settings.differentialPrivacy
            prefs[Keys.autoPeriodicSync] = settings.autoPeriodicSync
            prefs[Keys.syncIntervalMinutes] = settings.syncIntervalMinutes.coerceIn(15, 24 * 60)
            prefs[Keys.autoSyncOnTypingBurst] = settings.autoSyncOnTypingBurst
            prefs[Keys.typingSyncWordThreshold] = settings.typingSyncWordThreshold.coerceIn(5, 200)
            prefs[Keys.roundIntervalHours] = (settings.syncIntervalMinutes / 60).coerceIn(1, 24)
            prefs[Keys.serverUrl] = normalizeServerUrl(settings.serverUrl)
            prefs[Keys.authEnabled] = settings.authEnabled
            prefs[Keys.authKeyId] = settings.authKeyId.trim().ifBlank { "demo-client" }
            prefs[Keys.authSecret] = settings.authSecret.trim().ifBlank { "demo-secret" }
            prefs[Keys.aggregationProtocol] = normalizeAggregationProtocol(settings.aggregationProtocol)
            prefs[Keys.keyboardTheme] = normalizeTheme(settings.keyboardTheme)
            prefs[Keys.keyboardOverlayImageUri] = settings.keyboardOverlayImageUri.trim()
            prefs[Keys.appHeaderImageUri] = settings.appHeaderImageUri.trim()
        }
    }

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        val current = getSettings()
        save(transform(current))
    }

    private fun normalizeServerUrl(url: String): String {
        val trimmed = url.trim().ifBlank { "http://10.0.2.2:8000/" }
        return if (trimmed.endsWith('/')) trimmed else "$trimmed/"
    }

    private fun normalizeTheme(value: String): String {
        return when (value.trim().lowercase()) {
            "sunset", "mint", "ocean" -> value.trim().lowercase()
            else -> "ocean"
        }
    }

    private fun normalizeAggregationProtocol(value: String): String {
        return when (value.trim().lowercase()) {
            "secure_batch_v1", "stream_fedavg_v1" -> value.trim().lowercase()
            else -> "stream_fedavg_v1"
        }
    }
}
