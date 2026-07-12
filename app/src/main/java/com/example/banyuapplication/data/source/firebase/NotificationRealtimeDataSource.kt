package com.example.banyuapplication.data.source.firebase

import android.util.Log
import com.example.banyuapplication.model.Notification
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import kotlin.math.abs

class NotificationRealtimeDataSource {
    private val TAG = "NotificationRealtime"
    private val database = FirebaseDatabase.getInstance()


    // Mendapatkan notifikasi untuk satu perangkat tertentu (real-time)
    fun getDeviceNotificationsFlow(userId: String, deviceId: String): Flow<List<Notification>> = callbackFlow {
        Log.d(TAG, "Getting notifications flow for device $deviceId")

        val notificationsRef = database.getReference("users/$userId/notifications")
            .orderByChild("deviceId")
            .equalTo(deviceId)

        val listener = notificationsRef.addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val notifications = mutableListOf<Notification>()

                for (childSnapshot in snapshot.children) {
                    val notification = childSnapshot.getValue(Notification::class.java)
                    if (notification != null && !notification.dismissed) {
                        // Pastikan ID tersimpan dari key node
                        notification.id = childSnapshot.key ?: notification.id
                        notifications.add(notification)
                    }
                }

                // Urutkan berdasarkan timestamp (terbaru dulu)
                notifications.sortByDescending { it.timestamp?.time ?: 0 }

                Log.d(TAG, "Retrieved ${notifications.size} notifications for device $deviceId")
                trySend(notifications)
            }

