package com.example.banyuapplication.data.utils

import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.util.Base64
import android.util.Log
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException

object GoogleSignInDebugger {
    private const val TAG = "GoogleSignInDebugger"

    data class DebugInfo(
        val packageName: String,
        val sha1Fingerprint: String,
        val sha256Fingerprint: String,
        val webClientId: String,
        val currentLocale: String,
        val appSignatures: List<String>,
        val isDebugBuild: Boolean
    )

    fun getDebugInfo(context: Context): DebugInfo {
        return DebugInfo(
            packageName = context.packageName,
            sha1Fingerprint = getSHA1Fingerprint(context),
            sha256Fingerprint = getSHA256Fingerprint(context),
            webClientId = getWebClientId(context),
            currentLocale = getCurrentLocale(context),
            appSignatures = getAllAppSignatures(context),
            isDebugBuild = isDebugBuild(context)
        )
    }

    fun logDebugInfo(context: Context) {
        val debugInfo = getDebugInfo(context)

        Log.d(TAG, "=== GOOGLE SIGN-IN DEBUG INFO ===")
        Log.d(TAG, "Package Name: ${debugInfo.packageName}")
        Log.d(TAG, "SHA-1 Fingerprint: ${debugInfo.sha1Fingerprint}")
        Log.d(TAG, "SHA-256 Fingerprint: ${debugInfo.sha256Fingerprint}")
        Log.d(TAG, "Web Client ID: ${debugInfo.webClientId}")
        Log.d(TAG, "Current Locale: ${debugInfo.currentLocale}")
        Log.d(TAG, "Is Debug Build: ${debugInfo.isDebugBuild}")
        Log.d(TAG, "All App Signatures:")
        debugInfo.appSignatures.forEachIndexed { index, signature ->
            Log.d(TAG, "  Signature $index: $signature")
        }
        Log.d(TAG, "================================")
    }

    private fun getSHA1Fingerprint(context: Context): String {
        return getFingerprint(context, "SHA1")
    }

    private fun getSHA256Fingerprint(context: Context): String {
        return getFingerprint(context, "SHA256")
    }

    private fun getFingerprint(context: Context, algorithm: String): String {
        return try {
            val packageInfo = context.packageManager.getPackageInfo(
                context.packageName,
                PackageManager.GET_SIGNATURES
            )

            if (packageInfo.signatures.isNotEmpty()) {
                val signature = packageInfo.signatures[0]
                val md = MessageDigest.getInstance(algorithm)
                md.update(signature.toByteArray())

                val digest = md.digest()
                val hexString = StringBuilder()

                for (byte in digest) {
                    val hex = Integer.toHexString(0xFF and byte.toInt())
                    if (hex.length == 1) {
                        hexString.append('0')
                    }
                    hexString.append(hex)
                }

                // Format as XX:XX:XX for better readability
                hexString.toString().uppercase().chunked(2).joinToString(":")
            } else {
                "No signatures found"
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error getting $algorithm fingerprint", e)
            "Error: ${e.message}"
        }
    }

    private fun getAllAppSignatures(context: Context): List<String> {
        return try {
            val packageInfo = context.packageManager.getPackageInfo(
                context.packageName,
                PackageManager.GET_SIGNATURES
            )

            packageInfo.signatures.mapIndexed { index, signature ->
                val md5 = getSignatureDigest(signature, "MD5")
                val sha1 = getSignatureDigest(signature, "SHA1")
                val sha256 = getSignatureDigest(signature, "SHA256")

                "Signature $index:\n" +
                        "  MD5: $md5\n" +
                        "  SHA1: $sha1\n" +
                        "  SHA256: $sha256"
            }
        } catch (e: Exception) {
            listOf("Error getting signatures: ${e.message}")
        }
    }

    private fun getSignatureDigest(signature: Signature, algorithm: String): String {
        return try {
            val md = MessageDigest.getInstance(algorithm)
            md.update(signature.toByteArray())
            val digest = md.digest()
            digest.joinToString(":") { "%02X".format(it) }
        } catch (e: Exception) {
            "Error: ${e.message}"
        }
    }

    private fun getWebClientId(context: Context): String {
        return try {
            val resourceId = context.resources.getIdentifier(
                "default_web_client_id",
                "string",
                context.packageName
            )

            if (resourceId != 0) {
                val clientId = context.getString(resourceId)
                // Mask the client ID for security (show only first 10 and last 10 chars)
                if (clientId.length > 20) {
                    "${clientId.take(10)}...${clientId.takeLast(10)}"
                } else {
                    clientId
                }
            } else {
                "NOT FOUND - Check google-services.json"
            }
        } catch (e: Exception) {
            "Error: ${e.message}"
        }
    }

    private fun getCurrentLocale(context: Context): String {
        return try {
            val locale = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                context.resources.configuration.locales[0]
            } else {
                @Suppress("DEPRECATION")
                context.resources.configuration.locale
            }
            "${locale.language}_${locale.country} (${locale.displayName})"
        } catch (e: Exception) {
            "Error: ${e.message}"
        }
    }

    private fun isDebugBuild(context: Context): Boolean {
        return try {
            val applicationInfo = context.applicationInfo
            (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        } catch (e: Exception) {
            false
        }
    }

    // Helper function untuk generate SHA-1 dari command line
    fun getCommandLineInstructions(context: Context): String {
        val isDebug = isDebugBuild(context)

        return if (isDebug) {
            """
            Untuk mendapatkan SHA-1 fingerprint debug:
            
            keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android -keypass android
            
            Atau gunakan Gradle:
            ./gradlew signingReport
            """.trimIndent()
        } else {
            """
            Untuk mendapatkan SHA-1 fingerprint release:
            
            keytool -list -v -keystore your-release-key.keystore -alias your-alias
            
            Ganti 'your-release-key.keystore' dan 'your-alias' dengan nilai yang sesuai.
            """.trimIndent()
        }
    }
}