package com.example.banyuapplication.ui.profile

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import com.bumptech.glide.request.RequestOptions
import com.example.banyuapplication.R
import com.example.banyuapplication.data.utils.BatteryOptimizationHelper
import com.example.banyuapplication.data.utils.ServiceHelper
import com.example.banyuapplication.data.utils.ToastUtil
import com.example.banyuapplication.databinding.FragmentProfileBinding
import com.facebook.shimmer.ShimmerFrameLayout
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.auth.api.signin.GoogleSignInStatusCodes
import com.google.android.gms.common.api.ApiException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.util.Locale

class ProfileFragment : Fragment() {
    private val TAG = "ProfileFragment"
    private var _binding: FragmentProfileBinding? = null
    private val binding get() = _binding!!

    private val viewModel: ProfileViewModel by viewModels()
    private lateinit var googleSignInClient: GoogleSignInClient
    private lateinit var shimmerLayout: ShimmerFrameLayout
    private lateinit var swipeRefreshLayout: SwipeRefreshLayout

    // Cache Web Client ID to avoid locale issues
    companion object {
        private var cachedWebClientId: String? = null
    }

    // Helper functions untuk Toast
    private fun getToastContext() = if (isAdded && !isDetached) requireContext() else requireActivity().applicationContext

    private fun showToast(messageResId: Int) {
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

    // Get Web Client ID with English Context to avoid locale issues
    private fun getWebClientIdSafe(): String {
        // Return cached value if already loaded
        if (cachedWebClientId != null) {
            Log.d(TAG, "Using cached Web Client ID")
            return cachedWebClientId!!
        }

        return try {
            Log.d(TAG, "Loading Web Client ID with English context...")

            // Create English context specifically for getting Web Client ID
            val englishConfig = Configuration(requireContext().resources.configuration)
            englishConfig.setLocale(Locale.ENGLISH)

            val englishContext = requireContext().createConfigurationContext(englishConfig)
            val resourceId = englishContext.resources.getIdentifier(
                "default_web_client_id",
                "string",
                requireContext().packageName
            )

            val webClientId = if (resourceId != 0) {
                val id = englishContext.getString(resourceId)
                Log.d(TAG, "Web Client ID loaded from English context: ${id.take(30)}...")

                // Validate format
                if (id.endsWith(".apps.googleusercontent.com")) {
                    id
                } else {
                    Log.w(TAG, "Web Client ID format invalid, using fallback")
                    "1025361924228-k8ft6111cuepca24cd6g9v1cntb5ona3.apps.googleusercontent.com"
                }
            } else {
                Log.w(TAG, "Web Client ID resource not found, using fallback")
                "1025361924228-k8ft6111cuepca24cd6g9v1cntb5ona3.apps.googleusercontent.com"
            }

            // Cache for future use
            cachedWebClientId = webClientId
            Log.d(TAG, "Web Client ID cached successfully")

            webClientId

        } catch (e: Exception) {
            Log.e(TAG, "Error getting Web Client ID with safe method", e)
            // Fallback to hardcoded value
            val fallbackId = "1025361924228-k8ft6111cuepca24cd6g9v1cntb5ona3.apps.googleusercontent.com"
            cachedWebClientId = fallbackId
            fallbackId
        }
    }

    // Launchers
    private val batteryOptimizationLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        Log.d(TAG, "Pengguna kembali dari pengaturan optimasi baterai")
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            Log.d(TAG, "Izin notifikasi diberikan")
        } else {
            Log.d(TAG, "Izin notifikasi ditolak")
            showToast(R.string.notification_permission_required)
        }
    }

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val fineLocationGranted = permissions[android.Manifest.permission.ACCESS_FINE_LOCATION] ?: false
        val coarseLocationGranted = permissions[android.Manifest.permission.ACCESS_COARSE_LOCATION] ?: false

        if (fineLocationGranted || coarseLocationGranted) {
            Log.d(TAG, "Izin lokasi diberikan")
        } else {
            Log.d(TAG, "Izin lokasi ditolak")
            showToast(R.string.location_permission_required)
        }
    }

    private val signInLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val task = GoogleSignIn.getSignedInAccountFromIntent(result.data)
        try {
            val account = task.getResult(ApiException::class.java)
            Log.d(TAG, "Google Sign-In successful for: ${account.email}")
            firebaseAuthWithGoogle(account)
        } catch (e: ApiException) {
            handleSignInError(e)
        }
    }

    private fun handleSignInError(e: ApiException) {
        val errorMessage = when (e.statusCode) {
            GoogleSignInStatusCodes.SIGN_IN_CANCELLED -> getString(R.string.sign_in_cancelled)
            GoogleSignInStatusCodes.NETWORK_ERROR -> getString(R.string.network_error)
            GoogleSignInStatusCodes.SIGN_IN_FAILED -> getString(R.string.sign_in_failed)
            GoogleSignInStatusCodes.INVALID_ACCOUNT -> getString(R.string.invalid_account)
            GoogleSignInStatusCodes.SIGN_IN_REQUIRED -> getString(R.string.sign_in_required)
            GoogleSignInStatusCodes.INTERNAL_ERROR -> getString(R.string.internal_error)
            GoogleSignInStatusCodes.DEVELOPER_ERROR, 10 -> {
                Log.e(TAG, "Developer error detected - configuration issue")
                getString(R.string.developer_error)
            }
            else -> getString(R.string.sign_in_error_code, e.statusCode)
        }
        Log.e(TAG, "Google sign in failed: $errorMessage", e)
        showToast(errorMessage)
    }

    private fun firebaseAuthWithGoogle(account: GoogleSignInAccount) {
        viewModel.signInWithGoogle(account)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentProfileBinding.inflate(inflater, container, false)

        initializeGoogleSignInClient()

        return binding.root
    }

    private fun initializeGoogleSignInClient() {
        try {
            Log.d(TAG, "Initializing Google Sign-In client...")

            // Use locale-safe method to get Web Client ID
            val webClientId = getWebClientIdSafe()

            Log.d(TAG, "Using Web Client ID: ${webClientId.take(30)}...${webClientId.takeLast(15)}")

            val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                .requestIdToken(webClientId)
                .requestEmail()
                .requestProfile()
                .build()

            googleSignInClient = GoogleSignIn.getClient(requireActivity(), gso)
            Log.d(TAG, "Google Sign-In client initialized successfully")

        } catch (e: Exception) {
            Log.e(TAG, "Error initializing Google Sign-In client", e)
            showToast("Error initializing Google Sign-In: ${e.message}")
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        shimmerLayout = binding.shimmerLayoutProfile.root
        swipeRefreshLayout = binding.swipeRefreshLayout
        swipeRefreshLayout.setOnRefreshListener {
            viewModel.refreshData()
        }

        hideJoinedDate()
        showShimmerLoading(true)
        setupObservers()
        setupListeners()

        viewLifecycleOwner.lifecycleScope.launch {
            delay(500)
            checkRequiredPermissions()
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshData()
    }

    private fun checkRequiredPermissions() {
        checkNotificationPermission()
        checkBatteryOptimizations()
        checkLocationPermission()
    }

    private fun checkNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    requireContext(),
                    android.Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                showNotificationExplanationDialog()
            }
        }
    }

    private fun checkLocationPermission() {
        val hasFineLocation = ContextCompat.checkSelfPermission(
            requireContext(),
            android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        val hasCoarseLocation = ContextCompat.checkSelfPermission(
            requireContext(),
            android.Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasFineLocation && !hasCoarseLocation) {
            showLocationExplanationDialog()
        }
    }

    private fun showLocationExplanationDialog() {
        AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.location_permission_title))
            .setMessage(getString(R.string.location_permission_message))
            .setPositiveButton(getString(R.string.allow)) { _, _ ->
                locationPermissionLauncher.launch(
                    arrayOf(
                        android.Manifest.permission.ACCESS_FINE_LOCATION,
                        android.Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            }
            .setNegativeButton(getString(R.string.later)) { _, _ -> }
            .show()
    }

    private fun showNotificationExplanationDialog() {
        AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.notification_permission_title))
            .setMessage(getString(R.string.notification_permission_message))
            .setPositiveButton(getString(R.string.allow)) { _, _ ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            .setNegativeButton(getString(R.string.later)) { _, _ -> }
            .show()
    }

    private fun checkBatteryOptimizations() {
        if (!BatteryOptimizationHelper.isIgnoringBatteryOptimizations(requireContext())) {
            showBatteryOptimizationDialog()
        }
    }

    private fun showBatteryOptimizationDialog() {
        AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.important_battery_settings))
            .setMessage(getString(R.string.battery_optimization_message))
            .setPositiveButton(getString(R.string.allow)) { _, _ ->
                val intent = BatteryOptimizationHelper.getRequestIgnoreBatteryOptimizationIntent(requireContext())
                batteryOptimizationLauncher.launch(intent)
            }
            .setNegativeButton(getString(R.string.later)) { _, _ -> }
            .setCancelable(false)
            .show()
    }

    private fun hideJoinedDate() {
        try {
            binding.tvJoinedDate.visibility = View.GONE
            val joinedDateLayout = view?.findViewById<View>(R.id.layout_joined_date)
            joinedDateLayout?.visibility = View.GONE
        } catch (e: Exception) {
            // Ignore any errors if the view doesn't exist
        }
    }

    private fun setupObservers() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.isLoggedIn.collect { isLoggedIn ->
                updateUI(isLoggedIn)
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.user.collect { user ->
                if (user != null) {
                    binding.tvUserName.text = user.name
                    binding.tvUserEmail.text = user.email

                    if (user.photoUrl.isNotEmpty()) {
                        Glide.with(this@ProfileFragment)
                            .load(user.photoUrl)
                            .apply(RequestOptions()
                                .placeholder(R.drawable.ic_profile)
                                .error(R.drawable.ic_profile))
                            .transition(DrawableTransitionOptions.withCrossFade())
                            .into(binding.ivUserPhoto)
                    } else {
                        binding.ivUserPhoto.setImageResource(R.drawable.ic_profile)
                        try {
                            binding.ivUserPhoto.setBackgroundColor(
                                resources.getColor(R.color.primary, null)
                            )
                        } catch (e: Exception) {
                            Log.e(TAG, "Error setting background color", e)
                        }
                    }
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.deviceCount.collect { count ->
                binding.tvDeviceCountNum.text = count.toString()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.offlineCount.collect { count ->
                binding.tvAlertCount.text = count.toString()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.isLoading.collect { isLoading ->
                binding.progressBar.visibility = if (isLoading && !viewModel.isLoggedIn.value) View.VISIBLE else View.GONE
                binding.btnSignIn.isEnabled = !isLoading

                if (viewModel.isLoggedIn.value) {
                    binding.btnSignOut.isEnabled = !isLoading
                }

                if (!isLoading && viewModel.isLoggedIn.value) {
                    showShimmerLoading(false)
                }

                if (!isLoading) {
                    swipeRefreshLayout.isRefreshing = false
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.error.collect { errorMessage ->
                errorMessage?.let {
                    when (it) {
                        is ProfileViewModel.ErrorMessage.ResourceString -> {
                            if (it.args.isNotEmpty()) {
                                showToast(it.resId, *it.args.toTypedArray())
                            } else {
                                showToast(it.resId)
                            }
                        }
                        is ProfileViewModel.ErrorMessage.PlainString -> {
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
                        is ProfileViewModel.ErrorMessage.ResourceString -> {
                            if (it.args.isNotEmpty()) {
                                showToast(it.resId, *it.args.toTypedArray())
                            } else {
                                showToast(it.resId)
                            }
                        }
                        is ProfileViewModel.ErrorMessage.PlainString -> {
                            showToast(it.message)
                        }
                    }
                    viewModel.clearSuccessMessage()
                }
            }
        }
    }

    private fun showShimmerLoading(show: Boolean) {
        try {
            if (show) {
                shimmerLayout.visibility = View.VISIBLE
                shimmerLayout.startShimmer()
                binding.layoutLoggedIn.visibility = View.INVISIBLE
                binding.layoutLoggedOut.visibility = View.GONE
            } else {
                shimmerLayout.stopShimmer()
                shimmerLayout.visibility = View.GONE
                if (viewModel.isLoggedIn.value) {
                    binding.layoutLoggedIn.visibility = View.VISIBLE
                    binding.layoutLoggedOut.visibility = View.GONE
                } else {
                    binding.layoutLoggedIn.visibility = View.GONE
                    binding.layoutLoggedOut.visibility = View.VISIBLE
                }
            }

            if (!show) {
                swipeRefreshLayout.isRefreshing = false
            }

        } catch (e: Exception) {
            Log.e(TAG, "Error toggling shimmer", e)
        }
    }

    private fun setupListeners() {
        binding.btnSignIn.setOnClickListener {
            signIn()
        }

        binding.btnSignOut.setOnClickListener {
            confirmSignOut()
        }

        try {
            binding.layoutNotifications.visibility = View.GONE
        } catch (e: Exception) {
            // Ignore if the view doesn't exist
        }

        binding.layoutTerms.setOnClickListener {
            val intent = Intent(requireContext(), TermsOfServiceActivity::class.java)
            startActivity(intent)
        }

        binding.layoutPrivacy.setOnClickListener {
            val intent = Intent(requireContext(), PrivacyPolicyActivity::class.java)
            startActivity(intent)
        }
    }

    private fun updateUI(isLoggedIn: Boolean) {
        if (isLoggedIn) {
            binding.layoutLoggedIn.visibility = View.VISIBLE
            binding.layoutLoggedOut.visibility = View.GONE
        } else {
            binding.layoutLoggedIn.visibility = View.GONE
            binding.layoutLoggedOut.visibility = View.VISIBLE
            showShimmerLoading(false)
        }
    }

    private fun signIn() {
        try {
            Log.d(TAG, "Starting Google Sign-In process...")

            val lastSignedInAccount = GoogleSignIn.getLastSignedInAccount(requireContext())
            if (lastSignedInAccount != null) {
                Log.d(TAG, "Found existing Google account, clearing first")

                binding.progressBar.visibility = View.VISIBLE
                binding.btnSignIn.isEnabled = false

                googleSignInClient.revokeAccess().addOnCompleteListener { task ->
                    binding.progressBar.visibility = View.GONE
                    binding.btnSignIn.isEnabled = true

                    if (task.isSuccessful) {
                        Log.d(TAG, "Successfully revoked access, launching fresh sign-in")
                    } else {
                        Log.w(TAG, "Failed to revoke access, but continuing", task.exception)
                    }

                    launchSignIn()
                }
            } else {
                launchSignIn()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error starting sign-in: ${e.message}", e)
            showToast("Error starting sign-in: ${e.message}")
        }
    }

    private fun launchSignIn() {
        val signInIntent = googleSignInClient.signInIntent
        signInLauncher.launch(signInIntent)
    }

    private fun confirmSignOut() {
        AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.sign_out))
            .setMessage(getString(R.string.sign_out_confirmation))
            .setPositiveButton(getString(R.string.yes)) { _, _ ->
                signOut()
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun signOut() {
        showShimmerLoading(true)
        binding.btnSignOut.isEnabled = false

        lifecycleScope.launch {
            try {
                delay(300)

                ServiceHelper.stopAllServices(requireContext())

                try {
                    googleSignInClient.signOut().await()
                    Log.d(TAG, "Google sign out completed")
                } catch (e: Exception) {
                    Log.e(TAG, "Error signing out from Google", e)
                }

                try {
                    FirebaseMessaging.getInstance().deleteToken().await()
                    Log.d(TAG, "FCM token deleted")
                } catch (e: Exception) {
                    Log.e(TAG, "Error deleting FCM token", e)
                }

                FirebaseAuth.getInstance().signOut()
                viewModel.signOut()

                showToast(R.string.signed_out_successfully)
                updateUI(false)

            } catch (e: Exception) {
                Log.e(TAG, "Error during sign out", e)
                showToast("Error signing out: ${e.message}")
            } finally {
                showShimmerLoading(false)
                binding.btnSignOut.isEnabled = true
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        shimmerLayout.stopShimmer()
        _binding = null
    }
}