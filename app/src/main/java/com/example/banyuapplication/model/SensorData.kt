package com.example.banyuapplication.model

data class SensorData(
    val deviceId: String = "",
    val temperature: Float = 0f,
    val pH: Float? = null,
    val tds: Int? = null,
    val timestamp: Long = 0,
    val deviceName: String = "",
    val location: String = ""
)
