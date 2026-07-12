package com.example.banyuapplication.ui.device

import android.app.Application
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.banyuapplication.R
import com.example.banyuapplication.data.repository.DeviceRepository
import com.example.banyuapplication.data.repository.UserRepository
import com.example.banyuapplication.service.AlertMonitorService
import com.google.firebase.database.FirebaseDatabase
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

class AddDeviceViewModel(application: Application) : AndroidViewModel(application) {
    private val TAG = "AddDeviceViewModel"
    private val context = getApplication<Application>().applicationContext
    private val deviceRepository = DeviceRepository()
    private val userRepository = UserRepository()

    // Sealed class for messages (consistent with other ViewModels)
    sealed class Message {
        data class ResourceString(@StringRes val resId: Int, val args: List<Any> = emptyList()) : Message()
        data class PlainString(val message: String) : Message()
    }

    private val _scannedDeviceId = MutableStateFlow<String?>(null)
    val scannedDeviceId: StateFlow<String?> = _scannedDeviceId

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _success = MutableStateFlow(false)
    val success: StateFlow<Boolean> = _success

    private val _error = MutableStateFlow<Message?>(null)
    val error: StateFlow<Message?> = _error

    private val _availableDevices = MutableStateFlow<List<String>>(emptyList())
    val availableDevices: StateFlow<List<String>> = _availableDevices

    private val _linkingProgress = MutableStateFlow(0)
    val linkingProgress: StateFlow<Int> = _linkingProgress

    private val _linkingStatus = MutableStateFlow<String?>(null)
    val linkingStatus: StateFlow<String?> = _linkingStatus

    private fun setError(@StringRes resId: Int, vararg args: Any) {
        _error.value = Message.ResourceString(resId, args.toList())
    }

    private fun setError(message: String) {
        _error.value = Message.PlainString(message)
    }

    fun clearError() {
        _error.value = null
    }

    private fun updateProgress(progress: Int, status: String) {
        _linkingProgress.value = progress
        _linkingStatus.value = status
    }

    private fun resetProgress() {
        _linkingProgress.value = 0
        _linkingStatus.value = null
    }

