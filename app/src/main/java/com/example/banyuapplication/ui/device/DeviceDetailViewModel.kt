package com.example.banyuapplication.ui.device

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.banyuapplication.R
import com.example.banyuapplication.model.APModeConfig
import com.example.banyuapplication.model.Device
import com.example.banyuapplication.model.Prediction
import com.example.banyuapplication.model.SensorData
import com.example.banyuapplication.data.repository.DeviceRepository
import com.example.banyuapplication.data.repository.PredictionRepository
import com.example.banyuapplication.data.repository.UserRepository
import com.example.banyuapplication.data.source.firebase.FirestoreSource
import com.example.banyuapplication.data.source.firebase.RealtimeDatabaseSource
import com.example.banyuapplication.service.PredictionService
import com.google.firebase.database.FirebaseDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException

class DeviceDetailViewModel(application: Application) : AndroidViewModel(application) {
    private val TAG = "DeviceDetailViewModel"
    private val context = getApplication<Application>().applicationContext

    private val firestoreSource = FirestoreSource()
    private val realtimeDatabaseSource = RealtimeDatabaseSource()
    private val deviceRepository = DeviceRepository()
    private val userRepository = UserRepository()
    private val predictionRepository = PredictionRepository(realtimeDatabaseSource, application)

    // Constants for prediction interval (3 hours in milliseconds)
    private val PREDICTION_INTERVAL_MS = 3 * 60 * 60 * 1000L

    // Constants for device status - synced with ESP32 firmware
    private val ONLINE_THRESHOLD = 10 * 1000L // 1 minute for online threshold
    private val OFFLINE_THRESHOLD = 10 * 60 * 1000L // 10 minutes for definite offline - matches ESP behavior
    private val AP_MODE_HEARTBEAT_THRESHOLD = 120 * 1000L // 2 minutes for AP mode heartbeat

    // Sealed class for messages
    sealed class Message {
        data class ResourceString(@StringRes val resId: Int, val args: List<Any> = emptyList()) : Message()
        data class PlainString(val message: String) : Message()
    }

    // State flows
    private val _device = MutableStateFlow<Device?>(null)
    val device: StateFlow<Device?> = _device

    private val _currentData = MutableStateFlow<SensorData?>(null)
    val currentData: StateFlow<SensorData?> = _currentData

    private val _historyData = MutableStateFlow<List<SensorData>>(emptyList())
    val historyData: StateFlow<List<SensorData>> = _historyData

    private val _predictions = MutableStateFlow<List<Prediction>>(emptyList())
    val predictions: StateFlow<List<Prediction>> = _predictions

    private val _apModeConfig = MutableStateFlow<APModeConfig?>(null)
    val apModeConfig: StateFlow<APModeConfig?> = _apModeConfig

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    // Updated error and success handling
    private val _error = MutableStateFlow<Message?>(null)
    val error: StateFlow<Message?> = _error

    private val _successMessage = MutableStateFlow<Message?>(null)
    val successMessage: StateFlow<Message?> = _successMessage

    private val _isConnectedToDeviceHotspot = MutableStateFlow(false)
    val isConnectedToDeviceHotspot: StateFlow<Boolean> = _isConnectedToDeviceHotspot

    // Additional for WiFi scanning
    private val _availableNetworks = MutableStateFlow<List<String>>(emptyList())
    val availableNetworks: StateFlow<List<String>> = _availableNetworks

    // Flag for MCU WiFi detected
    private val _mcuWifiDetected = MutableStateFlow(false)
    val mcuWifiDetected: StateFlow<Boolean> = _mcuWifiDetected

    // WiFi scan receiver
    private var wifiScanReceiver: BroadcastReceiver? = null

    // AP mode status
    private val _apModeHeartbeat = MutableStateFlow<Long>(0)
    val apModeHeartbeat: StateFlow<Long> = _apModeHeartbeat

    // Added for prediction loading status
    private val _isPredictionLoading = MutableStateFlow(false)
    val isPredictionLoading: StateFlow<Boolean> = _isPredictionLoading

    // Enum to represent connection status
    enum class ConnectionStatus {
        ONLINE,    // Device is online and connected to WiFi with internet
        OFFLINE,   // Device is completely offline (no power)
        AP_MODE,   // Device is in AP mode (has AP config)
        NO_WIFI    // Device is powered on but not connected to WiFi
    }

    private val _connectionStatus = MutableStateFlow(ConnectionStatus.OFFLINE)
    val connectionStatus: StateFlow<ConnectionStatus> = _connectionStatus

    // Helper functions for messages
    private fun setError(@StringRes resId: Int, vararg args: Any) {
        _error.value = Message.ResourceString(resId, args.toList())
    }

    private fun setError(message: String) {
        _error.value = Message.PlainString(message)
    }

    private fun setSuccessMessage(@StringRes resId: Int, vararg args: Any) {
        _successMessage.value = Message.ResourceString(resId, args.toList())
    }

    private fun setSuccessMessage(message: String) {
        _successMessage.value = Message.PlainString(message)
    }

