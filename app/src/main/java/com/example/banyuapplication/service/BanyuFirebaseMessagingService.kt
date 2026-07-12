package com.example.banyuapplication.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.banyuapplication.BanyuApplication
import com.example.banyuapplication.MainActivity
import com.example.banyuapplication.R
import com.example.banyuapplication.data.repository.UserRepository
import com.example.banyuapplication.data.utils.ServiceHelper
import com.example.banyuapplication.receiver.BackgroundServiceWorker
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.ConcurrentHashMap

class BanyuFirebaseMessagingService : FirebaseMessagingService() {
    companion object {
        private const val TAG = "FCMService"
        private const val NOTIFICATION_CHANNEL_ID = "banyu_fcm_notifications"

        // Minimum interval antara notifikasi yang sama (dalam milidetik)
        private const val MIN_NOTIFICATION_INTERVAL = 60000L // 1 menit

        // Shared storage untuk tracking notifikasi (thread-safe)
        private val lastNotificationValues = ConcurrentHashMap<String, Float>()
        private val lastNotificationTimestamps = ConcurrentHashMap<String, Long>()
    }

    private val userRepository = UserRepository()
    private val coroutineScope = CoroutineScope(Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val name = "BanyuWaterGuard Notifications"
            val descriptionText = "Cloud notifications for water quality"
            val importance = NotificationManager.IMPORTANCE_HIGH
            val channel = NotificationChannel(NOTIFICATION_CHANNEL_ID, name, importance).apply {
                description = descriptionText
                enableLights(true)
                lightColor = Color.BLUE
                enableVibration(true)
            }

            val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
        }
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        Log.d(TAG, "FCM message received from: ${remoteMessage.from}")
        logToFile("FCM message received from: ${remoteMessage.from}")

        // Check if message contains data payload
        if (remoteMessage.data.isNotEmpty()) {
            Log.d(TAG, "Message data payload: ${remoteMessage.data}")

            // Handle the message based on type
            when (remoteMessage.data["type"]) {
                "alert" -> {
                    // Process water quality alert with duplicate check
                    handleAlert(remoteMessage.data)
                }
                "prediction" -> {
                    // Process water quality prediction
                    handlePrediction(remoteMessage.data)
                }
                "service_check" -> {
                    // Start services if not running
                    ensureServicesRunning()
                }
                "manual_prediction" -> {
                    // Trigger a manual prediction
                    val deviceId = remoteMessage.data["deviceId"]
                    triggerManualPrediction(deviceId)
                }
                else -> {
                    // Generic notification
                    val deviceName = remoteMessage.data["deviceName"]
                    showNotification(
                        remoteMessage.data["title"] ?: "BanyuWaterGuard",
                        remoteMessage.data["message"] ?: "You have a new notification",
                        deviceName
                    )
                }
            }
        }

