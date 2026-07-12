package com.example.banyuapplication

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.view.animation.AnimationUtils
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.WindowCompat
import com.example.banyuapplication.databinding.SplashBackgroundBinding

class SplashScreen : AppCompatActivity() {

    private lateinit var binding: SplashBackgroundBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Mengatur status bar dan navigation bar menjadi putih
        setWhiteSystemBars()

        // Menggunakan View Binding
        binding = SplashBackgroundBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Mengatur custom font untuk teks BANYU
        val customFont = ResourcesCompat.getFont(this, R.font.super_lobster)
        binding.appNameText.typeface = customFont

        // Animasi untuk logo
        val fadeIn = AnimationUtils.loadAnimation(this, R.anim.fade_in)
        binding.logoImage.startAnimation(fadeIn)

        // Animasi untuk teks nama aplikasi
        val slideUp = AnimationUtils.loadAnimation(this, R.anim.slide_up)
        binding.appNameText.startAnimation(slideUp)

        // Set versi aplikasi
        try {
            val packageInfo = packageManager.getPackageInfo(packageName, 0)
            binding.versionText.text = "Versi ${packageInfo.versionName}"
        } catch (e: Exception) {
            binding.versionText.text = "Versi 1.0"
        }

        // Buat delay sebelum pindah ke MainActivity
        Handler(Looper.getMainLooper()).postDelayed({
            // Intent untuk pindah ke MainActivity
            val intent = Intent(this, MainActivity::class.java)
            startActivity(intent)

            // Animasi transisi
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)

            // Tutup SplashScreen
            finish()
        }, 2500) // Delay 2.5 detik
    }

    private fun setWhiteSystemBars() {
        // Membuat sistem bar menjadi transparan
        window.setFlags(
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        )

        // Menggunakan WindowCompat untuk pengaturan modern
        WindowCompat.setDecorFitsSystemWindows(window, false)

        // Mengatur warna status bar menjadi putih
        window.statusBarColor = ContextCompat.getColor(this, android.R.color.white)

        // Mengatur warna navigation bar menjadi putih
        window.navigationBarColor = ContextCompat.getColor(this, android.R.color.white)

        // Mengatur icon status bar menjadi gelap (karena background putih)
        val windowInsetsController = WindowCompat.getInsetsController(window, window.decorView)
        windowInsetsController.isAppearanceLightStatusBars = true
        windowInsetsController.isAppearanceLightNavigationBars = true
    }
}