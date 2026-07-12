package com.example.banyuapplication.ui.home

import android.app.Application
import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.banyuapplication.R
import com.example.banyuapplication.model.Device
import com.example.banyuapplication.model.SensorData
import com.example.banyuapplication.data.repository.DeviceRepository
import com.example.banyuapplication.data.repository.UserRepository
import com.example.banyuapplication.data.utils.DeviceFilterUtils
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

class HomeViewModel(application: Application) : AndroidViewModel(application) {
    private val TAG = "HomeViewModel"
    private val userRepository = UserRepository()
    private val deviceRepository = DeviceRepository()
    private val context = getApplication<Application>().applicationContext

    // Constants untuk device status detection
    private val ONLINE_THRESHOLD = 10 * 1000L      // 1 minute
    private val OFFLINE_THRESHOLD = 10 * 60 * 1000L // 10 minutes
    private val AP_MODE_HEARTBEAT_THRESHOLD = 120 * 1000L // 2 minutes
    private val LOAD_TIMEOUT = 15000L // 15 seconds timeout

    //  Track monitoring jobs untuk prevent duplicates
    private val monitoringJobs = mutableMapOf<String, List<Job>>()
    private var loadTimeoutJob: Job? = null

    // Enum untuk connection status
    enum class ConnectionStatus {
        ONLINE, OFFLINE, AP_MODE, NO_WIFI
    }

    // Sealed class untuk messages
    sealed class Message {
        data class ResourceString(@StringRes val resId: Int, val args: List<Any> = emptyList()) : Message()
        data class PlainString(val message: String) : Message()
    }

    // State flows
    private val _isLoggedIn = MutableStateFlow(false)
    val isLoggedIn: StateFlow<Boolean> = _isLoggedIn

    private val _devices = MutableStateFlow<List<Device>>(emptyList())
    val devices: StateFlow<List<Device>> = _devices

    private val _sensorData = MutableStateFlow<Map<String, SensorData>>(emptyMap())
    val sensorData: StateFlow<Map<String, SensorData>> = _sensorData

    private val _deviceStatuses = MutableStateFlow<Map<String, ConnectionStatus>>(emptyMap())
    val deviceStatuses: StateFlow<Map<String, ConnectionStatus>> = _deviceStatuses

    private val _deviceListItems = MutableStateFlow<List<DeviceListItem>>(emptyList())
    val deviceListItems: StateFlow<List<DeviceListItem>> = _deviceListItems

    private val _currentFilter = MutableStateFlow(DeviceFilterUtils.FILTER_ALL)
    val currentFilter: StateFlow<Int> = _currentFilter

    private val _activeDevicesCount = MutableStateFlow(0)
    val activeDevicesCount: StateFlow<Int> = _activeDevicesCount

    private val _offlineDevicesCount = MutableStateFlow(0)
    val offlineDevicesCount: StateFlow<Int> = _offlineDevicesCount

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _error = MutableStateFlow<Message?>(null)
    val error: StateFlow<Message?> = _error

    private val _successMessage = MutableStateFlow<Message?>(null)
    val successMessage: StateFlow<Message?> = _successMessage

    init {
        _currentFilter.value = DeviceFilterUtils.getFilterType(context)
        checkUserLoggedIn()
    }

    // Helper functions untuk messages
    private fun setError(@StringRes resId: Int, vararg args: Any) {
        _error.value = Message.ResourceString(resId, args.toList())
    }

    private fun setError(message: String) {
        _error.value = Message.PlainString(message)
    }

    private fun setSuccessMessage(@StringRes resId: Int, vararg args: Any) {
        _successMessage.value = Message.ResourceString(resId, args.toList())
    }

    fun clearError() {
        _error.value = null
    }

    fun clearSuccessMessage() {
        _successMessage.value = null
    }

    private fun checkUserLoggedIn() {
        _isLoggedIn.value = userRepository.isUserLoggedIn()
        if (_isLoggedIn.value) {
            loadUserDevices()
        }
    }

    private fun startLoadingTimeout() {
        loadTimeoutJob?.cancel()
        loadTimeoutJob = viewModelScope.launch {
            delay(LOAD_TIMEOUT)
            if (_isLoading.value) {
                _isLoading.value = false
                setError(R.string.loading_timeout)
                if (_devices.value.isEmpty()) {
                    updateDeviceListItems()
                }
            }
        }
    }

