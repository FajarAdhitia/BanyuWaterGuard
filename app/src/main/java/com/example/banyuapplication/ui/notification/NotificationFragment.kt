package com.example.banyuapplication.ui.notification

import android.content.Context
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.banyuapplication.R
import com.example.banyuapplication.adapter.NotificationAdapter
import com.example.banyuapplication.data.utils.ToastUtil
import com.example.banyuapplication.databinding.FragmentNotificationBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

class NotificationFragment : Fragment() {
    private val TAG = "NotificationFragment"

    private var _binding: FragmentNotificationBinding? = null
    private val binding get() = _binding!!

    private val viewModel: NotificationViewModel by viewModels()
    private lateinit var adapter: NotificationAdapter

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentNotificationBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        setupRecyclerView()
        setupListeners()
        setupObservers()

        // Periksa apakah perlu scroll ke notifikasi tertentu
        arguments?.getString("NOTIFICATION_ID")?.let { notificationId ->
            scrollToNotification(notificationId)
        }
    }

    // Helper function untuk mendapatkan context yang benar untuk Toast
    private fun getToastContext() =
        if (isAdded && !isDetached) requireContext() else requireActivity().applicationContext

    // Helper functions untuk Toast
    private fun showToast(messageResId: Int) {
        if (isAdded && !isDetached) {
            ToastUtil.show(getToastContext(), messageResId)
        }
    }

    private fun showToast(messageResId: Int, vararg args: Any) {
        if (isAdded && !isDetached) {
            ToastUtil.show(getToastContext(), messageResId, *args)
        }
    }

    private fun showToast(message: String) {
        if (isAdded && !isDetached) {
            ToastUtil.show(getToastContext(), message)
        }
    }

    private fun setupRecyclerView() {
        adapter = NotificationAdapter(
            onItemClick = { notification ->
                // Tampilkan dialog detail
                showNotificationDetailDialog(notification)

                // Tandai notifikasi sebagai sudah dibaca
                if (!notification.read) {
                    viewModel.markAsRead(notification.id)
                }
            },
            onDismissClick = { notification ->
                viewModel.dismissNotification(notification.id)
            },
            formatTime = { date ->
                // Menggunakan fungsi formatDate dari ViewModel yang sudah mendukung lokalisasi
                viewModel.formatDate(date)
            }
        )

        binding.recyclerNotifications.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = this@NotificationFragment.adapter
        }
    }

    private fun setupListeners() {
        // Tombol kembali
        binding.btnBack.setOnClickListener {
            // Set flag pada savedStateHandle sebelum navigasi
            findNavController().previousBackStackEntry?.savedStateHandle?.set("FROM_NOTIFICATION", true)

            // Log untuk debugging
            Log.d(TAG, "Kembali ke fragment sebelumnya dengan flag FROM_NOTIFICATION")

            // Navigasi kembali
            findNavController().navigateUp()
        }

        // Tombol tandai semua dibaca
        binding.btnMarkAllRead.setOnClickListener {
            viewModel.markAllAsRead()
        }

        // Pull to refresh
        binding.swipeRefreshLayout.setOnRefreshListener {
            viewModel.loadNotifications()
        }
    }

    private fun setupObservers() {
        // Observer untuk daftar notifikasi
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.notifications.collect { notifications ->
                adapter.submitList(notifications)

                // Update empty state
                if (notifications.isEmpty()) {
                    binding.layoutEmptyState.visibility = View.VISIBLE
                    binding.recyclerNotifications.visibility = View.GONE
                } else {
                    binding.layoutEmptyState.visibility = View.GONE
                    binding.recyclerNotifications.visibility = View.VISIBLE
                }
            }
        }

        // Observer untuk loading state
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.isLoading.collect { isLoading ->
                binding.progressBar.visibility = if (isLoading) View.VISIBLE else View.GONE
                binding.swipeRefreshLayout.isRefreshing = isLoading
            }
        }

        // Observer untuk error messages
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.error.collect { errorMessage ->
                errorMessage?.let {
                    when (it) {
                        is NotificationViewModel.ErrorMessage.ResourceString -> {
                            if (it.args.isNotEmpty()) {
                                showToast(it.resId, *it.args.toTypedArray())
                            } else {
                                showToast(it.resId)
                            }
                        }
                        is NotificationViewModel.ErrorMessage.PlainString -> {
                            showToast(it.message)
                        }
                    }
                    viewModel.clearError()
                }
            }
        }

        // Observer untuk success messages
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.successMessage.collect { successMessage ->
                successMessage?.let {
                    when (it) {
                        is NotificationViewModel.ErrorMessage.ResourceString -> {
                            if (it.args.isNotEmpty()) {
                                showToast(it.resId, *it.args.toTypedArray())
                            } else {
                                showToast(it.resId)
                            }
                        }
                        is NotificationViewModel.ErrorMessage.PlainString -> {
                            showToast(it.message)
                        }
                    }
                    viewModel.clearSuccessMessage()
                }
            }
        }
    }

    private fun scrollToNotification(notificationId: String) {
        Log.d(TAG, "Scrolling to notification $notificationId")

        // Tunggu sampai recyclerview loaded dengan data
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.notifications.collect { notifications ->
                if (notifications.isNotEmpty()) {
                    val position = notifications.indexOfFirst { it.id == notificationId }
                    if (position != -1) {
                        // Scroll ke posisi notifikasi
                        binding.recyclerNotifications.smoothScrollToPosition(position)

                        // Tandai notifikasi sebagai sudah dibaca
                        viewModel.markAsRead(notificationId)

                        // Hanya perlu sekali
                        return@collect
                    }
                }
            }
        }
    }

    private fun showNotificationDetailDialog(notification: com.example.banyuapplication.model.Notification) {
        val inflater = LayoutInflater.from(requireContext())
        val view = inflater.inflate(R.layout.dialog_notification_detail, null, false)

        // Views
        val ivIcon = view.findViewById<ImageView>(R.id.iv_detail_icon)
        val tvTitle = view.findViewById<TextView>(R.id.tv_detail_title)
        val tvDevice = view.findViewById<TextView>(R.id.tv_detail_device)
        val tvTime = view.findViewById<TextView>(R.id.tv_detail_time)
        val tvCurrentValue = view.findViewById<TextView>(R.id.tv_detail_current_value)
        val tvStatus = view.findViewById<TextView>(R.id.tv_detail_status)
        val tvSafeRange = view.findViewById<TextView>(R.id.tv_detail_safe_range)
        val tvExplanation = view.findViewById<TextView>(R.id.tv_detail_explanation)

        // Icon & title
        ivIcon.setImageResource(notification.getParameterIcon())
        tvTitle.text = notification.getDisplayTitle(requireContext())

        // Device name
        if (notification.deviceName.isNullOrEmpty()) {
            tvDevice.visibility = View.GONE
        } else {
            tvDevice.visibility = View.VISIBLE
            tvDevice.text = notification.deviceName
        }

        // Time
        tvTime.text = viewModel.formatDate(notification.timestamp)

        // Current Value
        val formattedCurrent = notification.getFormattedValue(requireContext())
        tvCurrentValue.text = formattedCurrent

        // Status
        val statusText = notification.getStatusText(requireContext())
        tvStatus.text = statusText

        val (minVal, maxVal, unit) = when (notification.parameter.lowercase()) {
            "tds" -> Triple(0f, 400f, "ppm")
            "temperature" -> Triple(notification.minThreshold, notification.maxThreshold, "°C")
            "ph" -> Triple(notification.minThreshold, notification.maxThreshold, "")
            else -> Triple(notification.minThreshold, notification.maxThreshold, "")
        }

        val minStr = if (unit == "ppm") minVal.toInt().toString() else trimFloat(minVal)
        val maxStr = if (unit == "ppm") maxVal.toInt().toString() else trimFloat(maxVal)
        val safeRange = if (unit.isBlank()) "$minStr – $maxStr" else "$minStr – $maxStr $unit"
        tvSafeRange.text = safeRange

        // Explanation
        tvExplanation.text = buildExplanation(
            parameter = notification.parameter,
            formattedValue = formattedCurrent,
            min = minVal,
            max = maxVal,
            context = requireContext()
        )

        MaterialAlertDialogBuilder(requireContext())
            .setView(view)
            .setCancelable(true)
            .setPositiveButton(getString(R.string.close)) { d, _ -> d.dismiss() }
            .create()
            .show()
    }


    private fun trimFloat(v: Float): String {
        // 26.0 -> "26" ; 7.25 -> "7.25"
        return if (v % 1f == 0f) v.toInt().toString() else v.toString()
    }

    /**
     * Build explanation dengan input nilai yang sudah diformat (string),
     * agar tampilan Explanation konsisten dengan Current Value.
     */
    private fun buildExplanation(
        parameter: String,
        formattedValue: String,   // contoh: "8.5", "28.3 °C", "600 ppm"
        min: Float,
        max: Float,
        context: Context
    ): String {
        val p = parameter.lowercase()
        val (unit, lowHint, highHint, normalHint) = when (p) {
            "temperature" -> Quad(
                "°C",
                context.getString(R.string.explain_temp_low),
                context.getString(R.string.explain_temp_high),
                context.getString(R.string.explain_temp_normal)
            )
            "ph" -> Quad(
                "",
                context.getString(R.string.explain_ph_low),
                context.getString(R.string.explain_ph_high),
                context.getString(R.string.explain_ph_normal)
            )
            "tds" -> Quad(
                "ppm",
                context.getString(R.string.explain_tds_low),
                context.getString(R.string.explain_tds_high),
                context.getString(R.string.explain_tds_normal)
            )
            else -> Quad(
                "",
                context.getString(R.string.explain_generic_low, parameter),
                context.getString(R.string.explain_generic_high, parameter),
                context.getString(R.string.explain_generic_normal, parameter)
            )
        }

        // Format batas min/max konsisten (pH/temperature desimal seperlunya, TDS integer)
        val minStrRaw = if (p == "tds") min.toInt().toString() else trimFloat(min)
        val maxStrRaw = if (p == "tds") max.toInt().toString() else trimFloat(max)
        val minShow = if (unit.isBlank()) minStrRaw else "$minStrRaw $unit"
        val maxShow = if (unit.isBlank()) maxStrRaw else "$maxStrRaw $unit"

        // Ambil angka dari formattedValue (buang unit/simbol), untuk pembanding logika
        val valueNum = try {
            formattedValue.replace("[^0-9+\\-.,]".toRegex(), "")
                .replace(",", ".").toFloat()
        } catch (_: Exception) { Float.NaN }

        return when {
            !valueNum.isNaN() && valueNum < min ->
                context.getString(R.string.detail_explain_low_format, formattedValue, minShow, lowHint)
            !valueNum.isNaN() && valueNum > max ->
                context.getString(R.string.detail_explain_high_format, formattedValue, maxShow, highHint)
            else ->
                context.getString(R.string.detail_explain_normal_format, formattedValue, minShow, maxShow, normalHint)
        }
    }

    // Helper 4-tuple simpel
    data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
