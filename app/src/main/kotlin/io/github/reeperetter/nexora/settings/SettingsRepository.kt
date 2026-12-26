package io.github.reeperetter.nexora.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.nexora.core.appearance.AppearanceSettings
import dev.nexora.core.browser.BrowserSettings
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

/** Один DataStore на весь процес: делегат має бути оголошений на верхньому рівні файлу. */
private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/**
 * Зберігає налаштування вигляду файлового браузера (розділ 3.3 ТЗ: налаштування живуть лише в DataStore).
 * Пошкоджений або відсутній файл не ламає застосунок: повертаються типові значення.
 */
@Singleton
class SettingsRepository @Inject constructor(@ApplicationContext private val context: Context) {

    val settings: Flow<BrowserSettings> = context.settingsDataStore.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { it.toSettings() }

    val appearance: Flow<AppearanceSettings> = context.settingsDataStore.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { it.toAppearance() }

    /** Атомарно змінює налаштування вигляду застосунку: тема, кольори з шпалер, чорний фон. */
    suspend fun updateAppearance(transform: (AppearanceSettings) -> AppearanceSettings) {
        context.settingsDataStore.edit { preferences ->
            val next = transform(preferences.toAppearance())
            preferences[THEME_MODE] = next.themeMode.name
            preferences[DYNAMIC_COLOR] = next.dynamicColor
            preferences[AMOLED_BLACK] = next.amoledBlack
        }
    }

    /** Атомарно змінює налаштування: [transform] отримує поточні значення й повертає нові. */
    suspend fun update(transform: (BrowserSettings) -> BrowserSettings) {
        context.settingsDataStore.edit { preferences ->
            val next = transform(preferences.toSettings())
            preferences[SORT_KEY] = next.sort.key.name
            preferences[SORT_ASCENDING] = next.sort.ascending
            preferences[FOLDERS_FIRST] = next.sort.foldersFirst
            preferences[SHOW_HIDDEN] = next.showHidden
            preferences[GRID_MODE] = next.gridMode
        }
    }

    private fun Preferences.toSettings() = BrowserSettings.restore(
        sortKey = this[SORT_KEY],
        ascending = this[SORT_ASCENDING],
        foldersFirst = this[FOLDERS_FIRST],
        showHidden = this[SHOW_HIDDEN],
        gridMode = this[GRID_MODE],
    )

    private fun Preferences.toAppearance() = AppearanceSettings.restore(
        themeMode = this[THEME_MODE],
        dynamicColor = this[DYNAMIC_COLOR],
        amoledBlack = this[AMOLED_BLACK],
    )

    private companion object {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val AMOLED_BLACK = booleanPreferencesKey("amoled_black")

        val SORT_KEY = stringPreferencesKey("sort_key")
        val SORT_ASCENDING = booleanPreferencesKey("sort_ascending")
        val FOLDERS_FIRST = booleanPreferencesKey("folders_first")
        val SHOW_HIDDEN = booleanPreferencesKey("show_hidden")
        val GRID_MODE = booleanPreferencesKey("grid_mode")
    }
}
