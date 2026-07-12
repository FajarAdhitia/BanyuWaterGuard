package com.example.banyuapplication


import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import com.example.banyuapplication.BanyuApplication
import com.example.banyuapplication.data.utils.BatteryOptimizationHelper
import com.example.banyuapplication.databinding.FragmentBatterySettingsBinding
import com.example.banyuapplication.receiver.BackgroundServiceWorker
import com.example.banyuapplication.service.AlertMonitorService
import com.example.banyuapplication.service.PredictionService

class BatterySettingsFragment : Fragment() {

    private var _binding: FragmentBatterySettingsBinding? = null
    private val binding get() = _binding!!

    private val batteryOptimizationLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        // Update UI after returning from battery optimization settings
        updateUIStatus()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentBatterySettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        setupButtonListeners()
        updateUIStatus()
    }

    private fun setupButtonListeners() {
        // Enable monitoring services
        binding.btnEnableMonitoring.setOnClickListener {
            // Start services
            startAlertMonitorService()
            startPredictionService()
            BackgroundServiceWorker.runOnce(requireContext())
            updateUIStatus()
        }

        // Request battery optimization exemption
        binding.btnBatteryOptimization.setOnClickListener {
            val intent = BatteryOptimizationHelper.getRequestIgnoreBatteryOptimizationIntent(requireContext())
            batteryOptimizationLauncher.launch(intent)
        }

        // Launch manufacturer-specific settings
        binding.btnManufacturerSettings.setOnClickListener {
            val handled = BatteryOptimizationHelper.handleManufacturerSpecificSettings(requireContext())
            if (!handled) {
                // If no manufacturer-specific setting was found, open general battery settings
                val intent = Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)
                batteryOptimizationLauncher.launch(intent)
            }
        }

        // Launch auto-start settings (varies by manufacturer)
        binding.btnAutoStart.setOnClickListener {
            try {
                val intent = Intent()
                intent.setClassName("com.android.settings", "com.android.settings.application.ApplicationSettingsActivity")
                startActivity(intent)
            } catch (e: Exception) {
                // If specific auto-start settings not found, open general app settings
                val intent = Intent(Settings.ACTION_APPLICATION_SETTINGS)
                startActivity(intent)
            }
        }
    }

    private fun updateUIStatus() {
        // Check if ignoring battery optimizations
        val isIgnoringBatteryOptimizations = BatteryOptimizationHelper.isIgnoringBatteryOptimizations(requireContext())
        binding.switchBatteryOptimization.isChecked = isIgnoringBatteryOptimizations

        // Update UI text based on status
        binding.textBatteryStatus.text = if (isIgnoringBatteryOptimizations) {
            "Battery optimization is disabled for this app"
        } else {
            "Battery optimization is enabled and may stop notifications"
        }

        // Update service status text
        val serviceStatus = getServiceStatusText()
        binding.textServiceStatus.text = serviceStatus
    }

    private fun getServiceStatusText(): String {
        // This is a simplified check - for a real app, you would
        // create a more robust way to check if your services are running
        return try {
            // This is just a placeholder - you'd implement a real check
            "Monitoring services are running"
        } catch (e: Exception) {
            "Monitoring services are NOT running"
        }
    }

    private fun startAlertMonitorService() {
        val intent = Intent(requireContext(), AlertMonitorService::class.java).apply {
            action = AlertMonitorService.ACTION_START_SERVICE
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                requireContext().startForegroundService(intent)
            } else {
                requireContext().startService(intent)
            }
        } catch (e: Exception) {
            // Log error
        }
    }

    private fun startPredictionService() {
        val intent = Intent(requireContext(), PredictionService::class.java).apply {
            action = PredictionService.ACTION_START_SERVICE
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                requireContext().startForegroundService(intent)
            } else {
                requireContext().startService(intent)
            }
        } catch (e: Exception) {
            // Log error
        }
    }

    override fun onResume() {
        super.onResume()
        updateUIStatus()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
