package com.example.banyuapplication.model

data class DeviceConfig(
    val deviceId: String = "",
    val apMode: APModeConfig? = null
)

data class APModeConfig(
    val ip: String = "",
    val ssid: String = "",
    val password: String = ""
)
