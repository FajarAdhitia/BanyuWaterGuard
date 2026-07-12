package com.example.banyuapplication.model

import android.content.Context
import com.example.banyuapplication.R
import com.google.firebase.database.Exclude
import com.google.firebase.database.IgnoreExtraProperties
import java.util.Date

@IgnoreExtraProperties
data class Notification(
    var id: String = "",
    val deviceId: String = "",
    val deviceName: String = "",
    val parameter: String = "",
    val value: Float = 0f,
    val minThreshold: Float = 0f,
    val maxThreshold: Float = 0f,
    val alertId: String = "",
    val timestamp: Date? = Date(),
    val read: Boolean = false,
    val dismissed: Boolean = false
) {
    // Get notification title untuk tampilan
    @Exclude
    fun getDisplayTitle(context: Context): String {
        return when (parameter.lowercase()) {
            "temperature" -> context.getString(R.string.water_temperature)
            "ph" -> context.getString(R.string.water_ph)
            "tds" -> context.getString(R.string.water_tds)
            else -> parameter
        }
    }

    // Get notification message untuk tampilan
    @Exclude
    fun getDisplayMessage(context: Context): String {
        return when {
            value < minThreshold -> {
                when (parameter.lowercase()) {
                    "temperature" -> context.getString(R.string.temperature_too_low_message, value)
                    "ph" -> context.getString(R.string.ph_too_low_message, value)
                    "tds" -> context.getString(R.string.tds_too_low_message, value.toInt())
                    else -> context.getString(R.string.parameter_too_low_message, parameter, value)
                }
            }
            value > maxThreshold -> {
                when (parameter.lowercase()) {
                    "temperature" -> context.getString(R.string.temperature_too_high_message, value)
                    "ph" -> context.getString(R.string.ph_too_high_message, value)
                    "tds" -> context.getString(R.string.tds_too_high_message, value.toInt())
                    else -> context.getString(R.string.parameter_too_high_message, parameter, value)
                }
            }
            else -> {
                when (parameter.lowercase()) {
                    "temperature" -> context.getString(R.string.temperature_normal_message, value)
                    "ph" -> context.getString(R.string.ph_normal_message, value)
                    "tds" -> context.getString(R.string.tds_normal_message, value.toInt())
                    else -> context.getString(R.string.parameter_normal_message, parameter, value)
                }
            }
        }
    }

    // Get icon berdasarkan parameter
    @Exclude
    fun getParameterIcon(): Int {
        return when (parameter.lowercase()) {
            "temperature" -> R.drawable.ic_temperature
            "ph" -> R.drawable.ph_icon
            "tds" -> R.drawable.ic_tds
            else -> R.drawable.ic_notifications
        }
    }


    @Exclude
    fun getFormattedValue(context: Context): String {
        return when (parameter.lowercase()) {
            "temperature" -> context.getString(R.string.temperature_value_format, value)
            "ph" -> context.getString(R.string.ph_value_format, value)
            "tds" -> context.getString(R.string.tds_value_format, value.toInt())
            else -> "$value"
        }
    }

    @Exclude
    fun getStatusText(context: Context): String {
        return when {
            value < minThreshold -> context.getString(R.string.status_too_low)
            value > maxThreshold -> context.getString(R.string.status_too_high)
            else -> context.getString(R.string.status_normal)
        }
    }
}