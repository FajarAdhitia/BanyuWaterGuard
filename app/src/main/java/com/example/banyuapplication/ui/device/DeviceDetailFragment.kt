package com.example.banyuapplication.ui.device

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.annotation.StringRes
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import com.example.banyuapplication.R
import com.example.banyuapplication.data.utils.ToastUtil
import com.example.banyuapplication.databinding.FragmentDeviceDetailBinding
import com.example.banyuapplication.model.Prediction
import com.example.banyuapplication.model.SensorData
import com.example.banyuapplication.ui.devicesetup.WebViewActivity
import com.github.mikephil.charting.components.Legend
import com.github.mikephil.charting.components.XAxis
import com.github.mikephil.charting.data.Entry
import com.github.mikephil.charting.data.LineData
import com.github.mikephil.charting.data.LineDataSet
import com.github.mikephil.charting.formatter.IndexAxisValueFormatter
import com.github.mikephil.charting.formatter.ValueFormatter
import com.github.mikephil.charting.highlight.Highlight
import com.github.mikephil.charting.interfaces.datasets.ILineDataSet
import com.github.mikephil.charting.listener.OnChartValueSelectedListener
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DeviceDetailFragment : Fragment() {
    private val TAG = "DeviceDetailFragment"
    private var _binding: FragmentDeviceDetailBinding? = null
    private val binding get() = _binding!!

    private val args by navArgs<DeviceDetailFragmentArgs>()
    private val viewModel: DeviceDetailViewModel by viewModels()
    private var isWifiDialogShowing = false
    private var userDismissedDialog = false

    private val fullDateFormat = SimpleDateFormat("dd MMM yyyy, HH:mm:ss", Locale.getDefault())

    private val refreshHandler = Handler(Looper.getMainLooper())
    private val refreshRunnable = object : Runnable {
        override fun run() {
            if (isAdded && !isDetached) {
                Log.d(TAG, "Auto refreshing device status silently...")

                // Gunakan silent refresh - TIDAK ada shimmer atau toast
                viewModel.silentRefreshDeviceStatus(args.deviceId)

                refreshHandler.postDelayed(this, 30000) // Refresh every 30 seconds
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentDeviceDetailBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        setupChart()
        setupListeners()
        setupObservers()
        showShimmerLoading(true)

        val deviceId = args.deviceId

        // Check if connected to device hotspot and start WiFi scanning
        context?.let { ctx ->
            viewModel.checkIfConnectedToDeviceHotspot(ctx, deviceId)

            // Start WiFi scanning for automatic AP mode detection
            viewModel.startWifiScanning(ctx)

            // Log status
            Log.d(TAG, "Starting WiFi scanning for device $deviceId")
        }

        // Load device data
        viewModel.loadDeviceData(deviceId)

        // Start auto-refresh
        startAutoRefresh()
    }

    // Helper function untuk mendapatkan context yang benar untuk Toast
    private fun getToastContext(): Context {
        return if (isAdded && !isDetached) {
            requireContext()
        } else {
            requireActivity().applicationContext
        }
    }

    // Helper functions untuk Toast
    private fun showToast(@StringRes messageResId: Int) {
        if (isAdded && !isDetached) {
            ToastUtil.show(getToastContext(), messageResId)
        }
    }

    private fun showToast(@StringRes messageResId: Int, vararg args: Any) {
        if (isAdded && !isDetached) {
            ToastUtil.show(getToastContext(), messageResId, *args)
        }
    }

    private fun showToast(message: String) {
        if (isAdded && !isDetached) {
            ToastUtil.show(getToastContext(), message)
        }
    }

    private fun safeBinding(): FragmentDeviceDetailBinding? {
        return if (_binding != null && isAdded && !isDetached) _binding else null
    }

    override fun onResume() {
        super.onResume()

        startAutoRefresh()
        viewModel.refreshDeviceStatus(args.deviceId, showFeedback = false)

        // TAMBAHAN: Force refresh prediction UI based on current conditions
        lifecycleScope.launch {
            delay(1000) // Wait for data to be refreshed

            val predictions = viewModel.predictions.value
            val historyCount = viewModel.historyData.value.size
            val isOnline = viewModel.connectionStatus.value == DeviceDetailViewModel.ConnectionStatus.ONLINE

            if (historyCount >= 8 && isOnline && predictions.isNotEmpty()) {
                updatePredictionsUI(predictions.first())
            } else {
                updatePredictionsUI(null)
            }
        }

        checkAndTriggerPrediction()
    }

    override fun onPause() {
        super.onPause()
        // Stop auto-refresh when fragment paused
        stopAutoRefresh()
    }

    private fun startAutoRefresh() {
        refreshHandler.removeCallbacks(refreshRunnable)
        refreshHandler.postDelayed(refreshRunnable, 30000) // 30 seconds
    }

    private fun stopAutoRefresh() {
        refreshHandler.removeCallbacks(refreshRunnable)
    }

    private fun setupListeners() {
        binding.btnBack.setOnClickListener {
            findNavController().navigateUp()
        }

        binding.btnPredictNow.setOnClickListener {
            viewModel.generatePrediction(args.deviceId)
        }

        binding.btnConfigureWifi.setOnClickListener {
            // Reset user dismissed flag saat user secara manual menekan tombol
            userDismissedDialog = false

            val apConfig = viewModel.apModeConfig.value
            val wifiManager = context?.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val connInfo = wifiManager.connectionInfo
            val ssid = connInfo.ssid.replace("\"", "")

            // Check if MCU WiFi detected (ViewModel state)
            val mcuWifiDetected = viewModel.mcuWifiDetected.value

            // Function to launch WebViewActivity with given IP address
            fun launchWebViewActivity(ipAddress: String) {
                val intent = Intent(requireContext(), WebViewActivity::class.java).apply {
                    putExtra(WebViewActivity.EXTRA_IP_ADDRESS, ipAddress)
                    // If you need to pass deviceId to the activity as well
                    putExtra("DEVICE_ID", args.deviceId)
                }
                startActivity(intent)
            }

            // Check if connected to MCU WiFi (SSID contains BanyuWaterGuard)
            if (ssid.contains("BanyuWaterGuard")) {
                // If connected to MCU WiFi, always launch WebViewActivity with default IP
                launchWebViewActivity("192.168.4.1") // Default AP Mode IP
            } else if (apConfig != null) {
                // If AP configuration available, use IP from config
                launchWebViewActivity(apConfig.ip)
            } else if (mcuWifiDetected) {
                // MCU WiFi detected but not connected
                showWifiConnectionDialog()
            } else {
                // Otherwise, search for AP mode
                showToast(R.string.searching_ap_mode)
                viewModel.checkForAPMode(args.deviceId)
            }
        }

        binding.btnRefreshStatus.setOnClickListener {
            showToast(R.string.updating_status)

            viewModel.refreshDeviceStatus(args.deviceId, showFeedback = true)

            context?.let { ctx ->
                // Memicu pemindaian WiFi lagi untuk memastikan
                viewModel.triggerWifiScan(ctx)

                // Cek jika terhubung ke hotspot perangkat
                viewModel.checkIfConnectedToDeviceHotspot(ctx, args.deviceId)
            }
        }

        binding.btnDeleteDevice.setOnClickListener {
            showUnlinkConfirmationDialog()
        }
    }

    private fun showWifiConnectionDialog() {
        val deviceId = args.deviceId
        val availableNetworks = viewModel.availableNetworks.value

        // Cari SSID MCU WiFi
        val mcuNetwork = availableNetworks.firstOrNull {
            it.contains("BanyuWaterGuard") && (it.contains(deviceId) || deviceId.contains(it))
        }

        // Jika tidak ditemukan di list, tetap tampilkan dialog
        val networkName = mcuNetwork ?: "BanyuWaterGuard-${deviceId}"

        val builder = AlertDialog.Builder(requireContext())
        builder.setTitle(getString(R.string.mcu_wifi_detected))
        builder.setMessage(getString(R.string.mcu_wifi_connect_prompt, networkName))

        builder.setPositiveButton(getString(R.string.open_settings)) { dialog, _ ->
            dialog.dismiss()
            startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
        }

        builder.setNegativeButton(getString(R.string.cancel)) { dialog, _ ->
            dialog.dismiss()
        }

        builder.show()
    }

    private fun setupObservers() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.device.collect { device ->
                Log.d(TAG, "Device observer triggered with device: $device")
                if (device != null) {
                    Log.d(TAG, "Setting device name: '${device.deviceName}', location: '${device.location}'")
                    binding.tvDeviceName.text = device.deviceName
                    binding.tvLocation.text = device.location

                    if (device.deviceName.isBlank()) {
                        Log.w(TAG, "Device name is blank!")
                        binding.tvDeviceName.text = "Device ${device.id}"
                    }
                    if (device.location.isBlank()) {
                        Log.w(TAG, "Device location is blank!")
                        binding.tvLocation.text = "Unknown Location"
                    }
                } else {
                    Log.w(TAG, "Device is null in observer")
                    binding.tvDeviceName.text = "Device ${args.deviceId}"
                    binding.tvLocation.text = "Unknown Location"
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.currentData.collect { sensorData ->
                if (sensorData != null) {
                    updateSensorDataUI(sensorData)
                }
            }
        }

        // Connection status observer
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.connectionStatus.collect { status ->
                updateConnectionStatusUI(status)

                // Update prediction UI berdasarkan status koneksi
                val predictions = viewModel.predictions.value

                // : Gunakan repository check, bukan UI history count
                lifecycleScope.launch {
                    val userId = viewModel.getCurrentUserId()
                    val repositoryHistoryCount = if (userId != null) {
                        try {
                            viewModel.getHistoryDataForPrediction(userId, args.deviceId).size
                        } catch (e: Exception) {
                            0
                        }
                    } else 0

                    Log.d(TAG, "Connection status changed to: $status, repositoryHistoryCount: $repositoryHistoryCount")

                    if (status == DeviceDetailViewModel.ConnectionStatus.ONLINE &&
                        repositoryHistoryCount >= 8 && predictions.isNotEmpty()) {
                        updatePredictionsUI(predictions.first())
                    } else {
                        updatePredictionsUI(null)
                    }
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.historyData.collect { historyData ->
                Log.d(TAG, "History data updated: ${historyData.size} items (UI display data)")

                if (historyData.isNotEmpty()) {
                    binding.tvNoData.visibility = View.GONE
                    binding.temperatureChart.visibility = View.VISIBLE
                    updateChart(historyData)
                } else {
                    binding.tvNoData.visibility = View.VISIBLE
                    binding.temperatureChart.visibility = View.GONE
                }

                //  Check repository data untuk predictions, bukan UI data
                lifecycleScope.launch {
                    val predictions = viewModel.predictions.value
                    val isOnline = viewModel.connectionStatus.value == DeviceDetailViewModel.ConnectionStatus.ONLINE
                    val userId = viewModel.getCurrentUserId()

                    val repositoryHistoryCount = if (userId != null) {
                        try {
                            viewModel.getHistoryDataForPrediction(userId, args.deviceId).size
                        } catch (e: Exception) {
                            0
                        }
                    } else 0

                    Log.d(TAG, "History observer - repositoryHistoryCount: $repositoryHistoryCount, isOnline: $isOnline")

                    if (repositoryHistoryCount >= 8 && isOnline && predictions.isNotEmpty()) {
                        updatePredictionsUI(predictions.first())
                    } else {
                        updatePredictionsUI(null)
                    }
                }
            }
        }

        //  Enhanced predictions observer
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.predictions.collect { predictions ->
                Log.d(TAG, "=== PREDICTIONS OBSERVER TRIGGERED ===")
                Log.d(TAG, "Received ${predictions.size} predictions")

                // Log all predictions untuk debugging
                predictions.forEachIndexed { index, prediction ->
                    val timeStr = SimpleDateFormat("dd/MM HH:mm:ss", Locale.getDefault()).format(Date(prediction.timestamp))
                    Log.d(TAG, "Prediction[$index]: $timeStr - temp=${prediction.predictedTemperature}, pH=${prediction.predictedPH}, tds=${prediction.predictedTDS}")
                }

                //  Check repository conditions, bukan UI state
                lifecycleScope.launch {
                    val isOnline = viewModel.connectionStatus.value == DeviceDetailViewModel.ConnectionStatus.ONLINE
                    val userId = viewModel.getCurrentUserId()

                    val repositoryHistoryCount = if (userId != null) {
                        try {
                            viewModel.getHistoryDataForPrediction(userId, args.deviceId).size
                        } catch (e: Exception) {
                            0
                        }
                    } else 0

                    Log.d(TAG, "Predictions observer - repositoryHistoryCount: $repositoryHistoryCount, isOnline: $isOnline")

                    // Use repository data untuk validation
                    if (repositoryHistoryCount >= 8 && isOnline && predictions.isNotEmpty()) {
                        val latestPrediction = predictions.first()
                        Log.d(TAG, "Displaying prediction from ${Date(latestPrediction.timestamp)}")
                        updatePredictionsUI(latestPrediction)
                    } else {
                        Log.d(TAG, "Repository conditions not met or no predictions - showing default")
                        updatePredictionsUI(null)
                    }
                }
            }
        }

        // Rest of observers remain the same...
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.isLoading.collect { isLoading ->
                showShimmerLoading(isLoading)
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.error.collect { errorMessage ->
                errorMessage?.let {
                    when (it) {
                        is DeviceDetailViewModel.Message.ResourceString -> {
                            if (it.args.isNotEmpty()) {
                                showToast(it.resId, *it.args.toTypedArray())
                            } else {
                                showToast(it.resId)
                            }
                        }
                        is DeviceDetailViewModel.Message.PlainString -> {
                            showToast(it.message)
                        }
                    }
                    viewModel.clearError()
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.successMessage.collect { successMessage ->
                successMessage?.let {
                    when (it) {
                        is DeviceDetailViewModel.Message.ResourceString -> {
                            if (it.args.isNotEmpty()) {
                                showToast(it.resId, *it.args.toTypedArray())
                            } else {
                                showToast(it.resId)
                            }
                        }
                        is DeviceDetailViewModel.Message.PlainString -> {
                            showToast(it.message)
                        }
                    }
                    viewModel.clearSuccessMessage()
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.mcuWifiDetected.collect { detected ->
                Log.d(TAG, "MCU WiFi detected: $detected")

                if (detected && viewModel.connectionStatus.value != DeviceDetailViewModel.ConnectionStatus.ONLINE) {
                    viewModel.refreshDeviceStatus(args.deviceId)

                    val wifiManager = context?.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                    if (wifiManager != null) {
                        val connInfo = wifiManager.connectionInfo
                        val ssid = connInfo.ssid.replace("\"", "")

                        if (!ssid.contains("BanyuWaterGuard")) {
                            Log.d(TAG, "Showing WiFi connection dialog because MCU WiFi detected but not connected")
                            showWifiConnectionDialog()
                        }
                    }
                }
            }
        }
    }

    private fun updateConnectionStatusUI(status: DeviceDetailViewModel.ConnectionStatus) {
        Log.d(TAG, "Updating UI for connection status: $status")

        when (status) {
            DeviceDetailViewModel.ConnectionStatus.ONLINE -> {
                // Device is online, show green status indicator
                binding.tvStatus.text = getString(R.string.online)
                binding.tvStatus.setTextColor(resources.getColor(R.color.online_green, null))
                binding.statusIndicator.setCardBackgroundColor(resources.getColor(R.color.online_green, null))

                // Hide the configure WiFi button and reset dialog flags
                binding.btnConfigureWifi.visibility = View.GONE
                binding.notificationContainer.visibility = View.GONE

                // Reset dialog flags ketika device online
                userDismissedDialog = false
                isWifiDialogShowing = false
            }
            DeviceDetailViewModel.ConnectionStatus.OFFLINE -> {
                // Device is offline, show red status indicator
                binding.tvStatus.text = getString(R.string.offline)
                binding.tvStatus.setTextColor(resources.getColor(R.color.offline_red, null))
                binding.statusIndicator.setCardBackgroundColor(resources.getColor(R.color.offline_red, null))

                // Hide WiFi configuration button as device is completely offline
                binding.btnConfigureWifi.visibility = View.GONE

                // Show offline notification
                binding.notificationContainer.visibility = View.VISIBLE
                binding.tvOfflineNotification.text = getString(R.string.device_offline)
                binding.tvOfflineNotification.setTextColor(resources.getColor(R.color.offline_red, null))

                // Set warning icon color
                val warningIcon = binding.notificationContainer.getChildAt(0) as ImageView
                warningIcon.setColorFilter(resources.getColor(R.color.offline_red, null))
            }
            DeviceDetailViewModel.ConnectionStatus.AP_MODE -> {
                // Device is in AP mode, show orange status indicator
                binding.tvStatus.text = getString(R.string.ap_mode)
                binding.tvStatus.setTextColor(resources.getColor(R.color.warning_orange, null))
                binding.statusIndicator.setCardBackgroundColor(resources.getColor(R.color.warning_orange, null))

                // Show configure WiFi button ONLY for AP mode
                binding.btnConfigureWifi.visibility = View.VISIBLE
                binding.btnConfigureWifi.text = getString(R.string.configure_wifi)
                binding.btnConfigureWifi.isEnabled = true

                // Show AP mode notification
                binding.notificationContainer.visibility = View.VISIBLE
                binding.tvOfflineNotification.text = getString(R.string.device_ap_mode)
                binding.tvOfflineNotification.setTextColor(resources.getColor(R.color.warning_orange, null))

                // Set warning icon color
                val warningIcon = binding.notificationContainer.getChildAt(0) as ImageView
                warningIcon.setColorFilter(resources.getColor(R.color.warning_orange, null))
            }
            DeviceDetailViewModel.ConnectionStatus.NO_WIFI -> {
                // Device has power but no WiFi, show yellow status indicator
                binding.tvStatus.text = getString(R.string.no_wifi)
                binding.tvStatus.setTextColor(resources.getColor(R.color.warning_yellow, null))
                binding.statusIndicator.setCardBackgroundColor(resources.getColor(R.color.warning_yellow, null))

                // HIDE configure WiFi button for NO_WIFI status
                binding.btnConfigureWifi.visibility = View.GONE

                // Show WiFi missing notification
                binding.notificationContainer.visibility = View.VISIBLE
                binding.tvOfflineNotification.text = getString(R.string.device_no_wifi)
                binding.tvOfflineNotification.setTextColor(resources.getColor(R.color.warning_yellow, null))

                // Set warning icon color
                val warningIcon = binding.notificationContainer.getChildAt(0) as ImageView
                warningIcon.setColorFilter(resources.getColor(R.color.warning_yellow, null))
            }
        }

        // Update last update time if available
        val device = viewModel.device.value
        if (device != null && device.lastUpdated > 0) {
            val formattedDate = fullDateFormat.format(Date(device.lastUpdated))
            val currentTime = System.currentTimeMillis()
            val timeDifference = currentTime - device.lastUpdated

            // Show time since last update
            val timeAgo = when {
                timeDifference < 60000 -> getString(R.string.just_now)
                timeDifference < 3600000 -> getString(R.string.minutes_ago, timeDifference / 60000)
                timeDifference < 86400000 -> getString(R.string.hours_ago, timeDifference / 3600000)
                else -> getString(R.string.days_ago, timeDifference / 86400000)
            }

            binding.tvLastUpdate.text = getString(R.string.last_updated_with_time, formattedDate, timeAgo)
            binding.tvLastUpdate.visibility = View.VISIBLE
        } else {
            binding.tvLastUpdate.text = getString(R.string.never_updated)
            binding.tvLastUpdate.visibility = View.VISIBLE
        }

        // Update last automatic scan time
        updateLastUpdateTimeText()
    }

    private fun updateLastUpdateTimeText() {
        val device = viewModel.device.value
        if (device != null && device.lastUpdated > 0) {
            val currentTime = System.currentTimeMillis()
            val timeDifference = currentTime - device.lastUpdated

            // Update last update time text
            val timeAgo = when {
                timeDifference < 60000 -> getString(R.string.just_now)
                timeDifference < 3600000 -> getString(R.string.minutes_ago, timeDifference / 60000)
                timeDifference < 86400000 -> getString(R.string.hours_ago, timeDifference / 3600000)
                else -> getString(R.string.days_ago, timeDifference / 86400000)
            }

            val formattedDate = fullDateFormat.format(Date(device.lastUpdated))
            binding.tvLastUpdate.text = getString(R.string.last_updated_with_time, formattedDate, timeAgo)
        }
    }

    private fun updateSensorDataUI(sensorData: SensorData) {
        // Update temperature value
        binding.tvTemperature.text = String.format("%.1f°C", sensorData.temperature)

        // Update pH value (if available)
        if (sensorData.pH != null) {
            binding.tvPh.text = String.format("%.1f", sensorData.pH)
            binding.layoutPh.visibility = View.VISIBLE
        } else {
            binding.layoutPh.visibility = View.GONE
        }

        // Update TDS value (if available)
        if (sensorData.tds != null) {
            binding.tvTds.text = String.format("%d", sensorData.tds)
            binding.layoutTds.visibility = View.VISIBLE
        } else {
            binding.layoutTds.visibility = View.GONE
        }

        binding.tvLastUpdate.text = getString(R.string.last_updated_with_time,
            fullDateFormat.format(Date(sensorData.timestamp)),
            getString(R.string.just_now))
        binding.tvLastUpdate.visibility = View.VISIBLE
    }

    private fun showUnlinkConfirmationDialog() {
        val context = requireContext()
        val deviceName = binding.tvDeviceName.text.toString()

        val builder = AlertDialog.Builder(context)
        builder.setTitle(R.string.unlink_device_title)
        builder.setMessage(getString(R.string.unlink_device_message, deviceName))

        builder.setPositiveButton(R.string.unlink) { dialog, _ ->
            dialog.dismiss()
            unlinkDevice()
        }
        builder.setNegativeButton(R.string.cancel) { dialog, _ ->
            dialog.dismiss()
        }

        val dialog = builder.create()
        dialog.show()

        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.let { button ->
            button.setTextColor(resources.getColor(R.color.offline_red, null))
        }
    }

    private fun unlinkDevice() {
        showShimmerLoading(true)

        lifecycleScope.launch {
            viewModel.unlinkDevice(args.deviceId).collect { success ->
                showShimmerLoading(false)
                if (success) {
                    // Success message akan ditampilkan melalui observer successMessage
                    // Navigate after a short delay to allow the message to be seen
                    Handler(Looper.getMainLooper()).postDelayed({
                        findNavController().navigateUp()
                    }, 1000)
                }
            }
        }
    }

    private fun updatePredictionsUI(prediction: Prediction?) {
        val binding = safeBinding() ?: return // Exit jika binding null

        val warningContainer = binding.warningContainer
        val tvPredictionWarning = binding.tvPredictionWarning

        // Cek lifecycle sebelum melanjutkan coroutine
        if (!viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            return
        }

        viewLifecycleOwner.lifecycleScope.launch {
            try {
                // Double check binding masih valid di dalam coroutine
                val currentBinding = safeBinding() ?: return@launch

                val isOnline = viewModel.connectionStatus.value == DeviceDetailViewModel.ConnectionStatus.ONLINE
                val userId = viewModel.getCurrentUserId()

                val repositoryHistoryCount = if (userId != null) {
                    try {
                        viewModel.getHistoryDataForPrediction(userId, args.deviceId).size
                    } catch (e: Exception) {
                        0
                    }
                } else 0

                // Validation berdasarkan repository data
                if (repositoryHistoryCount < 8 || !isOnline) {
                    showPredictionWarning()
                    return@launch
                }

                if (prediction != null) {
                    val currentTime = System.currentTimeMillis()
                    val predictionAge = currentTime - prediction.timestamp
                    val isRecentPrediction = predictionAge < (24 * 60 * 60 * 1000)

                    if (isRecentPrediction) {
                        // Final check sebelum update UI
                        val uiBinding = safeBinding() ?: return@launch

                        uiBinding.warningContainer.visibility = View.GONE
                        uiBinding.tvPredictedTemp.text = String.format("%.1f°C", prediction.predictedTemperature)

                        if (prediction.predictedPH != null) {
                            uiBinding.tvPredictedPh.text = String.format("%.1f", prediction.predictedPH)
                        } else {
                            uiBinding.tvPredictedPh.text = "0.0"
                        }

                        if (prediction.predictedTDS != null) {
                            uiBinding.tvPredictedTds.text = String.format("%d", prediction.predictedTDS)
                        } else {
                            uiBinding.tvPredictedTds.text = "0"
                        }

                        val predictionTime = System.currentTimeMillis() + (3 * 60 * 60 * 1000)
                        val formattedTime = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault()).format(Date(predictionTime))

                        uiBinding.tvPredictionTime?.let {
                            it.text = getString(R.string.prediction_for_time, formattedTime)
                            it.visibility = View.VISIBLE
                            it.setTextColor(resources.getColor(R.color.text_primary, null))
                        }
                    } else {
                        showPredictionWarning()
                    }
                } else {
                    showPredictionWarning()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error in updatePredictionsUI", e)
            }
        }
    }

    private fun showPredictionWarning() {
        val binding = safeBinding() ?: return

        binding.warningContainer.visibility = View.VISIBLE
        binding.tvPredictionWarning.visibility = View.VISIBLE

        if (!viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            return
        }

        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val currentBinding = safeBinding() ?: return@launch

                val connectionStatus = viewModel.connectionStatus.value
                val userId = viewModel.getCurrentUserId()

                val repositoryHistoryCount = if (userId != null) {
                    try {
                        viewModel.getHistoryDataForPrediction(userId, args.deviceId).size
                    } catch (e: Exception) {
                        0
                    }
                } else 0

                when {
                    connectionStatus != DeviceDetailViewModel.ConnectionStatus.ONLINE -> {
                        currentBinding.tvPredictionWarning.text = getString(R.string.device_must_be_online_for_prediction)
                        currentBinding.tvPredictionWarning.setTextColor(resources.getColor(R.color.warning_orange, null))
                    }
                    repositoryHistoryCount < 8 -> {
                        currentBinding.tvPredictionWarning.text = getString(R.string.prediction_not_enough_data)
                        currentBinding.tvPredictionWarning.setTextColor(resources.getColor(R.color.offline_red, null))
                    }
                    else -> {
                        currentBinding.tvPredictionWarning.text = getString(R.string.no_recent_prediction)
                        currentBinding.tvPredictionWarning.setTextColor(resources.getColor(R.color.text_secondary, null))
                    }
                }

                currentBinding.tvPredictedTemp.text = "0.0°C"
                currentBinding.tvPredictedPh.text = "0.0"
                currentBinding.tvPredictedTds.text = "0"
                currentBinding.layoutPredictedPh.visibility = View.VISIBLE
                currentBinding.layoutPredictedTds.visibility = View.VISIBLE
                currentBinding.tvPredictionTime?.visibility = View.GONE
            } catch (e: Exception) {
                Log.e(TAG, "Error in showPredictionWarning", e)
            }
        }
    }

    private fun setupChart() {
        binding.temperatureChart.apply {
            description.isEnabled = false
            legend.isEnabled = true
            setTouchEnabled(true)
            setScaleEnabled(true)
            setPinchZoom(true)
            isDoubleTapToZoomEnabled = true

            setDrawGridBackground(false)
            setBackgroundColor(resources.getColor(android.R.color.white, null))

            animateX(1000)

            xAxis.apply {
                position = XAxis.XAxisPosition.BOTTOM
                setDrawGridLines(true)
                gridColor = resources.getColor(R.color.light_gray, null)
                granularity = 1f
                textSize = 8f
                textColor = resources.getColor(R.color.text_secondary, null)
                isGranularityEnabled = true
                setAvoidFirstLastClipping(true)
            }

            axisLeft.apply {
                textSize = 12f
                setDrawGridLines(true)
                gridColor = resources.getColor(R.color.light_gray, null)
                textColor = resources.getColor(R.color.text_secondary, null)
                axisLineColor = resources.getColor(R.color.light_gray, null)
                axisLineWidth = 1f
            }

            axisRight.isEnabled = false

            legend.apply {
                verticalAlignment = Legend.LegendVerticalAlignment.TOP
                horizontalAlignment = Legend.LegendHorizontalAlignment.RIGHT
                orientation = Legend.LegendOrientation.HORIZONTAL
                setDrawInside(false)
                form = Legend.LegendForm.CIRCLE
                formSize = 10f
                textSize = 10f
                xEntrySpace = 8f
                textColor = resources.getColor(R.color.text_secondary, null)
            }

            // Ensures that date labels at bottom don't get cut off
            extraBottomOffset = 22f

            // Setup value selection listener
            setOnChartValueSelectedListener(object : OnChartValueSelectedListener {
                override fun onValueSelected(e: Entry?, h: Highlight?) {
                    if (e != null && h != null) {
                        // Get the timestamp
                        val timestamp = e.data as? Long

                        if (timestamp != null) {
                            // Format the date
                            val dateStr = SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault())
                                .format(Date(timestamp))

                            // Get the dataset index to determine which value type was selected
                            val dataSetIndex = h.dataSetIndex
                            val value: String = when (dataSetIndex) {
                                0 -> String.format("%.1f°C", e.y) // Temperature
                                1 -> String.format("pH: %.1f", e.y) // pH
                                2 -> String.format("%d ppm", e.y.toInt()) // TDS
                                else -> ""
                            }

                            // Show the highlighted value in the center of the chart
                            binding.tvChartHighlightedDate.text = dateStr
                            binding.tvChartHighlightedValue.text = value
                            binding.tvChartHighlightedValue.setTextColor(
                                when (dataSetIndex) {
                                    0 -> resources.getColor(R.color.temperature_color, null)
                                    1 -> resources.getColor(R.color.ph_color, null)
                                    2 -> resources.getColor(R.color.tds_color, null)
                                    else -> resources.getColor(R.color.text_primary, null)
                                }
                            )
                            binding.layoutChartHighlightedValue.visibility = View.VISIBLE
                        }
                    }
                }

                override fun onNothingSelected() {
                    // Hide the highlighted value display when nothing is selected
                    binding.layoutChartHighlightedValue.visibility = View.GONE
                }
            })
        }
    }

    private fun checkAndTriggerPrediction() {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val deviceId = args.deviceId
                val userId = viewModel.getCurrentUserId() ?: return@launch

                // Check device status
                val isOnline = viewModel.connectionStatus.value == DeviceDetailViewModel.ConnectionStatus.ONLINE

                if (!isOnline) {
                    Log.d(TAG, "Device not online, skipping automatic prediction check")
                    return@launch
                }

                // Check if historical data is sufficient
                val historyCount = viewModel.historyData.value.size
                if (historyCount < 8) {
                    Log.d(TAG, "Historical data not sufficient for prediction ($historyCount/8)")
                    return@launch
                }

                // Check if new prediction is needed
                val shouldPredict = viewModel.shouldMakeNewPrediction(userId, deviceId)

                if (shouldPredict) {
                    Log.d(TAG, "Triggering automatic prediction based on 3-hour interval")

                    // Run prediction in background without loading spinner or notification
                    viewModel.generatePredictionQuietly(deviceId)

                    // Wait a moment to allow prediction to complete
                    delay(3000)

                    // Update prediction UI
                    updatePredictionsFromViewModel()
                } else {
                    Log.d(TAG, "Not time for a new prediction yet")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error checking prediction needs", e)
            }
        }
    }

    // Add helper function to update prediction UI without changing loading state
    private fun updatePredictionsFromViewModel() {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val predictions = viewModel.predictions.value
                if (predictions.isNotEmpty()) {
                    // Use the first prediction if available
                    updatePredictionsUI(predictions.first())
                } else {
                    // If no predictions available, explicitly call with null to show "0" values
                    updatePredictionsUI(null)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error updating predictions UI", e)
            }
        }
    }

    private fun updateChart(historyData: List<SensorData>) {
        try {
            val sortedData = historyData.sortedBy { it.timestamp }

            if (sortedData.isEmpty()) {
                binding.tvNoData.visibility = View.VISIBLE
                binding.temperatureChart.visibility = View.GONE
                return
            }

            binding.tvNoData.visibility = View.GONE
            binding.temperatureChart.visibility = View.VISIBLE

            // Get 5 evenly distributed data points
            val dataPoints = generateFiveDataPoints(sortedData)

            // Prepare data entries
            val temperatureEntries = ArrayList<Entry>()
            val phEntries = ArrayList<Entry>()
            val tdsEntries = ArrayList<Entry>()

            // Prepare labels for X-axis (exactly 5)
            val xLabels = ArrayList<String>()

            // Process data and create entries with fixed x-position indices (0-4)
            dataPoints.forEachIndexed { index, data ->
                val xPosition = index.toFloat()

                // Add temperature entry
                val tempEntry = Entry(xPosition, data.temperature)
                tempEntry.data = data.timestamp
                temperatureEntries.add(tempEntry)

                // Add pH entry if available
                data.pH?.let {
                    val phEntry = Entry(xPosition, it)
                    phEntry.data = data.timestamp
                    phEntries.add(phEntry)
                }

                // Add TDS entry if available
                data.tds?.let {
                    val tdsEntry = Entry(xPosition, it.toFloat())
                    tdsEntry.data = data.timestamp
                    tdsEntries.add(tdsEntry)
                }

                // Add date label for this position (dd MMM HH:mm)
                xLabels.add(SimpleDateFormat("dd MMM HH:mm", Locale.getDefault()).format(Date(data.timestamp)))
            }

            // Clear previous data
            binding.temperatureChart.clear()

            val datasets = ArrayList<ILineDataSet>()

            // Add temperature dataset
            val temperatureDataSet = createLineDataSet(
                temperatureEntries,
                getString(R.string.temperature),
                resources.getColor(R.color.temperature_color, null),
                resources.getColor(R.color.temperature_color_transparent, null),
                object : ValueFormatter() {
                    override fun getFormattedValue(value: Float): String {
                        return String.format("%.1f°C", value)
                    }
                }
            )
            datasets.add(temperatureDataSet)

            // Add pH dataset if available
            if (phEntries.isNotEmpty()) {
                val phDataSet = createLineDataSet(
                    phEntries,
                    getString(R.string.ph),
                    resources.getColor(R.color.ph_color, null),
                    resources.getColor(R.color.ph_color_transparent, null),
                    object : ValueFormatter() {
                        override fun getFormattedValue(value: Float): String {
                            return String.format("%.1f", value)
                        }
                    }
                )
                datasets.add(phDataSet)
            }

            // Add TDS dataset if available
            if (tdsEntries.isNotEmpty()) {
                val tdsDataSet = createLineDataSet(
                    tdsEntries,
                    getString(R.string.tds),
                    resources.getColor(R.color.tds_color, null),
                    resources.getColor(R.color.tds_color_transparent, null),
                    object : ValueFormatter() {
                        override fun getFormattedValue(value: Float): String {
                            return String.format("%d ppm", value.toInt())
                        }
                    }
                )
                datasets.add(tdsDataSet)
            }

            // Set data to chart
            val lineData = LineData(datasets)
            binding.temperatureChart.data = lineData

            // Configure X axis to display all 5 labels
            binding.temperatureChart.xAxis.apply {
                position = XAxis.XAxisPosition.BOTTOM
                setDrawGridLines(true)
                gridColor = resources.getColor(R.color.light_gray, null)
                granularity = 1f
                labelRotationAngle = 0f  // Horizontal labels
                textSize = 8f
                textColor = resources.getColor(R.color.text_secondary, null)
                valueFormatter = IndexAxisValueFormatter(xLabels)
                setLabelCount(5, true)  // Force exactly 5 labels

                // Set exact axis range to make labels position correctly
                axisMinimum = -0.5f
                axisMaximum = 4.5f   // For 5 points (0-4)

                // Critical setting to force showing all labels
                isGranularityEnabled = true
                setCenterAxisLabels(false)
                setAvoidFirstLastClipping(true)
            }

            // Refresh the chart
            binding.temperatureChart.invalidate()

        } catch (e: Exception) {
            Log.e(TAG, "Error updating chart", e)
            binding.tvNoData.visibility = View.VISIBLE
            binding.temperatureChart.visibility = View.GONE
            showToast(R.string.chart_error, e.message ?: "")
        }
    }

    /**
     * Creates a LineDataSet with the specified parameters
     */
    private fun createLineDataSet(
        entries: List<Entry>,
        label: String,
        color: Int,
        fillColor: Int,
        valueFormatter: ValueFormatter
    ): LineDataSet {
        return LineDataSet(entries, label).apply {
            this.color = color
            setCircleColor(color)
            circleHoleColor = color
            valueTextSize = 10f
            lineWidth = 2.5f
            circleRadius = 4f
            setDrawCircleHole(true)

            // Set fill for the area under the line
            setDrawFilled(true)
            fillAlpha = 40
            this.fillColor = fillColor

            // Set cubic curves for smooth lines when we have enough data
            mode = if (entries.size < 3) LineDataSet.Mode.LINEAR else LineDataSet.Mode.CUBIC_BEZIER

            this.valueFormatter = valueFormatter

            // Don't show values on each point to reduce clutter
            setDrawValues(false)

            // Set highlight options
            highlightLineWidth = 1f
            highLightColor = color
            setDrawHorizontalHighlightIndicator(true)
            setDrawVerticalHighlightIndicator(true)

            // Make data points more visible
            setDrawCircles(true)
        }
    }

    private fun showShimmerLoading(show: Boolean) {
        val shimmerLayout = view?.findViewById<View>(R.id.shimmer_layout)

        if (show) {
            // Hide content
            binding.headerLayout.visibility = View.INVISIBLE
            binding.cardCurrentData.visibility = View.INVISIBLE
            binding.layoutPredictions.visibility = View.INVISIBLE
            binding.cardHistory.visibility = View.INVISIBLE

            // Show shimmer
            shimmerLayout?.visibility = View.VISIBLE
        } else {
            // Hide shimmer
            shimmerLayout?.visibility = View.GONE

            // Show content
            binding.headerLayout.visibility = View.VISIBLE
            binding.cardCurrentData.visibility = View.VISIBLE
            binding.layoutPredictions.visibility = View.VISIBLE
            binding.cardHistory.visibility = View.VISIBLE
        }
    }

    private fun generateFiveDataPoints(data: List<SensorData>): List<SensorData> {
        // If data is less than or equal to 5, display as is
        if (data.size <= 5) {
            return data
        }

        // If data is more than 5, select 5 data points with equal spacing
        val result = ArrayList<SensorData>(5)
        val step = (data.size - 1) / 4.0

        for (i in 0 until 5) {
            val index = (i * step).toInt()
            result.add(data[index])
        }

        return result
    }


    private fun interpolate(start: Float, end: Float, ratio: Float): Float {
        return start + (end - start) * ratio
    }

    override fun onDestroyView() {
        // Stop automatic refresh
        stopAutoRefresh()

        // Stop WiFi scanning
        context?.let { ctx ->
            viewModel.stopWifiScanning(ctx)
        }

        super.onDestroyView()
        _binding = null
    }
}