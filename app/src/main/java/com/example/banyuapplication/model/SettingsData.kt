package com.example.banyuapplication.model

data class SettingsData(
    val language: String = "English",
    val notificationsEnabled: Boolean = true,
    val darkModeEnabled: Boolean = false
)