    fun clearError() {
        _error.value = null
    }

    fun clearSuccessMessage() {
        _successMessage.value = null
    }

    // Helper function to get string with current locale
    private fun getString(@StringRes resId: Int, vararg args: Any): String {
        // Create a context with current configuration to ensure we get the right locale
        val config = Configuration(context.resources.configuration)
        val locale = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            context.resources.configuration.locales[0]
        } else {
            @Suppress("DEPRECATION")
            context.resources.configuration.locale
        }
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

    // WiFi scanning functions
    fun startWifiScanning(context: Context) {
        // Cancel previous scanner if any
        stopWifiScanning(context)

        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

        wifiScanReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val success = intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false)
                if (success) {
                    scanSuccess(wifiManager)
                } else {
                    scanFailure(wifiManager)
                }
            }
        }

        val intentFilter = IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
        context.registerReceiver(wifiScanReceiver, intentFilter)

        // Start first scan
        wifiManager.startScan()

        // Schedule next scan with Handler
        val handler = Handler(Looper.getMainLooper())
        handler.postDelayed(object : Runnable {
            override fun run() {
                try {
                    wifiManager.startScan()
                    handler.postDelayed(this, 30000) // Scan every 30 seconds
                } catch (e: Exception) {
                    Log.e(TAG, "Error starting WiFi scan", e)
                }
            }
        }, 30000)
    }

    fun stopWifiScanning(context: Context) {
        wifiScanReceiver?.let {
            try {
                context.unregisterReceiver(it)
            } catch (e: Exception) {
                Log.e(TAG, "Error unregistering WiFi scan receiver", e)
            }
            wifiScanReceiver = null
        }
    }

    private fun scanSuccess(wifiManager: WifiManager) {
        val deviceId = _device.value?.id ?: return

        // Check for location permission first
        if (ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.ACCESS_FINE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            // Handle permission not granted case
            Log.e(TAG, "Location permission not granted - cannot access scan results")
            return
        }

        try {
            val results = wifiManager.scanResults

            // Process WiFi scan results
            val networkList = mutableListOf<String>()
            var mcuWifiFound = false

            for (scanResult in results) {
                val ssid = scanResult.SSID

                // Add to available networks list
                if (!ssid.isNullOrEmpty()) {
                    networkList.add(ssid)
                }

                // Check if MCU WiFi (BanyuWaterGuard + device ID)
                if (ssid.contains("BanyuWaterGuard") && (ssid.contains(deviceId) || deviceId.contains(ssid))) {
                    mcuWifiFound = true
                    Log.d(TAG, "MCU WiFi found: $ssid with signal strength: ${scanResult.level} dBm")
                }
            }

            // Update state for available networks
            _availableNetworks.value = networkList

            // Update MCU WiFi detection state with proper reset logic
            if (mcuWifiFound && !_isConnectedToDeviceHotspot.value) {
                Log.d(TAG, "Setting MCU WiFi detected to TRUE")
                _mcuWifiDetected.value = true
            } else if (!mcuWifiFound) {
                // Reset MCU WiFi detected jika tidak ditemukan lagi
                Log.d(TAG, "Setting MCU WiFi detected to FALSE - not found in scan")
                _mcuWifiDetected.value = false
            }

            Log.d(TAG, "WiFi scan completed, found ${networkList.size} networks, MCU WiFi detected: $mcuWifiFound")

        } catch (e: SecurityException) {
            Log.e(TAG, "Security exception accessing scan results", e)
        }
    }
    // Process failed scan
    private fun scanFailure(wifiManager: WifiManager) {
        // Fallback to previous scan results if any
        val deviceId = _device.value?.id ?: return

        // Check for location permission first
        if (ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.ACCESS_FINE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            // Handle permission not granted case
            Log.e(TAG, "Location permission not granted - cannot access scan results")
            return
        }

        try {
            val results = wifiManager.scanResults

            if (results.isNotEmpty()) {
                Log.d(TAG, "Using cached scan results")
                // Use same logic as scanSuccess
                val networkList = mutableListOf<String>()
                var mcuWifiFound = false

                for (scanResult in results) {
                    val ssid = scanResult.SSID

                    // Add to available networks list
                    if (!ssid.isNullOrEmpty()) {
                        networkList.add(ssid)
                    }

                    // Check if MCU WiFi (BanyuWaterGuard + device ID)
                    if (ssid.contains("BanyuWaterGuard") && (ssid.contains(deviceId) || deviceId.contains(ssid))) {
                        mcuWifiFound = true
                        Log.d(TAG, "MCU WiFi found in cached results: $ssid")
                    }
                }

                // Update state for available networks and MCU WiFi detection
                _availableNetworks.value = networkList

                // Update state for MCU WiFi detection only if found
                // and not currently connected to MCU hotspot
                if (mcuWifiFound && !_isConnectedToDeviceHotspot.value) {
                    Log.d(TAG, "Setting MCU WiFi detected to TRUE (from cached results)")
                    _mcuWifiDetected.value = true
                }
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "Security exception accessing scan results", e)
        }
    }

    fun checkIfConnectedToDeviceHotspot(context: Context, deviceId: String) {
        val wifiManager = context.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val connInfo = wifiManager.connectionInfo
        val ssid = connInfo.ssid.replace("\"", "")

        // Check if SSID contains device ID or "BanyuWaterGuard" string
        val isHotspot = ssid.contains("BanyuWaterGuard") || ssid.contains(deviceId)
        _isConnectedToDeviceHotspot.value = isHotspot

        Log.d(TAG, "Connected to WiFi: $ssid, isConnectedToDeviceHotspot: $isHotspot")

        // If connected to device hotspot, force connection status to AP_MODE
        if (isHotspot) {
            _connectionStatus.value = ConnectionStatus.AP_MODE
        }
    }

    /**
     * Function to determine online status based on timestamp
     */
    fun isDeviceOnline(timestamp: Long): Boolean {
        val currentTime = System.currentTimeMillis()
        val timeDifference = currentTime - timestamp

        Log.d(
            TAG,
            "isDeviceOnline check: timeDiff=${timeDifference / 1000}s, threshold=${ONLINE_THRESHOLD / 1000}s"
        )
        return timeDifference < ONLINE_THRESHOLD
    }

    fun loadDeviceData(deviceId: String) {
        viewModelScope.launch {
            _isLoading.value = true

            val userId = userRepository.getCurrentUser()?.uid
            if (userId == null) {
                setError(R.string.user_not_authenticated)
                _isLoading.value = false
                return@launch
            }

            try {
                // Force clear predictions di awal untuk fresh start
                Log.d(TAG, "Loading device data - clearing old predictions")
                _predictions.value = emptyList()

                // First check for AP mode
                checkForAPMode(deviceId)

                // Load last sensor data
                val lastSensorData = deviceRepository.getLastSensorData(deviceId)
                if (lastSensorData != null) {
                    _currentData.value = lastSensorData

                    // Determine online status
                    val isOnline = isDeviceOnline(lastSensorData.timestamp)

                    // Set device model with initial data
                    _device.value = Device(
                        id = deviceId,
                        deviceName = lastSensorData.deviceName,
                        location = lastSensorData.location,
                        isOnline = isOnline,
                        lastUpdated = lastSensorData.timestamp
                    )

                    // Check Firebase status
                    try {
                        val firebaseStatus = deviceRepository.getDeviceOnlineStatus(deviceId)
                        Log.d(TAG, "Firebase online status: $firebaseStatus")
                        _device.value = _device.value?.copy(isOnline = firebaseStatus)
                    } catch (e: Exception) {
                        Log.e(TAG, "Error getting device online status", e)
                    }

                    updateConnectionStatus()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error loading initial sensor data", e)
            }

            // Fallback loading dari Firestore
            if (_device.value == null) {
                val storedDeviceResult = firestoreSource.getDeviceDetails(userId, deviceId)
                if (storedDeviceResult.isSuccess) {
                    val storedDevice = storedDeviceResult.getOrNull()
                    if (storedDevice != null) {
                        _device.value = storedDevice
                        updateConnectionStatus()
                    }
                }
            }

            // Final fallback
            if (_device.value == null) {
                val deviceExists = deviceRepository.checkDeviceExists(deviceId)
                if (!deviceExists) {
                    setError(R.string.device_not_found)
                    _isLoading.value = false
                    return@launch
                } else {
                    _device.value = Device(
                        id = deviceId,
                        deviceName = "Device $deviceId",
                        location = "Unknown",
                        isOnline = false,
                        lastUpdated = 0
                    )
                    updateConnectionStatus()
                }
            }

            // Load historical data (5 untuk UI chart)
            loadHistoryData(userId, deviceId)

            // Setup data streams
            setupDataStreams(deviceId, userId)

            _isLoading.value = false
        }

        // Smart prediction loading berdasarkan repository data
        viewModelScope.launch {
            val userId = userRepository.getCurrentUser()?.uid ?: return@launch

            // Wait for device setup
            delay(2000)

            try {
                // KUNCI: Check repository data, bukan UI state
                val repositoryHistory = getHistoryDataForPrediction(userId, deviceId)
                val isOnline = _connectionStatus.value == ConnectionStatus.ONLINE

                Log.d(TAG, "Smart prediction loading - repositoryHistoryCount: ${repositoryHistory.size}, isOnline: $isOnline")

                if (repositoryHistory.size >= 8 && isOnline) {
                    // Load predictions karena ada cukup data di repository
                    predictionRepository.getRecentPredictions(userId, deviceId)
                        .catch { e ->
                            Log.e(TAG, "Error loading predictions", e)
                            _predictions.value = emptyList()
                        }
                        .collect { predictionList ->
                            Log.d(TAG, "Loaded ${predictionList.size} existing predictions")
                            _predictions.value = predictionList
                        }
                } else {
                    // Tidak cukup data di repository
                    Log.d(TAG, "Repository conditions not met - no predictions loaded")
                    _predictions.value = emptyList()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error in smart prediction loading", e)
                _predictions.value = emptyList()
            }
        }

        // Auto prediction check
        viewModelScope.launch {
            delay(3000)
            checkAndMakeAutoPrediction(deviceId)
        }
    }

    private fun setupDataStreams(deviceId: String, userId: String) {
        // Set up sensor data stream
        viewModelScope.launch {
            deviceRepository.getSensorDataFlow(deviceId)
                .catch { e ->
                    Log.e(TAG, "Error in sensor data stream", e)
                }
                .collect { data ->
                    _currentData.value = data

                    // PENTING: Update device data dengan nama dan lokasi dari sensor data
                    val currentDevice = _device.value
                    _device.value = currentDevice?.copy(
                        deviceName = data.deviceName,
                        location = data.location,
                        lastUpdated = data.timestamp
                    )

                    // Get Firebase online status
                    try {
                        val firebaseStatus = deviceRepository.getDeviceOnlineStatus(deviceId)
                        Log.d(TAG, "Updated Firebase online status: $firebaseStatus")
                        _device.value = _device.value?.copy(isOnline = firebaseStatus)
                    } catch (e: Exception) {
                        val isOnline = isDeviceOnline(data.timestamp)
                        _device.value = _device.value?.copy(isOnline = isOnline)
                    }

                    // Update connection status
                    updateConnectionStatus()

                    // Clear predictions jika kondisi berubah
                    clearPredictionsIfInvalid()
                }
        }

        // Listen for online status changes directly
        viewModelScope.launch {
            deviceRepository.getOnlineStatusFlow(deviceId)
                .catch { e ->
                    Log.e(TAG, "Error in online status stream", e)
                }
                .collect { isOnline ->
                    Log.d(TAG, "Online status flow update: $isOnline")
                    _device.value = _device.value?.copy(isOnline = isOnline)
                    updateConnectionStatus()

                    // Clear predictions jika device offline
                    clearPredictionsIfInvalid()
                }
        }

        // Set up AP mode config stream
        viewModelScope.launch {
            deviceRepository.getAPModeConfigFlow(deviceId)
                .catch { e ->
                    Log.e(TAG, "Error in AP mode config stream", e)
                }
                .collect { config ->
                    if (_apModeConfig.value != config) {
                        Log.d(TAG, "AP mode config updated: ${config != null}")
                        _apModeConfig.value = config

                        if (config != null) {
                            try {
                                val heartbeat = deviceRepository.getAPModeHeartbeat(deviceId)
                                _apModeHeartbeat.value = heartbeat
                                Log.d(TAG, "AP mode heartbeat: ${formatTime(heartbeat)}")
                            } catch (e: Exception) {
                                Log.e(TAG, "Error getting AP mode heartbeat", e)
                            }
                        }

                        updateConnectionStatus()

                        // Clear predictions jika status berubah
                        clearPredictionsIfInvalid()
                    }
                }
        }

        // Setup periodic refresh
        setupPeriodicRefresh(deviceId)
    }


    // Setup periodic refresh
    private fun setupPeriodicRefresh(deviceId: String) {
        viewModelScope.launch {
            while (true) {
                delay(30000) // Refresh every 30 seconds

                silentRefreshDeviceStatus(deviceId)

                // TAMBAHAN: Clear predictions jika kondisi berubah
                clearPredictionsIfInvalid()

                checkAndMakeAutoPrediction(deviceId)
            }
        }
    }

    /**
     * Get current user ID
     */
    fun getCurrentUserId(): String? {
        return userRepository.getCurrentUser()?.uid
    }

    /**
     * Check if need to make new prediction based on 3-hour interval
     */
    suspend fun shouldMakeNewPrediction(userId: String, deviceId: String): Boolean {
        return try {
            predictionRepository.shouldMakeNewPrediction(userId, deviceId)
        } catch (e: Exception) {
            Log.e(TAG, "Error checking for new prediction need", e)
            false
        }
    }

    private fun checkAndMakeAutoPrediction(deviceId: String) {
        viewModelScope.launch {
            try {
                Log.d(TAG, "=== AUTO PREDICTION CHECK START ===")

                val userId = getCurrentUserId() ?: return@launch
                Log.d(TAG, "Auto prediction check for deviceId: $deviceId")

                // Check device online
                val isOnline = connectionStatus.value == ConnectionStatus.ONLINE
                Log.d(TAG, "Device online status: $isOnline")

                if (!isOnline) {
                    Log.d(TAG, "Device not online, skipping auto prediction")
                    if (_predictions.value.isNotEmpty()) {
                        Log.d(TAG, "Clearing predictions - device offline")
                        _predictions.value = emptyList()
                    }
                    return@launch
                }

                //  repository data
                val repositoryHistory = getHistoryDataForPrediction(userId, deviceId)
                Log.d(TAG, "Repository history count: ${repositoryHistory.size}")

                if (repositoryHistory.size < 8) {
                    Log.d(TAG, "Not enough repository data for auto prediction (${repositoryHistory.size}/8)")
                    if (_predictions.value.isNotEmpty()) {
                        Log.d(TAG, "Clearing predictions - insufficient repository data")
                        _predictions.value = emptyList()
                    }
                    return@launch
                }

                // Check if new prediction needed
                val needNewPrediction = shouldMakeNewPrediction(userId, deviceId)
                Log.d(TAG, "Need new prediction (3-hour rule): $needNewPrediction")

                if (needNewPrediction) {
                    Log.d(TAG, "Triggering automatic prediction...")
                    generatePredictionQuietly(deviceId)
                } else {
                    Log.d(TAG, "No new prediction needed")
                }

                Log.d(TAG, "=== AUTO PREDICTION CHECK END ===")
            } catch (e: Exception) {
                Log.e(TAG, "Error in auto prediction check", e)
            }
        }
    }

    /**
     * Trigger prediction without showing UI loading (for automatic predictions)
     */
    fun generatePredictionQuietly(deviceId: String) {
        viewModelScope.launch {
            val userId = userRepository.getCurrentUser()?.uid ?: return@launch

            try {
                // Get historical data for prediction
                val historyForPrediction = getHistoryDataForPrediction(userId, deviceId)

                Log.d(TAG, "Quiet prediction: got ${historyForPrediction.size} data points")

                if (historyForPrediction.size < 8) {
                    Log.d(TAG, "Not enough data for automatic prediction")
                    return@launch
                }

                // Call service to perform prediction with suppressNotification flag
                val intent = Intent(context, PredictionService::class.java).apply {
                    action = PredictionService.ACTION_FORCE_PREDICTION
                    putExtra("deviceId", deviceId)
                    putExtra("suppressNotification", true) // Additional flag to suppress notification
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }

                // Wait a moment to give service time to work
                delay(2000)

                // Get latest prediction results and update state without showing message
                predictionRepository.getRecentPredictions(userId, deviceId)
                    .collect { predictions ->
                        if (predictions.isNotEmpty()) {
                            _predictions.value = predictions
                            Log.d(TAG, "Automatic prediction successfully updated")
                        }
                    }
            } catch (e: Exception) {
                Log.e(TAG, "Error triggering automatic prediction", e)
            }
        }
    }

    fun triggerWifiScan(context: Context): Boolean {
        try {
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            Log.d(TAG, "Memulai pemindaian WiFi manual")
            return wifiManager.startScan()
        } catch (e: Exception) {
            Log.e(TAG, "Error saat memulai pemindaian WiFi", e)
            return false
        }
    }

    private fun updateConnectionStatus() {
        viewModelScope.launch {
            val device = _device.value ?: return@launch
            val deviceId = device.id
            val apConfig = _apModeConfig.value
            val currentTime = System.currentTimeMillis()
            val lastDataTime = device.lastUpdated
            val timeDifference = currentTime - lastDataTime

            // Current Firebase online status - directly from status/isOnline field
            val isFirebaseOnline = device.isOnline

            // Check if AP mode is active based on heartbeat
            val isApModeActive = if (apConfig != null) {
                try {
                    val heartbeat = deviceRepository.getAPModeHeartbeat(deviceId)
                    _apModeHeartbeat.value = heartbeat
                    val heartbeatAge = currentTime - heartbeat
                    heartbeatAge < AP_MODE_HEARTBEAT_THRESHOLD
                } catch (e: Exception) {
                    Log.e(TAG, "Error checking AP mode heartbeat", e)
                    false
                }
            } else {
                false
            }

            // MCU WiFi detected from scan
            val isMcuWifiDetected = _mcuWifiDetected.value

            // Log all factors influencing the decision
            Log.d(TAG, "Updating connection status:")
            Log.d(TAG, "- Device info: ${device.deviceName}, lastUpdated=${formatTime(lastDataTime)}")
            Log.d(TAG, "- Time diff: ${timeDifference / 1000}s, online threshold: ${ONLINE_THRESHOLD / 1000}s")
            Log.d(TAG, "- Firebase online status: $isFirebaseOnline")
            Log.d(TAG, "- AP config present: ${apConfig != null}, AP mode active: $isApModeActive")
            Log.d(TAG, "- MCU WiFi detected: $isMcuWifiDetected")
            Log.d(TAG, "- Connected to hotspot: ${_isConnectedToDeviceHotspot.value}")

            // Jika heartbeat terlalu lama (lebih dari 5 menit) dan WiFi tidak terdeteksi, maka heartbeat dianggap tidak valid
            val isHeartbeatValid = if (apConfig != null) {
                val heartbeat = _apModeHeartbeat.value
                val heartbeatAge = currentTime - heartbeat
                // Hanya anggap valid jika heartbeat kurang dari 5 menit dan MCU WiFi terdeteksi
                heartbeatAge < 1 * 60 * 1000 && (isMcuWifiDetected || _isConnectedToDeviceHotspot.value)
            } else {
                false
            }

            // Jika AP config ada tapi WiFi tidak terdeteksi dan heartbeat terlalu lama,
            // otomatis hapusi AP dari Firebase
            if (apConfig != null && !isMcuWifiDetected && !_isConnectedToDeviceHotspot.value && !isHeartbeatValid) {
                Log.d(TAG, "AP config ada tapi WiFi MCU tidak terdeteksi dan heartbeat terlalu lama. Menghapus AP config...")
                viewModelScope.launch(Dispatchers.IO) {
                    try {
                        FirebaseDatabase.getInstance()
                            .getReference("devices")
                            .child(deviceId)
                            .child("config")
                            .child("ap_mode")
                            .removeValue()
                            .addOnSuccessListener {
                                Log.d(TAG, "Konfigurasi AP mode dihapus dari Firebase karena tidak valid")
                            }
                    } catch (e: Exception) {
                        Log.e(TAG, "Error menghapus konfigurasi AP mode", e)
                    }
                }

                // Set nilai lokal juga ke null
                _apModeConfig.value = null
            }

            val newStatus = when {
                // Case 1: Firebase reports online and data is recent (HIGHEST PRIORITY)
                isFirebaseOnline && timeDifference < ONLINE_THRESHOLD -> {
                    Log.d(TAG, "Setting status: ONLINE (Firebase online & recent data)")
                    ConnectionStatus.ONLINE
                }

                // Case 2: Connected directly to device WiFi (PASTI AP MODE)
                _isConnectedToDeviceHotspot.value -> {
                    Log.d(TAG, "Setting status: AP_MODE (Connected to device hotspot)")
                    ConnectionStatus.AP_MODE
                }

                // Case 3:  AP Mode hanya jika MCU WiFi terdeteksi
                // Atau jika heartbeat valid (baru) dan WiFi terdeteksi
                isMcuWifiDetected || isHeartbeatValid -> {
                    Log.d(TAG, "Setting status: AP_MODE (WiFi MCU terdeteksi atau heartbeat valid)")
                    ConnectionStatus.AP_MODE
                }

                // Case 4: Data still recent but Firebase offline - maybe WiFi connection issue
                !isFirebaseOnline && timeDifference < OFFLINE_THRESHOLD -> {
                    Log.d(TAG, "Setting status: NO_WIFI (Firebase offline but recent data)")
                    ConnectionStatus.NO_WIFI
                }

                // Case 5: No recent data and not detected - completely offline
                else -> {
                    Log.d(TAG, "Setting status: OFFLINE (no recent data or WiFi detected)")
                    ConnectionStatus.OFFLINE
                }
            }

            // Only update if changed to reduce unnecessary UI updates
            if (_connectionStatus.value != newStatus) {
                Log.d(TAG, "Connection status changed: ${_connectionStatus.value} -> $newStatus")
                _connectionStatus.value = newStatus

                // If status changed to ONLINE, check automatic prediction
                if (newStatus == ConnectionStatus.ONLINE) {
                    checkAndMakeAutoPrediction(deviceId)
                }
            }
        }
    }

    fun refreshDeviceStatus(deviceId: String, showFeedback: Boolean = true) {
        viewModelScope.launch {
            _isLoading.value = true

            try {
                checkIfConnectedToDeviceHotspot(context, deviceId)

                // Lakukan operasi refresh
                performRefreshOperations(deviceId)

                if (showFeedback) {
                    setSuccessMessage(R.string.status_updated)
                    delay(2000)
                    clearSuccessMessage()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error saat memperbarui status perangkat", e)
                if (showFeedback) {
                    setError(R.string.error_refreshing_status, e.message ?: getString(R.string.unknown_error))
                    delay(2000)
                    clearError()
                }
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun silentRefreshDeviceStatus(deviceId: String) {
        viewModelScope.launch {
            try {
                // Pastikan untuk memeriksa koneksi ke hotspot MCU
                checkIfConnectedToDeviceHotspot(context, deviceId)

                // Lakukan operasi refresh
                performRefreshOperations(deviceId)
                Log.d(TAG, "Silent refresh berhasil diselesaikan untuk perangkat $deviceId")
            } catch (e: Exception) {
                Log.e(TAG, "Error dalam silent refresh untuk perangkat $deviceId", e)
                // Tidak tampilkan error ke user, hanya log untuk debugging
            }
        }
    }

    private suspend fun performRefreshOperations(deviceId: String) {
        // Lakukan pemindaian WiFi di awal proses refresh
        try {
            triggerWifiScan(context)
            // Beri waktu sejenak agar pemindaian WiFi bisa dimulai
            delay(500)
        } catch (e: Exception) {
            Log.e(TAG, "Error saat memicu scan WiFi dalam refresh", e)
        }

        // Periksa koneksi ke hotspot perangkat
        checkIfConnectedToDeviceHotspot(context, deviceId)

        // 1. Check dan reset AP mode jika device online
        try {
            val isOnline = deviceRepository.getDeviceOnlineStatus(deviceId)
            if (isOnline) {
                _apModeConfig.value = null
                Log.d(TAG, "Device online, memaksa reset konfigurasi AP mode")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error saat memeriksa status online", e)
        }

        // 2. Check active AP mode dari Firebase
        val apConfig = deviceRepository.refreshAPModeStatus(deviceId)
        if (apConfig != _apModeConfig.value) {
            _apModeConfig.value = apConfig
            Log.d(TAG, "Konfigurasi AP mode diperbarui: ${apConfig != null}")
        }

        // 3. Check AP mode heartbeat
        if (apConfig != null) {
            try {
                val heartbeat = deviceRepository.getAPModeHeartbeat(deviceId)
                _apModeHeartbeat.value = heartbeat
                Log.d(TAG, "AP mode heartbeat: ${formatTime(heartbeat)}")
            } catch (e: Exception) {
                Log.e(TAG, "Error saat mendapatkan AP mode heartbeat", e)
            }
        }

        // 4. Get latest sensor data
        val lastData = deviceRepository.getLastSensorData(deviceId)
        if (lastData != null) {
            _currentData.value = lastData
            _device.value = _device.value?.copy(lastUpdated = lastData.timestamp)
        }

        // 5. Query Firebase untuk online status (priority tinggi)
        val isOnline = deviceRepository.getDeviceOnlineStatus(deviceId)
        _device.value = _device.value?.copy(isOnline = isOnline)

        // 6. Force reset AP mode jika device online
        if (isOnline && _apModeConfig.value != null) {
            Log.d(TAG, "Device online, memprioritaskan status ONLINE daripada AP mode")
        }

        // 7. Update connection status berdasarkan semua data baru
        updateConnectionStatus()
        clearPredictionsIfInvalid()

        // 8. Refresh history data
        val userId = userRepository.getCurrentUser()?.uid
        if (userId != null) {
            loadHistoryData(userId, deviceId)
        }
    }

    /**
     * Check if device is in AP mode
     */
    fun checkForAPMode(deviceId: String) {
        viewModelScope.launch {
            try {
                _isLoading.value = true

                // Refresh AP mode status - direct check
                val apConfig = deviceRepository.refreshAPModeStatus(deviceId)

                // Update state if there's a change
                if (apConfig != _apModeConfig.value) {
                    _apModeConfig.value = apConfig
                    Log.d(TAG, "AP mode config updated: ${apConfig != null}")

                    // Check heartbeat if AP config exists
                    if (apConfig != null) {
                        try {
                            val heartbeat = deviceRepository.getAPModeHeartbeat(deviceId)
                            _apModeHeartbeat.value = heartbeat
                            Log.d(TAG, "AP mode heartbeat: ${formatTime(heartbeat)}")
                        } catch (e: Exception) {
                            Log.e(TAG, "Error getting AP mode heartbeat", e)
                        }
                    }

                    // Update connection status with new AP mode info
                    updateConnectionStatus()
                }

                _isLoading.value = false
            } catch (e: Exception) {
                Log.e(TAG, "Error checking AP mode", e)
                _isLoading.value = false
            }
        }
    }

    /**
     * Function to unlink device from user
     */
    fun unlinkDevice(deviceId: String): Flow<Boolean> = flow {
        _isLoading.value = true

        try {
            val userId = userRepository.getCurrentUser()?.uid

            if (userId == null) {
                setError(R.string.user_not_authenticated)
                emit(false)
                _isLoading.value = false
                return@flow
            }

            // Perform device unlinking
            val result = deviceRepository.unlinkDeviceFromUser(userId, deviceId)

            if (result.isSuccess) {
                Log.d(TAG, "Device $deviceId successfully unlinked")
                setSuccessMessage(R.string.device_unlinked)
                emit(true)
            } else {
                val exception = result.exceptionOrNull()
                setError(R.string.error_unlinking_device, exception?.message ?: getString(R.string.unknown_error))
                Log.e(TAG, "Failed to unlink device", exception)
                emit(false)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error unlinking device", e)
            setError(R.string.error_unlinking_device, e.message ?: getString(R.string.unknown_error))
            emit(false)
        } finally {
            _isLoading.value = false
        }
    }

    private fun clearPredictionsIfInvalid() {
        viewModelScope.launch {
            val isOnline = _connectionStatus.value == ConnectionStatus.ONLINE
            val userId = getCurrentUserId()
            val deviceId = _device.value?.id

            if (userId == null || deviceId == null) {
                Log.d(TAG, "No user ID or device ID - clearing predictions")
                if (_predictions.value.isNotEmpty()) {
                    _predictions.value = emptyList()
                }
                return@launch
            }

            //  Gunakan repository data, BUKAN UI state
            try {
                val repositoryHistoryCount = getHistoryDataForPrediction(userId, deviceId).size

                Log.d(TAG, "clearPredictionsIfInvalid - repositoryHistoryCount: $repositoryHistoryCount, isOnline: $isOnline")

                // Clear predictions jika kondisi tidak memenuhi
                if (repositoryHistoryCount < 8 || !isOnline) {
                    if (_predictions.value.isNotEmpty()) {
                        Log.d(TAG, "Clearing predictions - insufficient repository data ($repositoryHistoryCount < 8) or device offline")
                        _predictions.value = emptyList()
                    }
                } else {
                    Log.d(TAG, "Repository conditions met - keeping predictions (repositoryCount: $repositoryHistoryCount)")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error checking repository history count", e)
                // If can't check repository, clear predictions to be safe
                if (_predictions.value.isNotEmpty()) {
                    Log.d(TAG, "Error checking repository - clearing predictions as fallback")
                    _predictions.value = emptyList()
                }
            }
        }
    }

    fun generatePrediction(deviceId: String) {
        viewModelScope.launch {
            val userId = userRepository.getCurrentUser()?.uid ?: return@launch

            _isLoading.value = true
            _isPredictionLoading.value = true

            try {
                val historyForPrediction = getHistoryDataForPrediction(userId, deviceId)
                Log.d(TAG, "Generate prediction: got ${historyForPrediction.size} data points")

                if (historyForPrediction.size < 8) {
                    setError(R.string.not_enough_data)
                    _isLoading.value = false
                    _isPredictionLoading.value = false
                    return@launch
                }

                predictionRepository.generatePrediction(userId, deviceId, historyForPrediction)
                    .catch { e ->
                        Log.e(TAG, "Error collecting prediction", e)
                        if (e is CancellationException) throw e
                        setError(R.string.prediction_error, e.message ?: getString(R.string.unknown_error))
                        _isLoading.value = false
                        _isPredictionLoading.value = false
                    }
                    .collect { result ->
                        _isLoading.value = false
                        _isPredictionLoading.value = false

                        if (result.isSuccess) {
                            setSuccessMessage(R.string.prediction_success)

                            // Reload predictions
                            try {
                                val newPredictions = predictionRepository.getRecentPredictions(userId, deviceId).first()
                                _predictions.value = newPredictions
                                Log.d(TAG, "Successfully updated predictions: ${newPredictions.size}")
                            } catch (e: Exception) {
                                Log.e(TAG, "Error updating predictions after generation", e)
                            }
                        } else {
                            val errorMessage = result.exceptionOrNull()?.message
                            setError(R.string.prediction_error, errorMessage ?: getString(R.string.unknown_error))
                        }
                    }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.e(TAG, "Error triggering prediction", e)
                setError(R.string.prediction_error, e.message ?: getString(R.string.unknown_error))
                _isLoading.value = false
                _isPredictionLoading.value = false
            }
        }
    }

    /**
     * Load historical data from Realtime Database
     */
    private fun loadHistoryData(userId: String, deviceId: String) {
        viewModelScope.launch {
            Log.d(TAG, "Loading history data for device $deviceId, userId: $userId")

            if (deviceId.isBlank()) {
                Log.e(TAG, "Cannot load history: DeviceId is blank")
                setError(R.string.empty_device_id)
                return@launch
            }

            deviceRepository.getRecentHistory(userId, deviceId, 5)
                .catch { e ->
                    Log.e(TAG, "Error loading history data for device $deviceId: ${e.message}", e)
                    setError(R.string.error_loading_history, e.message ?: getString(R.string.unknown_error))
                }
                .collect { history ->
                    Log.d(TAG, "History data received from repository: ${history.size} items")

                    val filteredHistory = if (history.isNotEmpty()) {
                        history.filter { it.deviceId == deviceId }
                    } else {
                        emptyList()
                    }

                    _historyData.value = filteredHistory
                    Log.d(TAG, "Saved ${filteredHistory.size} items to historyData state flow")

                    // TAMBAHAN: Clear predictions jika data history tidak cukup
                    clearPredictionsIfInvalid()
                }
        }
    }

    suspend fun getHistoryDataForPrediction(userId: String, deviceId: String): List<SensorData> {
        return try {
            Log.d(TAG, "Getting history data for prediction - userId: $userId, deviceId: $deviceId")

            // Get lebih banyak data (15) untuk memastikan cukup setelah filter
            val rawHistory = deviceRepository.getRecentHistory(userId, deviceId, 15).first()

            Log.d(TAG, "Raw history from repository: ${rawHistory.size} items")

            // Filter by deviceId dan sort by timestamp descending (terbaru dulu)
            val filteredHistory = rawHistory
                .filter { it.deviceId == deviceId }
                .sortedByDescending { it.timestamp }

            Log.d(TAG, "Filtered history: ${filteredHistory.size} items for deviceId: $deviceId")

            // Take 12 data terbaru
            val finalHistory = filteredHistory.take(12)

            Log.d(TAG, "Final history for prediction: ${finalHistory.size} items")

            return finalHistory
        } catch (e: Exception) {
            Log.e(TAG, "Error getting history data for prediction", e)
            return emptyList()
        }
    }

    /**
     * Helper for time formatting
     */
    private fun formatTime(timestamp: Long): String {
        if (timestamp == 0L) return "never"
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(timestamp))
    }

    override fun onCleared() {
        super.onCleared()
        // Make sure to clean up resources when ViewModel is destroyed
        context.let { context ->
            stopWifiScanning(context)
        }
    }
}