            override fun onCancelled(error: DatabaseError) {
                Log.e(TAG, "Error getting notifications", error.toException())
                trySend(emptyList())
            }
        })

        awaitClose {
            Log.d(TAG, "Closing notifications flow for device $deviceId")
            notificationsRef.removeEventListener(listener)
        }
    }

    // Mendapatkan semua notifikasi untuk user (real-time)
    fun getAllNotificationsFlow(userId: String): Flow<List<Notification>> = callbackFlow {
        Log.d(TAG, "Getting all notifications flow for user $userId")

        val notificationsRef = database.getReference("users/$userId/notifications")
            .orderByChild("dismissed")
            .equalTo(false)

        val listener = notificationsRef.addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val notifications = mutableListOf<Notification>()

                for (childSnapshot in snapshot.children) {
                    val notification = childSnapshot.getValue(Notification::class.java)
                    if (notification != null) {
                        // Pastikan ID tersimpan dari key node
                        notification.id = childSnapshot.key ?: notification.id
                        notifications.add(notification)
                    }
                }

                // Urutkan berdasarkan timestamp (terbaru dulu)
                notifications.sortByDescending { it.timestamp?.time ?: 0 }

                Log.d(TAG, "Retrieved ${notifications.size} notifications for user $userId")
                trySend(notifications)
            }

            override fun onCancelled(error: DatabaseError) {
                Log.e(TAG, "Error getting all notifications", error.toException())
                trySend(emptyList())
            }
        })

        awaitClose {
            Log.d(TAG, "Closing all notifications flow")
            notificationsRef.removeEventListener(listener)
        }
    }

    // Menambahkan notifikasi baru
    suspend fun saveNotification(userId: String, notification: Notification): Result<String> {
        return try {
            Log.d(TAG, "Saving notification for device ${notification.deviceId}")

            val notificationsRef = database.getReference("users/$userId/notifications")
            val newNotificationRef = notificationsRef.push()

            // Pastikan ID tersimpan
            val notificationWithId = notification.copy(id = newNotificationRef.key ?: "")

            // Log detail notifikasi untuk debugging
            Log.d(TAG, "Notification object to save: $notificationWithId")

            newNotificationRef.setValue(notificationWithId).await()

            Log.d(TAG, "Notification saved with ID: ${newNotificationRef.key}")
            Result.success(newNotificationRef.key ?: "")
        } catch (e: Exception) {
            Log.e(TAG, "Error saving notification", e)
            Result.failure(e)
        }
    }

    // Menandai notifikasi sebagai sudah dibaca
    suspend fun markNotificationAsRead(userId: String, notificationId: String): Result<Unit> {
        return try {
            Log.d(TAG, "Marking notification $notificationId as read")

            database.getReference("users/$userId/notifications/$notificationId")
                .child("read")
                .setValue(true)
                .await()

            Log.d(TAG, "Notification marked as read")
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Error marking notification as read", e)
            Result.failure(e)
        }
    }

    /**
     * ENHANCED: Smart dismiss dengan hard delete - menghapus notifikasi dan yang mirip dari database
     */
    suspend fun dismissNotificationEnhanced(
        userId: String,
        notificationId: String,
        hardDelete: Boolean = true
    ): Result<Unit> {
        return try {
            Log.d(TAG, "Starting smart dismiss for notification $notificationId")

            // STEP 1: Get target notification sebelum dihapus
            val targetSnapshot = database.getReference("users/$userId/notifications/$notificationId")
                .get()
                .await()

            if (!targetSnapshot.exists()) {
                Log.w(TAG, "Notification $notificationId not found")
                return Result.failure(Exception("Notification not found"))
            }

            val targetNotification = targetSnapshot.getValue(Notification::class.java)?.apply {
                id = targetSnapshot.key ?: ""
            }

            if (targetNotification == null) {
                Log.e(TAG, "Failed to parse target notification")
                return Result.failure(Exception("Failed to parse notification"))
            }

            Log.d(TAG, "Target: device=${targetNotification.deviceId}, param=${targetNotification.parameter}, value=${targetNotification.value}")

            // STEP 2: Find similar notifications
            val similarNotifications = findSimilarNotifications(userId, targetNotification)
            Log.d(TAG, "Found ${similarNotifications.size} similar notifications to delete")

            // STEP 3: Prepare batch delete
            val updates = mutableMapOf<String, Any?>()

            // Delete target notification
            updates["users/$userId/notifications/$notificationId"] = null

            // Delete similar notifications
            similarNotifications.forEach { similarNotif ->
                updates["users/$userId/notifications/${similarNotif.id}"] = null
                Log.d(TAG, "Will delete similar: ${similarNotif.id} (${similarNotif.parameter}=${similarNotif.value})")
            }

            // STEP 4: Execute batch delete
            database.reference.updateChildren(updates).await()

            val totalDeleted = 1 + similarNotifications.size
            Log.d(TAG, "Successfully deleted $totalDeleted notifications")

            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Error in smart dismiss", e)
            Result.failure(e)
        }
    }

    /**
     * Find notifications yang mirip berdasarkan device, parameter, timestamp dan value
     */
    private suspend fun findSimilarNotifications(userId: String, targetNotification: Notification): List<Notification> {
        return try {
            // Get all notifications for user
            val allNotificationsSnapshot = database.getReference("users/$userId/notifications")
                .get()
                .await()

            val similarNotifications = mutableListOf<Notification>()

            for (childSnapshot in allNotificationsSnapshot.children) {
                val notification = childSnapshot.getValue(Notification::class.java)?.apply {
                    id = childSnapshot.key ?: ""
                }

                if (notification != null &&
                    notification.id != targetNotification.id &&
                    !notification.dismissed &&
                    areNotificationsSimilar(targetNotification, notification)) {

                    similarNotifications.add(notification)
                }
            }

            Log.d(TAG, "Similarity check completed: ${similarNotifications.size} similar found")
            similarNotifications
        } catch (e: Exception) {
            Log.e(TAG, "Error finding similar notifications", e)
            emptyList()
        }
    }

    /**
     * Menentukan apakah dua notifikasi mirip
     * LOGIKA BARU: EXACT MATCH ONLY - harus sama persis!
     */
    private fun areNotificationsSimilar(notification1: Notification, notification2: Notification): Boolean {
        // Must be EXACTLY same device
        if (notification1.deviceId != notification2.deviceId) {
            Log.d(TAG, "Different device: ${notification1.deviceId} vs ${notification2.deviceId}")
            return false
        }

        // Must be EXACTLY same parameter
        if (notification1.parameter.lowercase() != notification2.parameter.lowercase()) {
            Log.d(TAG, "Different parameter: ${notification1.parameter} vs ${notification2.parameter}")
            return false
        }

        // Must have EXACTLY same timestamp
        val timestamp1 = notification1.timestamp?.time ?: 0L
        val timestamp2 = notification2.timestamp?.time ?: 0L

        if (timestamp1 != timestamp2) {
            Log.d(TAG, "Different timestamp: $timestamp1 vs $timestamp2")
            return false
        }

        // Must have EXACTLY same value (no threshold!)
        if (notification1.value != notification2.value) {
            Log.d(TAG, "Different value: ${notification1.value} vs ${notification2.value}")
            return false
        }

        // BONUS: Also check thresholds untuk memastikan benar-benar identik
        if (notification1.minThreshold != notification2.minThreshold ||
            notification1.maxThreshold != notification2.maxThreshold) {
            Log.d(TAG, "Different thresholds: min(${notification1.minThreshold} vs ${notification2.minThreshold}), max(${notification1.maxThreshold} vs ${notification2.maxThreshold})")
            return false
        }

        Log.d(TAG, "✅ Notifications are EXACTLY identical:")
        Log.d(TAG, "   - Device: ${notification1.deviceId}")
        Log.d(TAG, "   - Parameter: ${notification1.parameter}")
        Log.d(TAG, "   - Timestamp: $timestamp1")
        Log.d(TAG, "   - Value: ${notification1.value}")
        Log.d(TAG, "   - Thresholds: ${notification1.minThreshold}-${notification1.maxThreshold}")

        return true
    }

    // Original dismiss method - sekarang redirect ke enhanced version
    suspend fun dismissNotification(userId: String, notificationId: String): Result<Unit> {
        return dismissNotificationEnhanced(userId, notificationId, hardDelete = true)
    }

    // Mendapatkan jumlah notifikasi yang belum dibaca
    suspend fun getUnreadNotificationsCount(userId: String): Int {
        return try {
            var count = 0

            val snapshot = database.getReference("users/$userId/notifications")
                .orderByChild("read")
                .equalTo(false)
                .get()
                .await()

            for (childSnapshot in snapshot.children) {
                val dismissed = childSnapshot.child("dismissed").getValue(Boolean::class.java) ?: false
                if (!dismissed) {
                    count++
                }
            }

            Log.d(TAG, "Unread notification count: $count")
            count
        } catch (e: Exception) {
            Log.e(TAG, "Error getting unread notifications count", e)
            0
        }
    }

    // Menandai semua notifikasi sebagai sudah dibaca
    suspend fun markAllNotificationsAsRead(userId: String, notifications: List<Notification>): Result<Unit> {
        return try {
            Log.d(TAG, "Marking all notifications as read for user $userId")

            val updates = mutableMapOf<String, Any>()

            for (notification in notifications) {
                if (!notification.read && !notification.dismissed && notification.id.isNotEmpty()) {
                    updates["users/$userId/notifications/${notification.id}/read"] = true
                }
            }

            if (updates.isNotEmpty()) {
                database.reference.updateChildren(updates).await()
                Log.d(TAG, "All notifications marked as read")
            } else {
                Log.d(TAG, "No unread notifications to mark")
            }

            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Error marking all notifications as read", e)
            Result.failure(e)
        }
    }

    // Hard delete dismissed notifications (sudah tidak diperlukan karena langsung hard delete)
    suspend fun hardDeleteDismissedNotifications(userId: String): Result<Unit> {
        return try {
            Log.d(TAG, "Hard deleting dismissed notifications for user $userId")

            val notificationsRef = database.getReference("users/$userId/notifications")
            val snapshot = notificationsRef.get().await()

            val nodesToDelete = mutableListOf<String>()

            for (childSnapshot in snapshot.children) {
                val dismissed = childSnapshot.child("dismissed").getValue(Boolean::class.java) ?: false
                if (dismissed) {
                    childSnapshot.key?.let { nodesToDelete.add(it) }
                }
            }

            // Delete in batch
            val updates = mutableMapOf<String, Any?>()
            for (nodeKey in nodesToDelete) {
                updates["users/$userId/notifications/$nodeKey"] = null
            }

            if (updates.isNotEmpty()) {
                database.reference.updateChildren(updates).await()
                Log.d(TAG, "Hard deleted ${nodesToDelete.size} dismissed notifications")
            }

            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Error hard deleting dismissed notifications", e)
            Result.failure(e)
        }
    }
}