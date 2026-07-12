package com.example.banyuapplication

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import androidx.work.Configuration
import androidx.work.WorkManager
import com.example.banyuapplication.data.repository.UserRepository
import com.example.banyuapplication.data.utils.LocaleHelper
import com.example.banyuapplication.receiver.BackgroundServiceWorker
import com.example.banyuapplication.service.AlertMonitorService
import com.example.banyuapplication.service.PredictionService
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class BanyuApplication : Application(), Configuration.Provider {
    companion object {
        private const val TAG = "BanyuApplication"

        lateinit var instance: BanyuApplication
            private set
    }

    private lateinit var userRepository: UserRepository
    private var isServiceStarted = false

    // Implementing the expected property from Configuration.Provider
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setMinimumLoggingLevel(android.util.Log.INFO)
            .build()

    override fun onCreate() {
        super.onCreate()
        instance = this
        Log.d(TAG, "Application created")
        logToFile("Application onCreate called")

        // Initialize Firebase
        FirebaseApp.initializeApp(this)

        // Initialize repository
        userRepository = UserRepository()

        // Initialize theme and language settings
        initializeSettings()

        // Create all notification channels early
        createNotificationChannels()

        // Setup auth state listener
        setupAuthStateListener()

        // Initialize FCM
        initializeFCM()

        // Schedule the worker
        BackgroundServiceWorker.schedule(this)

        // Run worker immediately once
        BackgroundServiceWorker.runOnce(this)
    }

    // Add this method for theme and language initialization
    private fun initializeSettings() {
        // Get saved settings
        val sharedPreferences = getSharedPreferences("banyu_settings", Context.MODE_PRIVATE)

        // Initialize language
        val savedLanguage = sharedPreferences.getString("language", "English") ?: "English"
        val locale = when (savedLanguage) {
            "Bahasa Indonesia" -> "id"
            else -> "en"
        }
        LocaleHelper.setLocale(this, locale)

        // Initialize dark mode
        val isDarkModeEnabled = sharedPreferences.getBoolean("dark_mode_enabled", false)
        val nightMode = if (isDarkModeEnabled) {
            AppCompatDelegate.MODE_NIGHT_YES
        } else {
            AppCompatDelegate.MODE_NIGHT_NO
        }
        AppCompatDelegate.setDefaultNightMode(nightMode)

        logToFile("Settings initialized: language=$savedLanguage, darkMode=$isDarkModeEnabled")
    }

    // Add this method to apply locale setting when attaching base context
    override fun attachBaseContext(base: Context) {
        // Apply saved locale before attaching base context
        val sharedPreferences = base.getSharedPreferences("banyu_settings", Context.MODE_PRIVATE)
        val savedLanguage = sharedPreferences.getString("language", "English") ?: "English"
        val locale = when (savedLanguage) {
            "Bahasa Indonesia" -> "id"
            else -> "en"
        }

        val context = LocaleHelper.setLocale(base, locale)
        super.attachBaseContext(context ?: base)
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // Create all notification channels used in the app to ensure they're
            // available even if the specific services haven't been started yet
            val notificationManager = getSystemService(NotificationManager::class.java)

            // Alert Monitor Service channel
            val alertChannel = NotificationChannel(
                "water_quality_alerts",
                "Water Quality Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Notifications for water quality parameters"
                enableLights(true)
                lightColor = android.graphics.Color.RED
                enableVibration(true)
                setShowBadge(true)
            }

            // Prediction Service channel - ditingkatkan dari LOW ke DEFAULT
            val predictionChannel = NotificationChannel(
                "water_quality_predictions",
                "Water Quality Predictions",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Automatic water quality predictions"
                enableLights(true)
                lightColor = android.graphics.Color.BLUE
                enableVibration(true)
                setShowBadge(true)
            }

            val serviceChannel = NotificationChannel(
                "foreground_service",
                "Background Services",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = "Persistent background services"
                setShowBadge(false)
                enableLights(false)
                enableVibration(false)
                setSound(null, null)
                lockscreenVisibility = 1
            }

            // Register all channels
            notificationManager.createNotificationChannels(
                listOf(alertChannel, predictionChannel, serviceChannel)
            )
        }
    }

    private fun initializeFCM() {
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            if (!task.isSuccessful) {
                Log.w(TAG, "Failed to get FCM token", task.exception)
                logToFile("Failed to get FCM token: ${task.exception?.message}")
                return@addOnCompleteListener
            }

            val token = task.result
            Log.d(TAG, "FCM Token: $token")
            logToFile("FCM Token received: ${token.take(10)}...")

            // Save token if user is logged in
            if (userRepository.isUserLoggedIn()) {
                saveFCMToken(token)
            }
        }
    }

    private fun setupAuthStateListener() {
        FirebaseAuth.getInstance().addAuthStateListener { auth ->
            val user = auth.currentUser
            if (user != null) {
                Log.d(TAG, "User logged in: ${user.uid}")
                logToFile("User logged in: ${user.uid}")

                //  Delay start services untuk memastikan database ready
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        // Wait a bit for user profile to be ready
                        delay(1000)

                        // Start services
                        startAllServices()

                        // Update FCM token dengan retry
                        FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
                            CoroutineScope(Dispatchers.IO).launch {
                                try {
                                    userRepository.saveFCMToken(token)
                                    logToFile("FCM token saved after login")
                                } catch (e: Exception) {
                                    Log.e(TAG, "Error saving FCM token after login", e)
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Error in auth state listener", e)
                    }
                }
            } else {
                Log.d(TAG, "User logged out")
                logToFile("User logged out")

                // Stop services
                stopAllServices()
            }
        }
    }

    private fun saveFCMToken(token: String) {
        val currentUser = userRepository.getCurrentUser() ?: return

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

    /**
     * Start all background services
     */
    fun startAllServices() {
        if (isServiceStarted) {
            Log.d(TAG, "Services already started, skipping")
            return
        }

        // Start AlertMonitorService
        startAlertMonitorService()

        // Start PredictionService with delay flag
        startPredictionService()

        isServiceStarted = true
    }

    /**
     * Stop all background services
     */
    fun stopAllServices() {
        // Stop AlertMonitorService
        stopAlertMonitorService()

        // Stop PredictionService
        stopPredictionService()

        isServiceStarted = false
    }

    private fun startAlertMonitorService() {
        val intent = Intent(this, AlertMonitorService::class.java).apply {
            action = AlertMonitorService.ACTION_START_SERVICE
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
            Log.d(TAG, "AlertMonitorService started")
            logToFile("AlertMonitorService started")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start AlertMonitorService", e)
            logToFile("Failed to start AlertMonitorService: ${e.message}")
        }
    }

    private fun stopAlertMonitorService() {
        val intent = Intent(this, AlertMonitorService::class.java).apply {
            action = AlertMonitorService.ACTION_STOP_SERVICE
        }
        try {
            startService(intent)
            Log.d(TAG, "AlertMonitorService stopped")
            logToFile("AlertMonitorService stopped")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to stop AlertMonitorService", e)
            logToFile("Failed to stop AlertMonitorService: ${e.message}")
        }
    }

    private fun startPredictionService() {
        val intent = Intent(this, PredictionService::class.java).apply {
            action = PredictionService.ACTION_START_SERVICE
            // Tambahkan flag initialStartup untuk memberi tahu layanan ini adalah startup awal
            putExtra("initialStartup", true)
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
            Log.d(TAG, "PredictionService started with auto-prediction every 3 hours (delayed)")
            logToFile("PredictionService started with auto-prediction every 3 hours (delayed)")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start PredictionService", e)
            logToFile("Failed to start PredictionService: ${e.message}")
        }
    }

    private fun stopPredictionService() {
        val intent = Intent(this, PredictionService::class.java).apply {
            action = PredictionService.ACTION_STOP_SERVICE
        }
        try {
            startService(intent)
            Log.d(TAG, "PredictionService stopped")
            logToFile("PredictionService stopped")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to stop PredictionService", e)
            logToFile("Failed to stop PredictionService: ${e.message}")
        }
    }

    /**
     * Log message to debug file
     */
    fun logToFile(message: String) {
        try {
            val logDir = getExternalFilesDir("logs")
            if (!logDir?.exists()!!) {
                logDir.mkdirs()
            }

            val today = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
            val logFile = File(logDir, "banyu_app_$today.log")

            val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault()).format(Date())
            val logMessage = "$timestamp: $message\n"

            logFile.appendText(logMessage)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to write to log file: ${e.message}")
        }
    }
}