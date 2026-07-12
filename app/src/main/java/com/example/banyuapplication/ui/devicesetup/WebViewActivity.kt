package com.example.banyuapplication.ui.devicesetup

import android.os.Bundle
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import com.example.banyuapplication.R
import com.example.banyuapplication.data.utils.ToastUtil
import com.example.banyuapplication.databinding.ActivityWebViewBinding

class WebViewActivity : AppCompatActivity() {
    private var _binding: ActivityWebViewBinding? = null
    private val binding get() = _binding!!

    private var currentUrl: String? = null
    private var ipAddress: String? = null

    companion object {
        const val EXTRA_IP_ADDRESS = "IP_ADDRESS"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Initialize view binding for activity
        _binding = ActivityWebViewBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Get IP address from intent extras instead of navigation args
        ipAddress = intent.getStringExtra(EXTRA_IP_ADDRESS)
        if (ipAddress.isNullOrEmpty()) {
            showToast(R.string.invalid_ip_address)
            finish()
            return
        }

        setupSwipeRefresh()
        setupWebView()

        binding.btnBack.setOnClickListener {
            finish()
        }
    }

    // Helper function for getting the appropriate context for Toast
    private fun getToastContext() = this

    // Helper functions for Toast
    private fun showToast(@StringRes messageResId: Int) {
        ToastUtil.show(getToastContext(), messageResId)
    }

    private fun showToast(@StringRes messageResId: Int, vararg args: Any) {
        ToastUtil.show(getToastContext(), messageResId, *args)
    }

    private fun showToast(message: String) {
        ToastUtil.show(getToastContext(), message)
    }

    private fun setupSwipeRefresh() {
        binding.swipeRefresh.setOnRefreshListener {
            // Reload current page when user swipes down
            if (currentUrl != null) {
                binding.webView.loadUrl(currentUrl!!)
            } else {
                // If no URL is set yet, load the initial URL
                loadInitialUrl()
            }
        }

        // Customize the loading indicator colors
        binding.swipeRefresh.setColorSchemeResources(
            android.R.color.holo_blue_bright,
            android.R.color.holo_green_light,
            android.R.color.holo_orange_light,
            android.R.color.holo_red_light
        )
    }

    private fun setupWebView() {
        binding.webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
        }

        binding.webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                // Store current URL
                currentUrl = url
                // Show loading indicator
                binding.progressBar.visibility = View.VISIBLE
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)

                // Hide loading indicators
                binding.progressBar.visibility = View.GONE
                binding.swipeRefresh.isRefreshing = false

                // Handle different completion scenarios based on URL patterns
                when {
                    // WiFi configuration success (from ESP32 save-wifi endpoint)
                    url?.contains("save-wifi") == true -> {
                        showToast(R.string.configuring_wifi)
                        // Don't navigate immediately, wait for ESP32 to handle the connection
                    }

                    // Device restart confirmation
                    url?.contains("restart-device") == true -> {
                        showToast(R.string.device_restarting)
                        // Wait 3 seconds then finish activity
                        binding.root.postDelayed({
                            showToast(R.string.returning_to_device_details)
                            finish() // Use finish() instead of popBackStack()
                        }, 3000)
                    }

                    // Connected to WiFi status page
                    url?.contains("wifi-status") == true -> {
                        // This is handled by ESP32 JavaScript, no action needed
                    }

                    // Back to main setup page (could mean error or timeout)
                    url == "http://${ipAddress}/" && currentUrl?.contains("save-wifi") == true -> {
                        showToast(R.string.configuration_may_have_failed)
                    }
                }
            }

            override fun onReceivedError(
                view: WebView?,
                errorCode: Int,
                description: String?,
                failingUrl: String?
            ) {
                super.onReceivedError(view, errorCode, description, failingUrl)

                // Hide loading indicators
                binding.progressBar.visibility = View.GONE
                binding.swipeRefresh.isRefreshing = false

                // Handle different types of errors
                when {
                    // Connection timeout or host lookup failure
                    errorCode == ERROR_TIMEOUT || errorCode == ERROR_HOST_LOOKUP -> {
                        // This might mean the device has successfully connected and is no longer in AP mode
                        if (failingUrl?.contains("restart-device") == true ||
                            failingUrl?.contains("wifi-status") == true) {
                            showToast(R.string.device_connected_to_wifi)
                            binding.root.postDelayed({
                                finish()
                            }, 2000)
                        } else {
                            showToast(R.string.connection_timeout)
                            binding.root.postDelayed({
                                finish()
                            }, 2000)
                        }
                    }

                    // Generic error
                    else -> {
                        showToast(R.string.webview_load_error, description ?: getString(R.string.unknown_error))
                    }
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                super.onReceivedHttpError(view, request, errorResponse)

                // Hide loading indicators
                binding.progressBar.visibility = View.GONE
                binding.swipeRefresh.isRefreshing = false

                // Log the error for debugging
                val statusCode = errorResponse?.statusCode ?: 0
                val reasonPhrase = errorResponse?.reasonPhrase ?: getString(R.string.unknown)

                when (statusCode) {
                    404 -> {
                        // No action needed for 404
                    }
                    500 -> {
                        showToast(R.string.server_error_500)
                        // Navigate back after server error, device might be restarting
                        binding.root.postDelayed({
                            finish()
                        }, 3000)
                    }
                    else -> {
                        showToast(R.string.http_error, statusCode, reasonPhrase)
                    }
                }
            }
        }

        // Load the initial URL
        loadInitialUrl()
    }

    private fun loadInitialUrl() {
        val url = "http://$ipAddress/"
        currentUrl = url
        binding.webView.loadUrl(url)
        binding.progressBar.visibility = View.VISIBLE

        // Show initial toast
        showToast(R.string.connecting_to_device, ipAddress ?: "")
    }

    // Handle back button press in WebView - different from Fragment
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (binding.webView.canGoBack()) {
            binding.webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onResume() {
        super.onResume()
        binding.webView.onResume()
    }

    override fun onPause() {
        super.onPause()
        binding.webView.onPause()
    }

    override fun onDestroy() {
        // Clean up WebView properly
        binding.webView.apply {
            stopLoading()
            // Set empty WebViewClient instead of null to avoid crashes
            webViewClient = object : WebViewClient() {}
            clearHistory()
            clearCache(true)
            destroy()
        }

        _binding = null
        super.onDestroy()
    }
}