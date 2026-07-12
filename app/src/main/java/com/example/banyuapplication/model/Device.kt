package com.example.banyuapplication.model

data class Device(
    val id: String = "",
    val deviceName: String = "",
    val location: String = "",
    val isOnline: Boolean = false,
    val lastUpdated: Long = 0
)