    //  Enhanced loadUserDevices dengan proper cleanup
    private fun loadUserDevices() {
        val userId = userRepository.getCurrentUser()?.uid ?: return

        viewModelScope.launch {
            _isLoading.value = true
            clearError()
            startLoadingTimeout()

            //  Clear semua monitoring jobs lama
            clearAllMonitoring()

            deviceRepository.getUserDevices(userId)
                .catch { e ->
                    Log.e(TAG, "Error loading devices: ${e.message}", e)
                    setError(R.string.error_loading_devices, e.message ?: "")
                    _isLoading.value = false
                    loadTimeoutJob?.cancel()
                }
                .collect { deviceList ->
                    Log.d(TAG, "Received device list: ${deviceList.size} devices")

                    // Reset semua states ketika ada perubahan device list
                    resetDeviceStates(deviceList)

                    _devices.value = deviceList
                    _isLoading.value = false
                    loadTimeoutJob?.cancel()

                    // Force update status counts after loading
                    updateStatusCounts()
                    updateDeviceListItems()

                    // Start monitoring untuk setiap device
                    if (deviceList.isNotEmpty()) {
                        deviceList.forEach { device ->
                            startDeviceMonitoring(device.id)
                        }
                    }
                }
        }
    }

    //  Clear all monitoring jobs
    private fun clearAllMonitoring() {
        Log.d(TAG, "Clearing ${monitoringJobs.size} monitoring jobs")
        monitoringJobs.values.forEach { jobs ->
            jobs.forEach { job ->
                job.cancel()
            }
        }
        monitoringJobs.clear()
    }

    //  Reset device states saat ada perubahan
    private fun resetDeviceStates(newDeviceList: List<Device>) {
        val newDeviceIds = newDeviceList.map { it.id }.toSet()
        val oldDeviceIds = _devices.value.map { it.id }.toSet()

        Log.d(TAG, "Resetting device states - Old: ${oldDeviceIds.size}, New: ${newDeviceIds.size}")

        // Remove sensor data untuk device yang sudah tidak ada
        val currentSensorData = _sensorData.value.toMutableMap()
        val removedSensorKeys = currentSensorData.keys.filter { !newDeviceIds.contains(it) }
        removedSensorKeys.forEach { currentSensorData.remove(it) }
        _sensorData.value = currentSensorData

        // Remove status untuk device yang sudah tidak ada
        val currentStatuses = _deviceStatuses.value.toMutableMap()
        val removedStatusKeys = currentStatuses.keys.filter { !newDeviceIds.contains(it) }
        removedStatusKeys.forEach { currentStatuses.remove(it) }
        _deviceStatuses.value = currentStatuses

        Log.d(TAG, "Reset states - removed ${removedSensorKeys.size} sensor entries and ${removedStatusKeys.size} status entries")
    }

    //  Enhanced device monitoring dengan job tracking
    private fun startDeviceMonitoring(deviceId: String) {
        Log.d(TAG, "Starting monitoring for device: $deviceId")

        val jobs = mutableListOf<Job>()

        // 1. Monitor sensor data
        val sensorJob = viewModelScope.launch {
            collectSensorData(deviceId)
        }
        jobs.add(sensorJob)

        // 2. Monitor Firebase online status
        val onlineJob = viewModelScope.launch {
            monitorFirebaseOnlineStatus(deviceId)
        }
        jobs.add(onlineJob)

        // 3. Monitor AP mode
        val apJob = viewModelScope.launch {
            checkAPModeRealTime(deviceId)
        }
        jobs.add(apJob)

        // 4. Periodic status check
        val periodicJob = viewModelScope.launch {
            performPeriodicStatusCheck(deviceId)
        }
        jobs.add(periodicJob)

        // Track jobs
        monitoringJobs[deviceId] = jobs
    }

    //  Enhanced real-time Firebase monitoring
    private suspend fun monitorFirebaseOnlineStatus(deviceId: String) {
        deviceRepository.getOnlineStatusFlow(deviceId)
            .catch { e ->
                Log.e(TAG, "Error monitoring Firebase status for device $deviceId: ${e.message}")
            }
            .collect { isOnline ->
                Log.d(TAG, "REAL-TIME Firebase status for $deviceId: $isOnline")

                // Update device immediately
                updateDeviceOnlineStatus(deviceId, isOnline)

                // Force immediate status update
                updateDeviceStatus(deviceId)

                // Force immediate UI update
                updateStatusCounts()
                updateDeviceListItems()
            }
    }

    private fun updateDeviceOnlineStatus(deviceId: String, isOnline: Boolean) {
        val currentDevices = _devices.value.toMutableList()
        val index = currentDevices.indexOfFirst { it.id == deviceId }

        if (index != -1) {
            currentDevices[index] = currentDevices[index].copy(isOnline = isOnline)
            _devices.value = currentDevices
            Log.d(TAG, "Updated device $deviceId online status to: $isOnline")
        }
    }

