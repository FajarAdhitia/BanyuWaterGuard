package com.example.banyuapplication.data.utils

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.widget.Toast
import androidx.annotation.StringRes
import java.util.Locale

object ToastUtil {

    // Function to ensure we get the correct localized context
    private fun getLocalizedContext(context: Context): Context {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            // Get current locale from system
            val currentLocale = getCurrentLocale(context)

            // Create a new configuration with the current locale
            val config = Configuration(context.resources.configuration)
            config.setLocale(currentLocale)

            // Create a new context with this configuration
            context.createConfigurationContext(config)
        } else {
            // For older versions, just return the context as is
            context
        }
    }

    // Function to get current app locale
    private fun getCurrentLocale(context: Context): Locale {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            context.resources.configuration.locales[0]
        } else {
            @Suppress("DEPRECATION")
            context.resources.configuration.locale
        }
    }

    // Toast dengan resource ID string (untuk multi-bahasa)
    fun show(context: Context, @StringRes messageResId: Int, duration: Int = Toast.LENGTH_SHORT) {
        try {
            // Always get fresh localized context
            val localizedContext = getLocalizedContext(context)

            // Get the string from the properly localized context
            val message = localizedContext.getString(messageResId)

            // Create toast using the original context but with the properly localized string
            Toast.makeText(context, message, duration).show()
        } catch (e: Exception) {
            // Fallback to original implementation if anything goes wrong
            Toast.makeText(context, context.getString(messageResId), duration).show()
        }
    }

    // VERSI 1: Sederhana tanpa duration (DIREKOMENDASIKAN)
    // Toast dengan resource ID dan parameter format
    fun show(context: Context, @StringRes messageResId: Int, vararg args: Any) {
        try {
            // Always get fresh localized context
            val localizedContext = getLocalizedContext(context)

            // Get the string from the properly localized context
            val message = localizedContext.getString(messageResId, *args)

            // Create toast using the original context but with the properly localized string
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            // Fallback to original implementation if anything goes wrong
            val message = context.getString(messageResId, *args)
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    // Toast dengan string yang sudah jadi (gunakan dengan hati-hati)
    fun show(context: Context, message: String, duration: Int = Toast.LENGTH_SHORT) {
        Toast.makeText(context, message, duration).show()
    }
}
