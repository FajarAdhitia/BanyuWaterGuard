package com.example.banyuapplication.model

data class Prediction(
    val deviceId: String = "",
    val predictedTemperature: Float = 0f,
    val predictedPH: Float? = null,
    val predictedTDS: Int? = null,
    val timestamp: Long = 0,
    val accuracy: Float = 0f
)
