package com.example.banyuapplication.ui.profile

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.banyuapplication.R
import com.example.banyuapplication.model.Device
import com.example.banyuapplication.model.SensorData
import com.example.banyuapplication.model.User
import com.example.banyuapplication.data.repository.DeviceRepository
import com.example.banyuapplication.data.repository.UserRepository
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import java.util.Locale

class ProfileViewModel(application: Application) : AndroidViewModel(application) {
    private val TAG = "ProfileViewModel"
    private val userRepository = UserRepository()
    private val deviceRepository = DeviceRepository()
    private val context = getApplication<Application>().applicationContext

    // Use the same constants as HomeViewModel
    private val ONLINE_THRESHOLD = 10 * 1000L      // 1 minute
    private val OFFLINE_THRESHOLD = 10 * 60 * 1000L // 10 minutes
    private val AP_MODE_HEARTBEAT_THRESHOLD = 120 * 1000L // 2 minutes

    // Use the same ConnectionStatus enum
    enum class ConnectionStatus {
        ONLINE,    // Device is online and connected to WiFi with internet
        OFFLINE,   // Device is completely offline (no power)
        AP_MODE,   // Device is in AP mode (has AP config)
        NO_WIFI    // Device is powered on but not connected to WiFi
    }

    // State untuk error dan success messages (sama seperti NotificationViewModel)
    sealed class ErrorMessage {
        data class ResourceString(@StringRes val resId: Int, val args: List<Any> = emptyList()) : ErrorMessage()
        data class PlainString(val message: String) : ErrorMessage()
    }

    private val _error = MutableStateFlow<ErrorMessage?>(null)
    val error: StateFlow<ErrorMessage?> = _error

    private val _successMessage = MutableStateFlow<ErrorMessage?>(null)
    val successMessage: StateFlow<ErrorMessage?> = _successMessage

    // User profile data
    private val _user = MutableStateFlow<User?>(null)
    val user: StateFlow<User?> = _user

    // State to track if user is logged in
    private val _isLoggedIn = MutableStateFlow(false)
    val isLoggedIn: StateFlow<Boolean> = _isLoggedIn

    // Loading state
    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    // State for user's devices - needed for status tracking
    private val _devices = MutableStateFlow<List<Device>>(emptyList())
    val devices: StateFlow<List<Device>> = _devices

    // State for latest sensor data for each device - needed for status tracking
    private val _sensorData = MutableStateFlow<Map<String, SensorData>>(emptyMap())

    // State for device connection statuses - needed for counting
    private val _deviceStatuses = MutableStateFlow<Map<String, ConnectionStatus>>(emptyMap())

    // Status summary for dashboard - these match what you need for profile stats
    private val _deviceCount = MutableStateFlow(0)
    val deviceCount: StateFlow<Int> = _deviceCount

    private val _offlineCount = MutableStateFlow(0)
    val offlineCount: StateFlow<Int> = _offlineCount

    // Track all active listeners
    private val deviceListeners = mutableMapOf<String, Job>()
    private var userDevicesListenerJob: Job? = null

    init {
        checkUserLoggedIn()
    }

    private fun checkUserLoggedIn() {
        _isLoggedIn.value = userRepository.isUserLoggedIn()
        if (_isLoggedIn.value) {
            loadUserProfile()
            loadUserDevices() // Load devices to get counts
        }
    }

    private fun loadUserProfile() {
        val userId = userRepository.getCurrentUser()?.uid ?: return

        viewModelScope.launch {
            _isLoading.value = true
            userRepository.getUserProfile(userId)
                .catch { e ->
                    setError(R.string.error_loading_user_profile, e.message ?: "")
                    _isLoading.value = false
                    Log.e(TAG, "Error loading user profile: ${e.message}")
                }
                .collect { result ->
                    _isLoading.value = false
                    if (result.isSuccess) {
                        _user.value = result.getOrNull()
                        Log.d(TAG, "User profile loaded successfully: ${_user.value?.name}")
                    } else {
                        setError(R.string.error_loading_user_profile, result.exceptionOrNull()?.message ?: "")
                        Log.e(TAG, "Failed to load user profile: ${result.exceptionOrNull()?.message}")
                    }
                }
        }
    }

