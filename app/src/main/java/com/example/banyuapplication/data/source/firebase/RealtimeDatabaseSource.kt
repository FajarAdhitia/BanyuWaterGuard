package com.example.banyuapplication.data.source.firebase

import android.util.Log
import com.example.banyuapplication.model.APModeConfig
import com.example.banyuapplication.model.SensorData
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RealtimeDatabaseSource {
    private val TAG = "RealtimeDatabaseSource"
    private val database = FirebaseDatabase.getInstance()
    private val devicesRef = database.getReference("devices")
    private val usersRef = database.getReference("users")
    private val dateFormat = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.getDefault())

    init {
        // Monitor Firebase connection status
        database.getReference(".info/connected").addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val connected = snapshot.getValue(Boolean::class.java) ?: false
                Log.d(TAG, "Firebase connection status: $connected")
            }

            override fun onCancelled(error: DatabaseError) {
                Log.e(TAG, "Firebase connection check failed", error.toException())
            }
        })

        // Set database persistence to true to enable offline capabilities
        try {
            database.setPersistenceEnabled(true)
        } catch (e: Exception) {
            Log.w(TAG, "Firebase persistence already enabled or could not be enabled", e)
        }
    }

    // Get real-time sensor data
    fun getSensorDataFlow(deviceId: String): Flow<SensorData> = callbackFlow {
        Log.d(TAG, "Starting to listen for sensor data for device: $deviceId")

        // Untuk menyimpan referensi ke CoroutineScope
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

        val listener = devicesRef.child(deviceId).child("data")
            .addValueEventListener(object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    try {
                        val currentTime = System.currentTimeMillis()

                        if (!snapshot.exists()) {
                            Log.w(TAG, "Data node does not exist for device: $deviceId")
                            return
                        }

                        val temperature = snapshot.child("temperature").getValue(Float::class.java) ?: 0f
                        val pH = snapshot.child("pH").getValue(Float::class.java)
                        val tds = snapshot.child("tds").getValue(Int::class.java)
                        val timestamp = snapshot.child("timestamp").getValue(Long::class.java) ?: 0L
                        val deviceName = snapshot.child("deviceName").getValue(String::class.java) ?: ""
                        val location = snapshot.child("location").getValue(String::class.java) ?: ""

                        // Log time difference for debugging
                        val timeDiff = currentTime - timestamp
                        Log.d(TAG, "Received sensor data: deviceId=$deviceId" +
                                ", temp=$temperature, pH=$pH, tds=$tds" +
                                ", deviceTime=${dateFormat.format(Date(timestamp))}" +
                                ", currentTime=${dateFormat.format(Date(currentTime))}" +
                                ", difference=${timeDiff}ms (${timeDiff/1000.0}s)")

                        // Menggunakan CoroutineScope untuk memanggil fungsi suspend
                        scope.launch {
                            try {
                                updateDeviceOnlineStatus(deviceId, true)
                            } catch (e: Exception) {
                                Log.e(TAG, "Error updating online status for device $deviceId", e)
                            }
                        }

                        val sensorData = SensorData(
                            deviceId = deviceId,
                            temperature = temperature,
                            pH = pH,
                            tds = tds,
                            timestamp = timestamp,
                            deviceName = deviceName,
                            location = location
                        )

                        trySend(sensorData)
                    } catch (e: Exception) {
                        Log.e(TAG, "Error parsing sensor data for device $deviceId", e)
                    }
                }

                override fun onCancelled(error: DatabaseError) {
                    Log.e(TAG, "Database error while listening for sensor data: ${error.message}", error.toException())
                    close(error.toException())
                }
            })

        awaitClose {
            Log.d(TAG, "Stopping sensor data listener for device: $deviceId")
            devicesRef.child(deviceId).child("data").removeEventListener(listener)
            // Batalkan semua coroutine saat listener dibersihkan
            scope.cancel()
        }
    }

    fun getDeviceHistoryFlow(deviceId: String, limit: Int = 24): Flow<List<SensorData>> = callbackFlow {
        Log.d(TAG, "Mengambil data historis dari Realtime Database untuk perangkat: $deviceId, limit: $limit")

        val historyRef = devicesRef.child(deviceId).child("history").child("data")
            .limitToLast(limit) // Ambil data terbaru sesuai limit yang diminta

        val listener = historyRef.addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                try {
                    if (!snapshot.exists()) {
                        Log.d(TAG, "Tidak ada data historis untuk perangkat $deviceId")
                        trySend(emptyList())
                        return
                    }

                    val historyItems = mutableListOf<SensorData>()

                    // Iterasi melalui semua data historis (timestamp sebagai key)
                    for (dataSnapshot in snapshot.children) {
                        try {
                            // Ambil timestamp dari key
                            val timestamp = dataSnapshot.key?.toLongOrNull() ?: continue

                            // Ambil data sensor
                            val temperature = dataSnapshot.child("temperature").getValue(Float::class.java) ?: 0f
                            val pH = dataSnapshot.child("pH").getValue(Float::class.java)
                            val tds = dataSnapshot.child("tds").getValue(Int::class.java)


                            // Gunakan scope untuk mendapatkan data sensor terbaru
                            val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
                            var deviceName = ""
                            var location = ""

                            // Coba dapatkan deviceName dan location langsung dari data historis
                            // Jika tidak ada, gunakan data terakhir
                            scope.launch {
                                try {
                                    val latestData = getLastSensorData(deviceId)
                                    if (latestData != null) {
                                        deviceName = latestData.deviceName
                                        location = latestData.location
                                    }
                                } catch (e: Exception) {
                                    Log.e(TAG, "Gagal mendapatkan data perangkat terbaru", e)
                                }
                            }

                            val sensorData = SensorData(
                                deviceId = deviceId,
                                temperature = temperature,
                                pH = pH,
                                tds = tds,
                                timestamp = timestamp,
                                deviceName = deviceName,
                                location = location
                            )

                            historyItems.add(sensorData)
                        } catch (e: Exception) {
                            Log.e(TAG, "Error parsing data historis: ${dataSnapshot.key}", e)
                        }
                    }

                    // Urutkan berdasarkan timestamp (dari lama ke baru)
                    val sortedItems = historyItems.sortedBy { it.timestamp }
                    Log.d(TAG, "Berhasil mengambil ${sortedItems.size} data historis untuk perangkat $deviceId")

                    trySend(sortedItems)
                } catch (e: Exception) {
                    Log.e(TAG, "Error saat memproses data historis", e)
                    trySend(emptyList())
                }
            }

            override fun onCancelled(error: DatabaseError) {
                Log.e(TAG, "Error database saat mengambil data historis: ${error.message}", error.toException())
                trySend(emptyList())
            }
        })

        awaitClose {
            Log.d(TAG, "Menutup listener data historis untuk perangkat: $deviceId")
            historyRef.removeEventListener(listener)
        }
    }

    // New function to get device online status directly
    suspend fun getDeviceOnlineStatus(deviceId: String): Boolean {
        return try {
            val snapshot = devicesRef.child(deviceId)
                .child("status")
                .child("isOnline")
                .get()
                .await()

            val isOnline = snapshot.getValue(Boolean::class.java) ?: false
            Log.d(TAG, "Got device online status for $deviceId: $isOnline")
            isOnline
        } catch (e: Exception) {
            Log.e(TAG, "Error getting device online status", e)
            false
        }
    }

    // New function to monitor device's online status directly
    fun getDeviceOnlineStatusFlow(deviceId: String): Flow<Boolean> = callbackFlow {
        Log.d(TAG, "Starting to listen for online status for device: $deviceId")

        val listener = devicesRef.child(deviceId).child("status").child("isOnline")
            .addValueEventListener(object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    val isOnline = snapshot.getValue(Boolean::class.java) ?: false
                    Log.d(TAG, "Device $deviceId online status changed to: $isOnline")
                    trySend(isOnline)
                }

                override fun onCancelled(error: DatabaseError) {
                    Log.e(TAG, "Database error while listening for online status: ${error.message}", error.toException())
                    close(error.toException())
                }
            })

        awaitClose {
            Log.d(TAG, "Stopping online status listener for device: $deviceId")
            devicesRef.child(deviceId).child("status").child("isOnline").removeEventListener(listener)
        }
    }

    // Function to update the online status of a device
    suspend fun updateDeviceOnlineStatus(deviceId: String, isOnline: Boolean): Result<Unit> {
        return try {
            Log.d(TAG, "Updating online status for device $deviceId to $isOnline")

            val updates = mapOf(
                "status/isOnline" to isOnline,
                "status/lastUpdateTime" to System.currentTimeMillis()
            )

            devicesRef.child(deviceId).updateChildren(updates).await()
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Error updating online status for device $deviceId", e)
            Result.failure(e)
        }
    }

    // Function to get AP mode configuration for a device
    fun getAPModeConfigFlow(deviceId: String): Flow<APModeConfig?> = callbackFlow {
        Log.d(TAG, "Starting to listen for AP mode config for device: $deviceId")

        val listener = devicesRef.child(deviceId).child("config").child("ap_mode")
            .addValueEventListener(object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    if (snapshot.exists()) {
                        val ip = snapshot.child("ip").getValue(String::class.java) ?: ""
                        val ssid = snapshot.child("ssid").getValue(String::class.java) ?: ""
                        val password = snapshot.child("password").getValue(String::class.java) ?: ""

                        Log.d(TAG, "Received AP mode config for device $deviceId: ip=$ip, ssid=$ssid")

                        val apConfig = APModeConfig(
                            ip = ip,
                            ssid = ssid,
                            password = password
                        )
                        trySend(apConfig)
                    } else {
                        Log.d(TAG, "No AP mode config found for device $deviceId")
                        trySend(null)
                    }
                }

                override fun onCancelled(error: DatabaseError) {
                    Log.e(TAG, "Database error while listening for AP mode: ${error.message}", error.toException())
                    close(error.toException())
                }
            })

        awaitClose {
            Log.d(TAG, "Stopping AP mode config listener for device: $deviceId")
            devicesRef.child(deviceId).child("config").child("ap_mode").removeEventListener(listener)
        }
    }

    // Function to refresh AP mode configuration (one-time check)
    suspend fun refreshAPModeConfig(deviceId: String): APModeConfig? {
        return try {
            val snapshot = devicesRef.child(deviceId)
                .child("config")
                .child("ap_mode")
                .get()
                .await()

            if (snapshot.exists()) {
                val ip = snapshot.child("ip").getValue(String::class.java) ?: ""
                val ssid = snapshot.child("ssid").getValue(String::class.java) ?: ""
                val password = snapshot.child("password").getValue(String::class.java) ?: ""

                Log.d(TAG, "Refreshed AP mode config for device $deviceId: ip=$ip, ssid=$ssid")

                APModeConfig(
                    ip = ip,
                    ssid = ssid,
                    password = password
                )
            } else {
                Log.d(TAG, "No AP mode config found during refresh for device $deviceId")
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error refreshing AP mode config for device $deviceId", e)
            null
        }
    }

    // Get list of user's devices
    fun getUserDevicesFlow(userId: String): Flow<List<String>> = callbackFlow {
        Log.d(TAG, "Starting to listen for devices of user: $userId")

        val listener = usersRef.child(userId).child("devices")
            .addValueEventListener(object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    try {
                        val deviceIds = mutableListOf<String>()

                        for (devSnapshot in snapshot.children) {
                            val deviceId = devSnapshot.key
                            if (deviceId != null) {
                                // Ubah kode untuk handle kasus ketika value bukan boolean
                                val value = devSnapshot.getValue()

                                // Kasus 1: Jika nilai adalah boolean true
                                if (value is Boolean && value) {
                                    deviceIds.add(deviceId)
                                }
                                // Kasus 2: Jika nilai adalah HashMap (mungkin struktur jadwal prediksi)
                                else if (value is Map<*, *>) {
                                    // Cek apakah punya properti isLinked = true atau sejenisnya
                                    val isLinked = value["isLinked"] as? Boolean
                                    if (isLinked == true) {
                                        deviceIds.add(deviceId)
                                    } else {
                                        // Anggap perangkat terhubung jika map ada, kecuali ada flag eksplisit
                                        deviceIds.add(deviceId)
                                    }
                                }
                                // Jika nilai null atau lainnya, anggap tidak terhubung
                            }
                        }

                        Log.d(TAG, "User $userId has ${deviceIds.size} devices: $deviceIds")
                        trySend(deviceIds)
                    } catch (e: Exception) {
                        Log.e(TAG, "Error processing user devices: ${e.message}", e)
                        // Jangan crash, kirim list kosong
                        trySend(emptyList())
                    }
                }

                override fun onCancelled(error: DatabaseError) {
                    Log.e(TAG, "Database error while listening for user devices: ${error.message}", error.toException())
                    close(error.toException())
                }
            })

        awaitClose {
            Log.d(TAG, "Stopping user devices listener for user: $userId")
            usersRef.child(userId).child("devices").removeEventListener(listener)
        }
    }

    // Link a device to a user
    suspend fun linkDeviceToUser(userId: String, deviceId: String): Result<Unit> {
        return try {
            Log.d(TAG, "Linking device $deviceId to user $userId")
            usersRef.child(userId).child("devices").child(deviceId).setValue(true).await()
            Log.d(TAG, "Successfully linked device $deviceId to user $userId")
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Error linking device $deviceId to user $userId", e)
            Result.failure(e)
        }
    }

    // Update device name and location
    suspend fun updateDeviceInfo(deviceId: String, deviceName: String, location: String): Result<Unit> {
        return try {
            Log.d(TAG, "Updating device info for $deviceId: name=$deviceName, location=$location")

            val updates = mapOf(
                "data/deviceName" to deviceName,
                "data/location" to location
            )

            devicesRef.child(deviceId).updateChildren(updates).await()
            Log.d(TAG, "Successfully updated device info for $deviceId")
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Error updating device info for $deviceId", e)
            Result.failure(e)
        }
    }

    suspend fun unlinkDeviceFromUser(userId: String, deviceId: String): Result<Unit> {
        return try {
            Log.d(TAG, "Unlinking device $deviceId from user $userId")

            // Hapus tautan perangkat dari pengguna
            usersRef.child(userId)
                .child("devices")
                .child(deviceId)
                .removeValue()
                .await()

            Log.d(TAG, "Successfully unlinked device $deviceId from user $userId")
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Error unlinking device $deviceId from user $userId", e)
            Result.failure(e)
        }
    }

    // Get the last update time of a device
    suspend fun getDeviceLastUpdateTime(deviceId: String): Long {
        return try {
            val snapshot = devicesRef.child(deviceId)
                .child("status")
                .child("lastUpdateTime")
                .get()
                .await()

            val lastUpdateTime = snapshot.getValue(Long::class.java) ?: 0L
            Log.d(TAG, "Retrieved last update time for device $deviceId: ${dateFormat.format(Date(lastUpdateTime))}")
            lastUpdateTime
        } catch (e: Exception) {
            Log.e(TAG, "Error retrieving last update time for device $deviceId", e)
            0L
        }
    }

    // Function to check if the device's timestamps are accurate
    suspend fun verifyDeviceTimeSync(deviceId: String): Boolean {
        return try {
            val dataSnapshot = devicesRef.child(deviceId)
                .child("data")
                .child("timestamp")
                .get()
                .await()

            val deviceTimestamp = dataSnapshot.getValue(Long::class.java) ?: 0L
            val currentTime = System.currentTimeMillis()
            val difference = currentTime - deviceTimestamp

            // Log time difference
            Log.d(TAG, "Time verification for device $deviceId:" +
                    " Device time: ${dateFormat.format(Date(deviceTimestamp))}" +
                    " Current time: ${dateFormat.format(Date(currentTime))}" +
                    " Difference: ${difference}ms (${difference/1000.0}s)")

            // Consider the time in sync if difference is less than 10 seconds
            val inSync = Math.abs(difference) < 10_000
            Log.d(TAG, "Device $deviceId time sync status: $inSync")

            inSync
        } catch (e: Exception) {
            Log.e(TAG, "Error verifying time sync for device $deviceId", e)
            false
        }
    }

    // Function to check if a device exists
    suspend fun checkDeviceExists(deviceId: String): Boolean {
        return try {
            val snapshot = devicesRef.child(deviceId).get().await()
            val exists = snapshot.exists()
            Log.d(TAG, "Device $deviceId exists: $exists")
            exists
        } catch (e: Exception) {
            Log.e(TAG, "Error checking if device $deviceId exists", e)
            false
        }
    }

    // Function to get the last sensor readings from a device
    suspend fun getLastSensorData(deviceId: String): SensorData? {
        return try {
            val snapshot = devicesRef.child(deviceId).child("data").get().await()

            if (!snapshot.exists()) {
                Log.d(TAG, "No data found for device $deviceId")
                return null
            }

            val temperature = snapshot.child("temperature").getValue(Float::class.java) ?: 0f
            val pH = snapshot.child("pH").getValue(Float::class.java)
            val tds = snapshot.child("tds").getValue(Int::class.java)
            val timestamp = snapshot.child("timestamp").getValue(Long::class.java) ?: 0L
            val deviceName = snapshot.child("deviceName").getValue(String::class.java) ?: ""
            val location = snapshot.child("location").getValue(String::class.java) ?: ""

            SensorData(
                deviceId = deviceId,
                temperature = temperature,
                pH = pH,
                tds = tds,
                timestamp = timestamp,
                deviceName = deviceName,
                location = location
            ).also {
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error retrieving last sensor data for device $deviceId", e)
            null
        }
    }

    suspend fun isAPModeActive(deviceId: String): Boolean {
        try {
            val snapshot = devicesRef.child(deviceId)
                .child("config")
                .child("ap_mode")
                .get()
                .await()

            if (!snapshot.exists()) {
                return false
            }

            // Periksa heartbeat terbaru
            val lastHeartbeat = snapshot.child("lastHeartbeat").getValue(Long::class.java) ?: 0L
            val currentTime = System.currentTimeMillis()

            // Anggap AP Mode aktif hanya jika heartbeat kurang dari 2 menit
            return (currentTime - lastHeartbeat) < 120000 // 2 menit
        } catch (e: Exception) {
            Log.e(TAG, "Error memeriksa aktivitas AP Mode", e)
            return false
        }
    }
}