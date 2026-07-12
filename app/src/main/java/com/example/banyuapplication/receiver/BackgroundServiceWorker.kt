package com.example.banyuapplication.receiver

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.work.*
import com.example.banyuapplication.data.repository.UserRepository
import com.example.banyuapplication.service.AlertMonitorService
import com.example.banyuapplication.service.PredictionService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class BackgroundServiceWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    private val userRepository = UserRepository()

    companion object {
        private const val TAG = "BackgroundServiceWorker"
        private const val WORK_NAME = "background_service_worker"

        /**
         * Schedules the worker to run periodically
         */
        fun schedule(context: Context) {
            Log.d(TAG, "Scheduling background service worker")

            // Create a periodic work request that runs every 15 minutes
            val workRequest = PeriodicWorkRequestBuilder<BackgroundServiceWorker>(
                15, TimeUnit.MINUTES
            )
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .setBackoffCriteria(
                    BackoffPolicy.LINEAR,
                    10, TimeUnit.MINUTES
                )
                .build()

            // Schedule the work as a unique, replacing any existing one
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.REPLACE,
                workRequest
            )
        }

        /**
         * Immediately runs the worker once
         */
        fun runOnce(context: Context) {
            Log.d(TAG, "Running background service worker once")

            val workRequest = OneTimeWorkRequestBuilder<BackgroundServiceWorker>()
                .build()

            WorkManager.getInstance(context).enqueue(workRequest)
        }
    }

    override suspend fun doWork(): Result {
        Log.d(TAG, "Background service worker running")

        // Switch to IO dispatcher for network operations
        return withContext(Dispatchers.IO) {
            try {
                // Check if user is logged in
                if (!userRepository.isUserLoggedIn()) {
                    Log.d(TAG, "User not logged in, skipping service check")
                    return@withContext Result.success()
                }

                val alertRunning = isAlertServiceRunning()
                val predictionRunning = isPredictionServiceRunning()

                Log.d(TAG, "Service status check - Alert: $alertRunning, Prediction: $predictionRunning")

                // Start services if needed
                if (!alertRunning) {
                    startAlertMonitorService()
                }

                if (!predictionRunning) {
                    startPredictionService()
                }

                // PENTING: Jangan memicu prediksi secara langsung di sini
                // Biarkan layanan PredictionService menangani dengan penundaan

                return@withContext Result.success()
            } catch (e: Exception) {
                Log.e(TAG, "Error in background service worker", e)
                return@withContext Result.retry()
            }
        }
    }

    // Metode untuk memeriksa apakah AlertMonitorService berjalan
    private fun isAlertServiceRunning(): Boolean {
        try {
            val intent = Intent(applicationContext, AlertMonitorService::class.java)

            //  Gunakan PendingIntent.FLAG_IMMUTABLE di semua versi Android
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            } else {
                PendingIntent.FLAG_NO_CREATE
            }

            val pendingIntent = PendingIntent.getService(
                applicationContext, 0, intent, flags
            )

            return pendingIntent != null
        } catch (e: Exception) {
            Log.e(TAG, "Error checking if AlertMonitorService is running", e)
            return false
        }
    }

    // Metode untuk memeriksa apakah PredictionService berjalan
    private fun isPredictionServiceRunning(): Boolean {
        try {
            val intent = Intent(applicationContext, PredictionService::class.java)

            //  Gunakan PendingIntent.FLAG_IMMUTABLE di semua versi Android
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            } else {
                PendingIntent.FLAG_NO_CREATE
            }

            val pendingIntent = PendingIntent.getService(
                applicationContext, 1, intent, flags
            )

            return pendingIntent != null
        } catch (e: Exception) {
            Log.e(TAG, "Error checking if PredictionService is running", e)
            return false
        }
    }

    // Memulai AlertMonitorService tanpa memicu prediksi
    private fun startAlertMonitorService() {
        Log.d(TAG, "Starting AlertMonitorService from worker")

        try {
            val intent = Intent(applicationContext, AlertMonitorService::class.java).apply {
                action = AlertMonitorService.ACTION_START_SERVICE
            }

            // Gunakan startService normal alih-alih startForegroundService untuk menghindari batas waktu 5 detik
            // Service akan memanggil startForeground() sendiri di dalam onStartCommand
            applicationContext.startService(intent)

            Log.d(TAG, "AlertMonitorService start request sent successfully")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start AlertMonitorService from worker", e)
        }
    }

    // Memulai PredictionService dengan flag initialStartup
    private fun startPredictionService() {
        Log.d(TAG, "Starting PredictionService from worker")

        try {
            val intent = Intent(applicationContext, PredictionService::class.java).apply {
                action = PredictionService.ACTION_START_SERVICE
                // Tambahkan flag untuk menandai bahwa ini adalah startup awal
                putExtra("initialStartup", true)
            }

            // Gunakan startService normal alih-alih startForegroundService
            applicationContext.startService(intent)

            Log.d(TAG, "PredictionService start request sent successfully")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start PredictionService from worker", e)
        }
    }
}