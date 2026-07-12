package com.example.banyuapplication.ui.notification

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.banyuapplication.R
import com.example.banyuapplication.data.repository.NotificationRepository
import com.example.banyuapplication.data.repository.UserRepository
import com.example.banyuapplication.model.Notification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class NotificationViewModel(application: Application) : AndroidViewModel(application) {
    private val TAG = "NotificationViewModel"
    private val userRepository = UserRepository()
    private val notificationRepository = NotificationRepository()
    private val context = getApplication<Application>().applicationContext

    // State untuk notifikasi (langsung dari repository, tidak ada filtering)
    private val _notifications = MutableStateFlow<List<Notification>>(emptyList())
    val notifications: StateFlow<List<Notification>> = _notifications

    // State untuk jumlah notifikasi yang belum dibaca
    private val _unreadCount = MutableStateFlow(0)
    val unreadCount: StateFlow<Int> = _unreadCount

    // State untuk loading
    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    // State untuk error (using sealed class)
    sealed class ErrorMessage {
        data class ResourceString(@StringRes val resId: Int, val args: List<Any> = emptyList()) : ErrorMessage()
        data class PlainString(val message: String) : ErrorMessage()
    }

    private val _error = MutableStateFlow<ErrorMessage?>(null)
    val error: StateFlow<ErrorMessage?> = _error

    // State untuk success message
    private val _successMessage = MutableStateFlow<ErrorMessage?>(null)
    val successMessage: StateFlow<ErrorMessage?> = _successMessage

    init {
        loadNotifications()
    }

    fun loadNotifications() {
        val user = userRepository.getCurrentUser() ?: return

        viewModelScope.launch {
            _isLoading.value = true
            notificationRepository.getAllNotificationsFlow(user.uid)
                .catch { e ->
                    Log.e(TAG, "Error loading notifications", e)
                    setError(R.string.error_loading_notifications)
                    _isLoading.value = false
                }
                .collect { rawNotificationList ->
                    // Filter duplikat menggunakan EXACT MATCH logic yang sama dengan dismiss
                    val filteredNotifications = filterExactDuplicates(rawNotificationList)
                    _notifications.value = filteredNotifications

                    // Update unread count berdasarkan filtered data
                    updateUnreadCount(filteredNotifications)

                    _isLoading.value = false

                    Log.d(TAG, "Notifications updated: Raw=${rawNotificationList.size}, Filtered=${filteredNotifications.size}")
                }
        }
    }

    /**
     * Filter notifikasi menggunakan EXACT MATCH logic yang sama dengan smart dismiss
     * Hanya menampilkan 1 notifikasi untuk setiap group yang identik
     */
    private fun filterExactDuplicates(notifications: List<Notification>): List<Notification> {
        if (notifications.isEmpty()) return notifications

        // Group notifications berdasarkan exact match criteria
        val grouped = notifications.groupBy { notification ->
            // Key yang sama dengan logic di smart dismiss
            Triple(
                Triple(notification.deviceId, notification.parameter.lowercase(), notification.timestamp?.time ?: 0L),
                notification.value,
                Pair(notification.minThreshold, notification.maxThreshold)
            )
        }

        Log.d(TAG, "Filtering exact duplicates: ${notifications.size} raw -> ${grouped.size} groups")

        // Untuk setiap group, ambil yang prioritas tinggi (unread first, then latest ID)
        val filteredNotifications = grouped.values.map { identicalNotifications ->
            if (identicalNotifications.size == 1) {
                identicalNotifications.first()
            } else {
                // Pilih berdasarkan prioritas: unread > read, then latest ID
                val selected = identicalNotifications
                    .sortedWith(compareBy<Notification> { it.read }.thenByDescending { it.id })
                    .first()

                Log.d(TAG, "Exact duplicates found: ${identicalNotifications.size} notifications, kept ID=${selected.id}")
                selected
            }
        }

        // Sort hasil akhir berdasarkan timestamp (terbaru dulu)
        val sortedResult = filteredNotifications.sortedByDescending { it.timestamp?.time ?: 0L }

        Log.d(TAG, "Exact duplicate filtering result: ${notifications.size} -> ${sortedResult.size} notifications")

        return sortedResult
    }

    /**
     * Update unread count berdasarkan notifikasi
     */
    private fun updateUnreadCount(notifications: List<Notification>) {
        val count = notifications.count { !it.read }
        _unreadCount.value = count
        Log.d(TAG, "Unread count updated to: $count")
    }

    /**
     * Public method untuk refresh unread count
     */
    fun refreshUnreadCount() {
        val notifications = _notifications.value
        updateUnreadCount(notifications)
    }

    fun markAsRead(notificationId: String) {
        val user = userRepository.getCurrentUser() ?: return

        viewModelScope.launch {
            try {
                val result = notificationRepository.markNotificationAsRead(user.uid, notificationId)

                if (result.isSuccess) {
                    // Update local state immediately untuk responsivitas UI
                    updateLocalNotificationStatus(notificationId, true)
                    setSuccessMessage(R.string.notification_marked_read)
                } else {
                    Log.e(TAG, "Failed to mark as read: ${result.exceptionOrNull()?.message}")
                    setError(R.string.error_marking_notification_read)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error marking notification as read", e)
                setError(R.string.error_marking_notification_read)
            }
        }
    }

    fun dismissNotification(notificationId: String) {
        val user = userRepository.getCurrentUser() ?: return

        viewModelScope.launch {
            try {
                val result = notificationRepository.dismissNotification(user.uid, notificationId)

                if (result.isSuccess) {
                    // Firebase listener akan otomatis update UI
                    // Tidak ada success message - langsung hilang saja
                    Log.d(TAG, "Notification dismissed successfully (including exact duplicates)")
                } else {
                    Log.e(TAG, "Failed to dismiss notification: ${result.exceptionOrNull()?.message}")
                    setError(R.string.error_dismissing_notification)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error dismissing notification", e)
                setError(R.string.error_dismissing_notification)
            }
        }
    }

    fun markAllAsRead() {
        val user = userRepository.getCurrentUser() ?: return
        val notificationList = _notifications.value

        if (notificationList.isEmpty()) {
            setError(R.string.no_notifications_to_mark)
            return
        }

        viewModelScope.launch {
            try {
                val result = notificationRepository.markAllNotificationsAsRead(user.uid, notificationList)

                if (result.isSuccess) {
                    // Update local state immediately
                    updateAllLocalNotificationsAsRead()
                    setSuccessMessage(R.string.all_notifications_marked_read)
                } else {
                    Log.e(TAG, "Failed to mark all as read: ${result.exceptionOrNull()?.message}")
                    setError(R.string.error_marking_all_notifications_read)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error marking all notifications as read", e)
                setError(R.string.error_marking_all_notifications_read)
            }
        }
    }

    /**
     * Update status notifikasi di local state untuk responsivitas UI
     */
    private fun updateLocalNotificationStatus(notificationId: String, isRead: Boolean) {
        val updatedNotifications = _notifications.value.map { notification ->
            if (notification.id == notificationId) {
                notification.copy(read = isRead)
            } else {
                notification
            }
        }
        _notifications.value = updatedNotifications

        // Update unread count
        updateUnreadCount(updatedNotifications)
    }

    /**
     * Mark semua notifikasi sebagai read di local state
     */
    private fun updateAllLocalNotificationsAsRead() {
        val updatedNotifications = _notifications.value.map { it.copy(read = true) }
        _notifications.value = updatedNotifications

        // Reset unread count to 0
        _unreadCount.value = 0
    }

    // Private helper functions for error/success messages
    private fun setError(@StringRes resId: Int, vararg args: Any) {
        _error.value = ErrorMessage.ResourceString(resId, args.toList())
    }

    private fun setError(message: String) {
        _error.value = ErrorMessage.PlainString(message)
    }

    private fun setSuccessMessage(@StringRes resId: Int, vararg args: Any) {
        _successMessage.value = ErrorMessage.ResourceString(resId, args.toList())
    }

    private fun setSuccessMessage(message: String) {
        _successMessage.value = ErrorMessage.PlainString(message)
    }

    fun clearError() {
        _error.value = null
    }

    fun clearSuccessMessage() {
        _successMessage.value = null
    }

    // Function to format timestamp with current locale
    fun formatTimestamp(timestamp: Long): String {
        if (timestamp <= 0) return getString(R.string.unknown_time)

        val now = System.currentTimeMillis()
        val diff = now - timestamp

        return when {
            diff < 60000 -> getString(R.string.just_now)
            diff < 3600000 -> getString(R.string.minutes_ago, diff / 60000)
            diff < 86400000 -> getString(R.string.hours_ago, diff / 3600000)
            diff < 604800000 -> getString(R.string.days_ago, diff / 86400000)
            else -> {
                // Format with locale-specific formatter
                val locale = getCurrentLocale()
                SimpleDateFormat("dd MMM yyyy, HH:mm", locale).format(Date(timestamp))
            }
        }
    }

    // Function to format Date with current locale
    fun formatDate(date: Date?): String {
        if (date == null) return getString(R.string.unknown_time)

        val timestamp = date.time
        return formatTimestamp(timestamp)
    }

    // Helper function to get current locale
    private fun getCurrentLocale(): Locale {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            context.resources.configuration.locales[0]
        } else {
            @Suppress("DEPRECATION")
            context.resources.configuration.locale
        }
    }

    // Helper function to get string with current locale
    private fun getString(@StringRes resId: Int, vararg args: Any): String {
        // Create a context with current configuration to ensure we get the right locale
        val config = Configuration(context.resources.configuration)
        val locale = getCurrentLocale()
        config.setLocale(locale)

        val localizedContext = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            context.createConfigurationContext(config)
        } else {
            context
        }

        return if (args.isNotEmpty()) {
            localizedContext.getString(resId, *args)
        } else {
            localizedContext.getString(resId)
        }
    }
}