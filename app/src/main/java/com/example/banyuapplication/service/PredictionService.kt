package com.example.banyuapplication.service

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.banyuapplication.MainActivity
import com.example.banyuapplication.R
import com.example.banyuapplication.data.repository.DeviceRepository
import com.example.banyuapplication.data.repository.PredictionRepository
import com.example.banyuapplication.data.repository.UserRepository
import com.example.banyuapplication.data.utils.ServiceNotificationManager
import com.example.banyuapplication.model.Prediction
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class PredictionService : Service() {
    companion object {
        private const val TAG = "PredictionService"
        private const val NOTIFICATION_CHANNEL_ID = "water_quality_predictions"
        private val FOREGROUND_SERVICE_ID = ServiceNotificationManager.SHARED_FOREGROUND_SERVICE_ID
        private const val PREDICTION_INTERVAL_HOURS = 3L
        private const val PREDICTION_HORIZON_HOURS = 3L
        private const val INITIAL_DELAY_MINUTES = 30L
        private const val FOLLOW_UP_CHECK_INTERVAL_MINUTES = 5L
//        private const val INITIAL_DELAY_MINUTES = 1L      // Ubah dari 30 ke 1 menit
//        private const val FOLLOW_UP_CHECK_INTERVAL_MINUTES = 1L  // Ubah dari 5 ke 1 menit (cek setiap menit)

        // Status checking intervals
        private const val ONLINE_CHECK_INTERVAL_MINUTES = 1L // Check every minute
        private const val MAX_OFFLINE_TIME_MS = 2 * 60 * 1000L // 2 minutes
        private const val REQUIRED_ONLINE_DURATION_MS = 15 * 60 * 1000L // 15 minutes online required
//        private const val REQUIRED_ONLINE_DURATION_MS = 30 * 1000L

        const val ACTION_START_SERVICE = "com.example.banyuapplication.START_PREDICTION_SERVICE"
        const val ACTION_STOP_SERVICE = "com.example.banyuapplication.STOP_PREDICTION_SERVICE"
        const val ACTION_FORCE_PREDICTION = "com.example.banyuapplication.FORCE_PREDICTION"
    }

    private val job = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.IO + job)
    private var predictionJob: Job? = null
    private var followUpCheckerJob: Job? = null
    private var onlineMonitorJob: Job? = null

    private val userRepository = UserRepository()
    private val deviceRepository = DeviceRepository()
    private lateinit var predictionRepository: PredictionRepository

    private var isRunning = false

    // Track device online status dan prediction states
    private val deviceOnlineStartTime = mutableMapOf<String, Long>()
    private val deviceLastOnlineCheck = mutableMapOf<String, Long>()
    private val pendingPredictions = mutableSetOf<String>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "PredictionService created")
        logToFile("PredictionService created")
        createPredictionNotificationChannel()
        ServiceNotificationManager.createServiceNotificationChannel(applicationContext)
        predictionRepository = PredictionRepository(context = applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "onStartCommand received with action: ${intent?.action}")
        startForegroundImmediate()

        when (intent?.action) {
            ACTION_START_SERVICE -> {
                if (!isRunning) {
                    Log.d(TAG, "Starting PredictionService")
                    logToFile("Starting PredictionService")

                    val isInitialStartup = intent.getBooleanExtra("initialStartup", true)

                    if (isInitialStartup) {
                        Log.d(TAG, "Initial startup detected, delaying first prediction")
                        logToFile("Initial startup detected, delaying first prediction")
                        startPredictionJobWithDelay()
                    } else {
                        startPredictionJob()
                    }

                    startFollowUpCheckerJob()
                    startOnlineMonitorJob() // Start monitoring online status
                    isRunning = true
                }
            }
            ACTION_STOP_SERVICE -> {
                Log.d(TAG, "Stopping PredictionService")
                logToFile("Stopping PredictionService")
                stopAllJobs()
                stopForeground(true)
                stopSelf()
                isRunning = false
                clearAllTracking()
                ServiceNotificationManager.resetNotificationStatus()
            }
            ACTION_FORCE_PREDICTION -> {
                Log.d(TAG, "Manual prediction requested")
                logToFile("Manual prediction requested")
                if (!isRunning) {
                    isRunning = true
                }
                scope.launch {
                    try {
                        val deviceId = intent.getStringExtra("deviceId")
                        val suppressNotification = intent.getBooleanExtra("suppressNotification", false)

                        if (deviceId != null) {
                            logToFile("Forcing prediction for single device: $deviceId, suppress notification: $suppressNotification")
                            performPredictionForSingleDevice(deviceId, suppressNotification)
                        } else {
                            logToFile("Forcing prediction for all devices")
                            performPredictionForAllDevices()
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Log.e(TAG, "Error during manual prediction", e)
                        logToFile("Error during manual prediction: ${e.message}")
                    }
                }
            }
        }

        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        stopAllJobs()
        job.cancel()
        clearAllTracking()
        Log.d(TAG, "PredictionService destroyed")
        logToFile("PredictionService destroyed")
    }

    private fun createPredictionNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val name = "Water Quality Predictions"
            val descriptionText = "Prediksi kualitas air otomatis"
            val importance = NotificationManager.IMPORTANCE_DEFAULT
            val channel = NotificationChannel(NOTIFICATION_CHANNEL_ID, name, importance).apply {
                description = descriptionText
                enableLights(true)
                lightColor = android.graphics.Color.BLUE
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

    // Job baru untuk monitor status online devices
    private fun startOnlineMonitorJob() {
        stopOnlineMonitorJob()

        onlineMonitorJob = scope.launch {
            try {
                Log.d(TAG, "Online monitor job started")
                logToFile("Online monitor job started")

                while (isActive) {
                    val currentUser = userRepository.getCurrentUser()
                    if (currentUser != null) {
                        val deviceIds = deviceRepository.getUserDeviceIds(currentUser.uid)

                        for (deviceId in deviceIds) {
                            checkAndUpdateDeviceOnlineStatus(deviceId)
                        }
                    }

                    delay(TimeUnit.MINUTES.toMillis(ONLINE_CHECK_INTERVAL_MINUTES))
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.e(TAG, "Error in online monitor job", e)
                logToFile("Error in online monitor job: ${e.message}")
                delay(TimeUnit.MINUTES.toMillis(5))
                startOnlineMonitorJob() // Restart on error
            }
        }
    }

    private suspend fun checkAndUpdateDeviceOnlineStatus(deviceId: String) {
        try {
            val currentTime = System.currentTimeMillis()

            // Check current online status using the reliable method
            val isCurrentlyOnline = deviceRepository.isDeviceReliablyOnline(deviceId)

            if (isCurrentlyOnline) {
                // Device is online
                if (!deviceOnlineStartTime.containsKey(deviceId)) {
                    // First time seeing this device online
                    deviceOnlineStartTime[deviceId] = currentTime
                    Log.d(TAG, "Device $deviceId came online")
                    logToFile("Device $deviceId came online")
                } else {
                    // Check if device has been online long enough
                    val onlineDuration = currentTime - deviceOnlineStartTime[deviceId]!!
                    if (onlineDuration >= REQUIRED_ONLINE_DURATION_MS && !pendingPredictions.contains(deviceId)) {
                        Log.d(TAG, "Device $deviceId has been online for ${onlineDuration/1000}s, ready for prediction")
                        logToFile("Device $deviceId has been online for ${onlineDuration/1000}s, ready for prediction")
                    }
                }
                deviceLastOnlineCheck[deviceId] = currentTime
            } else {
                // Device is offline
                if (deviceOnlineStartTime.containsKey(deviceId)) {
                    Log.d(TAG, "Device $deviceId went offline")
                    logToFile("Device $deviceId went offline")

                    // Remove from online tracking
                    deviceOnlineStartTime.remove(deviceId)

                    // Cancel any pending predictions
                    if (pendingPredictions.contains(deviceId)) {
                        pendingPredictions.remove(deviceId)
                        Log.d(TAG, "Cancelled pending prediction for offline device $deviceId")
                        logToFile("Cancelled pending prediction for offline device $deviceId")
                    }
                }
                deviceLastOnlineCheck.remove(deviceId)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error checking device $deviceId online status", e)
            logToFile("Error checking device $deviceId online status: ${e.message}")
        }
    }

    private fun startFollowUpCheckerJob() {
        stopFollowUpCheckerJob()

        followUpCheckerJob = scope.launch {
            try {
                Log.d(TAG, "Follow-up checker job started")
                logToFile("Follow-up checker job started")

                while (isActive) {
                    checkForFollowUpPredictions()
                    delay(TimeUnit.MINUTES.toMillis(FOLLOW_UP_CHECK_INTERVAL_MINUTES))
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.e(TAG, "Error in follow-up checker job", e)
                logToFile("Error in follow-up checker job: ${e.message}")
                delay(TimeUnit.MINUTES.toMillis(5))
                startFollowUpCheckerJob()
            }
        }
    }

    private suspend fun checkForFollowUpPredictions() {
        val currentUser = userRepository.getCurrentUser() ?: return

        try {
            val deviceIds = deviceRepository.getUserDeviceIds(currentUser.uid)

            for (deviceId in deviceIds) {
                try {
                    // Only check for devices that are currently online long enough
                    if (!isDeviceReadyForPrediction(deviceId)) {
                        continue
                    }

                    val shouldPredict = predictionRepository.shouldMakeNewPrediction(currentUser.uid, deviceId)

                    if (shouldPredict) {
                        Log.d(TAG, "Time for follow-up prediction for device $deviceId")
                        logToFile("Time for follow-up prediction for device $deviceId")

                        // Add to pending predictions
                        pendingPredictions.add(deviceId)

                        // Perform prediction
                        performPredictionForSingleDevice(deviceId, suppressNotification = false)

                        // Remove from pending
                        pendingPredictions.remove(deviceId)
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.e(TAG, "Error checking follow-up prediction for device $deviceId", e)
                    pendingPredictions.remove(deviceId)
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Error checking follow-up predictions", e)
        }
    }

    private fun isDeviceReadyForPrediction(deviceId: String): Boolean {
        val currentTime = System.currentTimeMillis()
        val onlineStartTime = deviceOnlineStartTime[deviceId] ?: return false
        val onlineDuration = currentTime - onlineStartTime

        return onlineDuration >= REQUIRED_ONLINE_DURATION_MS
    }

    private fun startPredictionJobWithDelay() {
        stopPredictionJob()

        predictionJob = scope.launch {
            try {
                val delayMs = TimeUnit.MINUTES.toMillis(INITIAL_DELAY_MINUTES)
                Log.d(TAG, "Menunda prediksi pertama selama $INITIAL_DELAY_MINUTES menit")
                logToFile("Delaying first prediction by $INITIAL_DELAY_MINUTES minutes")
                delay(delayMs)

                while (isActive) {
                    Log.d(TAG, "Waktu prediksi tiba, menunggu ${PREDICTION_INTERVAL_HOURS} jam untuk pemeriksaan berikutnya")
                    logToFile("Prediction time reached, waiting ${PREDICTION_INTERVAL_HOURS} hours for next check")
                    delay(TimeUnit.HOURS.toMillis(PREDICTION_INTERVAL_HOURS))
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.e(TAG, "Error in prediction job", e)
                logToFile("Error in prediction job: ${e.message}")
                delay(TimeUnit.MINUTES.toMillis(15))
                startPredictionJobWithDelay()
            }
        }
    }

    private fun startPredictionJob() {
        stopPredictionJob()

        predictionJob = scope.launch {
            while (isActive) {
                try {
                    Log.d(TAG, "Waktu prediksi tiba, menunggu ${PREDICTION_INTERVAL_HOURS} jam untuk pengecekan berikutnya")
                    logToFile("Prediction time reached, waiting ${PREDICTION_INTERVAL_HOURS} hours for next check")
                    delay(TimeUnit.HOURS.toMillis(PREDICTION_INTERVAL_HOURS))
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.e(TAG, "Error in prediction job", e)
                    logToFile("Error in prediction job: ${e.message}")
                    delay(TimeUnit.MINUTES.toMillis(15))
                }
            }
        }
    }

    private fun stopPredictionJob() {
        predictionJob?.cancel()
        predictionJob = null
    }

    private fun stopFollowUpCheckerJob() {
        followUpCheckerJob?.cancel()
        followUpCheckerJob = null
    }

    private fun stopOnlineMonitorJob() {
        onlineMonitorJob?.cancel()
        onlineMonitorJob = null
    }

    private fun stopAllJobs() {
        stopPredictionJob()
        stopFollowUpCheckerJob()
        stopOnlineMonitorJob()
    }

    private fun clearAllTracking() {
        deviceOnlineStartTime.clear()
        deviceLastOnlineCheck.clear()
        pendingPredictions.clear()
    }

    private suspend fun performPredictionForSingleDevice(deviceId: String, suppressNotification: Boolean = false): Boolean {
        val currentUser = userRepository.getCurrentUser() ?: return false

        try {
            // Triple check device online status
            val isFirebaseOnline = deviceRepository.getDeviceOnlineStatus(deviceId)
            val isReliablyOnline = deviceRepository.isDeviceReliablyOnline(deviceId)
            val isReadyForPrediction = isDeviceReadyForPrediction(deviceId)

            Log.d(TAG, "Device $deviceId status check - Firebase: $isFirebaseOnline, Reliable: $isReliablyOnline, Ready: $isReadyForPrediction")
            logToFile("Device $deviceId status check - Firebase: $isFirebaseOnline, Reliable: $isReliablyOnline, Ready: $isReadyForPrediction")

            if (!isFirebaseOnline || !isReliablyOnline || !isReadyForPrediction) {
                Log.d(TAG, "Device $deviceId tidak memenuhi syarat untuk prediksi")
                logToFile("Device $deviceId does not meet criteria for prediction")

                // Remove from tracking if not ready
                if (!isReliablyOnline) {
                    deviceOnlineStartTime.remove(deviceId)
                    pendingPredictions.remove(deviceId)
                }

                return false
            }

            // Verify last sensor data timestamp
            val lastSensorData = deviceRepository.getLastSensorData(deviceId)
            if (lastSensorData != null) {
                val currentTime = System.currentTimeMillis()
                val timeDifference = currentTime - lastSensorData.timestamp

                if (timeDifference > MAX_OFFLINE_TIME_MS) {
                    Log.d(TAG, "Device $deviceId: data terlalu lama (${timeDifference/1000}s), dibatalkan")
                    logToFile("Device $deviceId: data too old (${timeDifference/1000}s), cancelled")
                    deviceOnlineStartTime.remove(deviceId)
                    return false
                }
            }

            // Get historical data for prediction
            val historyData = deviceRepository.getRecentHistory(currentUser.uid, deviceId, 12).first()

            Log.d(TAG, "Mengambil data historis untuk prediksi: ${historyData.size} data")
            logToFile("Retrieved historical data for prediction: ${historyData.size} data points")

            if (historyData.size < 8) {
                Log.d(TAG, "Data historis tidak cukup untuk perangkat $deviceId (${historyData.size}/8)")
                logToFile("Insufficient historical data for device $deviceId (${historyData.size}/8)")
                return false
            }

            try {
                // Final online check before prediction
                if (!deviceRepository.isDeviceReliablyOnline(deviceId)) {
                    Log.d(TAG, "Device $deviceId went offline during prediction setup")
                    logToFile("Device $deviceId went offline during prediction setup")
                    return false
                }

                val predictionResult = predictionRepository.generatePrediction(
                    currentUser.uid,
                    deviceId,
                    historyData
                )
                    .catch { e ->
                        if (e is CancellationException) throw e
                        Log.e(TAG, "Flow exception in prediction for device $deviceId: ${e.message}")
                        logToFile("Flow exception in prediction for device $deviceId: ${e.message}")
                        throw e
                    }
                    .first()

                if (predictionResult.isSuccess) {
                    val prediction = predictionResult.getOrNull()
                    if (prediction != null) {
                        Log.d(TAG, "Berhasil membuat prediksi untuk perangkat $deviceId")
                        logToFile("Successfully created prediction for device $deviceId")

                        // Final check before showing notification
                        if (!suppressNotification && deviceRepository.isDeviceReliablyOnline(deviceId)) {
                            showPredictionNotification(deviceId, prediction)
                        }

                        return true
                    } else {
                        Log.e(TAG, "Prediksi hasil null untuk perangkat $deviceId")
                        logToFile("Prediction result was null for device $deviceId")
                    }
                } else {
                    val error = predictionResult.exceptionOrNull()
                    Log.e(TAG, "Gagal membuat prediksi untuk perangkat $deviceId: ${error?.message}")
                    logToFile("Failed to create prediction for device $deviceId: ${error?.message}")
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.e(TAG, "Error saat melakukan prediksi untuk perangkat $deviceId", e)
                logToFile("Error during prediction for device $deviceId: ${e.message}")
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Error saat memprediksi untuk perangkat $deviceId", e)
            logToFile("Error predicting for device $deviceId: ${e.message}")
        }

        return false
    }

    private suspend fun performPredictionForAllDevices(): Int {
        val currentUser = userRepository.getCurrentUser() ?: return 0
        var successCount = 0

        try {
            val deviceIds = deviceRepository.getUserDeviceIds(currentUser.uid)

            if (deviceIds.isEmpty()) {
                Log.d(TAG, "Tidak ada perangkat terdaftar untuk user")
                logToFile("No registered devices for user")
                return 0
            }

            logToFile("Found ${deviceIds.size} devices for user")

            for (deviceId in deviceIds) {
                try {
                    // Only process devices that are ready for prediction
                    if (!isDeviceReadyForPrediction(deviceId)) {
                        Log.d(TAG, "Device $deviceId not ready for prediction, skipping")
                        logToFile("Device $deviceId not ready for prediction, skipping")
                        continue
                    }

                    logToFile("Processing prediction for device $deviceId")
                    pendingPredictions.add(deviceId)

                    val success = performPredictionForSingleDevice(deviceId)
                    if (success) {
                        successCount++
                    }

                    pendingPredictions.remove(deviceId)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.e(TAG, "Error saat memprediksi untuk perangkat $deviceId", e)
                    logToFile("Error predicting for device $deviceId: ${e.message}")
                    pendingPredictions.remove(deviceId)
                }
            }

            if (successCount > 0) {
                Log.d(TAG, "Berhasil membuat prediksi untuk $successCount perangkat")
                logToFile("Successfully created predictions for $successCount devices")
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Error saat melakukan prediksi untuk semua perangkat", e)
            logToFile("Error predicting for all devices: ${e.message}")
        }

        return successCount
    }

    private fun showPredictionNotification(deviceId: String, prediction: Prediction) {
        try {
            // One more check before showing notification
            scope.launch {
                if (!deviceRepository.isDeviceReliablyOnline(deviceId)) {
                    Log.d(TAG, "Device $deviceId offline, skipping notification")
                    logToFile("Device $deviceId offline, skipping notification")
                    return@launch
                }

                // Get device name
                val deviceName = try {
                    val sensorData = deviceRepository.getLastSensorData(deviceId)
                    sensorData?.deviceName ?: "Device $deviceId"
                } catch (e: Exception) {
                    "Device $deviceId"
                }

                // Format prediction time (3 hours ahead)
                val predictionTime = SimpleDateFormat("HH:mm", Locale.getDefault())
                    .format(Date(System.currentTimeMillis() + TimeUnit.HOURS.toMillis(3)))

                // Create notification
                val notificationIntent = Intent(this@PredictionService, MainActivity::class.java)
                notificationIntent.putExtra("deviceId", deviceId)
                val pendingIntent = PendingIntent.getActivity(
                    this@PredictionService,
                    0,
                    notificationIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )

                // Format judul dengan nama device
                val notificationTitle = "$deviceName - Prediksi Kualitas Air"

                val notificationBuilder = NotificationCompat.Builder(this@PredictionService, NOTIFICATION_CHANNEL_ID)
                    .setContentTitle(notificationTitle)
                    .setContentText("Prediksi untuk $deviceName pada $predictionTime")
                    .setSmallIcon(R.drawable.logo_apps)
                    .setContentIntent(pendingIntent)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setAutoCancel(true)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

                // Format nilai suhu dengan 1 angka desimal
                val formattedTemp = String.format("%.1f°C", prediction.predictedTemperature)

                // Format nilai pH dengan 1 angka desimal (tanpa unit)
                val formattedPH = if (prediction.predictedPH != null) {
                    String.format("%.1f", prediction.predictedPH) // Hanya 1 angka desimal
                } else null

                // Add prediction details
                val bigTextStyle = NotificationCompat.BigTextStyle()
                    .setBigContentTitle("Prediksi untuk $deviceName pada $predictionTime")
                    .bigText(
                        "Suhu: $formattedTemp\n" +
                                (if (formattedPH != null) "pH: $formattedPH\n" else "") +
                                (if (prediction.predictedTDS != null) "TDS: ${prediction.predictedTDS} ppm" else "")
                    )

                notificationBuilder.setStyle(bigTextStyle)

                // Show notification
                val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val notificationId = ("prediction_" + deviceId).hashCode()
                notificationManager.notify(notificationId, notificationBuilder.build())

                Log.d(TAG, "Prediction notification shown for device $deviceId")
                logToFile("Notification ditampilkan untuk prediksi perangkat $deviceId")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error showing prediction notification", e)
            logToFile("Error menampilkan notifikasi prediksi: ${e.message}")
        }
    }

    private fun logToFile(message: String) {
        try {
            val logFile = File(getExternalFilesDir(null), "banyu_service.log")
            if (!logFile.exists()) {
                logFile.createNewFile()
            }
            val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault()).format(Date())
            val logMessage = "$timestamp: $message\n"
            FileOutputStream(logFile, true).use { it.write(logMessage.toByteArray()) }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to write to log file: ${e.message}")
        }
    }
}