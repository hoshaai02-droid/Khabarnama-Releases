package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.AppThemeMode
import com.example.data.model.ReaderFontSize
import com.example.data.model.UserPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "khabarnama_prefs")

class UserPreferencesRepository(private val context: Context) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val READER_FONT_SIZE = stringPreferencesKey("reader_font_size")
        val DISABLED_SOURCES = stringSetPreferencesKey("disabled_sources")
    }

    val preferencesFlow: Flow<UserPreferences> = context.dataStore.data.map { prefs ->
        val themeName = prefs[Keys.THEME_MODE] ?: AppThemeMode.DARK.name
        val fontSizeName = prefs[Keys.READER_FONT_SIZE] ?: ReaderFontSize.MEDIUM.name
        val disabled = prefs[Keys.DISABLED_SOURCES] ?: emptySet()

        UserPreferences(
            themeMode = AppThemeMode.entries.firstOrNull { it.name == themeName } ?: AppThemeMode.DARK,
            readerFontSize = ReaderFontSize.entries.firstOrNull { it.name == fontSizeName } ?: ReaderFontSize.MEDIUM,
            disabledSourceIds = disabled
        )
    }

    suspend fun setThemeMode(mode: AppThemeMode) {
        context.dataStore.edit { prefs ->
            prefs[Keys.THEME_MODE] = mode.name
        }
    }

    suspend fun setReaderFontSize(size: ReaderFontSize) {
        context.dataStore.edit { prefs ->
            prefs[Keys.READER_FONT_SIZE] = size.name
        }
    }

    suspend fun toggleSourceEnabled(sourceId: String, enabled: Boolean) {
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.DISABLED_SOURCES]?.toMutableSet() ?: mutableSetOf()
            if (enabled) {
                current.remove(sourceId)
            } else {
                current.add(sourceId)
            }
            prefs[Keys.DISABLED_SOURCES] = current
        }
    }
}