    private fun loadUserDevices() {
        val userId = userRepository.getCurrentUser()?.uid ?: return

        // Cancel previous listener if exists
        userDevicesListenerJob?.cancel()

        _isLoading.value = true
        userDevicesListenerJob = deviceRepository.getUserDevices(userId)
            .catch { e ->
                setError(R.string.error_loading_devices, e.message ?: "")
                _isLoading.value = false
                Log.e(TAG, "Error loading devices: ${e.message}")
            }
            .onCompletion {
                _isLoading.value = false
            }
            .onEach { deviceList ->
                Log.d(TAG, "Loaded ${deviceList.size} devices for profile")
                _devices.value = deviceList
                _deviceCount.value = deviceList.size

                // Log for debugging
                Log.d(TAG, "Device count updated to: ${_deviceCount.value}")

                // Cancel existing device listeners
                cancelAllDeviceListeners()

                // Start monitoring each device's status
                deviceList.forEach { device ->
                    startDeviceMonitoring(device.id)
                }
            }
            .launchIn(viewModelScope)
    }

    private fun startDeviceMonitoring(deviceId: String) {
        // Start sensor data collection
        val sensorJob = deviceRepository.getSensorDataFlow(deviceId)
            .catch { e ->
                Log.e(TAG, "Error loading data for device $deviceId: ${e.message}")
            }
            .onEach { data ->
                // Update sensor data map
                val currentMap = _sensorData.value.toMutableMap()
                currentMap[deviceId] = data
                _sensorData.value = currentMap

                // Update device status based on new data
                updateDeviceStatus(deviceId)
            }
            .launchIn(viewModelScope)

        deviceListeners["sensor_$deviceId"] = sensorJob

        // Start online status monitoring
        val statusJob = deviceRepository.getOnlineStatusFlow(deviceId)
            .catch { e ->
                Log.e(TAG, "Error monitoring status for device $deviceId: ${e.message}")
            }
            .onEach { isOnline ->
                Log.d(TAG, "Profile: Firebase online status for device $deviceId: $isOnline")
                // Update device status based on Firebase online flag
                updateDeviceStatus(deviceId)
            }
            .launchIn(viewModelScope)

        deviceListeners["status_$deviceId"] = statusJob
    }

    private fun updateDeviceStatus(deviceId: String) {
        viewModelScope.launch {
            try {
                // Get the current device from our devices list
                val device = _devices.value.find { it.id == deviceId } ?: return@launch

                // Get sensor data
                val sensorData = _sensorData.value[deviceId]
                val lastUpdateTime = sensorData?.timestamp ?: device.lastUpdated
                val currentTime = System.currentTimeMillis()
                val timeDifference = currentTime - lastUpdateTime

                // Get Firebase online status (direct flag)
                val isFirebaseOnline = try {
                    deviceRepository.getDeviceOnlineStatus(deviceId)
                } catch (e: Exception) {
                    Log.e(TAG, "Error getting online status for $deviceId", e)
                    false
                }

                // Check for AP mode
                val apConfig = try {
                    deviceRepository.refreshAPModeStatus(deviceId)
                } catch (e: Exception) {
                    Log.e(TAG, "Error checking AP mode for $deviceId", e)
                    null
                }

                // Check AP mode heartbeat
                val isApModeActive = if (apConfig != null) {
                    try {
                        val heartbeat = deviceRepository.getAPModeHeartbeat(deviceId)
                        val heartbeatAge = currentTime - heartbeat
                        heartbeatAge < AP_MODE_HEARTBEAT_THRESHOLD
                    } catch (e: Exception) {
                        Log.e(TAG, "Error checking AP heartbeat for $deviceId", e)
                        false
                    }
                } else {
                    false
                }

                // Determine status by priority
                val status = when {
                    // Firebase directly reports online and data is fresh
                    isFirebaseOnline && timeDifference < ONLINE_THRESHOLD -> {
                        ConnectionStatus.ONLINE
                    }
                    // AP Mode detected and active
                    apConfig != null && isApModeActive -> {
                        ConnectionStatus.AP_MODE
                    }
                    // Recent data but offline status - potentially WiFi issue
                    !isFirebaseOnline && timeDifference < OFFLINE_THRESHOLD -> {
                        ConnectionStatus.NO_WIFI
                    }
                    // Otherwise offline
                    else -> {
                        ConnectionStatus.OFFLINE
                    }
                }

                // Update status map
                val statusMap = _deviceStatuses.value.toMutableMap()
                statusMap[deviceId] = status
                _deviceStatuses.value = statusMap

                // Update device counts
                updateDeviceCounts()
            } catch (e: Exception) {
                Log.e(TAG, "Error updating status for device $deviceId", e)
            }
        }
    }

