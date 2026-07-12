package com.example.banyuapplication.service

import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.banyuapplication.MainActivity
import com.example.banyuapplication.R
import com.example.banyuapplication.data.repository.DeviceRepository
import com.example.banyuapplication.data.repository.NotificationRepository
import com.example.banyuapplication.data.repository.UserRepository
import com.example.banyuapplication.data.utils.ServiceNotificationManager
import com.example.banyuapplication.model.Notification
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.util.*

class AlertMonitorService : Service() {
    companion object {
        private const val TAG = "AlertMonitorService"
        private const val NOTIFICATION_CHANNEL_ID = "water_quality_alerts"
        private val FOREGROUND_SERVICE_ID = ServiceNotificationManager.SHARED_FOREGROUND_SERVICE_ID

        const val ACTION_START_SERVICE = "com.example.banyuapplication.START_ALERT_MONITOR"
        const val ACTION_STOP_SERVICE = "com.example.banyuapplication.STOP_ALERT_MONITOR"
    }

    private val job = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.IO + job)

    private val userRepository = UserRepository()
    private val deviceRepository = DeviceRepository()
    private val notificationRepository = NotificationRepository()

    private val listeners = mutableMapOf<String, ValueEventListener>()
    private var authStateListener: FirebaseAuth.AuthStateListener? = null

    // Menyimpan nilai terakhir untuk setiap kombinasi device dan parameter
    private val lastAlertValues = mutableMapOf<String, Float>()

    // Menyimpan timestamp terakhir untuk mencegah spam
    private val lastAlertTimestamps = mutableMapOf<String, Long>()

    // Minimum interval antara notifikasi yang sama (dalam milidetik)
    private val MIN_NOTIFICATION_INTERVAL = 60000L // 1 menit

    private var isServiceStarted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "AlertMonitorService created")
        createAlertNotificationChannel()
        ServiceNotificationManager.createServiceNotificationChannel(applicationContext)
        setupAuthStateListener()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "onStartCommand received with action: ${intent?.action}")

        startForegroundImmediate()

        when (intent?.action) {
            ACTION_START_SERVICE -> {
                if (!isServiceStarted) {
                    Log.d(TAG, "Starting AlertMonitorService")
                    isServiceStarted = true

                    scope.launch {
                        setupAlertListeners()
                    }
                } else {
                    //  Jika service sudah running, refresh listeners
                    Log.d(TAG, "Service already running, refreshing listeners")
                    scope.launch {
                        setupAlertListeners() // Ini akan clear dan setup ulang
                    }
                }
            }
            ACTION_STOP_SERVICE -> {
                Log.d(TAG, "Stopping AlertMonitorService")
                removeAllListeners()
                stopForeground(true)
                stopSelf()
                isServiceStarted = false
                ServiceNotificationManager.resetNotificationStatus()
            }
            else -> {
                Log.d(TAG, "Received intent with unknown action: ${intent?.action}")
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        removeAllListeners()
        job.cancel()
        authStateListener?.let { FirebaseAuth.getInstance().removeAuthStateListener(it) }
        // Clear cached values
        lastAlertValues.clear()
        lastAlertTimestamps.clear()
        Log.d(TAG, "AlertMonitorService destroyed")
    }

    private fun createAlertNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val name = getString(R.string.notification_channel_name)
            val descriptionText = getString(R.string.notification_channel_description)
            val importance = NotificationManager.IMPORTANCE_HIGH
            val channel = NotificationChannel(NOTIFICATION_CHANNEL_ID, name, importance).apply {
                description = descriptionText
                enableLights(true)
                lightColor = Color.RED
                enableVibration(true)
                setShowBadge(true)
            }

            val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun startForegroundImmediate() {
        try {
            if (ServiceNotificationManager.isNotificationAlreadyDisplayed()) {
                startForeground(FOREGROUND_SERVICE_ID,
                    ServiceNotificationManager.createForegroundNotification(applicationContext))
                Log.d(TAG, "Using existing foreground notification")
            } else {
                startForeground(FOREGROUND_SERVICE_ID,
                    ServiceNotificationManager.createForegroundNotification(applicationContext))
                ServiceNotificationManager.markNotificationDisplayed()
                Log.d(TAG, "Foreground notification displayed")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error displaying foreground notification", e)
        }
    }

    private fun setupAuthStateListener() {
        authStateListener = FirebaseAuth.AuthStateListener { auth ->
            val user = auth.currentUser
            if (user != null) {
                Log.d(TAG, "User logged in: ${user.uid}")
                scope.launch {
                    setupAlertListeners()
                }
            } else {
                Log.d(TAG, "User logged out")
                removeAllListeners()
                // Clear cached values when user logs out
                lastAlertValues.clear()
                lastAlertTimestamps.clear()
            }
        }
        FirebaseAuth.getInstance().addAuthStateListener(authStateListener!!)
    }

    private fun setupAlertListeners() {
        val currentUser = userRepository.getCurrentUser() ?: return

        scope.launch {
            try {
                val deviceIds = deviceRepository.getUserDeviceIds(currentUser.uid)
                Log.d(TAG, "Found ${deviceIds.size} devices to monitor")

                listeners.forEach { (deviceId, listener) ->
                    try {
                        FirebaseDatabase.getInstance()
                            .getReference("devices")
                            .child(deviceId)
                            .child("alerts")
                            .removeEventListener(listener)
                    } catch (e: Exception) {
                        Log.e(TAG, "Error removing existing listener for device $deviceId", e)
                    }
                }
                listeners.clear()

                // Setup listeners untuk semua device
                deviceIds.forEach { deviceId ->
                    setupDeviceAlertListener(deviceId)
                }

                Log.d(TAG, "Alert listeners setup completed for ${listeners.size} devices")
            } catch (e: Exception) {
                Log.e(TAG, "Error setting up alert listeners", e)
            }
        }
    }

    private fun setupDeviceAlertListener(deviceId: String) {
        listeners[deviceId]?.let { existingListener ->
            FirebaseDatabase.getInstance()
                .getReference("devices")
                .child(deviceId)
                .child("alerts")
                .removeEventListener(existingListener)
        }

        try {
            val alertsRef = FirebaseDatabase.getInstance()
                .getReference("devices")
                .child(deviceId)
                .child("alerts")

            val listener = object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    try {
                        snapshot.children.forEach { alertSnapshot ->
                            val isHandled = alertSnapshot.child("isHandled").getValue(Boolean::class.java) ?: false

                            if (!isHandled) {
                                val parameter = alertSnapshot.child("parameter").getValue(String::class.java) ?: ""
                                val value = alertSnapshot.child("value").getValue(Float::class.java) ?: 0f
                                val minThreshold = alertSnapshot.child("minThreshold").getValue(Float::class.java) ?: 0f
                                val maxThreshold = alertSnapshot.child("maxThreshold").getValue(Float::class.java) ?: 0f
                                val timestamp = alertSnapshot.child("timestamp").getValue(Long::class.java) ?: 0L
                                val deviceName = alertSnapshot.child("deviceName").getValue(String::class.java) ?: ""
                                val location = alertSnapshot.child("location").getValue(String::class.java) ?: ""

                                // Buat key unik untuk device dan parameter
                                val alertKey = "$deviceId-$parameter"

                                // Cek apakah nilai sama dengan nilai terakhir
                                val lastValue = lastAlertValues[alertKey]
                                val lastTimestamp = lastAlertTimestamps[alertKey] ?: 0L
                                val currentTime = System.currentTimeMillis()

                                // Skip jika nilai sama DAN belum melewati interval minimum
                                if (lastValue != null && lastValue == value &&
                                    (currentTime - lastTimestamp) < MIN_NOTIFICATION_INTERVAL) {
                                    Log.d(TAG, "Skipping duplicate notification for $alertKey with value $value")
                                    // Tetap mark sebagai handled untuk menghindari loop
                                    alertSnapshot.ref.child("isHandled").setValue(true)
                                    return@forEach
                                }

                                // Update nilai dan timestamp terakhir
                                lastAlertValues[alertKey] = value
                                lastAlertTimestamps[alertKey] = currentTime

                                // Process the alert
                                handleAlert(deviceId, parameter, value, minThreshold, maxThreshold,
                                    timestamp, deviceName, location)

                                // Mark alert as handled
                                alertSnapshot.ref.child("isHandled").setValue(true)
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Error processing alert data for device $deviceId", e)
                    }
                }

                override fun onCancelled(error: DatabaseError) {
                    Log.e(TAG, "Error listening to alerts for device $deviceId", error.toException())
                }
            }

            alertsRef.addValueEventListener(listener)
            listeners[deviceId] = listener
            Log.d(TAG, "Alert listener set up for device $deviceId")
        } catch (e: Exception) {
            Log.e(TAG, "Error setting up alert listener for device $deviceId", e)
        }
    }

    private fun handleAlert(
        deviceId: String,
        parameter: String,
        value: Float,
        minThreshold: Float,
        maxThreshold: Float,
        timestamp: Long,
        deviceName: String,
        location: String
    ) {
        scope.launch {
            try {
                // Get semua users yang linked ke device ini
                val linkedUsers = getLinkedUsersForDevice(deviceId)

                linkedUsers.forEach { (userId, userDeviceInfo) ->
                    try {
                        val notification = Notification(
                            deviceId = deviceId,
                            deviceName = userDeviceInfo["deviceName"] as? String ?: deviceName,
                            parameter = parameter,
                            value = value,
                            minThreshold = minThreshold,
                            maxThreshold = maxThreshold,
                            timestamp = Date(timestamp),
                            read = false,
                            dismissed = false
                        )

                        val result = notificationRepository.addNotification(userId, notification)
                        if (result.isSuccess) {
                            val notificationId = result.getOrNull() ?: ""
                            val updatedNotification = notification.copy(id = notificationId)
                            showSystemNotification(updatedNotification)
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Error handling alert for user $userId", e)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error handling alert", e)
            }
        }
    }

    private suspend fun getLinkedUsersForDevice(deviceId: String): Map<String, Map<String, Any>> {
        return try {
            val snapshot = FirebaseDatabase.getInstance()
                .getReference("devices")
                .child(deviceId)
                .child("linkedUsers")
                .get()
                .await()

            val linkedUsers = mutableMapOf<String, Map<String, Any>>()
            snapshot.children.forEach { userSnapshot ->
                val userId = userSnapshot.key ?: return@forEach
                val userData = userSnapshot.value as? Map<String, Any> ?: return@forEach
                linkedUsers[userId] = userData
            }
            linkedUsers
        } catch (e: Exception) {
            emptyMap()
        }
    }

    private suspend fun getAlertIdFromTimestamp(deviceId: String, timestamp: Long): String {
        return try {
            // Cari alert dengan timestamp yang sama
            val snapshot = FirebaseDatabase.getInstance()
                .getReference("devices")
                .child(deviceId)
                .child("alerts")
                .orderByChild("timestamp")
                .equalTo(timestamp.toDouble())
                .get()
                .await()

            snapshot.children.firstOrNull()?.key ?: ""
        } catch (e: Exception) {
            Log.e(TAG, "Error getting alert ID", e)
            ""
        }
    }

    private fun showSystemNotification(notification: Notification) {
        try {
            val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            val intent = Intent(this, MainActivity::class.java).apply {
                putExtra("NAVIGATE_TO_NOTIFICATIONS", true)
                putExtra("NOTIFICATION_ID", notification.id)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }

            val pendingIntent = PendingIntent.getActivity(
                this,
                System.currentTimeMillis().toInt(),
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            val deviceTitle = if (!notification.deviceName.isNullOrEmpty()) {
                "${notification.deviceName} - ${notification.getDisplayTitle(this)}"
            } else {
                notification.getDisplayTitle(this)
            }

            val message = notification.getDisplayMessage(this)

            val notificationBuilder = NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
                .setContentTitle(deviceTitle)
                .setContentText(message)
                .setSmallIcon(R.drawable.logo_apps)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setVibrate(longArrayOf(0, 250, 250, 250))
                .setLights(Color.RED, 1000, 1000)

            val notificationId = System.currentTimeMillis().toInt()
            notificationManager.notify(notificationId, notificationBuilder.build())

            Log.d(TAG, "System notification displayed successfully")
        } catch (e: Exception) {
            Log.e(TAG, "Error showing system notification", e)
        }
    }

    private fun removeAllListeners() {
        listeners.forEach { (deviceId, listener) ->
            try {
                FirebaseDatabase.getInstance()
                    .getReference("devices")
                    .child(deviceId)
                    .child("alerts")
                    .removeEventListener(listener)
            } catch (e: Exception) {
                Log.e(TAG, "Error removing listener for device $deviceId", e)
            }
        }
        listeners.clear()
        // Clear cached values when removing listeners
        lastAlertValues.clear()
        lastAlertTimestamps.clear()
        Log.d(TAG, "All alert listeners removed")
    }
}