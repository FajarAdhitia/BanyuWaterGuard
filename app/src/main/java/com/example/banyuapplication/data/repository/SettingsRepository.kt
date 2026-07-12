package com.example.banyuapplication.data.repository

import android.content.Context
import android.content.SharedPreferences
import com.example.banyuapplication.model.SettingsData
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class SettingsRepository(context: Context) {
    private val PREFS_NAME = "banyu_settings"
    private val KEY_LANGUAGE = "language"
    private val KEY_NOTIFICATIONS = "notifications_enabled"
    private val KEY_DARK_MODE = "dark_mode_enabled"

    private val sharedPreferences: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _settingsFlow = MutableStateFlow(loadSettings())
    val settingsFlow: Flow<SettingsData> = _settingsFlow.asStateFlow()

    private fun loadSettings(): SettingsData {
        return SettingsData(
            language = sharedPreferences.getString(KEY_LANGUAGE, "English") ?: "English",
            notificationsEnabled = sharedPreferences.getBoolean(KEY_NOTIFICATIONS, true),
            darkModeEnabled = sharedPreferences.getBoolean(KEY_DARK_MODE, false)
        )
    }

    fun saveSettings(settings: SettingsData) {
        sharedPreferences.edit().apply {
            putString(KEY_LANGUAGE, settings.language)
            putBoolean(KEY_NOTIFICATIONS, settings.notificationsEnabled)
            putBoolean(KEY_DARK_MODE, settings.darkModeEnabled)
            apply()
        }

        // Update the flow
        _settingsFlow.value = settings
    }

    fun updateLanguage(language: String) {
        val currentSettings = _settingsFlow.value
        val newSettings = currentSettings.copy(language = language)
        saveSettings(newSettings)
    }

    fun updateNotifications(enabled: Boolean) {
        val currentSettings = _settingsFlow.value
        val newSettings = currentSettings.copy(notificationsEnabled = enabled)
        saveSettings(newSettings)
    }

    fun updateDarkMode(enabled: Boolean) {
        val currentSettings = _settingsFlow.value
        val newSettings = currentSettings.copy(darkModeEnabled = enabled)
        saveSettings(newSettings)
    }
}