package com.example.banyuapplication.ui.settings

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.util.Log
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.banyuapplication.R
import com.example.banyuapplication.data.repository.SettingsRepository
import com.example.banyuapplication.data.utils.LocaleHelper
import com.example.banyuapplication.databinding.ActivityAboutAppBinding
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.Locale

class AboutAppActivity : AppCompatActivity() {
    private val TAG = "AboutAppActivity"
    private lateinit var binding: ActivityAboutAppBinding
    private lateinit var settingsRepository: SettingsRepository

    override fun attachBaseContext(newBase: Context?) {
        // Apply locale SEBELUM activity dibuat
        super.attachBaseContext(applyLocaleFromSettings(newBase))
    }

    private fun applyLocaleFromSettings(context: Context?): Context? {
        if (context == null) return null

        return try {
            val settingsRepository = SettingsRepository(context.applicationContext as android.app.Application)

            // Gunakan runBlocking untuk mendapatkan settings secara sinkron
            val settings = runBlocking {
                settingsRepository.settingsFlow.first()
            }

            val localeCode = when (settings.language) {
                "Bahasa Indonesia" -> "id"
                else -> "en"
            }

            Log.d(TAG, "Applying locale: $localeCode for language: ${settings.language}")

            // Gunakan LocaleHelper yang sudah ada
            LocaleHelper.setLocale(context, localeCode) ?: context

        } catch (e: Exception) {
            Log.e(TAG, "Error applying locale in attachBaseContext: ${e.message}")
            context
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        settingsRepository = SettingsRepository(application)
        binding = ActivityAboutAppBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupUI()
        setupListeners()

        Log.d(TAG, "Activity created with locale: ${resources.configuration.locales[0].language}")
    }

    private fun setupUI() {
        // Set app version
        try {
            val packageInfo = packageManager.getPackageInfo(packageName, 0)
            binding.tvAppVersion.text = "Version ${packageInfo.versionName}"
        } catch (e: PackageManager.NameNotFoundException) {
            Log.e(TAG, "Error getting app version", e)
            binding.tvAppVersion.text = "Version 1.0.0"
        }

        // Set texts dengan locale yang sudah benar
        binding.tvAppName.text = getString(R.string.app_name)
        binding.tvAppDescription.text = getString(R.string.app_description)
        binding.tvAppFeatures.text = getString(R.string.app_features)
        binding.tvDeveloper.text = getString(R.string.developer_team)
        binding.tvCopyright.text = getString(R.string.copyright_text)

        // Debug log
        Log.d(TAG, "UI setup - app_name: '${getString(R.string.app_name)}'")
        Log.d(TAG, "UI setup - developer: '${getString(R.string.developer_team)}'")
        Log.d(TAG, "Current locale: ${resources.configuration.locales[0].language}")
    }

    private fun setupListeners() {
        binding.btnBack.setOnClickListener {
            finish()
        }
    }
}