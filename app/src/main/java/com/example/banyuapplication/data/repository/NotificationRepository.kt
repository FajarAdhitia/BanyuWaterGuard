package com.example.banyuapplication.data.repository

import com.example.banyuapplication.data.source.firebase.NotificationRealtimeDataSource
import com.example.banyuapplication.model.Notification
import kotlinx.coroutines.flow.Flow

class NotificationRepository {
    private val notificationDataSource = NotificationRealtimeDataSource()

    fun getDeviceNotificationsFlow(userId: String, deviceId: String): Flow<List<Notification>> {
        return notificationDataSource.getDeviceNotificationsFlow(userId, deviceId)
    }

    fun getAllNotificationsFlow(userId: String): Flow<List<Notification>> {
        return notificationDataSource.getAllNotificationsFlow(userId)
    }

    suspend fun addNotification(userId: String, notification: Notification): Result<String> {
        return notificationDataSource.saveNotification(userId, notification)
    }

    suspend fun markNotificationAsRead(userId: String, notificationId: String): Result<Unit> {
        return notificationDataSource.markNotificationAsRead(userId, notificationId)
    }

    /**
     * Smart dismiss - menghapus notifikasi dan yang mirip dari database (hard delete)
     */
    suspend fun dismissNotification(userId: String, notificationId: String): Result<Unit> {
        return notificationDataSource.dismissNotificationEnhanced(userId, notificationId, hardDelete = true)
    }

    suspend fun getUnreadNotificationsCount(userId: String): Int {
        return notificationDataSource.getUnreadNotificationsCount(userId)
    }

    suspend fun markAllNotificationsAsRead(userId: String, notifications: List<Notification>): Result<Unit> {
        return notificationDataSource.markAllNotificationsAsRead(userId, notifications)
    }
}