    private fun updateDeviceCounts() {
        // Count devices by status
        val statuses = _deviceStatuses.value

        // Count all devices (should match _devices.value.size)
        _deviceCount.value = _devices.value.size

        // Count offline devices for alerts
        val offlineCount = statuses.count { it.value == ConnectionStatus.OFFLINE }

        _offlineCount.value = offlineCount
        Log.d(TAG, "Profile updated: ${_deviceCount.value} total devices, ${_offlineCount.value} offline")
    }

    fun signInWithGoogle(account: GoogleSignInAccount) {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val result = userRepository.signInWithGoogle(account.idToken ?: "")
                _isLoading.value = false

                if (result.isSuccess) {
                    _isLoggedIn.value = true
                    loadUserProfile()
                    loadUserDevices() // Load devices after successful sign-in
                    Log.d(TAG, "Google sign-in successful")
                    setSuccessMessage(R.string.sign_in_success)
                } else {
                    setError(R.string.sign_in_failed)
                    Log.e(TAG, "Google sign-in failed: ${result.exceptionOrNull()?.message}")
                }
            } catch (e: Exception) {
                _isLoading.value = false
                setError(R.string.sign_in_error, e.message ?: "")
                Log.e(TAG, "Exception during Google sign-in", e)
            }
        }
    }

    fun refreshData() {
        if (_isLoggedIn.value) {
            loadUserProfile()
            loadUserDevices() // Refresh device data
        }
    }

    private fun cancelAllDeviceListeners() {
        // Cancel all device listeners
        deviceListeners.values.forEach { job ->
            job.cancel()
        }
        deviceListeners.clear()
        Log.d(TAG, "Cancelled all device listeners")
    }

    fun signOut() {
        viewModelScope.launch {
            try {
                // First, cancel all listeners to prevent permission errors
                cancelAllDeviceListeners()
                userDevicesListenerJob?.cancel()
                userDevicesListenerJob = null

                // Then sign out from Firebase
                userRepository.signOut()

                // Finally reset all state values
                _isLoggedIn.value = false
                _user.value = null
                _devices.value = emptyList()
                _deviceStatuses.value = emptyMap()
                _sensorData.value = emptyMap()
                _deviceCount.value = 0
                _offlineCount.value = 0

                Log.d(TAG, "User successfully signed out and all state cleared")
            } catch (e: Exception) {
                Log.e(TAG, "Error during sign out", e)
                setError(R.string.error_sign_out, e.message ?: "")
            }
        }
    }

    // Private helper functions for error/success messages (sama seperti NotificationViewModel)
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

    override fun onCleared() {
        super.onCleared()
        // Make sure to clean up when ViewModel is destroyed
        cancelAllDeviceListeners()
        userDevicesListenerJob?.cancel()
    }
}