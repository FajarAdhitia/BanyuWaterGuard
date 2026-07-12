package com.example.banyuapplication.data.source.firebase

import android.util.Log
import com.example.banyuapplication.model.Device
import com.example.banyuapplication.model.Prediction
import com.example.banyuapplication.model.SensorData
import com.example.banyuapplication.model.User
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class FirestoreSource {
    private val TAG = "FirestoreSource"
    private val firestore = FirebaseFirestore.getInstance()

    // Get user profile
    suspend fun getUserProfile(userId: String): Result<User> {
        return try {
            Log.d(TAG, "Getting user profile for $userId")
            val document = firestore.collection("users").document(userId).get().await()
            if (document.exists()) {
                val user = document.toObject(User::class.java)
                if (user != null) {
                    Log.d(TAG, "Successfully retrieved user profile for $userId")
                    Result.success(user)
                } else {
                    Log.e(TAG, "Failed to parse user data for $userId")
                    Result.failure(Exception("Failed to parse user data"))
                }
            } else {
                Log.e(TAG, "User document does not exist for $userId")
                Result.failure(Exception("User document does not exist"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error getting user profile for $userId", e)
            Result.failure(e)
        }
    }

    // Get device details
    suspend fun getDeviceDetails(userId: String, deviceId: String): Result<Device> {
        return try {
            Log.d(TAG, "Getting device details for user $userId, device $deviceId")
            val document = firestore.collection("users")
                .document(userId)
                .collection("devices")
                .document(deviceId)
                .get().await()

            if (document.exists()) {
                val device = document.toObject(Device::class.java)
                if (device != null) {
                    Log.d(TAG, "Successfully retrieved device details")
                    Result.success(device)
                } else {
                    Log.e(TAG, "Failed to parse device data")
                    Result.failure(Exception("Failed to parse device data"))
                }
            } else {
                Log.e(TAG, "Device document does not exist")
                Result.failure(Exception("Device document does not exist"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error getting device details", e)
            Result.failure(e)
        }
    }

    // Save or update device details
    suspend fun saveDevice(userId: String, device: Device): Result<Unit> {
        return try {
            Log.d(TAG, "Saving device ${device.id} for user $userId")
            firestore.collection("users")
                .document(userId)
                .collection("devices")
                .document(device.id)
                .set(device)
                .await()
            Log.d(TAG, "Successfully saved device ${device.id}")
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Error saving device", e)
            Result.failure(e)
        }
    }


    suspend fun savePrediction(userId: String, deviceId: String, prediction: Prediction): Result<Unit> {
        return try {
            Log.d(TAG, "Saving prediction for device $deviceId")
            // Create a unique document ID with timestamp and a random component
            val documentId = "${prediction.timestamp}_${System.nanoTime()}"

            firestore.collection("users")
                .document(userId)
                .collection("devices")
                .document(deviceId)
                .collection("predictions")
                .document(documentId)
                .set(prediction)
                .await()

            Log.d(TAG, "Successfully saved prediction")
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Error saving prediction", e)
            Result.failure(e)
        }
    }

    

    fun getRecentPredictionsFlow(userId: String, deviceId: String, limit: Int = 8): Flow<List<Prediction>> = callbackFlow {
        Log.d(TAG, "Getting recent predictions for device $deviceId, limit: $limit")
        val listener = firestore.collection("users")
            .document(userId)
            .collection("devices")
            .document(deviceId)
            .collection("predictions")
            .orderBy("timestamp", Query.Direction.DESCENDING)
            .limit(limit.toLong())
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.e(TAG, "Error getting predictions snapshot", error)
                    trySend(emptyList())
                    return@addSnapshotListener
                }

                if (snapshot != null) {
                    try {
                        val predictions = snapshot.documents.mapNotNull {
                            it.toObject(Prediction::class.java)
                        }
                        Log.d(TAG, "Retrieved ${predictions.size} predictions for device $deviceId")
                        trySend(predictions)
                    } catch (e: Exception) {
                        Log.e(TAG, "Error processing predictions snapshot", e)
                        trySend(emptyList())
                    }
                } else {
                    Log.d(TAG, "No predictions snapshot available")
                    trySend(emptyList())
                }
            }

        awaitClose {
            Log.d(TAG, "Closing predictions flow for device $deviceId")
            listener.remove()
        }
    }

    fun getUserDevicesFlow(userId: String): Flow<List<Device>> = callbackFlow {
        Log.d(TAG, "Getting devices flow for user $userId")
        val listener = firestore.collection("users")
            .document(userId)
            .collection("devices")
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.e(TAG, "Error getting devices snapshot", error)
                    trySend(emptyList())
                    return@addSnapshotListener
                }

                if (snapshot != null) {
                    try {
                        val devices = snapshot.documents.mapNotNull {
                            it.toObject(Device::class.java)
                        }
                        Log.d(TAG, "Retrieved ${devices.size} devices for user $userId")
                        trySend(devices)
                    } catch (e: Exception) {
                        Log.e(TAG, "Error processing devices snapshot", e)
                        trySend(emptyList())
                    }
                } else {
                    Log.d(TAG, "No devices snapshot available")
                    trySend(emptyList())
                }
            }

        awaitClose {
            Log.d(TAG, "Closing devices flow for user $userId")
            listener.remove()
        }
    }

    suspend fun unlinkDeviceFromFirestore(userId: String, deviceId: String): Result<Unit> {
        return try {
            Log.d(TAG, "Unlinking device $deviceId from Firestore for user $userId")

            // Use a batch to remove the device document and related subcollections
            val db = FirebaseFirestore.getInstance()
            val deviceRef = db.collection("users")
                .document(userId)
                .collection("devices")
                .document(deviceId)

            // First delete the device document
            deviceRef.delete().await()

            // Optionally, you could also delete all history and predictions subcollections
            // Note: This approach requires additional operations for each document
            val historySnapshot = deviceRef.collection("history").get().await()
            for (doc in historySnapshot.documents) {
                doc.reference.delete().await()
            }

            val predictionsSnapshot = deviceRef.collection("predictions").get().await()
            for (doc in predictionsSnapshot.documents) {
                doc.reference.delete().await()
            }

            Log.d(TAG, "Successfully unlinked device from Firestore")
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Error unlinking device from Firestore", e)
            Result.failure(e)
        }
    }
}