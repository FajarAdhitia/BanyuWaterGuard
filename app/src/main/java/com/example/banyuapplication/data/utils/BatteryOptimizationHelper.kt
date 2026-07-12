package com.example.banyuapplication.data.utils

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log

class BatteryOptimizationHelper {
    companion object {
        private const val TAG = "BatteryOptimization"

        /**
         * Checks if the app is ignoring battery optimizations
         */
        fun isIgnoringBatteryOptimizations(context: Context): Boolean {
            val packageName = context.packageName
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            return powerManager.isIgnoringBatteryOptimizations(packageName)
        }

        /**
         * Creates an intent to request battery optimization exception
         */
        fun getRequestIgnoreBatteryOptimizationIntent(context: Context): Intent {
            val packageName = context.packageName
            return Intent().apply {
                action = Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
                data = Uri.parse("package:$packageName")
            }
        }

        /**
         * Checks and handles various device manufacturer-specific battery optimization settings
         * Returns true if a specific intent was launched
         */
        fun handleManufacturerSpecificSettings(context: Context): Boolean {
            val manufacturer = Build.MANUFACTURER.lowercase()

            try {
                when {
                    // Xiaomi/Redmi/MIUI devices
                    manufacturer.contains("xiaomi") || Build.BRAND.lowercase().contains("redmi") -> {
                        val intent = Intent().apply {
                            component = android.content.ComponentName(
                                "com.miui.powerkeeper",
                                "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"
                            )
                            putExtra("package_name", context.packageName)
                            putExtra("package_label", context.applicationInfo.loadLabel(context.packageManager))
                        }
                        context.startActivity(intent)
                        return true
                    }

                    // Huawei devices
                    manufacturer.contains("huawei") || manufacturer.contains("honor") -> {
                        val intent = Intent().apply {
                            component = android.content.ComponentName(
                                "com.huawei.systemmanager",
                                "com.huawei.systemmanager.optimize.process.ProtectActivity"
                            )
                        }
                        context.startActivity(intent)
                        return true
                    }

                    // Samsung devices
                    manufacturer.contains("samsung") -> {
                        val intent = Intent().apply {
                            component = android.content.ComponentName(
                                "com.samsung.android.lool",
                                "com.samsung.android.sm.ui.battery.BatteryActivity"
                            )
                        }
                        context.startActivity(intent)
                        return true
                    }

                    // OPPO devices
                    manufacturer.contains("oppo") || manufacturer.contains("realme") -> {
                        val intent = Intent().apply {
                            component = android.content.ComponentName(
                                "com.coloros.safecenter",
                                "com.coloros.safecenter.permission.startup.StartupAppListActivity"
                            )
                        }
                        context.startActivity(intent)
                        return true
                    }

                    // Vivo devices
                    manufacturer.contains("vivo") -> {
                        val intent = Intent().apply {
                            component = android.content.ComponentName(
                                "com.iqoo.secure",
                                "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"
                            )
                        }
                        context.startActivity(intent)
                        return true
                    }

                    // OnePlus devices
                    manufacturer.contains("oneplus") -> {
                        val intent = Intent().apply {
                            component = android.content.ComponentName(
                                "com.oneplus.security",
                                "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"
                            )
                        }
                        context.startActivity(intent)
                        return true
                    }

                    // Fall back to standard battery optimization settings
                    else -> return false
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error launching manufacturer-specific settings", e)
                return false
            }
        }
    }
}