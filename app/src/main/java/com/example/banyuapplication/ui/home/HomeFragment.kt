package com.example.banyuapplication.ui.home

import android.animation.ValueAnimator
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import androidx.annotation.StringRes
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.banyuapplication.R
import com.example.banyuapplication.data.repository.DeviceRepository
import com.example.banyuapplication.data.utils.DeviceFilterUtils
import com.example.banyuapplication.data.utils.ToastUtil
import com.example.banyuapplication.databinding.FragmentHomeBinding
import com.example.banyuapplication.ui.notification.NotificationViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class HomeFragment : Fragment() {
    private val TAG = "HomeFragment"
    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!

    private val viewModel: HomeViewModel by viewModels()
    private val notificationViewModel: NotificationViewModel by viewModels()
    private lateinit var deviceAdapter: DeviceAdapter
    private var valueAnimator: ValueAnimator? = null

    private var isSwipeRefresh = false
    private var isInitialLoading = true
    private var hasLoadedDataBefore = false
    private var isNavigating = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        setupRecyclerView()
        setupObservers()
        setupListeners()
        setupNotificationBadge()

        // Navigation observer
        findNavController().currentBackStackEntry?.savedStateHandle?.getLiveData<Boolean>("FROM_NOTIFICATION")?.observe(
            viewLifecycleOwner
        ) { fromNotification ->
            if (fromNotification) {
                Log.d(TAG, "Kembali dari notifikasi, memulihkan UI")
                forceRestoreUI()
                findNavController().currentBackStackEntry?.savedStateHandle?.remove<Boolean>("FROM_NOTIFICATION")
            }
        }

        binding.swipeRefreshLayout.setOnRefreshListener {
            Log.d(TAG, "Manual swipe refresh triggered")
            isSwipeRefresh = true
            showShimmerEffect()

            // Force complete refresh
            viewModel.refreshDevices()
        }

        showShimmerEffect()
    }

    private fun getToastContext() = if (isAdded && !isDetached) requireContext() else requireActivity().applicationContext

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

    private fun convertMessageToString(message: HomeViewModel.Message): String {
        return when (message) {
            is HomeViewModel.Message.ResourceString -> {
                if (message.args.isNotEmpty()) {
                    getToastContext().getString(message.resId, *message.args.toTypedArray())
                } else {
                    getToastContext().getString(message.resId)
                }
            }
            is HomeViewModel.Message.PlainString -> message.message
        }
    }

    private fun forceRestoreUI() {
        try {
            if (_binding == null) {
                Log.d(TAG, "Skipping forceRestoreUI because binding is null")
                return
            }

            binding.shimmerHomeContent.stopShimmer()
            binding.shimmerHomeContent.visibility = View.GONE
            binding.layoutActualContent.visibility = View.VISIBLE

            valueAnimator?.cancel()

            val currentAlpha = binding.layoutActualContent.alpha
            if (currentAlpha < 1.0f) {
                valueAnimator = ValueAnimator.ofFloat(currentAlpha, 1.0f).apply {
                    duration = 200
                    interpolator = LinearInterpolator()
                    addUpdateListener { valueAnimator ->
                        if (_binding != null) {
                            val value = valueAnimator.animatedValue as Float
                            binding.layoutActualContent.alpha = value
                        } else {
                            cancel()
                        }
                    }
                    start()
                }
            } else {
                binding.layoutActualContent.alpha = 1.0f
            }

            updateAdapterAndUI()

        } catch (e: Exception) {
            Log.e(TAG, "Error dalam forceRestoreUI: ${e.message}")
            if (_binding != null) {
                binding.layoutActualContent.visibility = View.VISIBLE
                binding.layoutActualContent.alpha = 1.0f
            }
        }
    }

    private fun updateAdapterAndUI() {
        if (::deviceAdapter.isInitialized && deviceAdapter.itemCount > 0) {
            viewLifecycleOwner.lifecycleScope.launch {
                val visibleItems = viewModel.deviceListItems.value
                for (item in visibleItems) {
                    viewModel.refreshDeviceStatusQuiet(item.device.id)
                }
            }
        }
        updateViewBasedOnData()
    }

    private fun updateViewBasedOnData() {
        if (::deviceAdapter.isInitialized) {
            if (deviceAdapter.itemCount > 0) {
                binding.layoutEmptyState.visibility = View.GONE
                binding.recyclerDevices.visibility = View.VISIBLE
            } else if (!viewModel.isLoading.value) {
                binding.layoutEmptyState.visibility = View.VISIBLE
                binding.recyclerDevices.visibility = View.GONE
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewLifecycleOwner.lifecycleScope.launch {
            delay(100)
            forceRestoreUI()
        }
    }

    override fun onResume() {
        super.onResume()
        isSwipeRefresh = false
        checkLoadingStateAfterResume()
        forceRestoreUI()

        //  Force status refresh on resume
        performEnhancedStatusRefresh()

        notificationViewModel.refreshUnreadCount()

        // Debug logging
        viewLifecycleOwner.lifecycleScope.launch {
            delay(500)
            val activeCount = viewModel.activeDevicesCount.value
            val offlineCount = viewModel.offlineDevicesCount.value
            val deviceCount = viewModel.devices.value.size
            val statusCount = viewModel.deviceStatuses.value.size

            Log.d(TAG, "After resume - Devices: $deviceCount, Statuses: $statusCount, Active: $activeCount, Offline: $offlineCount")
        }
    }

    //  Enhanced status refresh on resume
    private fun performEnhancedStatusRefresh() {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                if (::deviceAdapter.isInitialized && deviceAdapter.itemCount > 0) {
                    Log.d(TAG, "Performing enhanced status refresh on resume")

                    // Force complete refresh dari ViewModel
                    viewModel.refreshDevices()
                } else {
                    Log.d(TAG, "No devices found, performing initial load")
                    viewModel.refreshDevices()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error during enhanced status refresh", e)
            }
        }
    }

    private fun checkLoadingStateAfterResume() {
        if (::deviceAdapter.isInitialized && deviceAdapter.itemCount == 0) {
            if (hasLoadedDataBefore) {
                isInitialLoading = true
                showShimmerEffect()

                viewLifecycleOwner.lifecycleScope.launch {
                    delay(10000)
                    if (isInitialLoading && deviceAdapter.itemCount == 0) {
                        isInitialLoading = false
                        hideShimmerEffect()
                        binding.layoutEmptyState.visibility = View.VISIBLE
                        binding.recyclerDevices.visibility = View.GONE
                    }
                }
            } else {
                isInitialLoading = true
                showShimmerEffect()
            }
        }
    }

    private fun setupRecyclerView() {
        deviceAdapter = DeviceAdapter(
            onItemClick = { deviceId ->
                findNavController().navigate(
                    HomeFragmentDirections.actionNavigationHomeToDeviceDetailFragment(deviceId)
                )
            },
            viewModel = viewModel
        )

        binding.recyclerDevices.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = deviceAdapter
        }
    }

    private fun setupObservers() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.isLoggedIn.collect { isLoggedIn ->
                if (!isLoggedIn) {
                    findNavController().navigate(R.id.navigation_profile)
                }
            }
        }

        // Device list observer
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.deviceListItems.collect { items ->
                Log.d(TAG, "Device list items updated: ${items.size} items")

                if (items.isNotEmpty()) {
                    hasLoadedDataBefore = true
                    hideShimmerEffect()
                    binding.layoutEmptyState.visibility = View.GONE
                    binding.recyclerDevices.visibility = View.VISIBLE

                    deviceAdapter.submitList(items) {
                        Log.d(TAG, "Device list submitted to adapter")
                    }

                    if (binding.swipeRefreshLayout.isRefreshing) {
                        binding.swipeRefreshLayout.isRefreshing = false
                        isSwipeRefresh = false
                    }

                    isInitialLoading = false
                    forceRestoreUI()
                } else if (!viewModel.isLoading.value) {
                    hideShimmerEffect()
                    binding.layoutEmptyState.visibility = View.VISIBLE
                    binding.recyclerDevices.visibility = View.GONE
                }
            }
        }

        //  Enhanced device status observer dengan immediate updates
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.deviceStatuses.collect { statusMap ->
                Log.d(TAG, "Device statuses updated: $statusMap")

                if (::deviceAdapter.isInitialized) {
                    // Update each device status individually untuk efficiency
                    statusMap.forEach { (deviceId, status) ->
                        Log.d(TAG, "Updating adapter status for $deviceId: $status")
                        deviceAdapter.updateItemStatus(deviceId, status)
                    }

                    // Also ensure adapter has latest list
                    val currentItems = viewModel.deviceListItems.value
                    if (currentItems.isNotEmpty()) {
                        deviceAdapter.submitList(currentItems)
                    }
                }
            }
        }

        //  Enhanced device counts observer dengan logging
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.activeDevicesCount.collect { count ->
                Log.d(TAG, "Active devices count updated: $count")
                binding.tvActiveDevicesCount.text = count.toString()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.offlineDevicesCount.collect { count ->
                Log.d(TAG, "Offline devices count updated: $count")
                binding.tvAlertsCount.text = count.toString()
            }
        }

        // Loading state observer
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.isLoading.collect { isLoading ->
                if (isLoading) {
                    showShimmerEffect()
                } else {
                    if (binding.swipeRefreshLayout.isRefreshing) {
                        binding.swipeRefreshLayout.isRefreshing = false
                        isSwipeRefresh = false
                    }
                    handleLoadingComplete()
                }
            }
        }

        // Error messages observer
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.error.collect { errorMessage ->
                errorMessage?.let {
                    when (it) {
                        is HomeViewModel.Message.ResourceString -> {
                            if (it.args.isNotEmpty()) {
                                showToast(it.resId, *it.args.toTypedArray())
                            } else {
                                showToast(it.resId)
                            }
                        }
                        is HomeViewModel.Message.PlainString -> {
                            showToast(it.message)
                        }
                    }

                    hideShimmerEffect()

                    if (deviceAdapter.itemCount == 0) {
                        binding.layoutEmptyState.visibility = View.VISIBLE
                        binding.recyclerDevices.visibility = View.GONE
                    }

                    if (binding.swipeRefreshLayout.isRefreshing) {
                        binding.swipeRefreshLayout.isRefreshing = false
                        isSwipeRefresh = false
                    }

                    isInitialLoading = false
                    forceRestoreUI()
                    viewModel.clearError()
                }
            }
        }

        // Success messages observer
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.successMessage.collect { successMessage ->
                successMessage?.let {
                    when (it) {
                        is HomeViewModel.Message.ResourceString -> {
                            if (it.args.isNotEmpty()) {
                                if (it.resId == R.string.filter_applied && it.args.isNotEmpty()) {
                                    val filterNameResId = it.args[0] as? Int ?: R.string.all_devices
                                    val filterName = getToastContext().getString(filterNameResId)
                                    showToast(it.resId, filterName)
                                } else {
                                    showToast(it.resId, *it.args.toTypedArray())
                                }
                            } else {
                                showToast(it.resId)
                            }
                        }
                        is HomeViewModel.Message.PlainString -> {
                            showToast(it.message)
                        }
                    }
                    viewModel.clearSuccessMessage()
                }
            }
        }

        // Current filter observer
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.currentFilter.collect { filterType ->
                updateFilterIndicator(filterType)
            }
        }
    }

    private fun handleLoadingComplete() {
        if (deviceAdapter.itemCount == 0) {
            hideShimmerEffect()
            binding.layoutEmptyState.visibility = View.VISIBLE
            binding.recyclerDevices.visibility = View.GONE
        } else {
            hideShimmerEffect()
            binding.layoutEmptyState.visibility = View.GONE
            binding.recyclerDevices.visibility = View.VISIBLE
        }

        isInitialLoading = false
        forceRestoreUI()
    }

    private fun updateFilterIndicator(filterType: Int) {
        try {
            val color = if (filterType == DeviceFilterUtils.FILTER_ALL)
                requireContext().getColor(R.color.primary)
            else
                requireContext().getColor(R.color.warning_orange)

            binding.btnFilter.setColorFilter(color)
        } catch (e: Exception) {
            Log.e(TAG, "Error updating filter indicator: ${e.message}")
        }
    }

    private fun showShimmerEffect() {
        try {
            binding.layoutActualContent.visibility = View.VISIBLE
            binding.layoutActualContent.alpha = 0.0f
            binding.layoutEmptyState.visibility = View.GONE
            binding.shimmerHomeContent.visibility = View.VISIBLE
            binding.shimmerHomeContent.startShimmer()
        } catch (e: Exception) {
            Log.e(TAG, "Error showing shimmer: ${e.message}")
            binding.layoutActualContent.visibility = View.VISIBLE
            binding.layoutActualContent.alpha = 1.0f
        }
    }

    private fun hideShimmerEffect() {
        try {
            if (_binding == null) {
                Log.d(TAG, "Skipping hideShimmerEffect because binding is null")
                return
            }

            valueAnimator?.cancel()
            binding.shimmerHomeContent.stopShimmer()
            binding.shimmerHomeContent.visibility = View.GONE
            binding.layoutActualContent.visibility = View.VISIBLE

            val currentAlpha = binding.layoutActualContent.alpha

            if (currentAlpha < 1.0f) {
                valueAnimator = ValueAnimator.ofFloat(currentAlpha, 1.0f).apply {
                    duration = 150
                    interpolator = LinearInterpolator()
                    addUpdateListener { animator ->
                        if (_binding != null) {
                            val value = animator.animatedValue as Float
                            binding.layoutActualContent.alpha = value
                        } else {
                            cancel()
                        }
                    }
                    start()
                }
            } else {
                binding.layoutActualContent.alpha = 1.0f
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error hiding shimmer: ${e.message}")

            if (_binding != null) {
                binding.layoutActualContent.visibility = View.VISIBLE
                binding.layoutActualContent.alpha = 1.0f
                binding.shimmerHomeContent.visibility = View.GONE
            }
        }
    }

    private fun setupListeners() {
        binding.btnAddDevice.setOnClickListener {
            isNavigating = true
            findNavController().navigate(R.id.action_navigation_home_to_scanDeviceFragment)
        }

        binding.btnEmptyAddDevice?.setOnClickListener {
            isNavigating = true
            findNavController().navigate(R.id.action_navigation_home_to_scanDeviceFragment)
        }

        binding.ivNotifications.setOnClickListener {
            isNavigating = true
            findNavController().navigate(
                HomeFragmentDirections.actionNavigationHomeToNavigationNotification("")
            )
        }

        binding.btnFilter.setOnClickListener {
            showFilterBottomSheet()
        }
    }

    private fun showFilterBottomSheet() {
        val currentFilter = viewModel.currentFilter.value
        val filterBottomSheet = DeviceFilterBottomSheet.newInstance(currentFilter)

        filterBottomSheet.setFilterSelectedListener { filterType ->
            viewModel.setDeviceFilter(filterType)
            isInitialLoading = false
        }

        filterBottomSheet.show(childFragmentManager, DeviceFilterBottomSheet.TAG)
    }

    private fun setupNotificationBadge() {
        viewLifecycleOwner.lifecycleScope.launch {
            notificationViewModel.unreadCount.collect { count ->
                if (count > 0) {
                    binding.tvNotificationBadge.visibility = View.VISIBLE
                    binding.tvNotificationBadge.text = if (count > 99) "99+" else count.toString()
                } else {
                    binding.tvNotificationBadge.visibility = View.GONE
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        binding.layoutActualContent.alpha = 1.0f
    }

    override fun onDestroyView() {
        valueAnimator?.cancel()
        valueAnimator = null
        super.onDestroyView()
        _binding = null
    }
}