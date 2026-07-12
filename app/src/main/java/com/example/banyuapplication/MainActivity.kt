package com.example.banyuapplication

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.navigation.findNavController
import com.example.banyuapplication.data.repository.UserRepository
import com.example.banyuapplication.data.utils.BatteryOptimizationHelper
import com.example.banyuapplication.data.utils.ServiceHelper
import com.example.banyuapplication.databinding.ActivityMainBinding
import com.example.banyuapplication.ui.settings.SettingsViewModel
import com.example.banyuapplication.ui.settings.SettingsViewModelFactory
import com.example.banyuapplication.service.AlertMonitorService // ✅ TAMBAHAN: Import
import com.google.firebase.messaging.FirebaseMessaging // ✅ TAMBAHAN: Import
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay // ✅ TAMBAHAN: Import
import np.com.susanthapa.curved_bottom_navigation.CbnMenuItem

class MainActivity : BaseActivity() {
    private val TAG = "MainActivity"
    private lateinit var binding: ActivityMainBinding
    private val userRepository = UserRepository()

    // Flag untuk mencegah navigasi rekursif
    private var isNavigating = false

    // ViewModel untuk pengaturan
    private lateinit var settingsViewModel: SettingsViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Inisialisasi SettingsViewModel
        settingsViewModel = ViewModelProvider(this,
            SettingsViewModelFactory(application))
            .get(SettingsViewModel::class.java)

        // Pastikan layanan berjalan jika sudah login
        if (userRepository.isUserLoggedIn()) {
            ServiceHelper.startAllServices(this)
        }

        val navController = findNavController(R.id.nav_host_fragment)

        // Periksa permintaan navigasi langsung
        if (intent.getBooleanExtra("NAVIGATE_TO_NOTIFICATIONS", false)) {
            // Navigasi langsung ke fragmen notifikasi akan dilakukan di sini
            // navController.navigate(R.id.navigation_notifications)
        }

        //  Set destinasi awal dengan benar berdasarkan status login
        val startDestination = when {
            savedInstanceState?.getBoolean("WAS_IN_SETTINGS", false) == true -> {
                R.id.navigation_settings
            }
            userRepository.isUserLoggedIn() -> {
                // Langsung ke home jika sudah login
                R.id.navigation_home
            }
            else -> {
                // Ke profile jika belum login
                R.id.navigation_profile
            }
        }

        val navGraph = navController.navInflater.inflate(R.navigation.mobile_navigation)
        navGraph.setStartDestination(startDestination)
        navController.graph = navGraph

        // Menyiapkan item menu navigasi bawah
        val menuItems = arrayOf(
            CbnMenuItem(
                R.drawable.ic_home,
                R.drawable.avd_home,
                R.id.navigation_home
            ),
            CbnMenuItem(
                R.drawable.ic_profile,
                R.drawable.avd_profile,
                R.id.navigation_profile
            ),
            CbnMenuItem(
                R.drawable.ic_settings,
                R.drawable.avd_settings,
                R.id.navigation_settings
            )
        )

        // Set indeks aktif berdasarkan startDestination
        val activeIndex = when (startDestination) {
            R.id.navigation_home -> 0
            R.id.navigation_profile -> 1
            R.id.navigation_settings -> 2
            else -> 1 // Default ke profile
        }

        // Menyiapkan navigasi bawah dengan kesadaran tema
        setupBottomNavigation(navController, menuItems, activeIndex)

