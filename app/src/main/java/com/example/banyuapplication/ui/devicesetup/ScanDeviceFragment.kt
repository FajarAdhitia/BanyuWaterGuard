package com.example.banyuapplication.ui.devicesetup

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import com.budiyev.android.codescanner.AutoFocusMode
import com.budiyev.android.codescanner.CodeScanner
import com.budiyev.android.codescanner.DecodeCallback
import com.budiyev.android.codescanner.ErrorCallback
import com.budiyev.android.codescanner.ScanMode
import com.example.banyuapplication.R
import com.example.banyuapplication.data.utils.ToastUtil
import com.example.banyuapplication.databinding.FragmentScanDeviceBinding
import com.example.banyuapplication.ui.device.AddDeviceViewModel
import kotlinx.coroutines.launch
import java.util.regex.Pattern

class ScanDeviceFragment : Fragment() {
    private var _binding: FragmentScanDeviceBinding? = null
    private val binding get() = _binding!!

    private val viewModel: AddDeviceViewModel by viewModels()
    private lateinit var codeScanner: CodeScanner
    private val handler = Handler(Looper.getMainLooper())
    private var progressStatus = 0

    private val requestCameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            startQrCodeScanner()
        } else {
            showToast(R.string.camera_permission_required)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentScanDeviceBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        setupToolbar()
        setupQrScanner()
        setupObservers()
        setupListeners()
    }

    // Helper function untuk mendapatkan context yang benar untuk Toast
    private fun getToastContext() = if (isAdded && !isDetached) requireContext() else requireActivity().applicationContext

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

    private fun setupToolbar() {
        binding.toolbar.setNavigationOnClickListener {
            findNavController().navigateUp()
        }
    }

    private fun setupQrScanner() {
        codeScanner = CodeScanner(requireContext(), binding.scannerView)
        codeScanner.apply {
            camera = CodeScanner.CAMERA_BACK
            formats = CodeScanner.ALL_FORMATS
            autoFocusMode = AutoFocusMode.SAFE
            scanMode = ScanMode.SINGLE
            isAutoFocusEnabled = true
            isFlashEnabled = false

            decodeCallback = DecodeCallback { result ->
                requireActivity().runOnUiThread {
                    val scannedText = result.text
                    processScannedResult(scannedText)
                }
            }

            errorCallback = ErrorCallback {
                requireActivity().runOnUiThread {
                    showToast(R.string.qr_scan_error, it.message ?: "")
                    stopScanner()
                }
            }
        }
    }

    private fun processScannedResult(result: String) {
        val pattern = Pattern.compile("MC\\d{3}")
        val matcher = pattern.matcher(result)

        if (matcher.find()) {
            val deviceId = matcher.group()

            binding.etDeviceId.setText(deviceId)
            binding.tvScanHint.text = getString(R.string.device_found, deviceId)
            stopScanner()
            showProgressBar()
            viewModel.checkDeviceAvailability(deviceId)
        } else {
            showToast(R.string.unknown_qr_code)
            binding.tvScanHint.text = getString(R.string.invalid_qr_format)
            stopScanner()
        }
    }

    private fun showProgressBar() {
        binding.progressBarContainer.visibility = View.VISIBLE
        binding.scanAnimation.visibility = View.GONE
        binding.tvScanHint.visibility = View.GONE
        binding.tvProgressStatus.text = getString(R.string.checking_device)
        progressStatus = 0
        binding.progressBar.progress = 0

        // Run a simulated progress
        val progressRunnable = object : Runnable {
            override fun run() {
                if (progressStatus < 100) {
                    progressStatus += 5
                    binding.progressBar.progress = progressStatus
                    handler.postDelayed(this, 100)
                } else {
                    // Do nothing, viewModel observer will handle the next steps
                }
            }
        }

        handler.post(progressRunnable)
    }

    private fun hideProgressBar() {
        binding.progressBarContainer.visibility = View.GONE
        binding.scanAnimation.visibility = View.VISIBLE
        binding.tvScanHint.visibility = View.VISIBLE
    }

    private fun setupObservers() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.isLoading.collect { isLoading ->
                if (!isLoading) {
                    hideProgressBar()
                }

                binding.btnScan.isEnabled = !isLoading
                binding.btnEnterManually.isEnabled = !isLoading
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.scannedDeviceId.collect { deviceId ->
                if (deviceId != null) {
                    // Navigate to configure device
                    findNavController().navigate(
                        ScanDeviceFragmentDirections.actionScanDeviceFragmentToConfigureDeviceFragment(deviceId)
                    )
                    viewModel.resetState()
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            // Handler error message dengan sealed class
            viewModel.error.collect { errorMessage ->
                errorMessage?.let {
                    hideProgressBar()
                    when (it) {
                        is AddDeviceViewModel.Message.ResourceString -> {
                            if (it.args.isNotEmpty()) {
                                showToast(it.resId, *it.args.toTypedArray())
                            } else {
                                showToast(it.resId)
                            }
                        }
                        is AddDeviceViewModel.Message.PlainString -> {
                            showToast(it.message)
                        }
                    }
                    viewModel.clearError()
                }
            }
        }
    }

    private fun setupListeners() {
        binding.btnScan.setOnClickListener {
            // Directly request camera permission when user clicks Scan button
            requestCameraPermission()
        }

        // Manual entry option
        binding.btnEnterManually.setOnClickListener {
            val deviceId = binding.etDeviceId.text.toString().trim()
            if (deviceId.isEmpty()) {
                binding.tilDeviceId.error = getString(R.string.enter_device_id_error)
                showToast(R.string.enter_device_id_error)
                return@setOnClickListener
            }

            // Check if it matches the format (e.g., "MC001")
            val pattern = Pattern.compile("^MC\\d{3}$")
            if (!pattern.matcher(deviceId).matches()) {
                binding.tilDeviceId.error = getString(R.string.invalid_device_id_format)
                showToast(R.string.invalid_device_id_format)
                return@setOnClickListener
            }

            binding.tilDeviceId.error = null

            // Show processing progress
            binding.tvScanHint.text = getString(R.string.checking_device_with_id, deviceId)
            showProgressBar()

            // Check device availability
            viewModel.checkDeviceAvailability(deviceId)
        }
    }

    private fun requestCameraPermission() {
        if (ContextCompat.checkSelfPermission(
                requireContext(),
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED) {
            // Permission already granted, start scanner
            startQrCodeScanner()
        } else {
            // Request permission
            requestCameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun startQrCodeScanner() {
        hideProgressBar()
        binding.scannerView.visibility = View.VISIBLE
        binding.scannerPlaceholder.visibility = View.GONE
        binding.tvScanHint.text = getString(R.string.ready_to_scan)
        binding.btnScan.isEnabled = false
        codeScanner.startPreview()
    }

    private fun stopScanner() {
        binding.scannerView.visibility = View.GONE
        binding.scannerPlaceholder.visibility = View.VISIBLE
        binding.btnScan.isEnabled = true
        codeScanner.releaseResources()
    }

    override fun onResume() {
        super.onResume()
        if (::codeScanner.isInitialized && binding.scannerView.visibility == View.VISIBLE) {
            codeScanner.startPreview()
        }
    }

    override fun onPause() {
        if (::codeScanner.isInitialized) {
            codeScanner.releaseResources()
        }
        handler.removeCallbacksAndMessages(null)
        super.onPause()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        handler.removeCallbacksAndMessages(null)
        _binding = null
    }
}