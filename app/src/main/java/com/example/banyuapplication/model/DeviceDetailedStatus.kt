package com.example.banyuapplication.model

data class DeviceDetailedStatus(
    val isOnline: Boolean = false,
    val isInMaintenanceMode: Boolean = false,
    val isRestarting: Boolean = false,
    val lastSeen: Long = 0L,
    val wifiConnected: Boolean = false,
    val signalStrength: Int = -100
)