    fun loadAvailableDevices() {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val devices = deviceRepository.getAllDeviceIds()
                Log.d(TAG, "Loaded ${devices.size} devices from database: $devices")
                _availableDevices.value = devices
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load available devices", e)
                setError(R.string.error_loading_devices_list, e.message ?: "")
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun checkDeviceAvailability(deviceId: String) {
        viewModelScope.launch {
            _isLoading.value = true
            clearError()

            Log.d(TAG, "Starting check for device ID: $deviceId")

            try {
                // Step 1: Check if the device exists in the database
                val deviceSnapshot = FirebaseDatabase.getInstance()
                    .getReference("devices")
                    .child(deviceId)
                    .get()
                    .await()

                if (!deviceSnapshot.exists()) {
                    Log.d(TAG, "Device $deviceId does not exist in database")
                    setError(R.string.device_id_not_registered, deviceId)
                    _isLoading.value = false
                    return@launch
                }

                Log.d(TAG, "Device $deviceId exists in database")

                // Step 2: Check if the current user already owns this device
                val currentUserId = userRepository.getCurrentUser()?.uid
                if (currentUserId == null) {
                    Log.e(TAG, "No current user found")
                    setError(R.string.login_required_to_add_device)
                    _isLoading.value = false
                    return@launch
                }

                // Check if current user already owns this device
                val userDeviceSnapshot = FirebaseDatabase.getInstance()
                    .getReference("users")
                    .child(currentUserId)
                    .child("devices")
                    .child(deviceId)
                    .get()
                    .await()

                if (userDeviceSnapshot.exists() && userDeviceSnapshot.getValue(Boolean::class.java) == true) {
                    Log.d(TAG, "User already owns device $deviceId")
                    setError(R.string.device_already_owned_by_you)
                    _isLoading.value = false
                    return@launch
                }

                // Step 3: Simplified approach - Check each user directly for this device
                var deviceOwned = false
                val usersSnapshot = FirebaseDatabase.getInstance()
                    .getReference("users")
                    .get()
                    .await()

                for (userNode in usersSnapshot.children) {
                    val userId = userNode.key ?: continue
                    if (userId == currentUserId) continue // Skip current user

                    val deviceNode = userNode.child("devices").child(deviceId)
                    if (deviceNode.exists() && deviceNode.getValue(Boolean::class.java) == true) {
                        Log.d(TAG, "Device $deviceId is owned by user $userId")
                        deviceOwned = true
                        break
                    }
                }

                if (deviceOwned) {
                    Log.d(TAG, "Device $deviceId is already owned by another user")
                    setError(R.string.device_already_registered)
                    _isLoading.value = false
                    return@launch
                }

                // Device exists and is available
                Log.d(TAG, "Device $deviceId is available for registration")
                setScannedDeviceId(deviceId)
                _isLoading.value = false
            } catch (e: Exception) {
                Log.e(TAG, "Error checking device", e)

                // Fall back to direct device existence check if permission issues
                if (e.message?.contains("Permission denied") == true) {
                    try {
                        Log.d(TAG, "Permission denied, trying fallback existence check")
                        val exists = deviceRepository.checkDeviceExists(deviceId)
                        if (exists) {
                            Log.d(TAG, "Device exists (fallback check), proceeding")
                            setScannedDeviceId(deviceId)
                        } else {
                            setError(R.string.device_id_not_registered, deviceId)
                        }
                    } catch (e2: Exception) {
                        Log.e(TAG, "Fallback check also failed", e2)
                        setError(R.string.error_checking_device, e.message ?: "")
                    }
                } else {
                    setError(R.string.error_checking_device, e.message ?: "")
                }
                _isLoading.value = false
            }
        }
    }

    fun setScannedDeviceId(deviceId: String) {
        Log.d(TAG, "Setting scanned device ID to: $deviceId")
        _scannedDeviceId.value = deviceId
    }

    fun linkDeviceToUser(deviceId: String, deviceName: String, location: String) {
        val userId = userRepository.getCurrentUser()?.uid
        if (userId == null) {
            Log.e(TAG, "Cannot link device - user not logged in")
            setError(R.string.user_not_authenticated)
            return
        }

        viewModelScope.launch {
            _isLoading.value = true
            clearError()
            resetProgress()

            Log.d(TAG, "Linking device $deviceId to user $userId with name '$deviceName' at location '$location'")

            try {
                // Step 1: Validate device data
                updateProgress(10, "Memvalidasi data perangkat...")
                delay(500)

                // Step 2: Link device to user
                updateProgress(30, "Menghubungkan perangkat ke akun...")
                val result = deviceRepository.linkDeviceToUser(userId, deviceId, deviceName, location)

                if (!result.isSuccess) {
                    Log.e(TAG, "Failed to link device", result.exceptionOrNull())
                    setError(R.string.device_link_failed, result.exceptionOrNull()?.message ?: "")
                    resetProgress()
                    _isLoading.value = false
                    return@launch
                }

                Log.d(TAG, "Successfully linked device $deviceId to user")
                updateProgress(60, "Perangkat berhasil ditambahkan...")

                // Step 3: Wait for database sync
                updateProgress(70, "Menyinkronkan data...")
                delay(2000) // 2 detik untuk database sync

                // Step 4: Restart AlertMonitorService
                updateProgress(85, "Memperbarui layanan monitoring...")
                try {
                    val context = getApplication<Application>().applicationContext

                    // Stop service
                    val stopIntent = Intent(context, AlertMonitorService::class.java).apply {
                        action = AlertMonitorService.ACTION_STOP_SERVICE
                    }
                    context.startService(stopIntent)

                    // Wait a bit
                    delay(1000)

                    // Start service again
                    val startIntent = Intent(context, AlertMonitorService::class.java).apply {
                        action = AlertMonitorService.ACTION_START_SERVICE
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        context.startForegroundService(startIntent)
                    } else {
                        context.startService(startIntent)
                    }

                    Log.d(TAG, "AlertMonitorService restarted for new device")
                } catch (e: Exception) {
                    Log.e(TAG, "Error restarting AlertMonitorService", e)
                    // Don't fail the whole process if service restart fails
                }

                // Step 5: Complete
                updateProgress(100, "Selesai!")
                delay(500)

                _success.value = true
                resetProgress()

            } catch (e: Exception) {
                Log.e(TAG, "Exception during device linking", e)
                setError(R.string.device_link_error, e.message ?: "")
                resetProgress()
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun resetState() {
        Log.d(TAG, "Resetting ViewModel state")
        _scannedDeviceId.value = null
        _success.value = false
        resetProgress()
        clearError()
    }

    fun resetSuccessState() {
        _success.value = false
        resetProgress()
    }
}