    // Monitor AP mode
    private suspend fun checkAPModeRealTime(deviceId: String) {
        deviceRepository.getAPModeConfigFlow(deviceId)
            .catch { e ->
                Log.e(TAG, "Error monitoring AP mode for device $deviceId: ${e.message}")
            }
            .collect { apConfig ->
                Log.d(TAG, "AP mode config update for device $deviceId: ${apConfig != null}")
                updateDeviceStatus(deviceId)
            }
    }

    // Periodic status check
    private suspend fun performPeriodicStatusCheck(deviceId: String) {
        while (true) {
            delay(30000) // Check every 30 seconds

            // Verify device still exists before checking
            if (_devices.value.any { it.id == deviceId }) {
                refreshDeviceStatusSilently(deviceId)
            } else {
                Log.d(TAG, "Device $deviceId no longer exists, stopping periodic check")
                break
            }
        }
    }

    private suspend fun refreshDeviceStatusSilently(deviceId: String) {
        try {
            val isOnline = deviceRepository.getDeviceOnlineStatus(deviceId)
            updateDeviceOnlineStatus(deviceId, isOnline)
            updateDeviceStatus(deviceId)
            Log.d(TAG, "Silent refresh completed for device $deviceId: online=$isOnline")
        } catch (e: Exception) {
            Log.e(TAG, "Error in silent refresh for device $deviceId", e)
        }
    }

    private suspend fun collectSensorData(deviceId: String) {
        deviceRepository.getSensorDataFlow(deviceId)
            .catch { e ->
                Log.e(TAG, "Error loading sensor data for device $deviceId: ${e.message}")
            }
            .collect { data ->
                val currentMap = _sensorData.value.toMutableMap()
                currentMap[deviceId] = data
                _sensorData.value = currentMap

                updateDeviceStatus(deviceId)
                updateDeviceListItems()
            }
    }

    //  Enhanced device status update dengan validation
    private fun updateDeviceStatus(deviceId: String) {
        viewModelScope.launch {
            try {
                // Verify device still exists
                val device = _devices.value.find { it.id == deviceId }
                if (device == null) {
                    Log.d(TAG, "Device $deviceId no longer exists, skipping status update")
                    return@launch
                }

                val sensorData = _sensorData.value[deviceId]
                val lastUpdateTime = sensorData?.timestamp ?: device.lastUpdated
                val currentTime = System.currentTimeMillis()
                val timeDifference = currentTime - lastUpdateTime

                val isFirebaseOnline = device.isOnline

                // Check AP mode
                val apConfig = try {
                    deviceRepository.refreshAPModeStatus(deviceId)
                } catch (e: Exception) {
                    Log.e(TAG, "Error checking AP mode for $deviceId", e)
                    null
                }

                val isApModeActive = if (apConfig != null) {
                    try {
                        val heartbeat = deviceRepository.getAPModeHeartbeat(deviceId)
                        val heartbeatAge = currentTime - heartbeat
                        heartbeatAge < AP_MODE_HEARTBEAT_THRESHOLD
                    } catch (e: Exception) {
                        false
                    }
                } else {
                    false
                }

                // Determine status
                val status = when {
                    isFirebaseOnline && timeDifference < ONLINE_THRESHOLD -> {
                        ConnectionStatus.ONLINE
                    }
                    apConfig != null && isApModeActive -> {
                        ConnectionStatus.AP_MODE
                    }
                    !isFirebaseOnline && timeDifference < OFFLINE_THRESHOLD -> {
                        ConnectionStatus.NO_WIFI
                    }
                    else -> {
                        ConnectionStatus.OFFLINE
                    }
                }

                // Update status dengan immediate UI refresh
                val statusMap = _deviceStatuses.value.toMutableMap()
                val oldStatus = statusMap[deviceId]

                if (oldStatus != status) {
                    Log.d(TAG, "STATUS CHANGE: Device $deviceId: $oldStatus -> $status")
                    statusMap[deviceId] = status
                    _deviceStatuses.value = statusMap

                    // Force immediate updates
                    updateStatusCounts()
                    updateDeviceListItems()
                }

            } catch (e: Exception) {
                Log.e(TAG, "Error updating status for device $deviceId", e)
            }
        }
    }

    //  Enhanced status counts dengan accurate counting
    private fun updateStatusCounts() {
        val statuses = _deviceStatuses.value
        val devices = _devices.value

        // Only count devices that actually exist
        val activeCount = statuses.count { (deviceId, status) ->
            devices.any { it.id == deviceId } && status == ConnectionStatus.ONLINE
        }

        val offlineCount = statuses.count { (deviceId, status) ->
            devices.any { it.id == deviceId } && status == ConnectionStatus.OFFLINE
        }

        Log.d(TAG, "Status counts updated: Active=$activeCount, Offline=$offlineCount (Total devices: ${devices.size})")

        _activeDevicesCount.value = activeCount
        _offlineDevicesCount.value = offlineCount
    }

