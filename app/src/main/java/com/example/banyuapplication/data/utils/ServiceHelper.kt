package com.example.banyuapplication.data.utils

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.example.banyuapplication.BanyuApplication
import com.example.banyuapplication.receiver.BackgroundServiceWorker
import com.example.banyuapplication.service.AlertMonitorService
import com.example.banyuapplication.service.PredictionService

/**
 * Helper class for managing services
 */
class ServiceHelper {
    companion object {
        private const val TAG = "ServiceHelper"
        // Flag untuk menandai apakah sedang dalam proses start/stop services
        private var isManagingServices = false

        /**
         * Start all background services
         */
        fun startAllServices(context: Context) {
            // Tandai bahwa kita sedang mengelola services
            isManagingServices = true

            try {
                // Reset status notifikasi sebelum memulai layanan
                ServiceNotificationManager.resetNotificationStatus()

                // Mulai layanan dengan urutan tertentu
                // (Alert service pertama karena biasanya lebih penting)
                startAlertMonitorService(context)
                startPredictionService(context)
                BackgroundServiceWorker.runOnce(context)

                Log.d(TAG, "All services started")
                logToFile(context, "All services started")
            } finally {
                isManagingServices = false
            }
        }

        /**
         * Restart all services (stop and start)
         */
        fun restartAllServices(context: Context) {
            isManagingServices = true

            try {
                stopAllServices(context)

                // Small delay to ensure services have time to shut down
                Thread.sleep(500)

                // Reset status notifikasi setelah menghentikan semua layanan
                ServiceNotificationManager.resetNotificationStatus()

                startAllServices(context)

                Log.d(TAG, "All services restarted")
                logToFile(context, "All services restarted")
            } finally {
                isManagingServices = false
            }
        }

        /**
         * Start the AlertMonitorService
         */
        fun startAlertMonitorService(context: Context) {
            val intent = Intent(context, AlertMonitorService::class.java).apply {
                action = AlertMonitorService.ACTION_START_SERVICE
            }

            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
                Log.d(TAG, "AlertMonitorService started")
                logToFile(context, "AlertMonitorService started")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start AlertMonitorService", e)
                logToFile(context, "Failed to start AlertMonitorService: ${e.message}")
            }
        }

        /**
         * Start the PredictionService
         */
        fun startPredictionService(context: Context) {
            val intent = Intent(context, PredictionService::class.java).apply {
                action = PredictionService.ACTION_START_SERVICE
            }

            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
                Log.d(TAG, "PredictionService started")
                logToFile(context, "PredictionService started")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start PredictionService", e)
                logToFile(context, "Failed to start PredictionService: ${e.message}")
            }
        }

        /**
         * Stop all services
         */
        fun stopAllServices(context: Context) {
            isManagingServices = true

            try {
                stopPredictionService(context)
                stopAlertMonitorService(context)

                // Reset status notifikasi setelah menghentikan semua layanan
                ServiceNotificationManager.resetNotificationStatus()

                Log.d(TAG, "All services stopped")
                logToFile(context, "All services stopped")
            } finally {
                isManagingServices = false
            }
        }

        /**
         * Stop the AlertMonitorService
         */
        fun stopAlertMonitorService(context: Context) {
            val intent = Intent(context, AlertMonitorService::class.java).apply {
                action = AlertMonitorService.ACTION_STOP_SERVICE
            }

            try {
                context.startService(intent)
                Log.d(TAG, "AlertMonitorService stopped")
                logToFile(context, "AlertMonitorService stopped")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to stop AlertMonitorService", e)
                logToFile(context, "Failed to stop AlertMonitorService: ${e.message}")
            }
        }

        /**
         * Stop the PredictionService
         */
        fun stopPredictionService(context: Context) {
            val intent = Intent(context, PredictionService::class.java).apply {
                action = PredictionService.ACTION_STOP_SERVICE
            }

            try {
                context.startService(intent)
                Log.d(TAG, "PredictionService stopped")
                logToFile(context, "PredictionService stopped")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to stop PredictionService", e)
                logToFile(context, "Failed to stop PredictionService: ${e.message}")
            }
        }

        /**
         * Force a manual prediction for a specific device
         * Diperbaiki untuk tidak menggunakan notifikasi jika sudah ada service yang berjalan
         */
        fun triggerManualPrediction(context: Context, deviceId: String? = null) {
            val intent = Intent(context, PredictionService::class.java).apply {
                action = PredictionService.ACTION_FORCE_PREDICTION
                deviceId?.let {
                    putExtra("deviceId", it)
                }

                // Jika service berjalan dan menampilkan notifikasi
                if (isServiceRunning(context, PredictionService::class.java) ||
                    isServiceRunning(context, AlertMonitorService::class.java)) {
                    // Suppress notifikasi agar tidak muncul notifikasi baru
                    putExtra("suppressNotification", true)
                }
            }

            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
                Log.d(TAG, "Manual prediction triggered" + (deviceId?.let { " for device $it" } ?: ""))
                logToFile(context, "Manual prediction triggered" + (deviceId?.let { " for device $it" } ?: ""))
            } catch (e: Exception) {
                Log.e(TAG, "Failed to trigger manual prediction", e)
                logToFile(context, "Failed to trigger manual prediction: ${e.message}")
            }
        }

        /**
         * Check if a specific service is running
         */
        fun isServiceRunning(context: Context, serviceClass: Class<*>): Boolean {
            try {
                val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                @Suppress("DEPRECATION") // Still the most reliable way to check
                for (service in manager.getRunningServices(Integer.MAX_VALUE)) {
                    if (serviceClass.name == service.service.className) {
                        return true
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error checking if service is running", e)
            }
            return false
        }

        /**
         * Log to application log file
         */
        private fun logToFile(context: Context, message: String) {
            try {
                (context.applicationContext as? BanyuApplication)?.logToFile(message)
            } catch (e: Exception) {
                Log.e(TAG, "Error logging to file", e)
            }
        }
    }
}