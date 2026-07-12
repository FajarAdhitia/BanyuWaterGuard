package com.example.banyuapplication.data.repository

import android.util.Log
import com.example.banyuapplication.model.User
import com.example.banyuapplication.data.source.firebase.FirebaseAuthSource
import com.example.banyuapplication.data.source.firebase.FirestoreSource
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.tasks.await

class UserRepository(
    private val authSource: FirebaseAuthSource = FirebaseAuthSource(),
    private val firestoreSource: FirestoreSource = FirestoreSource()
) {
    private val TAG = "UserRepository"
    private val database = FirebaseDatabase.getInstance()

    fun isUserLoggedIn(): Boolean {
        return authSource.isUserLoggedIn()
    }

    fun getCurrentUser(): FirebaseUser? {
        return authSource.getCurrentUser()
    }

    suspend fun signInWithGoogle(idToken: String): Result<FirebaseUser> {
        return authSource.signInWithGoogle(idToken)
    }

    suspend fun signOut() {
        // TAMBAHAN: Clear FCM token saat logout
        try {
            val currentUser = getCurrentUser()
            if (currentUser != null) {
                clearUserFCMTokens(currentUser.uid)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error clearing FCM tokens during logout", e)
        }

        authSource.signOut()
    }

    fun getUserProfile(userId: String): Flow<Result<User>> = flow {
        emit(firestoreSource.getUserProfile(userId))
    }

    suspend fun saveFCMToken(token: String): Result<Unit> {
        return try {
            val currentUser = getCurrentUser()
            if (currentUser == null) {
                Log.e(TAG, "No current user to save FCM token")
                return Result.failure(Exception("User not authenticated"))
            }

            val userId = currentUser.uid
            Log.d(TAG, "Saving FCM token for user $userId")

            var retryCount = 0
            var success = false

            while (retryCount < 3 && !success) {
                try {
                    // Save token ke user profile
                    database.getReference("users")
                        .child(userId)
                        .child("fcmToken")
                        .setValue(token)
                        .await()

                    // Update token di semua devices yang dimiliki user
                    updateFCMTokenInLinkedDevices(userId, token)

                    success = true
                    Log.d(TAG, "FCM token saved successfully")
                } catch (e: Exception) {
                    retryCount++
                    Log.w(TAG, "FCM token save attempt $retryCount failed: ${e.message}")
                    if (retryCount < 3) {
                        kotlinx.coroutines.delay(1000) // Wait 1 second before retry
                    }
                }
            }

            if (success) {
                Result.success(Unit)
            } else {
                Result.failure(Exception("Failed to save FCM token after 3 attempts"))
            }

        } catch (e: Exception) {
            Log.e(TAG, "Error saving FCM token", e)
            Result.failure(e)
        }
    }

    /**
     * Update FCM token di semua devices yang di-link ke user
     */
    private suspend fun updateFCMTokenInLinkedDevices(userId: String, token: String) {
        try {
            // Get semua devices yang dimiliki user
            val userDevicesSnapshot = database.getReference("users")
                .child(userId)
                .child("devices")
                .get()
                .await()

            // Update FCM token di setiap device
            userDevicesSnapshot.children.forEach { deviceSnapshot ->
                val deviceId = deviceSnapshot.key ?: return@forEach

                try {
                    // Update token di device's linkedUsers
                    database.getReference("devices")
                        .child(deviceId)
                        .child("linkedUsers")
                        .child(userId)
                        .child("fcmToken")
                        .setValue(token)
                        .await()

                    // Also update lastTokenUpdate timestamp
                    database.getReference("devices")
                        .child(deviceId)
                        .child("linkedUsers")
                        .child(userId)
                        .child("lastTokenUpdate")
                        .setValue(System.currentTimeMillis())
                        .await()

                    Log.d(TAG, "FCM token updated for device $deviceId")
                } catch (e: Exception) {
                    Log.e(TAG, "Error updating FCM token for device $deviceId", e)
                }
            }

        } catch (e: Exception) {
            Log.e(TAG, "Error updating FCM token in linked devices", e)
        }
    }

    /**
     * Clear FCM tokens dari semua devices saat user logout
     */
    private suspend fun clearUserFCMTokens(userId: String) {
        try {
            Log.d(TAG, "Clearing FCM tokens for user $userId")

            // Clear token dari user profile
            database.getReference("users")
                .child(userId)
                .child("fcmToken")
                .removeValue()
                .await()

            // Get semua devices yang dimiliki user
            val userDevicesSnapshot = database.getReference("users")
                .child(userId)
                .child("devices")
                .get()
                .await()

            // Clear FCM token dari setiap device
            userDevicesSnapshot.children.forEach { deviceSnapshot ->
                val deviceId = deviceSnapshot.key ?: return@forEach

                try {
                    // Clear token dari device's linkedUsers
                    database.getReference("devices")
                        .child(deviceId)
                        .child("linkedUsers")
                        .child(userId)
                        .child("fcmToken")
                        .removeValue()
                        .await()

                    Log.d(TAG, "FCM token cleared for device $deviceId")
                } catch (e: Exception) {
                    Log.e(TAG, "Error clearing FCM token for device $deviceId", e)
                }
            }

            Log.d(TAG, "All FCM tokens cleared for user $userId")

        } catch (e: Exception) {
            Log.e(TAG, "Error clearing FCM tokens", e)
        }
    }

    /**
     * Get FCM token untuk user saat ini
     */
    suspend fun getCurrentUserFCMToken(): String? {
        return try {
            val currentUser = getCurrentUser() ?: return null

            val snapshot = database.getReference("users")
                .child(currentUser.uid)
                .child("fcmToken")
                .get()
                .await()

            snapshot.getValue(String::class.java)
        } catch (e: Exception) {
            Log.e(TAG, "Error getting FCM token", e)
            null
        }
    }

    /**
     * Initialize FCM token untuk user baru atau yang belum punya token
     */
    suspend fun initializeFCMToken(): Result<Unit> {
        return try {
            val currentUser = getCurrentUser()
            if (currentUser == null) {
                return Result.failure(Exception("User not authenticated"))
            }

            // Check apakah user sudah punya FCM token
            val existingToken = getCurrentUserFCMToken()

            if (existingToken.isNullOrEmpty()) {
                // Generate new FCM token
                val newToken = FirebaseMessaging.getInstance().token.await()
                saveFCMToken(newToken)
                Log.d(TAG, "New FCM token initialized for user ${currentUser.uid}")
            } else {
                // Refresh existing token di linked devices
                updateFCMTokenInLinkedDevices(currentUser.uid, existingToken)
                Log.d(TAG, "Existing FCM token refreshed for user ${currentUser.uid}")
            }

            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Error initializing FCM token", e)
            Result.failure(e)
        }
    }

    /**
     * Force refresh FCM token (untuk testing atau troubleshooting)
     */
    suspend fun refreshFCMToken(): Result<String> {
        return try {
            val currentUser = getCurrentUser()
            if (currentUser == null) {
                return Result.failure(Exception("User not authenticated"))
            }

            // Delete existing token dan generate baru
            FirebaseMessaging.getInstance().deleteToken().await()
            val newToken = FirebaseMessaging.getInstance().token.await()

            // Save token baru
            saveFCMToken(newToken)

            Log.d(TAG, "FCM token refreshed for user ${currentUser.uid}")
            Result.success(newToken)

        } catch (e: Exception) {
            Log.e(TAG, "Error refreshing FCM token", e)
            Result.failure(e)
        }
    }

    /**
     * Debug function - get semua FCM tokens yang terkait dengan user
     */
    suspend fun debugUserFCMTokens(): Map<String, Any> {
        return try {
            val currentUser = getCurrentUser() ?: return emptyMap()
            val userId = currentUser.uid

            val result = mutableMapOf<String, Any>()

            // Get token dari user profile
            val userToken = getCurrentUserFCMToken()
            result["userProfileToken"] = userToken ?: "null"

            // Get tokens dari semua linked devices
            val userDevicesSnapshot = database.getReference("users")
                .child(userId)
                .child("devices")
                .get()
                .await()

            val deviceTokens = mutableMapOf<String, String>()
            userDevicesSnapshot.children.forEach { deviceSnapshot ->
                val deviceId = deviceSnapshot.key ?: return@forEach

                try {
                    val tokenSnapshot = database.getReference("devices")
                        .child(deviceId)
                        .child("linkedUsers")
                        .child(userId)
                        .child("fcmToken")
                        .get()
                        .await()

                    val token = tokenSnapshot.getValue(String::class.java) ?: "null"
                    deviceTokens[deviceId] = token
                } catch (e: Exception) {
                    deviceTokens[deviceId] = "error: ${e.message}"
                }
            }

            result["deviceTokens"] = deviceTokens
            result

        } catch (e: Exception) {
            Log.e(TAG, "Error debugging FCM tokens", e)
            mapOf("error" to e.message.toString())
        }
    }
}