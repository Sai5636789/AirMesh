package com.airmesh.data.repositories

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.airmesh.core.designsystem.ThemePreference
import com.airmesh.domain.repositories.SettingsRepository
import com.airmesh.domain.repositories.UserSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "airmesh_settings"
)

/**
 * DataStore-backed settings. Only user preferences live here — cryptographic
 * material belongs in the Android Keystore, never in DataStore.
 */
@Singleton
class DataStoreSettingsRepository @Inject constructor(
    @ApplicationContext context: Context,
) : SettingsRepository {

    private val dataStore = context.settingsDataStore

    override val settings: Flow<UserSettings> = dataStore.data.map { prefs ->
        UserSettings(
            displayName = prefs[Keys.DISPLAY_NAME] ?: "",
            theme = prefs[Keys.THEME]
                ?.let { runCatching { ThemePreference.valueOf(it) }.getOrNull() }
                ?: ThemePreference.DARK,
            notificationsEnabled = prefs[Keys.NOTIFICATIONS] ?: true,
            discoveryEnabled = prefs[Keys.DISCOVERY] ?: true,
            saveToDownloads = prefs[Keys.SAVE_TO_DOWNLOADS] ?: true,
        )
    }

    override suspend fun setDisplayName(name: String) {
        dataStore.edit { it[Keys.DISPLAY_NAME] = name }
    }

    override suspend fun setTheme(theme: ThemePreference) {
        dataStore.edit { it[Keys.THEME] = theme.name }
    }

    override suspend fun setNotificationsEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.NOTIFICATIONS] = enabled }
    }

    override suspend fun setDiscoveryEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.DISCOVERY] = enabled }
    }

    override suspend fun setSaveToDownloads(enabled: Boolean) {
        dataStore.edit { it[Keys.SAVE_TO_DOWNLOADS] = enabled }
    }

    private object Keys {
        val DISPLAY_NAME = stringPreferencesKey("display_name")
        val THEME = stringPreferencesKey("theme")
        val NOTIFICATIONS = booleanPreferencesKey("notifications_enabled")
        val DISCOVERY = booleanPreferencesKey("discovery_enabled")
        val SAVE_TO_DOWNLOADS = booleanPreferencesKey("save_to_downloads")
    }
}
