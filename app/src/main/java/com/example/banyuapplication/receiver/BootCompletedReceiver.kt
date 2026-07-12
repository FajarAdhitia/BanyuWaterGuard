package com.example.banyuapplication.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.example.banyuapplication.BanyuApplication
import com.example.banyuapplication.service.AlertMonitorService
import com.example.banyuapplication.service.PredictionService
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class BootCompletedReceiver : BroadcastReceiver() {
    private val TAG = "BootReceiver"
    private val coroutineScope = CoroutineScope(Dispatchers.IO)

    override fun onReceive(context: Context, intent: Intent) {
        Log.d(TAG, "Received intent: ${intent.action}")
        logToFile(context, "Received intent: ${intent.action}")

        val actions = listOf(
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            "android.intent.action.MY_PACKAGE_REPLACED",
            Intent.ACTION_LOCKED_BOOT_COMPLETED // Added for early boot on some devices
        )

        if (intent.action in actions) {
            // Use coroutine to handle delayed startup and prevent ANR
            coroutineScope.launch {
                // Wait a bit to ensure system is fully initialized
                delay(5000) // 5 seconds delay

                // First, schedule and run the WorkManager worker
                BackgroundServiceWorker.schedule(context)
                BackgroundServiceWorker.runOnce(context)

                // Then start services directly if user is logged in
                val currentUser = FirebaseAuth.getInstance().currentUser
                if (currentUser != null) {
                    Log.d(TAG, "Starting services after boot for user: ${currentUser.uid}")
                    logToFile(context, "Starting services after boot for user: ${currentUser.uid}")

                    // Start AlertMonitorService
                    startAlertMonitorService(context)

                    // Start PredictionService
                    startPredictionService(context)
                } else {
                    Log.d(TAG, "No user logged in, not starting services directly after boot")
                    logToFile(context, "No user logged in after boot, relying on WorkManager")
                }
            }
        }
    }

    private fun startAlertMonitorService(context: Context) {
        val alertIntent = Intent(context, AlertMonitorService::class.java).apply {
            action = AlertMonitorService.ACTION_START_SERVICE
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(alertIntent)
            } else {
                context.startService(alertIntent)
            }
            Log.d(TAG, "AlertMonitorService started after boot")
            logToFile(context, "AlertMonitorService started after boot")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start AlertMonitorService after boot", e)
            logToFile(context, "Failed to start AlertMonitorService: ${e.message}")
        }
    }

    private fun startPredictionService(context: Context) {
        val predictionIntent = Intent(context, PredictionService::class.java).apply {
            action = PredictionService.ACTION_START_SERVICE
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(predictionIntent)
            } else {
                context.startService(predictionIntent)
            }
            Log.d(TAG, "PredictionService started after boot")
            logToFile(context, "PredictionService started after boot")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start PredictionService after boot", e)
            logToFile(context, "Failed to start PredictionService: ${e.message}")
        }
    }

    private fun logToFile(context: Context, message: String) {
        try {
            (context.applicationContext as? BanyuApplication)?.logToFile(message)
                ?: Log.d(TAG, "Application instance not available for logging: $message")
        } catch (e: Exception) {
            Log.e(TAG, "Error logging to file: ${e.message}")
        }
    }
}