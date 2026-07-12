package com.example.banyuapplication.data.utils

import android.content.Context
import android.content.SharedPreferences

/**
 * Utility class for handling device filter preferences
 */
object DeviceFilterUtils {
    // Filter constants
    const val FILTER_ALL = 0
    const val FILTER_ONLINE = 1
    const val FILTER_OFFLINE = 2

    private const val PREF_NAME = "device_filter_prefs"
    private const val KEY_FILTER_TYPE = "filter_type"

    /**
     * Get the saved filter type from SharedPreferences
     */
    fun getFilterType(context: Context): Int {
        val prefs = getPreferences(context)
        return prefs.getInt(KEY_FILTER_TYPE, FILTER_ALL)
    }

    /**
     * Save the filter type to SharedPreferences
     */
    fun saveFilterType(context: Context, filterType: Int) {
        val prefs = getPreferences(context)
        prefs.edit().putInt(KEY_FILTER_TYPE, filterType).apply()
    }

    /**
     * Get filter name based on filter type constant
     */
    fun getFilterName(filterType: Int): String {
        return when (filterType) {
            FILTER_ONLINE -> "Online Devices"
            FILTER_OFFLINE -> "Offline Devices"
            else -> "All Devices"
        }
    }

    private fun getPreferences(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    }
}