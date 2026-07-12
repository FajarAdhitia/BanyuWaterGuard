package com.example.banyuapplication.ui.devicesetup

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import com.example.banyuapplication.R
import com.example.banyuapplication.data.utils.ToastUtil
import com.example.banyuapplication.databinding.FragmentConfigureDeviceBinding
import com.example.banyuapplication.ui.device.AddDeviceViewModel
import kotlinx.coroutines.launch

class ConfigureDeviceFragment : Fragment() {
    private var _binding: FragmentConfigureDeviceBinding? = null
    private val binding get() = _binding!!

    private val args: ConfigureDeviceFragmentArgs by navArgs()
    private val viewModel: AddDeviceViewModel by viewModels()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentConfigureDeviceBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        setupUI()
        setupObservers()
        setupListeners()
    }

    private fun setupUI() {
        // Show device ID
        binding.tvDeviceId.text = args.deviceId

        // Set default device name
        binding.etDeviceName.setText("Water Monitor ${args.deviceId}")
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

    private fun setupObservers() {
        // Loading state - show/hide simple progress bar
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.isLoading.collect { isLoading ->
                if (isLoading) {
                    binding.progressContainer.visibility = View.VISIBLE
                } else {
                    binding.progressContainer.visibility = View.GONE
                }

                binding.btnRegister.isEnabled = !isLoading
                binding.btnCancel.isEnabled = !isLoading
                binding.etDeviceName.isEnabled = !isLoading
                binding.etLocation.isEnabled = !isLoading
            }
        }

        // Progress tracking - simple percentage display
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.linkingProgress.collect { progress ->
                if (progress > 0) {
                    binding.progressBar.progress = progress
                    binding.tvProgressPercentage.text = "$progress%"
                    binding.tvProgressPercentage.visibility = View.VISIBLE
                } else {
                    binding.tvProgressPercentage.visibility = View.GONE
                }
            }
        }

        // Success state
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.success.collect { success ->
                if (success) {
                    showToast(R.string.registration_success)

                    // Navigate back to home screen
                    findNavController().navigate(R.id.action_configureDeviceFragment_to_navigation_home)

                    // Reset state
                    viewModel.resetSuccessState()
                }
            }
        }

        // Error handling
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.error.collect { errorMessage ->
                errorMessage?.let {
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
        binding.btnBack.setOnClickListener {
            findNavController().navigateUp()
        }

        binding.btnRegister.setOnClickListener {
            registerDevice()
        }

        binding.btnCancel.setOnClickListener {
            findNavController().navigateUp()
        }
    }

    private fun registerDevice() {
        val deviceName = binding.etDeviceName.text.toString().trim()
        val location = binding.etLocation.text.toString().trim()

        // Validate inputs
        if (deviceName.isEmpty()) {
            binding.etDeviceName.error = getString(R.string.enter_device_name_error)
            showToast(R.string.enter_device_name_error)
            return
        }

        if (location.isEmpty()) {
            binding.etLocation.error = getString(R.string.enter_location_error)
            showToast(R.string.enter_location_error)
            return
        }

        viewModel.linkDeviceToUser(args.deviceId, deviceName, location)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

}