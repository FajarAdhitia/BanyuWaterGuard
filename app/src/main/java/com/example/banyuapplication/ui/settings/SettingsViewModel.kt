package com.example.banyuapplication.ui.settings

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.banyuapplication.R
import com.example.banyuapplication.data.repository.SettingsRepository
import com.example.banyuapplication.data.utils.LocaleHelper
import com.example.banyuapplication.model.SettingsData
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class SettingsViewModel(application: android.app.Application) : AndroidViewModel(application) {
    private val TAG = "SettingsViewModel"
    private val context = getApplication<android.app.Application>()

    private val settingsRepository = SettingsRepository(application)

    // Settings data
    private val _settings = MutableStateFlow<SettingsData?>(null)
    val settings: StateFlow<SettingsData?> = _settings.asStateFlow()

    // Loading state
    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    // Error state using sealed class (similar to HomeViewModel and NotificationViewModel)
    sealed class Message {
        data class ResourceString(@StringRes val resId: Int, val args: List<Any> = emptyList()) : Message()
        data class PlainString(val message: String) : Message()
    }

    private val _error = MutableStateFlow<Message?>(null)
    val error: StateFlow<Message?> = _error.asStateFlow()

    // Success messages using sealed class
    private val _successMessage = MutableStateFlow<Message?>(null)
    val successMessage: StateFlow<Message?> = _successMessage.asStateFlow()

    // Language change success state
    private val _languageChangeSuccess = MutableStateFlow(false)
    val languageChangeSuccess: StateFlow<Boolean> = _languageChangeSuccess.asStateFlow()

    // Notification change success state
    private val _notificationChangeSuccess = MutableStateFlow<Boolean?>(null)
    val notificationChangeSuccess: StateFlow<Boolean?> = _notificationChangeSuccess.asStateFlow()

    // Dark mode change success state
    private val _darkModeChangeSuccess = MutableStateFlow(false)
    val darkModeChangeSuccess: StateFlow<Boolean> = _darkModeChangeSuccess.asStateFlow()

    // Navigasi kembali flag - untuk digunakan oleh Activity
    private val _shouldNavigateToSettings = MutableStateFlow(false)
    val shouldNavigateToSettings: StateFlow<Boolean> = _shouldNavigateToSettings.asStateFlow()

    // Flag untuk menyimpan halaman aktif sebelum recreate
    private val _lastActiveFragment = MutableStateFlow<String?>(null)
    val lastActiveFragment: StateFlow<String?> = _lastActiveFragment.asStateFlow()

    // Helper functions for messages
    private fun setError(@StringRes resId: Int, vararg args: Any) {
        _error.value = Message.ResourceString(resId, args.toList())
    }

    private fun setError(message: String) {
        _error.value = Message.PlainString(message)
    }

    private fun setSuccessMessage(@StringRes resId: Int, vararg args: Any) {
        _successMessage.value = Message.ResourceString(resId, args.toList())
    }

    private fun setSuccessMessage(message: String) {
        _successMessage.value = Message.PlainString(message)
    }

    fun clearError() {
        _error.value = null
    }

    fun clearSuccessMessage() {
        _successMessage.value = null
    }

    // Initialize ViewModel
    init {
        refreshSettings()
    }

    // Refresh settings data
    fun refreshSettings() {
        viewModelScope.launch {
            try {
                _isLoading.value = true
                clearError()

                settingsRepository.settingsFlow.collect { settingsData ->
                    _settings.value = settingsData
                    _isLoading.value = false
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // JANGAN tampilkan error untuk cancellation - ini normal
                Log.d(TAG, "Settings loading was cancelled")
                _isLoading.value = false
                // HAPUS baris yang set error untuk CancellationException
            } catch (e: Exception) {
                Log.e(TAG, "Error loading settings", e)
                setError(R.string.error_loading_settings, e.message ?: "")
                _isLoading.value = false
            }
        }
    }

    // Buka pengaturan notifikasi sistem
    fun openAppNotificationSettings() {
        try {
            // Intent untuk membuka pengaturan notifikasi aplikasi
            val intent = when {
                // Untuk Android 8.0+
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> {
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    }
                }
                // Untuk Android 5.0-7.1
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP -> {
                    Intent("android.settings.APP_NOTIFICATION_SETTINGS").apply {
                        putExtra("app_package", context.packageName)
                        putExtra("app_uid", context.applicationInfo.uid)
                    }
                }
                // Untuk Android di bawah 5.0
                else -> {
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:${context.packageName}")
                    }
                }
            }

            // Tambahkan flag agar intent dibuka di task baru
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

            // Buka pengaturan
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Error opening notification settings: ${e.message}")
            setError(R.string.error_notification_settings, e.message ?: "")
        }
    }

    // Reset notification change success flag
    fun resetNotificationChangeSuccess() {
        _notificationChangeSuccess.value = null
    }

    // Update dark mode settings
    fun updateDarkModeSettings(enabled: Boolean) {
        viewModelScope.launch {
            try {
                // Simpan fragment saat ini sebelum recreate
                _lastActiveFragment.value = "settings"

                // Update repository
                settingsRepository.updateDarkMode(enabled)

                // Set flag untuk navigasi kembali ke settings
                _shouldNavigateToSettings.value = true

                // Apply theme change dengan delay yang cukup
                val nightMode = if (enabled) {
                    AppCompatDelegate.MODE_NIGHT_YES
                } else {
                    AppCompatDelegate.MODE_NIGHT_NO
                }

                // Gunakan Handler untuk memberikan waktu sistem menyiapkan perubahan tema
                Handler(Looper.getMainLooper()).postDelayed({
                    // Apply the theme change
                    AppCompatDelegate.setDefaultNightMode(nightMode)

                    // Signal dark mode change success
                    _darkModeChangeSuccess.value = true
                }, 100)
            } catch (e: Exception) {
                Log.e(TAG, "Error updating dark mode", e)
                setError(R.string.error_dark_mode_settings, e.message ?: "")
            }
        }
    }

    // Reset dark mode change success flag
    fun resetDarkModeChangeSuccess() {
        _darkModeChangeSuccess.value = false
    }

    // Reset navigation flag
    fun resetNavigateToSettings() {
        _shouldNavigateToSettings.value = false
    }

    // Reset last active fragment
    fun resetLastActiveFragment() {
        _lastActiveFragment.value = null
    }

    // Show language selector
    fun showLanguageSelector(context: Context) {
        // Get the proper language options based on current locale
        val currentLocale = context.resources.configuration.locales[0].language

        // Get language names in current locale
        val languages = arrayOf(
            context.getString(R.string.english),
            context.getString(R.string.bahasa_indonesia)
        )

        val currentSettings = _settings.value ?: SettingsData()

        // Convert stored value to display value if needed
        val currentLangDisplay = getCurrentLanguageDisplay(currentSettings.language, context)
        var selectedLanguageIndex = languages.indexOf(currentLangDisplay)

        if (selectedLanguageIndex < 0) selectedLanguageIndex = 0

        AlertDialog.Builder(context)
            .setTitle(context.getString(R.string.select_language))
            .setSingleChoiceItems(languages, selectedLanguageIndex) { _, which ->
                selectedLanguageIndex = which
            }
            .setPositiveButton(context.getString(R.string.ok)) { dialog, _ ->
                if (selectedLanguageIndex >= 0 && selectedLanguageIndex < languages.size) {
                    // Perlu menerjemahkan nama tampilan ke nilai penyimpanan
                    val languageValue = if (languages[selectedLanguageIndex] == context.getString(R.string.bahasa_indonesia)) {
                        "Bahasa Indonesia"
                    } else {
                        "English"
                    }

                    updateLanguage(context, languageValue)
                }
                dialog.dismiss()
            }
            .setNegativeButton(context.getString(R.string.cancel)) { dialog, _ ->
                dialog.dismiss()
            }
            .show()
    }

    // Helper untuk mendapatkan tampilan bahasa berdasarkan nilai yang disimpan
    private fun getCurrentLanguageDisplay(storedLanguage: String, context: Context): String {
        return when (storedLanguage) {
            "Bahasa Indonesia" -> context.getString(R.string.bahasa_indonesia)
            else -> context.getString(R.string.english)
        }
    }

    private fun updateLanguage(context: Context, language: String) {
        viewModelScope.launch {
            try {
                // Simpan fragment saat ini sebelum recreate
                _lastActiveFragment.value = "settings"

                // Reset error state
                clearError()

                // Update language in repository
                settingsRepository.updateLanguage(language)

                // Set flag untuk navigasi kembali ke settings
                _shouldNavigateToSettings.value = true

                // Apply language change
                val locale = when (language) {
                    "Bahasa Indonesia" -> "id"
                    else -> "en"
                }
                LocaleHelper.setLocale(context, locale)

                // Set language change success flag
                _languageChangeSuccess.value = true


//                setSuccessMessage(R.string.language_changed_success)

                // Recreate activity
                if (context is Activity) {
                    context.recreate()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error updating language", e)
                setError(R.string.error_language_update, e.message ?: "")
                _languageChangeSuccess.value = false
            }
        }
    }

    // Reset language change success flag
    fun resetLanguageChangeSuccess() {
        _languageChangeSuccess.value = false
    }
}