        // Mengamati shouldNavigateToSettings
        lifecycleScope.launch {
            settingsViewModel.shouldNavigateToSettings.collect { shouldNavigate ->
                if (shouldNavigate && !isNavigating) {
                    isNavigating = true
                    try {
                        Log.d(TAG, "Navigating to settings from shouldNavigateToSettings")
                        // Navigasi ke fragmen pengaturan
                        navController.navigate(R.id.navigation_settings)

                        // Perbarui nav bawah
                        val settingsIndex = menuItems.indexOfFirst { it.destinationId == R.id.navigation_settings }
                        if (settingsIndex >= 0) {
                            binding.navView.setMenuItems(menuItems, settingsIndex)
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Error navigating to settings", e)
                    } finally {
                        // Reset flag
                        settingsViewModel.resetNavigateToSettings()

                        // Reset flag isNavigating dengan delay
                        Handler(Looper.getMainLooper()).postDelayed({
                            isNavigating = false
                        }, 300)
                    }
                }
            }
        }

        // Mengamati lastActiveFragment
        lifecycleScope.launch {
            settingsViewModel.lastActiveFragment.collect { fragmentId ->
                if (fragmentId == "settings" && !isNavigating) {
                    isNavigating = true
                    try {
                        Log.d(TAG, "Navigating to settings from lastActiveFragment")
                        // Navigasi ke pengaturan
                        navController.navigate(R.id.navigation_settings)

                        // Perbarui nav bawah
                        val settingsIndex = menuItems.indexOfFirst { it.destinationId == R.id.navigation_settings }
                        if (settingsIndex >= 0) {
                            binding.navView.setMenuItems(menuItems, settingsIndex)
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Error navigating to last active fragment", e)
                    } finally {
                        // Reset state
                        settingsViewModel.resetLastActiveFragment()

                        // Reset flag isNavigating dengan delay
                        Handler(Looper.getMainLooper()).postDelayed({
                            isNavigating = false
                        }, 300)
                    }
                }
            }
        }

        // Tambahkan listener perubahan destinasi untuk menangani pengalihan
        navController.addOnDestinationChangedListener { controller, destination, _ ->
            // Lewati logika pengalihan jika navigasi sudah berlangsung
            if (isNavigating) {
                return@addOnDestinationChangedListener
            }

            if (destination.id == R.id.navigation_home && !userRepository.isUserLoggedIn()) {
                isNavigating = true

                // Delay singkat untuk mencegah masalah animasi
                Handler(Looper.getMainLooper()).postDelayed({
                    try {
                        // Navigasi ke profile
                        controller.navigate(R.id.navigation_profile)

                        // Perbarui UI untuk menampilkan tab profile sebagai yang dipilih
                        binding.navView.setMenuItems(menuItems, 1)
                    } catch (e: Exception) {
                        Log.e(TAG, "Error during navigation redirect", e)
                    } finally {
                        // Reset flag dengan delay ringan
                        Handler(Looper.getMainLooper()).postDelayed({
                            isNavigating = false
                        }, 100)
                    }
                }, 50)
            }
        }
    }

    // ✅ TAMBAHAN: Override onResume untuk fix masalah notifikasi
    override fun onResume() {
        super.onResume()

        if (userRepository.isUserLoggedIn()) {
            Log.d(TAG, "User logged in, ensuring services and FCM token are updated")

            lifecycleScope.launch {
                try {
                    // Delay sedikit untuk memastikan activity fully resumed
                    delay(500)

                    // 1. Refresh FCM token untuk memastikan ter-update
                    FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
                        lifecycleScope.launch {
                            try {
                                userRepository.saveFCMToken(token)
                                Log.d(TAG, "FCM token refreshed on resume")
                            } catch (e: Exception) {
                                Log.e(TAG, "Error refreshing FCM token on resume", e)
                            }
                        }
                    }

                    // 2. Restart AlertMonitorService untuk pickup device baru
                    val context = this@MainActivity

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

                    Log.d(TAG, "AlertMonitorService restarted on resume")

                } catch (e: Exception) {
                    Log.e(TAG, "Error on resume service refresh", e)
                }
            }
        }
    }

    /**
     * Menyiapkan navigasi bawah dengan dukungan tema dan menghindari masalah animasi
     *  Memperbaiki masalah warna bottom navigation di dark mode
     */
    private fun setupBottomNavigation(
        navController: androidx.navigation.NavController,
        menuItems: Array<CbnMenuItem>,
        activeIndex: Int
    ) {
        try {
            // Dapatkan warna tema terlebih dahulu sebelum view ditampilkan
            val typedValue = android.util.TypedValue()
            theme.resolveAttribute(com.google.android.material.R.attr.colorSurface, typedValue, true)
            val colorSurface = typedValue.data
            theme.resolveAttribute(com.google.android.material.R.attr.colorTertiary, typedValue, true)
            val colorTertiary = typedValue.data

            // Terapkan warna yang sesuai tema terlebih dahulu
            binding.navView.apply {
                navBackgroundColor = colorSurface
                fabBackgroundColor = colorTertiary
                navElevation = 8f
                fabElevation = 8f
            }

            // Setelah warna ditetapkan, kemudian atur menu items
            binding.navView.setMenuItems(menuItems, activeIndex)

            // Terakhir, siapkan dengan nav controller
            binding.navView.setupWithNavController(navController)

            // Gunakan post hanya untuk penanganan kesalahan jika diperlukan
            binding.navView.post {
                // Untuk menangani kasus edge jika ada masalah dengan setup
                try {
                    if (binding.navView.getSelectedIndex() != activeIndex) {
                        binding.navView.setMenuItems(menuItems, activeIndex)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error dalam post navigation setup", e)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error menyiapkan tampilan navigasi", e)
            // Fallback: coba setup dengan delay
            Handler(Looper.getMainLooper()).postDelayed({
                try {
                    binding.navView.setMenuItems(menuItems, activeIndex)
                    binding.navView.setupWithNavController(navController)
                } catch (e: Exception) {
                    Log.e(TAG, "Gagal mencoba ulang setup navigasi", e)
                }
            }, 300)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("NAVIGATE_TO_NOTIFICATIONS", false)) {
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        try {
            val currentDestId = findNavController(R.id.nav_host_fragment).currentDestination?.id
            outState.putInt("activeIndex", binding.navView.getSelectedIndex())
            outState.putBoolean("WAS_IN_SETTINGS", currentDestId == R.id.navigation_settings)
        } catch (e: Exception) {
            Log.e(TAG, "Error menyimpan indeks yang dipilih", e)
        }
    }
}