    private fun updateDeviceListItems() {
        val devices = _devices.value
        val sensorDataMap = _sensorData.value
        val statusMap = _deviceStatuses.value
        val filterType = _currentFilter.value

        // Create device list items
        var items = devices.map { device ->
            val status = statusMap[device.id] ?: ConnectionStatus.OFFLINE
            DeviceListItem(
                device = device,
                sensorData = sensorDataMap[device.id],
                connectionStatus = status
            )
        }

        // Apply filtering
        items = when (filterType) {
            DeviceFilterUtils.FILTER_ONLINE -> {
                items.filter { it.connectionStatus == ConnectionStatus.ONLINE }
            }
            DeviceFilterUtils.FILTER_OFFLINE -> {
                items.filter { it.connectionStatus == ConnectionStatus.OFFLINE }
            }
            else -> items
        }

        _deviceListItems.value = items
    }

    fun setDeviceFilter(filterType: Int) {
        _currentFilter.value = filterType
        DeviceFilterUtils.saveFilterType(getApplication(), filterType)
        updateDeviceListItems()

        val filterNameResId = getFilterNameResId(filterType)
        setSuccessMessage(R.string.filter_applied, filterNameResId)
    }

    private fun getFilterNameResId(filterType: Int): Int {
        return when (filterType) {
            DeviceFilterUtils.FILTER_ONLINE -> R.string.online_devices
            DeviceFilterUtils.FILTER_OFFLINE -> R.string.offline_devices
            else -> R.string.all_devices
        }
    }

    fun getStatusResId(status: ConnectionStatus?): Int {
        return when (status) {
            ConnectionStatus.ONLINE -> R.string.online
            ConnectionStatus.OFFLINE -> R.string.offline
            ConnectionStatus.AP_MODE -> R.string.ap_mode
            ConnectionStatus.NO_WIFI -> R.string.no_wifi
            null -> R.string.unknown
        }
    }

    fun getUpdateTimeMessage(timestamp: Long): Message {
        if (timestamp <= 0) return Message.ResourceString(R.string.never_updated)

        val now = System.currentTimeMillis()
        val diff = now - timestamp

        return when {
            diff < 60000 -> Message.ResourceString(R.string.just_now)
            diff < 3600000 -> Message.ResourceString(R.string.minutes_ago, listOf(diff / 60000))
            diff < 86400000 -> Message.ResourceString(R.string.hours_ago, listOf(diff / 3600000))
            else -> Message.ResourceString(R.string.days_ago, listOf(diff / 86400000))
        }
    }

    //  Enhanced refresh dengan complete reset
    fun refreshDevices() {
        if (userRepository.isUserLoggedIn()) {
            viewModelScope.launch {
                _isLoading.value = true
                clearError()

                try {
                    Log.d(TAG, "Starting complete refresh...")

                    // Complete reset for fresh start
                    clearAllMonitoring()

                    // Reset all states
                    _devices.value = emptyList()
                    _sensorData.value = emptyMap()
                    _deviceStatuses.value = emptyMap()
                    _deviceListItems.value = emptyList()

                    // Force reset counts to 0
                    _activeDevicesCount.value = 0
                    _offlineDevicesCount.value = 0

                    // Wait a bit untuk ensure state reset
                    delay(100)

                    // Reload from scratch
                    loadUserDevices()

                } catch (e: Exception) {
                    Log.e(TAG, "Error during complete refresh", e)
                    setError(R.string.error_refreshing_devices, e.message ?: "")
                    _isLoading.value = false
                }
            }
        } else {
            setError(R.string.login_required_devices)
            _isLoading.value = false
        }
    }

    fun refreshDeviceStatusQuiet(deviceId: String) {
        viewModelScope.launch {
            refreshDeviceStatusSilently(deviceId)
        }
    }

    fun refreshDeviceStatus(deviceId: String) {
        viewModelScope.launch {
            try {
                val isOnline = deviceRepository.getDeviceOnlineStatus(deviceId)
                updateDeviceOnlineStatus(deviceId, isOnline)
                updateDeviceStatus(deviceId)
                Log.d(TAG, "Individual refresh completed for device $deviceId")
            } catch (e: Exception) {
                Log.e(TAG, "Error refreshing device $deviceId", e)
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        clearAllMonitoring()
    }
}