        // Check if message contains notification payload
        remoteMessage.notification?.let {
            Log.d(TAG, "Message Notification Body: ${it.body}")
            val deviceName = remoteMessage.data["deviceName"]
            showNotification(it.title ?: "BanyuWaterGuard", it.body ?: "", deviceName)
        }
    }

    override fun onNewToken(token: String) {
        Log.d(TAG, "Refreshed FCM token: ${token.take(10)}...")
        logToFile("Refreshed FCM token")

        // Save token to database
        coroutineScope.launch {
            saveFCMToken(token)
        }
    }

    private fun saveFCMToken(token: String) {
        // Skip if not logged in
        val currentUser = FirebaseAuth.getInstance().currentUser ?: return

        val database = com.google.firebase.database.FirebaseDatabase.getInstance()
        val userRef = database.getReference("users").child(currentUser.uid)

        userRef.child("fcmToken").setValue(token)
            .addOnSuccessListener {
                Log.d(TAG, "FCM token saved successfully")
                logToFile("FCM token saved successfully")
            }
            .addOnFailureListener { e ->
                Log.e(TAG, "Failed to save FCM token", e)
                logToFile("Failed to save FCM token: ${e.message}")
            }
    }

    private fun handleAlert(data: Map<String, String>) {
        try {
            val parameter = data["parameter"] ?: "Unknown"
            val value = data["value"]?.toFloatOrNull() ?: 0f
            val deviceName = data["deviceName"] ?: "Your device"
            val deviceId = data["deviceId"] ?: ""
            val timestamp = data["timestamp"]?.toLongOrNull() ?: System.currentTimeMillis()

            // Buat key unik untuk device dan parameter
            val notificationKey = "$deviceId-$parameter"

            // Cek duplikasi
            val lastValue = lastNotificationValues[notificationKey]
            val lastTimestamp = lastNotificationTimestamps[notificationKey] ?: 0L
            val currentTime = System.currentTimeMillis()

            // Skip jika nilai sama DAN belum melewati interval minimum
            if (lastValue != null && lastValue == value &&
                (currentTime - lastTimestamp) < MIN_NOTIFICATION_INTERVAL) {
                Log.d(TAG, "Skipping duplicate FCM notification for $notificationKey with value $value")
                logToFile("Skipping duplicate FCM notification for $notificationKey with value $value")
                return
            }

            // Update nilai dan timestamp terakhir
            lastNotificationValues[notificationKey] = value
            lastNotificationTimestamps[notificationKey] = currentTime

            // Format angka dengan 1 desimal untuk suhu dan pH
            val formattedValue = when {
                parameter.equals("temperature", ignoreCase = true) -> {
                    String.format("%.1f", value)
                }
                parameter.equals("ph", ignoreCase = true) -> {
                    String.format("%.1f", value) // Format pH dengan 1 angka desimal
                }
                else -> value.toString()
            }

            // Build alert message
            val title = "Water Quality Alert"
            val message = when {
                parameter.equals("temperature", ignoreCase = true) -> {
                    "Suhu air ${formattedValue}°C di luar batas normal"
                }
                parameter.equals("ph", ignoreCase = true) -> {
                    "pH air $formattedValue di luar batas normal" // Tanpa "ppm" untuk pH
                }
                parameter.equals("tds", ignoreCase = true) -> {
                    "TDS air $formattedValue ppm di luar batas normal"
                }
                else -> {
                    "$parameter value of $formattedValue is outside the acceptable range"
                }
            }

            // Show notification
            showNotification(title, message, deviceName)

            // Ensure monitoring service is running
            ensureServicesRunning()

            Log.d(TAG, "Alert notification shown for $notificationKey with value $value")
            logToFile("Alert notification shown for $notificationKey with value $value")
        } catch (e: Exception) {
            Log.e(TAG, "Error handling alert notification", e)
            logToFile("Error handling alert notification: ${e.message}")
        }
    }

    private fun handlePrediction(data: Map<String, String>) {
        try {
            val deviceName = data["deviceName"] ?: "Your device"
            val deviceId = data["deviceId"] ?: ""
            val parameter = data["parameter"] ?: "water quality"
            val predictionTime = data["predictionTime"] ?: "upcoming hours"
            val value = data["value"]?.toFloatOrNull()

            // Untuk prediksi, kita bisa menggunakan key yang berbeda atau skip pengecekan duplikat
            // karena prediksi biasanya berubah-ubah

            // Format nilai prediksi jika tersedia dan parameter adalah suhu
            val formattedValue = if (value != null && parameter.equals("temperature", ignoreCase = true)) {
                String.format("%.1f°C", value)
            } else if (value != null) {
                value.toString()
            } else {
                null
            }

            // Build prediction message
            val title = "Water Quality Prediction"
            val message = if (formattedValue != null) {
                "Prediction for $parameter: $formattedValue in the $predictionTime"
            } else {
                "Prediction for $parameter may change in the $predictionTime"
            }

            // Show notification
            showNotification(title, message, deviceName)

            // Ensure prediction service is running
            ensureServicesRunning()
        } catch (e: Exception) {
            Log.e(TAG, "Error handling prediction notification", e)
            logToFile("Error handling prediction notification: ${e.message}")
        }
    }

    private fun showNotification(title: String, message: String, deviceName: String? = null) {
        try {
            val intent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }

            val pendingIntent = PendingIntent.getActivity(
                this,
                System.currentTimeMillis().toInt(),
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            val finalTitle = if (!deviceName.isNullOrEmpty()) {
                "$deviceName - $title"
            } else {
                title
            }

            val notificationBuilder = NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
                .setContentTitle(finalTitle)
                .setContentText(message)
                .setSmallIcon(R.drawable.logo_apps)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .setVibrate(longArrayOf(0, 500, 300, 500))
                .setLights(Color.BLUE, 1000, 1000)

            // Untuk pesan panjang
            if (message.length > 40) {
                notificationBuilder.setStyle(
                    NotificationCompat.BigTextStyle().bigText(message)
                )
            }

            val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val notificationId = System.currentTimeMillis().toInt()
            notificationManager.notify(notificationId, notificationBuilder.build())

            Log.d(TAG, "Notification displayed: $finalTitle")
            logToFile("Notification displayed: $finalTitle")
        } catch (e: Exception) {
            Log.e(TAG, "Error showing notification", e)
            logToFile("Error showing notification: ${e.message}")
        }
    }

    private fun ensureServicesRunning() {
        // Check if we're logged in
        if (userRepository.isUserLoggedIn()) {
            Log.d(TAG, "Ensuring services are running")
            logToFile("Ensuring services are running after FCM message")

            // Check and start alert service
            val isAlertServiceRunning = ServiceHelper.isServiceRunning(this, AlertMonitorService::class.java)
            if (!isAlertServiceRunning) {
                Log.d(TAG, "AlertMonitorService was not running, starting it")
                logToFile("AlertMonitorService was not running, starting it")
                ServiceHelper.startAlertMonitorService(this)
            }

            // Check and start prediction service
            val isPredictionServiceRunning = ServiceHelper.isServiceRunning(this, PredictionService::class.java)
            if (!isPredictionServiceRunning) {
                Log.d(TAG, "PredictionService was not running, starting it")
                logToFile("PredictionService was not running, starting it")
                ServiceHelper.startPredictionService(this)
            }

            // Schedule worker to ensure services keep running
            BackgroundServiceWorker.schedule(this)
        }
    }

    private fun triggerManualPrediction(deviceId: String?) {
        Log.d(TAG, "Triggering manual prediction from FCM" + (deviceId?.let { " for device $it" } ?: ""))
        logToFile("Triggering manual prediction from FCM" + (deviceId?.let { " for device $it" } ?: ""))

        // Use service helper to trigger prediction
        ServiceHelper.triggerManualPrediction(this, deviceId)
    }

    private fun logToFile(message: String) {
        try {
            (applicationContext as? BanyuApplication)?.logToFile(message)
                ?: Log.d(TAG, "Unable to log to file: $message")
        } catch (e: Exception) {
            Log.e(TAG, "Error logging to file", e)
        }
    }

    // Method untuk clear cache jika diperlukan (misalnya saat logout)
    fun clearNotificationCache() {
        lastNotificationValues.clear()
        lastNotificationTimestamps.clear()
        Log.d(TAG, "Notification cache cleared")
    }
}