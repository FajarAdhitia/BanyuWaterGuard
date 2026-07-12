package com.example.banyuapplication.ui.settings

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.example.banyuapplication.R
import com.example.banyuapplication.data.utils.ToastUtil
import com.example.banyuapplication.databinding.FragmentSettingsBinding
import com.example.banyuapplication.ui.settings.AboutAppActivity
import com.facebook.shimmer.ShimmerFrameLayout
import kotlinx.coroutines.launch

class SettingsFragment : Fragment() {
    private val TAG = "SettingsFragment"
    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!

    // Mendapatkan ViewModel dari Activity
    private lateinit var viewModel: SettingsViewModel

    private lateinit var shimmerLayout: ShimmerFrameLayout

    // Support contact information
    private val SUPPORT_EMAIL = "supportbanyuapp@gmail.com"

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // Dapatkan ViewModel dari Activity, sehingga instance-nya sama dengan yang di MainActivity
        viewModel = ViewModelProvider(requireActivity(),
            SettingsViewModelFactory(requireActivity().application))
            .get(SettingsViewModel::class.java)

        // Initialize shimmer layout
        shimmerLayout = binding.shimmerLayoutSettings.shimmerLayout

        // Refresh settings saat mulai
        viewModel.refreshSettings()

        setupAppVersion()
        setupObservers()
        setupListeners()

