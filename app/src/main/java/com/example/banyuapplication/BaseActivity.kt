package com.example.banyuapplication

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.example.banyuapplication.data.utils.LocaleHelper

open class BaseActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: Context) {
        // Get saved language preference
        val prefs = newBase.getSharedPreferences("banyu_settings", Context.MODE_PRIVATE)
        val language = prefs.getString("language", "English") ?: "English"
        val locale = when (language) {
            "Bahasa Indonesia" -> "id"
            else -> "en"
        }

        // Apply the locale
        val context = LocaleHelper.setLocale(newBase, locale)
        super.attachBaseContext(context ?: newBase)
    }

    override fun applyOverrideConfiguration(overrideConfiguration: Configuration?) {
        // Ensure the language configuration is applied before super.applyOverrideConfiguration
        if (overrideConfiguration != null) {
            val uiMode = overrideConfiguration.uiMode
            overrideConfiguration.setTo(baseContext.resources.configuration)
            overrideConfiguration.uiMode = uiMode
        }
        super.applyOverrideConfiguration(overrideConfiguration)
    }
}