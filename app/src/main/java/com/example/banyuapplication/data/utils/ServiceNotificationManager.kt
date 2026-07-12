package com.example.banyuapplication.data.utils

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.banyuapplication.MainActivity
import com.example.banyuapplication.R

/**
 * Helper untuk mengelola notifikasi foreground layanan
 * Dibuat untuk menghindari duplikasi notifikasi persistensi dari beberapa layanan
 */
object ServiceNotificationManager {
    private const val TAG = "ServiceNotificationManager"

    // Channel untuk notifikasi service foreground dengan prioritas rendah
    private const val SERVICE_CHANNEL_ID = "banyu_services_channel"

    // ID notifikasi yang sama untuk semua layanan foreground
    const val SHARED_FOREGROUND_SERVICE_ID = 1339

    // Flag untuk melacak apakah notifikasi sudah ditampilkan oleh layanan lain
    @Volatile
    private var isNotificationDisplayed = false

    /**
     * Membuat channel notifikasi untuk layanan foreground
     */
    fun createServiceNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val name = "Banyu Services"
            val descriptionText = "Notifikasi untuk layanan yang berjalan di latar belakang"
            val importance = NotificationManager.IMPORTANCE_MIN
            val channel = NotificationChannel(SERVICE_CHANNEL_ID, name, importance).apply {
                description = descriptionText
                enableLights(false)
                enableVibration(false)
                setShowBadge(false)
            }

            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
            Log.d(TAG, "Service notification channel created")
        }
    }

    /**
     * Membuat notifikasi untuk layanan foreground
     */
    fun createForegroundNotification(context: Context): Notification {
        val notificationIntent = Intent(context, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            context, 0, notificationIntent,
            PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(context, SERVICE_CHANNEL_ID)
            .setContentTitle("Banyu")
            .setContentText("Aplikasi Monitoring Aktif")
            .setSmallIcon(R.drawable.logo_apps)
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .build()
    }

    /**
     * Menandai bahwa notifikasi sudah ditampilkan
     */
    fun markNotificationDisplayed() {
        isNotificationDisplayed = true
        Log.d(TAG, "Notification marked as displayed")
    }

    /**
     * Memeriksa apakah notifikasi layanan sudah ditampilkan
     */
    fun isNotificationAlreadyDisplayed(): Boolean {
        return isNotificationDisplayed
    }

    /**
     * Me-reset status notifikasi (dipanggil saat semua layanan dihentikan)
     */
    fun resetNotificationStatus() {
        isNotificationDisplayed = false
        Log.d(TAG, "Notification status reset")
    }
}