        // Log untuk debugging
        Log.d(TAG, "Settings fragment created/recreated")
    }

    override fun onResume() {
        super.onResume()
        // Refresh data when returning to the fragment
        viewModel.refreshSettings()
        Log.d(TAG, "Settings fragment resumed")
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

    private fun setupAppVersion() {
        try {
            val packageInfo = requireActivity().packageManager.getPackageInfo(
                requireActivity().packageName, 0
            )
            val version = packageInfo.versionName
            binding.tvAppVersion.text = version
        } catch (e: PackageManager.NameNotFoundException) {
            Log.e(TAG, "Error getting app version", e)
            showToast(R.string.error_getting_app_version)
        }
    }

    private fun setupObservers() {
        viewLifecycleOwner.lifecycleScope.launch {
            // Observe loading state
            viewModel.isLoading.collect { isLoading ->
                binding.progressBar.visibility = if (isLoading) View.VISIBLE else View.GONE

                // Handle shimmer loading
                if (isLoading) {
                    showShimmerLoading(true)
                } else {
                    showShimmerLoading(false)
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            // Observe settings data
            viewModel.settings.collect { settings ->
                if (settings != null) {
                    // Pastikan nilai bahasa ditampilkan dengan benar berdasarkan bahasa saat ini
                    updateLanguageDisplay(settings.language)

                    // Update dark mode switch
                    binding.switchDarkMode.isChecked = settings.darkModeEnabled
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            // Observe errors using sealed class
            viewModel.error.collect { errorMessage ->
                errorMessage?.let {
                    when (it) {
                        is SettingsViewModel.Message.ResourceString -> {
                            if (it.args.isNotEmpty()) {
                                showToast(it.resId, *it.args.toTypedArray())
                            } else {
                                showToast(it.resId)
                            }
                        }
                        is SettingsViewModel.Message.PlainString -> {
                            // Filter out cancellation messages
                            if (!it.message.contains("cancelled", ignoreCase = true)) {
                                showToast(it.message)
                            }
                        }
                    }

                    // Stop shimmer on error
                    showShimmerLoading(false)

                    // Clear error after showing
                    viewModel.clearError()
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            // Observe success messages
            viewModel.successMessage.collect { successMessage ->
                successMessage?.let {
                    when (it) {
                        is SettingsViewModel.Message.ResourceString -> {
                            if (it.args.isNotEmpty()) {
                                showToast(it.resId, *it.args.toTypedArray())
                            } else {
                                showToast(it.resId)
                            }
                        }
                        is SettingsViewModel.Message.PlainString -> {
                            showToast(it.message)
                        }
                    }
                    viewModel.clearSuccessMessage()
                }
            }
        }

        // Observe language change success
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.languageChangeSuccess.collect { success ->
                if (success) {
                    // Toast sudah ditampilkan melalui successMessage
                    // Reset state setelah digunakan
                    viewModel.resetLanguageChangeSuccess()
                }
            }
        }

        // Observe notification changes
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.notificationChangeSuccess.collect { enabled ->
                if (enabled != null) {
                    // Tampilkan pesan sesuai status notifikasi (aktif/nonaktif)
                    if (enabled) {
                        showToast(R.string.notifications_enabled)
                    } else {
                        showToast(R.string.notifications_disabled)
                    }

                    // Reset state setelah digunakan
                    viewModel.resetNotificationChangeSuccess()
                }
            }
        }

        // Observe dark mode changes
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.darkModeChangeSuccess.collect { success ->
                if (success) {
                    // Reset state setelah digunakan
                    viewModel.resetDarkModeChangeSuccess()
                }
            }
        }

        // Observe navigation flags untuk debug
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.shouldNavigateToSettings.collect { shouldNavigate ->
                if (shouldNavigate) {
                    Log.d(TAG, "Should navigate to settings flag detected")
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.lastActiveFragment.collect { fragmentId ->
                if (fragmentId == "settings") {
                    Log.d(TAG, "Last active fragment was settings")
                }
            }
        }
    }

    // Function to update language display according to current locale
    private fun updateLanguageDisplay(language: String) {
        // Get current app language
        val currentLocale = resources.configuration.locales[0].language

        // Determine proper display text based on current locale and selected language
        val displayText = when {
            currentLocale == "id" -> {
                // In Indonesian mode
                when (language) {
                    "English" -> getString(R.string.english)
                    else -> getString(R.string.bahasa_indonesia)
                }
            }
            else -> {
                // In English mode
                when (language) {
                    "Bahasa Indonesia" -> getString(R.string.bahasa_indonesia)
                    else -> getString(R.string.english)
                }
            }
        }

        // Update the display text
        binding.tvCurrentLanguage.text = displayText
    }

    private fun showShimmerLoading(show: Boolean) {
        try {
            if (show) {
                binding.shimmerLayoutSettings.root.visibility = View.VISIBLE
                shimmerLayout.startShimmer()
                binding.layoutSettings.visibility = View.INVISIBLE
            } else {
                shimmerLayout.stopShimmer()
                binding.shimmerLayoutSettings.root.visibility = View.GONE
                binding.layoutSettings.visibility = View.VISIBLE
            }

            Log.d(TAG, "Shimmer visibility changed to: $show")
        } catch (e: Exception) {
            Log.e(TAG, "Error toggling shimmer", e)
            showToast(R.string.error_toggling_shimmer)
        }
    }

    private fun setupListeners() {
        // Language selector
        binding.layoutLanguage.setOnClickListener {
            viewModel.showLanguageSelector(requireContext())
        }

        // Notification settings - gunakan panah ke kanan untuk navigasi ke sistem
        binding.layoutNotifications.setOnClickListener {
            openAppNotificationSettings()
        }

        // Dark mode toggle
        binding.switchDarkMode.setOnCheckedChangeListener { _, isChecked ->
            viewModel.updateDarkModeSettings(isChecked)
        }

        // Contact Support
        binding.layoutContactSupport.setOnClickListener {
            contactSupport()
        }

        // TAMBAHAN: App Version - navigate to About App Activity
        binding.layoutAppVersion.setOnClickListener {
            navigateToAboutApp()
        }
    }

    // TAMBAHAN: Function untuk navigasi ke About App Activity
    private fun navigateToAboutApp() {
        try {
            val intent = Intent(requireContext(), AboutAppActivity::class.java)
            startActivity(intent)
            Log.d(TAG, "Navigating to About App Activity")
        } catch (e: Exception) {
            Log.e(TAG, "Error navigating to About App Activity", e)
        }
    }

    // Buka pengaturan notifikasi sistem
    private fun openAppNotificationSettings() {
        try {
            val intent = when {
                // Untuk Android 8.0+
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> {
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, requireActivity().packageName)
                    }
                }
                // Untuk Android 5.0-7.1
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP -> {
                    Intent("android.settings.APP_NOTIFICATION_SETTINGS").apply {
                        putExtra("app_package", requireActivity().packageName)
                        putExtra("app_uid", requireActivity().applicationInfo.uid)
                    }
                }
                // Untuk Android di bawah 5.0
                else -> {
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:${requireActivity().packageName}")
                    }
                }
            }

            // Buka pengaturan
            startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Error opening notification settings: ${e.message}")
            showToast(R.string.error_cannot_open_settings)
        }
    }

    private fun openWebUrl(url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Error opening URL: $url", e)
            showToast(R.string.error_cannot_open_link)
        }
    }

    private fun contactSupport() {
        try {
            val intent = Intent(Intent.ACTION_SENDTO).apply {
                data = Uri.parse("mailto:$SUPPORT_EMAIL")
                putExtra(Intent.EXTRA_SUBJECT, getString(R.string.support_email_subject))
            }
            startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Error launching email", e)
            showToast(R.string.error_cannot_open_email)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        shimmerLayout.stopShimmer()
        _binding = null
    }
}