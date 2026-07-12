package com.example.banyuapplication.ui.profile

import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.appcompat.app.AppCompatActivity
import com.example.banyuapplication.data.repository.SettingsRepository
import com.example.banyuapplication.data.utils.LocaleHelper
import com.example.banyuapplication.databinding.ActivityTermsOfServiceBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

class TermsOfServiceActivity : AppCompatActivity() {
    companion object {
        private const val TAG = "TermsOfServiceActivity"
    }

    private lateinit var binding: ActivityTermsOfServiceBinding

    override fun attachBaseContext(newBase: Context?) {
        // Apply locale SEBELUM activity dibuat
        super.attachBaseContext(applyLocaleFromSettings(newBase))
    }

    private fun applyLocaleFromSettings(context: Context?): Context? {
        if (context == null) return null

        return try {
            val appContext = context.applicationContext
            val settingsRepository = SettingsRepository(appContext as android.app.Application)

            // Gunakan runBlocking dengan dispatcher IO
            val settings = runBlocking(Dispatchers.IO) {
                settingsRepository.settingsFlow.first()
            }

            val localeCode = when (settings.language) {
                "Bahasa Indonesia" -> "id"
                "English" -> "en"
                else -> "en"
            }

            Log.d(TAG, "Applying locale: $localeCode for language: ${settings.language}")

            // Gunakan LocaleHelper yang sudah ada
            LocaleHelper.setLocale(context, localeCode) ?: context

        } catch (e: Exception) {
            Log.e(TAG, "Error applying locale in attachBaseContext", e)
            context
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTermsOfServiceBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()

        Log.d(TAG, "Activity created with locale: ${resources.configuration.locales[0].language}")
    }

    private fun setupToolbar() {
        binding.toolbar.setNavigationOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        super.onBackPressed()
        finish()
    }
}