package com.example.banyuapplication.ui.home

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.RadioButton
import com.example.banyuapplication.data.utils.DeviceFilterUtils
import com.example.banyuapplication.databinding.BottomSheetFilterBinding
import com.google.android.material.bottomsheet.BottomSheetDialogFragment

class DeviceFilterBottomSheet : BottomSheetDialogFragment() {

    private var _binding: BottomSheetFilterBinding? = null
    private val binding get() = _binding!!

    private var onFilterSelected: ((filterType: Int) -> Unit)? = null
    private var initialFilterType: Int = DeviceFilterUtils.FILTER_ALL

    fun setFilterSelectedListener(listener: (filterType: Int) -> Unit) {
        onFilterSelected = listener
    }

    fun setInitialFilterType(filterType: Int) {
        initialFilterType = filterType
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetFilterBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // Set initial filter selection
        val selectedRadioButton = when (initialFilterType) {
            DeviceFilterUtils.FILTER_ONLINE -> binding.radioOnline
            DeviceFilterUtils.FILTER_OFFLINE -> binding.radioOffline
            else -> binding.radioAll
        }
        selectedRadioButton.isChecked = true

        // Close button click
        binding.btnCloseFilter.setOnClickListener {
            dismiss()
        }

        // Apply filter button click
        binding.btnApplyFilter.setOnClickListener {
            val selectedFilter = when (binding.radioGroupFilter.checkedRadioButtonId) {
                binding.radioOnline.id -> DeviceFilterUtils.FILTER_ONLINE
                binding.radioOffline.id -> DeviceFilterUtils.FILTER_OFFLINE
                else -> DeviceFilterUtils.FILTER_ALL
            }

            onFilterSelected?.invoke(selectedFilter)
            dismiss()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val TAG = "DeviceFilterBottomSheet"

        fun newInstance(currentFilter: Int): DeviceFilterBottomSheet {
            return DeviceFilterBottomSheet().apply {
                setInitialFilterType(currentFilter)
            }
        }
    }
}