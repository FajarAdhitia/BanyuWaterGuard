package com.example.banyuapplication.data.repository

import android.content.Context
import android.util.Log
import com.example.banyuapplication.model.APModeConfig
import com.example.banyuapplication.model.Device
import com.example.banyuapplication.model.SensorData
import com.example.banyuapplication.data.source.firebase.FirestoreSource
import com.example.banyuapplication.data.source.firebase.RealtimeDatabaseSource
import com.example.banyuapplication.model.DeviceDetailedStatus
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.GenericTypeIndicator
import com.google.firebase.database.ValueEventListener
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DeviceRepository(
    private val realtimeDbSource: RealtimeDatabaseSource = RealtimeDatabaseSource(),
    private val firestoreSource: FirestoreSource = FirestoreSource()
) {
    private val TAG = "DeviceRepository"

    //  Database instance untuk consistency
    private val database = FirebaseDatabase.getInstance()

    // Konstanta untuk deteksi status online dengan lebih ketat
    private val ONLINE_THRESHOLD = 60 * 1000L // 1 menit
    private val RECENT_DATA_THRESHOLD = 120 * 1000L // 2 menit
    private val OFFLINE_THRESHOLD = 10 * 60 * 1000L // 10 menit

    // Format waktu untuk logging
    private val dateFormat = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.getDefault())
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    fun getUserDevices(userId: String): Flow<List<Device>> {
        val deviceIdsFlow = realtimeDbSource.getUserDevicesFlow(userId)

        return deviceIdsFlow.combine(firestoreSource.getUserDevicesFlow(userId)) { deviceIds, firestoreDevices ->
            val deviceMap = firestoreDevices.associateBy { it.id }

            deviceIds.map { deviceId ->
                deviceMap[deviceId] ?: Device(id = deviceId)
            }
        }
    }

    fun getSensorDataFlow(deviceId: String): Flow<SensorData> {
        return realtimeDbSource.getSensorDataFlow(deviceId)
    }

    /**
     * Mendapatkan aliran status online perangkat langsung dari Realtime Database
     */
    fun getOnlineStatusFlow(deviceId: String): Flow<Boolean> = callbackFlow {
        Log.d(TAG, "Starting online status flow for device: $deviceId")

        val listener = database
            .getReference("devices")
            .child(deviceId)
            .child("status")
            .child("isOnline")
            .addValueEventListener(object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    val isOnline = snapshot.getValue(Boolean::class.java) ?: false
                    Log.d(TAG, "Device $deviceId online status changed to: $isOnline")
                    trySend(isOnline)
                }

                override fun onCancelled(error: DatabaseError) {
                    Log.e(TAG, "Error listening to online status: ${error.message}", error.toException())
                }
            })

        awaitClose {
            Log.d(TAG, "Stopping online status flow for device: $deviceId")
            database
                .getReference("devices")
                .child(deviceId)
                .child("status")
                .child("isOnline")
                .removeEventListener(listener)
        }
    }

    /**
     * Mendapatkan status online langsung dari Firebase (single call)
     */
    suspend fun getDeviceOnlineStatus(deviceId: String): Boolean {
        return try {
            Log.d(TAG, "Getting online status for device $deviceId directly from status node")

            val snapshot = database
                .getReference("devices")
                .child(deviceId)
                .child("status")
                .child("isOnline")
                .get()
                .await()

            val isOnline = snapshot.getValue(Boolean::class.java) ?: false
            Log.d(TAG, "Device $deviceId online status from status node: $isOnline")
            isOnline
        } catch (e: Exception) {
            Log.e(TAG, "Error getting device online status", e)
            false
        }
    }

    /**
     * Memeriksa apakah device benar-benar online dengan multiple validations
     * Method ini menggunakan kombinasi beberapa check untuk memastikan keandalan
     */
    suspend fun isDeviceReliablyOnline(deviceId: String): Boolean {
        return try {
            Log.d(TAG, "Checking if device $deviceId is reliably online")

            // Check 1: Status node dari Firebase (real-time status)
            val statusOnline = getDeviceOnlineStatus(deviceId)
            if (!statusOnline) {
                Log.d(TAG, "Device $deviceId offline dari status node")
                return false
            }

            // Check 2: Timestamp sensor data terbaru
            val lastData = getLastSensorData(deviceId)
            if (lastData != null) {
                val currentTime = System.currentTimeMillis()
                val timeDiff = currentTime - lastData.timestamp

                // Data tidak boleh lebih dari 2 menit
                if (timeDiff > RECENT_DATA_THRESHOLD) {
                    Log.d(TAG, "Device $deviceId data terlalu lama: ${timeDiff/1000}s")
                    return false
                }

                Log.d(TAG, "Device $deviceId last data: ${timeFormat.format(Date(lastData.timestamp))}, age: ${timeDiff/1000}s")
            } else {
                Log.d(TAG, "Device $deviceId tidak ada sensor data")
                return false
            }

            // Check 3: Pastikan tidak dalam AP mode
            val apConfig = refreshAPModeStatus(deviceId)
            if (apConfig != null) {
                Log.d(TAG, "Device $deviceId dalam AP mode, tidak reliable untuk prediksi")
                return false
            }

            // Check 4: Verify dengan heartbeat jika ada
            try {
                val isOnlineByCheck = isDeviceOnline(deviceId)
                if (!isOnlineByCheck) {
                    Log.d(TAG, "Device $deviceId gagal validasi isDeviceOnline")
                    return false
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error in additional online check", e)
            }

            // Check 5: Pastikan device tidak dalam kondisi restart atau maintenance
            val deviceStatus = getDeviceDetailedStatus(deviceId)
            if (deviceStatus.isInMaintenanceMode || deviceStatus.isRestarting) {
                Log.d(TAG, "Device $deviceId dalam maintenance atau restarting")
                return false
            }

            Log.d(TAG, "Device $deviceId is reliably online ✓")
            return true

        } catch (e: Exception) {
            Log.e(TAG, "Error checking reliable online status for device $deviceId", e)
            false
        }
    }

    suspend fun getDeviceDetailedStatus(deviceId: String): DeviceDetailedStatus {
        return try {
            val statusSnapshot = database
                .getReference("devices")
                .child(deviceId)
                .child("status")
                .get()
                .await()

            DeviceDetailedStatus(
                isOnline = statusSnapshot.child("isOnline").getValue(Boolean::class.java) ?: false,
                isInMaintenanceMode = statusSnapshot.child("maintenanceMode").getValue(Boolean::class.java) ?: false,
                isRestarting = statusSnapshot.child("restarting").getValue(Boolean::class.java) ?: false,
                lastSeen = statusSnapshot.child("lastSeen").getValue(Long::class.java) ?: 0L,
                wifiConnected = statusSnapshot.child("wifiConnected").getValue(Boolean::class.java) ?: false,
                signalStrength = statusSnapshot.child("signalStrength").getValue(Int::class.java) ?: -100
            )
        } catch (e: Exception) {
            Log.e(TAG, "Error getting detailed status", e)
            DeviceDetailedStatus()
        }
    }

    suspend fun getDeviceOnlineDuration(deviceId: String): Long {
        return try {
            if (!isDeviceReliablyOnline(deviceId)) {
                return -1
            }

            // Get status timeline if available
            val statusSnapshot = database
                .getReference("devices")
                .child(deviceId)
                .child("status")
                .child("onlineSince")
                .get()
                .await()

            val onlineSince = statusSnapshot.getValue(Long::class.java)
            if (onlineSince != null && onlineSince > 0) {
                val duration = System.currentTimeMillis() - onlineSince
                Log.d(TAG, "Device $deviceId online duration: ${duration/1000}s")
                return duration
            }

            // Fallback to last sensor data timestamp
            val lastData = getLastSensorData(deviceId)
            if (lastData != null) {
                val duration = System.currentTimeMillis() - lastData.timestamp
                Log.d(TAG, "Device $deviceId estimated online duration from sensor data: ${duration/1000}s")
                return duration
            }

            return -1
        } catch (e: Exception) {
            Log.e(TAG, "Error getting device online duration", e)
            -1
        }
    }

    suspend fun hasDeviceBeenOnlineLongEnough(deviceId: String, requiredDuration: Long): Boolean {
        val onlineDuration = getDeviceOnlineDuration(deviceId)
        val isLongEnough = onlineDuration >= requiredDuration

        Log.d(TAG, "Device $deviceId online duration check: ${onlineDuration/1000}s (required: ${requiredDuration/1000}s) = $isLongEnough")

        return isLongEnough
    }

    suspend fun getDeviceStabilityScore(deviceId: String): Int {
        return try {
            var score = 0

            // Factor 1: Is currently online (40 points)
            if (isDeviceReliablyOnline(deviceId)) {
                score += 40
            }

            // Factor 2: Data freshness (20 points)
            val lastData = getLastSensorData(deviceId)
            if (lastData != null) {
                val dataAge = System.currentTimeMillis() - lastData.timestamp
                when {
                    dataAge < 30000 -> score += 20 // < 30s
                    dataAge < 60000 -> score += 15 // < 1min
                    dataAge < 120000 -> score += 10 // < 2min
                    dataAge < 300000 -> score += 5 // < 5min
                }
            }

            // Factor 3: Online duration (20 points)
            val onlineDuration = getDeviceOnlineDuration(deviceId)
            when {
                onlineDuration > 3600000 -> score += 20 // > 1 hour
                onlineDuration > 1800000 -> score += 15 // > 30 min
                onlineDuration > 900000 -> score += 10 // > 15 min
                onlineDuration > 300000 -> score += 5 // > 5 min
            }

            // Factor 4: Not in AP mode (10 points)
            if (refreshAPModeStatus(deviceId) == null) {
                score += 10
            }

            // Factor 5: WiFi signal strength (10 points)
            val detailedStatus = getDeviceDetailedStatus(deviceId)
            if (detailedStatus.wifiConnected) {
                when {
                    detailedStatus.signalStrength > -50 -> score += 10
                    detailedStatus.signalStrength > -70 -> score += 7
                    detailedStatus.signalStrength > -85 -> score += 5
                    detailedStatus.signalStrength > -95 -> score += 2
                }
            }

            Log.d(TAG, "Device $deviceId stability score: $score/100")
            score

        } catch (e: Exception) {
            Log.e(TAG, "Error calculating stability score", e)
            0
        }
    }

    /**
     * Unlinks a device from a user, removing all relevant data associations
     * @param userId The user ID to unlink from
     * @param deviceId The device ID to unlink
     * @return Result indicating success or failure
     */
    suspend fun unlinkDeviceFromUser(userId: String, deviceId: String): Result<Unit> {
        return try {
            Log.d(TAG, "Unlinking device $deviceId from user $userId")

            // STEP 1: Unlink from Realtime Database
            val realtimeResult = realtimeDbSource.unlinkDeviceFromUser(userId, deviceId)
            if (realtimeResult.isFailure) {
                Log.e(TAG, "Failed to unlink device in Realtime Database", realtimeResult.exceptionOrNull())
                return realtimeResult
            }
            Log.d(TAG, "Removed device link from user in Realtime Database")

            // STEP 2: Unlink from Firestore
            val firestoreResult = firestoreSource.unlinkDeviceFromFirestore(userId, deviceId)
            if (firestoreResult.isFailure) {
                Log.e(TAG, "Failed to unlink device in Firestore", firestoreResult.exceptionOrNull())
                return firestoreResult
            }
            Log.d(TAG, "Removed device from Firestore")

            // STEP 3: Remove dari linkedUsers (FCM token cleanup)
            val unlinkResult = updateDeviceLinkedUsers(deviceId, userId, "unlink")
            if (unlinkResult.isFailure) {
                Log.e(TAG, "Failed to remove from linkedUsers", unlinkResult.exceptionOrNull())
            }

            // STEP 4: Clean up predictions for this device
            cleanupDevicePredictions(database, userId, deviceId)

            // STEP 5: Clean up device configurations
            cleanupDeviceConfigurations(database, userId, deviceId)

            // STEP 6: Update device status if no other users linked
            updateDeviceStatusIfUnused(database, userId, deviceId)

            // STEP 7: Clean up any historical sensor data (optional)
            cleanupHistoricalData(database, userId, deviceId)

            // Log final status
            Log.d(TAG, "Successfully completed all unlink operations for device $deviceId from user $userId")

            Result.success(Unit)

        } catch (e: Exception) {
            Log.e(TAG, "Error unlinking device from user", e)
            Result.failure(e)
        }
    }

    private suspend fun cleanupDevicePredictions(database: FirebaseDatabase, userId: String, deviceId: String) {
        Log.d(TAG, "Cleaning up predictions for device $deviceId and user $userId")
        try {
            // Get all user predictions from database
            val predictionsRef = database.getReference("predictions").child(userId)
            val predictionsSnapshot = predictionsRef.get().await()

            // Find and remove predictions for this device
            if (predictionsSnapshot.exists()) {
                var removedCount = 0
                val predictionGroupsToCheck = mutableListOf<String>()

                // Phase 1: Identify all predictions to remove
                for (predictionSnapshot in predictionsSnapshot.children) {
                    val predictionKey = predictionSnapshot.key
                    if (predictionKey != null) {
                        // Check if this prediction group contains the device
                        val devicePrediction = predictionSnapshot.child(deviceId)
                        if (devicePrediction.exists()) {
                            // Mark for removal
                            predictionGroupsToCheck.add(predictionKey)
                            removedCount++
                        }
                    }
                }

                // Phase 2: Remove predictions in a batch if possible
                for (groupKey in predictionGroupsToCheck) {
                    // Remove this device's predictions from this group
                    database.getReference("predictions")
                        .child(userId)
                        .child(groupKey)
                        .child(deviceId)
                        .removeValue()
                        .await()

                    Log.d(TAG, "Removed prediction $groupKey for device $deviceId")

                    // Check if prediction group is now empty
                    val groupSnapshot = database.getReference("predictions")
                        .child(userId)
                        .child(groupKey)
                        .get()
                        .await()

                    if (!groupSnapshot.hasChildren()) {
                        // Remove empty prediction group
                        database.getReference("predictions")
                            .child(userId)
                            .child(groupKey)
                            .removeValue()
                            .await()
                        Log.d(TAG, "Removed empty prediction group: $groupKey")
                    }
                }

                Log.d(TAG, "Cleaned up $removedCount predictions for device $deviceId")
            } else {
                Log.d(TAG, "No predictions found for user $userId")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error cleaning up predictions", e)
            // Don't fail the unlink operation if prediction cleanup fails
        }
    }

    /**
     * Clean up device-specific configurations
     */
    private suspend fun cleanupDeviceConfigurations(database: FirebaseDatabase, userId: String, deviceId: String) {
        Log.d(TAG, "Cleaning up device-specific configurations for device $deviceId")
        try {
            // Remove any user-specific device settings if they exist
            database.getReference("deviceConfigs")
                .child(userId)
                .child(deviceId)
                .removeValue()
                .await()
            Log.d(TAG, "Removed device configurations for device $deviceId")
        } catch (e: Exception) {
            Log.w(TAG, "No device configurations to clean up or error occurred", e)
            // This is optional, don't fail if it doesn't exist
        }
    }

    /**
     * Clean up historical sensor data if needed
     */
    private suspend fun cleanupHistoricalData(database: FirebaseDatabase, userId: String, deviceId: String) {
        Log.d(TAG, "Handling historical data for device $deviceId")
        try {
            // First check if other users are still linked to this device
            val usersSnapshot = database.getReference("users").get().await()
            var hasOtherLinkedUsers = false
            var otherUsersCount = 0

            for (userSnapshot in usersSnapshot.children) {
                val userKey = userSnapshot.key
                if (userKey != userId) {
                    val userDevicesSnapshot = userSnapshot.child("devices").child(deviceId)
                    if (userDevicesSnapshot.exists()) {
                        hasOtherLinkedUsers = true
                        otherUsersCount++
                        Log.d(TAG, "Device $deviceId is still linked to user $userKey")
                    }
                }
            }

            // If no other users are linked to this device, clean up the history data
            if (!hasOtherLinkedUsers) {
                Log.d(TAG, "No other users linked to device $deviceId - proceeding with history cleanup")

                // Get the data
                val historySnapshot = database.getReference("devices")
                    .child(deviceId)
                    .child("history")
                    .child("data")
                    .get()
                    .await()

                if (historySnapshot.exists()) {
                    // Create archive with metadata
                    val archiveRef = database.getReference("archivedData")
                        .child("devices")
                        .child(deviceId)
                        .child("history")

                    // Add metadata about the archiving
                    val metadataMap = hashMapOf<String, Any>(
                        "archivedAt" to System.currentTimeMillis(),
                        "lastLinkedUser" to userId,
                        "reason" to "device_unlinked"
                    )

                    // Set archive metadata
                    archiveRef.child("metadata").setValue(metadataMap).await()

                    // Copy all history data to archive
                    for (dataSnapshot in historySnapshot.children) {
                        val timestamp = dataSnapshot.key ?: continue
                        val data = dataSnapshot.getValue(object : GenericTypeIndicator<Map<String, Any>>() {})

                        if (data != null) {
                            archiveRef.child("data").child(timestamp).setValue(data).await()
                        }
                    }

                    // Now remove the original data
                    database.getReference("devices")
                        .child(deviceId)
                        .child("history")
                        .child("data")
                        .removeValue()
                        .await()

                    Log.d(TAG, "Historical data archived and removed for device $deviceId")
                }

            } else {
                Log.d(TAG, "Device $deviceId still has $otherUsersCount other linked users - preserving history data")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error handling historical data", e)
            // Log but don't fail the main unlinking operation
        }
    }

    /**
     * Update device status if no other users have it linked
     */
    private suspend fun updateDeviceStatusIfUnused(database: FirebaseDatabase, userId: String, deviceId: String) {
        Log.d(TAG, "Checking if device $deviceId should be marked as unused")
        try {
            // Check if any other users are still linked to this device
            val usersSnapshot = database.getReference("users").get().await()

            var hasOtherLinkedUsers = false
            var otherUsersCount = 0

            for (userSnapshot in usersSnapshot.children) {
                val userKey = userSnapshot.key
                if (userKey != userId) {
                    val userDevicesSnapshot = userSnapshot.child("devices").child(deviceId)
                    if (userDevicesSnapshot.exists()) {
                        hasOtherLinkedUsers = true
                        otherUsersCount++
                        Log.d(TAG, "Device $deviceId is still linked to user $userKey")
                    }
                }
            }

            if (!hasOtherLinkedUsers) {
                Log.d(TAG, "Device $deviceId has no other linked users")

                // Use a map for atomic updates
                val updates = hashMapOf<String, Any>()
                updates["status/isLinked"] = false
                updates["status/lastUnlinked"] = System.currentTimeMillis()

                // Apply all updates at once
                database.getReference("devices")
                    .child(deviceId)
                    .updateChildren(updates)
                    .await()

                Log.d(TAG, "Marked device $deviceId as unlinked")
            } else {
                Log.d(TAG, "Device $deviceId still has $otherUsersCount other linked users")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error checking other linked users", e)
            // This is not critical, continue with success
        }
    }

    suspend fun getLastSensorData(deviceId: String): SensorData? {
        return try {
            Log.d(TAG, "Getting last sensor data for device $deviceId")
            val snapshot = database
                .getReference("devices")
                .child(deviceId)
                .child("data")
                .get()
                .await()

            if (snapshot.exists()) {
                val temperature = snapshot.child("temperature").getValue(Float::class.java) ?: 0f
                val pH = snapshot.child("pH").getValue(Float::class.java)
                val tds = snapshot.child("tds").getValue(Int::class.java)
                val timestamp = snapshot.child("timestamp").getValue(Long::class.java) ?: 0L
                val deviceName = snapshot.child("deviceName").getValue(String::class.java) ?: ""
                val location = snapshot.child("location").getValue(String::class.java) ?: ""

                // Format date for better logging
                val formattedDate = if (timestamp > 0) {
                    dateFormat.format(Date(timestamp))
                } else {
                    "never"
                }

                Log.d(TAG, "Retrieved last sensor data: temp=$temperature, pH=$pH, tds=$tds, time=$formattedDate")
                SensorData(
                    deviceId = deviceId,
                    temperature = temperature,
                    pH = pH,
                    tds = tds,
                    timestamp = timestamp,
                    deviceName = deviceName,
                    location = location
                )
            } else {
                Log.d(TAG, "No sensor data found for device $deviceId")
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error getting last sensor data", e)
            null
        }
    }

    fun getAPModeConfigFlow(deviceId: String): Flow<APModeConfig?> {
        return realtimeDbSource.getAPModeConfigFlow(deviceId)
    }

    suspend fun linkDeviceToUser(userId: String, deviceId: String, deviceName: String, location: String): Result<Unit> {
        return try {
            Log.d(TAG, "Linking device $deviceId to user $userId")

            // STEP 1: Normal linking process
            val realtimeResult = realtimeDbSource.linkDeviceToUser(userId, deviceId)
            if (realtimeResult.isFailure) {
                Log.e(TAG, "Failed to link device in realtime database", realtimeResult.exceptionOrNull())
                return realtimeResult
            }

            Log.d(TAG, "Updating device info for $deviceId")
            val updateResult = realtimeDbSource.updateDeviceInfo(deviceId, deviceName, location)
            if (updateResult.isFailure) {
                Log.e(TAG, "Failed to update device info", updateResult.exceptionOrNull())
                return updateResult
            }

            Log.d(TAG, "Saving device to Firestore for $deviceId")
            val device = Device(
                id = deviceId,
                deviceName = deviceName,
                location = location,
                isOnline = false,
                lastUpdated = System.currentTimeMillis()
            )

            val firestoreResult = firestoreSource.saveDevice(userId, device)
            if (firestoreResult.isFailure) {
                Log.e(TAG, "Failed to save device to Firestore", firestoreResult.exceptionOrNull())
                return firestoreResult
            }

            // STEP 2: Update linkedUsers di device dengan FCM token
            val linkResult = updateDeviceLinkedUsers(deviceId, userId, "link")
            if (linkResult.isFailure) {
                Log.e(TAG, "Failed to update linkedUsers", linkResult.exceptionOrNull())
                // Continue anyway, this is not critical for basic functionality
            }

            try {
                val currentUser = FirebaseAuth.getInstance().currentUser
                if (currentUser?.uid == userId) {
                    Log.d(TAG, "Ensuring FCM token is properly set for newly linked device")

                    // Get current FCM token
                    val token = FirebaseMessaging.getInstance().token.await()

                    // Force update token di user profile
                    database.getReference("users")
                        .child(userId)
                        .child("fcmToken")
                        .setValue(token)
                        .await()

                    // Force update token di device linkedUsers dengan retry
                    var retryCount = 0
                    var success = false

                    while (retryCount < 3 && !success) {
                        try {
                            val userLinkData = mapOf(
                                "fcmToken" to token,
                                "linkedAt" to System.currentTimeMillis(),
                                "deviceName" to deviceName,
                                "location" to location,
                                "userId" to userId,
                                "lastTokenUpdate" to System.currentTimeMillis()
                            )

                            database.getReference("devices")
                                .child(deviceId)
                                .child("linkedUsers")
                                .child(userId)
                                .setValue(userLinkData)
                                .await()

                            success = true
                            Log.d(TAG, "FCM token successfully saved to device linkedUsers")
                        } catch (e: Exception) {
                            retryCount++
                            Log.w(TAG, "Retry $retryCount for FCM token save: ${e.message}")
                            if (retryCount < 3) {
                                kotlinx.coroutines.delay(1000) // Wait 1 second before retry
                            }
                        }
                    }

                    if (!success) {
                        Log.e(TAG, "Failed to save FCM token after 3 retries")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error ensuring FCM token during device linking", e)
            }

            Log.d(TAG, "Device successfully linked and FCM token configured")
            Result.success(Unit)

        } catch (e: Exception) {
            Log.e(TAG, "Error linking device to user", e)
            Result.failure(e)
        }
    }

    /**
     * Update FCM token management untuk device linked users
     */
    suspend fun updateDeviceLinkedUsers(deviceId: String, userId: String, action: String): Result<Unit> {
        return try {
            // FIX: Get current user dari FirebaseAuth langsung
            val currentUser = FirebaseAuth.getInstance().currentUser
            if (currentUser == null) {
                Log.e(TAG, "No current user found for FCM token management")
                return Result.failure(Exception("User not authenticated"))
            }

            when (action) {
                "link" -> {
                    // Get current FCM token
                    val token = try {
                        FirebaseMessaging.getInstance().token.await()
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to get FCM token", e)
                        ""
                    }

                    // Get device info from user's perspective
                    val deviceData = getLastSensorData(deviceId)

                    val userLinkData = mapOf(
                        "fcmToken" to token,
                        "linkedAt" to System.currentTimeMillis(),
                        "deviceName" to (deviceData?.deviceName ?: "Device $deviceId"),
                        "location" to (deviceData?.location ?: "Unknown Location"),
                        "userId" to userId,
                        "lastTokenUpdate" to System.currentTimeMillis()
                    )

                    // Save to device's linkedUsers
                    database.getReference("devices")
                        .child(deviceId)
                        .child("linkedUsers")
                        .child(userId)
                        .setValue(userLinkData)
                        .await()

                    Log.d(TAG, "User $userId linked to device $deviceId with FCM token")
                }

                "unlink" -> {
                    // Remove user dari linkedUsers
                    database.getReference("devices")
                        .child(deviceId)
                        .child("linkedUsers")
                        .child(userId)
                        .removeValue()
                        .await()

                    Log.d(TAG, "User $userId unlinked from device $deviceId")
                }
            }

            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Error updating device linked users", e)
            Result.failure(e)
        }
    }

    /**
     * Debug function - get semua linked users untuk device
     */
    suspend fun debugDeviceLinkedUsers(deviceId: String): Map<String, Any> {
        return try {
            val snapshot = database.getReference("devices")
                .child(deviceId)
                .child("linkedUsers")
                .get()
                .await()

            val result = mutableMapOf<String, Any>()
            result["deviceId"] = deviceId
            result["linkedUsersCount"] = snapshot.childrenCount

            val linkedUsers = mutableMapOf<String, Any>()
            snapshot.children.forEach { userSnapshot ->
                val userId = userSnapshot.key ?: return@forEach
                val userData = userSnapshot.value as? Map<String, Any> ?: emptyMap()
                linkedUsers[userId] = userData
            }

            result["linkedUsers"] = linkedUsers

            Log.d(TAG, "Device $deviceId debug info: $result")
            result

        } catch (e: Exception) {
            Log.e(TAG, "Error debugging linked users for device $deviceId", e)
            mapOf("error" to e.message.toString())
        }
    }

    /**
     * Mendapatkan data historis dari Realtime Database (yang disimpan oleh ESP32)
     * Data historis disimpan setiap 1 jam di path /devices/{deviceId}/history/data
     */
    fun getRecentHistory(userId: String, deviceId: String, limit: Int = 24): Flow<List<SensorData>> {
        Log.d(TAG, "Getting recent history from Realtime Database: userId=$userId, deviceId=$deviceId, limit=$limit")

        // Menggunakan metode getDeviceHistoryFlow dari RealtimeDatabaseSource
        return realtimeDbSource.getDeviceHistoryFlow(deviceId, limit)
            .catch { e ->
                Log.e(TAG, "Error getting history data for device $deviceId: ${e.message}", e)
                emit(emptyList())
            }
    }

    /**
     * Memeriksa apakah perangkat sedang online
     * Menggunakan pendekatan lebih akurat dengan memprioritaskan status/isOnline field
     */
    suspend fun isDeviceOnline(deviceId: String): Boolean {
        return try {
            Log.d(TAG, "Checking if device $deviceId is online")

            // Periksa dari node status/isOnline - ini metode paling akurat
            // karena ESP32 memperbarui status ini setiap 30 detik
            val statusSnapshot = database
                .getReference("devices")
                .child(deviceId)
                .child("status")
                .child("isOnline")
                .get()
                .await()

            // Jika node status/isOnline ada, gunakan nilai tersebut
            if (statusSnapshot.exists()) {
                val isOnline = statusSnapshot.getValue(Boolean::class.java) ?: false
                Log.d(TAG, "Device $deviceId online status from status node: $isOnline")

                // Juga log informasi timestamp untuk debugging
                val sensorData = getLastSensorData(deviceId)
                if (sensorData != null) {
                    val currentTime = System.currentTimeMillis()
                    val timeDiff = currentTime - sensorData.timestamp
                    Log.d(TAG, "Device $deviceId last data timestamp: ${dateFormat.format(Date(sensorData.timestamp))}, age: ${timeDiff/1000}s")
                }

                return isOnline
            }

            // Fallback ke metode pengecekan timestamp jika status/isOnline tidak ada
            val sensorData = getLastSensorData(deviceId)
            if (sensorData != null) {
                val currentTime = System.currentTimeMillis()
                val timeDiff = currentTime - sensorData.timestamp

                val isOnline = timeDiff < ONLINE_THRESHOLD
                Log.d(TAG, "Device $deviceId online status from timestamp: $isOnline (last seen ${timeDiff/1000}s ago)")
                return isOnline
            }

            // Tidak ada data
            Log.d(TAG, "Device $deviceId has no sensor data, assuming offline")
            false
        } catch (e: Exception) {
            Log.e(TAG, "Error checking if device is online", e)
            false
        }
    }

    suspend fun refreshAPModeStatus(deviceId: String): APModeConfig? {
        return try {
            Log.d(TAG, "Refreshing AP mode status for device $deviceId")
            val snapshot = database
                .getReference("devices")
                .child(deviceId)
                .child("config")
                .child("ap_mode")
                .get()
                .await()

            if (snapshot.exists()) {
                val ip = snapshot.child("ip").getValue(String::class.java) ?: ""
                val ssid = snapshot.child("ssid").getValue(String::class.java) ?: ""
                val password = snapshot.child("password").getValue(String::class.java) ?: ""

                Log.d(TAG, "Device $deviceId is in AP mode with IP: $ip")
                APModeConfig(ip = ip, ssid = ssid, password = password)
            } else {
                Log.d(TAG, "Device $deviceId is not in AP mode")
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error refreshing AP mode status", e)
            null
        }
    }

    suspend fun checkDeviceExists(deviceId: String): Boolean {
        return try {
            Log.d(TAG, "Checking if device $deviceId exists")
            val snapshot = database
                .getReference("devices")
                .child(deviceId)
                .get()
                .await()

            val exists = snapshot.exists()
            Log.d(TAG, "Device $deviceId exists: $exists")
            exists
        } catch (e: Exception) {
            Log.e(TAG, "Error checking if device exists", e)
            false
        }
    }

    suspend fun getAllDeviceIds(): List<String> {
        return try {
            Log.d(TAG, "Getting all device IDs")
            val deviceSnapshot = database
                .getReference("devices")
                .get()
                .await()

            val deviceIds = deviceSnapshot.children.mapNotNull { it.key }
            Log.d(TAG, "Retrieved ${deviceIds.size} device IDs")
            deviceIds
        } catch (e: Exception) {
            Log.e(TAG, "Error getting all device IDs", e)
            emptyList()
        }
    }

    suspend fun isAPModeActive(deviceId: String): Boolean {
        try {
            val heartbeat = getAPModeHeartbeat(deviceId)
            if (heartbeat == 0L) return false

            val currentTime = System.currentTimeMillis()
            val heartbeatAge = currentTime - heartbeat

            // AP mode dianggap aktif jika heartbeat kurang dari 2 menit yang lalu
            val isActive = heartbeatAge < 120000 // 2 menit
            Log.d(TAG, "AP mode active check: heartbeat=${timeFormat.format(Date(heartbeat))}, age=${heartbeatAge/1000}s, isActive=$isActive")
            return isActive
        } catch (e: Exception) {
            Log.e(TAG, "Error checking if AP mode is active", e)
            return false
        }
    }

    suspend fun getAPModeHeartbeat(deviceId: String): Long {
        return try {
            Log.d(TAG, "Getting AP mode heartbeat for device $deviceId")
            val snapshot = database
                .getReference("devices")
                .child(deviceId)
                .child("config")
                .child("ap_mode")
                .child("lastHeartbeat")
                .get()
                .await()

            val heartbeat = snapshot.getValue(Long::class.java) ?: 0L
            Log.d(TAG, "AP mode heartbeat: ${heartbeat}, time: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(heartbeat))}")
            heartbeat
        } catch (e: Exception) {
            Log.e(TAG, "Error getting AP mode heartbeat", e)
            0L
        }
    }

    /**
     * Memeriksa apakah perangkat dimiliki oleh pengguna tertentu
     */
    suspend fun isDeviceOwnedByUser(userId: String, deviceId: String): Boolean {
        return try {
            Log.d(TAG, "Checking if device $deviceId is owned by user $userId")

            val snapshot = database
                .getReference("users")
                .child(userId)
                .child("devices")
                .child(deviceId)
                .get()
                .await()

            val isOwned = snapshot.exists()
            Log.d(TAG, "Device $deviceId is owned by user $userId: $isOwned")

            isOwned
        } catch (e: Exception) {
            Log.e(TAG, "Error checking device ownership", e)
            false
        }
    }

    /**
     * Mendapatkan daftar ID perangkat yang dimiliki pengguna
     */
    suspend fun getUserDeviceIds(userId: String): List<String> {
        return try {
            Log.d(TAG, "Getting device IDs for user $userId")

            val snapshot = database
                .getReference("users")
                .child(userId)
                .child("devices")
                .get()
                .await()

            val deviceIds = snapshot.children.mapNotNull { it.key }
            Log.d(TAG, "Retrieved ${deviceIds.size} device IDs for user $userId")
            deviceIds
        } catch (e: Exception) {
            Log.e(TAG, "Error getting user device IDs", e)
            emptyList()
        }
    }

    /**
     * Get list of devices that are currently ready for prediction
     * (online, stable, not in AP mode, sufficient data)
     */
    suspend fun getDevicesReadyForPrediction(userId: String): List<String> {
        return try {
            val deviceIds = getUserDeviceIds(userId)
            val readyDevices = mutableListOf<String>()

            for (deviceId in deviceIds) {
                val isReady = isDeviceReadyForPrediction(deviceId)
                if (isReady) {
                    readyDevices.add(deviceId)
                    Log.d(TAG, "Device $deviceId is ready for prediction")
                } else {
                    Log.d(TAG, "Device $deviceId is NOT ready for prediction")
                }
            }

            Log.d(TAG, "Found ${readyDevices.size} devices ready for prediction out of ${deviceIds.size}")
            readyDevices
        } catch (e: Exception) {
            Log.e(TAG, "Error getting devices ready for prediction", e)
            emptyList()
        }
    }

    /**
     * Check if specific device is ready for prediction
     */
    suspend fun isDeviceReadyForPrediction(deviceId: String): Boolean {
        return try {
            // Must be reliably online
            if (!isDeviceReliablyOnline(deviceId)) {
                Log.d(TAG, "Device $deviceId not reliably online")
                return false
            }

            // Must have been online for at least 15 minutes
            if (!hasDeviceBeenOnlineLongEnough(deviceId, 15 * 60 * 1000)) {
                Log.d(TAG, "Device $deviceId hasn't been online long enough")
                return false
            }

            // Must have good stability score
            val stabilityScore = getDeviceStabilityScore(deviceId)
            if (stabilityScore < 70) {
                Log.d(TAG, "Device $deviceId stability score too low: $stabilityScore")
                return false
            }

            // Must not be in AP mode
            if (refreshAPModeStatus(deviceId) != null) {
                Log.d(TAG, "Device $deviceId is in AP mode")
                return false
            }

            // Must have recent sensor data
            val lastData = getLastSensorData(deviceId)
            if (lastData == null) {
                Log.d(TAG, "Device $deviceId has no sensor data")
                return false
            }

            val dataAge = System.currentTimeMillis() - lastData.timestamp
            if (dataAge > RECENT_DATA_THRESHOLD) {
                Log.d(TAG, "Device $deviceId sensor data too old: ${dataAge/1000}s")
                return false
            }

            Log.d(TAG, "Device $deviceId is ready for prediction ✓")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Error checking if device is ready for prediction", e)
            false
        }
    }

    /**
     * TAMBAHAN: Get linked users untuk device tertentu (untuk notifikasi)
     */
    suspend fun getLinkedUsersForDevice(deviceId: String): Map<String, Map<String, Any>> {
        return try {
            val snapshot = database
                .getReference("devices")
                .child(deviceId)
                .child("linkedUsers")
                .get()
                .await()

            val linkedUsers = mutableMapOf<String, Map<String, Any>>()

            snapshot.children.forEach { userSnapshot ->
                val userId = userSnapshot.key ?: return@forEach
                val userData = userSnapshot.value as? Map<String, Any> ?: return@forEach
                linkedUsers[userId] = userData
            }

            Log.d(TAG, "Found ${linkedUsers.size} linked users for device $deviceId")
            linkedUsers
        } catch (e: Exception) {
            Log.e(TAG, "Error getting linked users for device $deviceId", e)
            emptyMap()
        }
    }
}