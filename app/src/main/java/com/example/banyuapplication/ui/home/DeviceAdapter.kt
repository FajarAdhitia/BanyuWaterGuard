package com.example.banyuapplication.ui.home

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.banyuapplication.R
import com.example.banyuapplication.model.Device
import com.example.banyuapplication.model.SensorData
import com.example.banyuapplication.databinding.ItemDeviceBinding

data class DeviceListItem(
    val device: Device,
    val sensorData: SensorData? = null,
    val connectionStatus: HomeViewModel.ConnectionStatus = HomeViewModel.ConnectionStatus.OFFLINE
)

class DeviceAdapter(
    private val onItemClick: (String) -> Unit,
    private val viewModel: HomeViewModel
) : ListAdapter<DeviceListItem, DeviceAdapter.DeviceViewHolder>(DeviceDiffCallback()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DeviceViewHolder {
        val binding = ItemDeviceBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return DeviceViewHolder(binding, onItemClick, viewModel)
    }

    override fun onBindViewHolder(holder: DeviceViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    //  Enhanced updateItemStatus dengan error handling
    fun updateItemStatus(deviceId: String, newStatus: HomeViewModel.ConnectionStatus) {
        try {
            val currentList = currentList.toMutableList()
            val index = currentList.indexOfFirst { it.device.id == deviceId }

            if (index != -1) {
                val updatedItem = currentList[index].copy(connectionStatus = newStatus)
                currentList[index] = updatedItem

                // Use payload untuk efficient update
                notifyItemChanged(index, "STATUS_ONLY")
            }
        } catch (e: Exception) {
            android.util.Log.e("DeviceAdapter", "Error updating item status for $deviceId", e)
        }
    }

    override fun onBindViewHolder(holder: DeviceViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) {
            super.onBindViewHolder(holder, position, payloads)
        } else {
            val item = getItem(position)
            val payload = payloads.firstOrNull() as? String

            when (payload) {
                "STATUS_ONLY" -> {
                    holder.updateStatusOnly(item.connectionStatus)
                }
                else -> {
                    holder.bind(item)
                }
            }
        }
    }

    class DeviceViewHolder(
        private val binding: ItemDeviceBinding,
        private val onItemClick: (String) -> Unit,
        private val viewModel: HomeViewModel
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: DeviceListItem) {
            val device = item.device
            val sensorData = item.sensorData
            val connectionStatus = item.connectionStatus

            binding.tvDeviceName.text = device.deviceName
            binding.tvLocation.text = device.location

            bindConnectionStatus(connectionStatus)
            bindSensorData(sensorData)

            binding.root.setOnClickListener {
                onItemClick(device.id)
            }
        }

        fun updateStatusOnly(status: HomeViewModel.ConnectionStatus) {
            bindConnectionStatus(status)
        }

        // Remove opacity effect completely
        private fun bindConnectionStatus(status: HomeViewModel.ConnectionStatus) {
            val statusColor = when (status) {
                HomeViewModel.ConnectionStatus.ONLINE -> R.color.online_green
                HomeViewModel.ConnectionStatus.OFFLINE -> R.color.offline_red
                HomeViewModel.ConnectionStatus.AP_MODE -> R.color.warning_orange
                HomeViewModel.ConnectionStatus.NO_WIFI -> R.color.warning_yellow
            }

            val color = ContextCompat.getColor(binding.root.context, statusColor)

            // Update status indicator
            binding.viewStatusIndicator.background.setTint(color)

            //  Always keep full opacity - no dimming
            binding.root.alpha = 1.0f
        }

        private fun bindSensorData(sensorData: SensorData?) {
            if (sensorData != null) {
                binding.tvTemperature.text = String.format("%.1f°C", sensorData.temperature)

                if (sensorData.pH != null) {
                    binding.tvPh.text = String.format("%.1f", sensorData.pH)
                } else {
                    binding.tvPh.text = "--"
                }

                if (sensorData.tds != null) {
                    binding.tvTds.text = String.format("%d", sensorData.tds)
                } else {
                    binding.tvTds.text = "--"
                }

                val timeMessage = viewModel.getUpdateTimeMessage(sensorData.timestamp)
                val timeText = convertMessageToString(timeMessage)
                binding.tvLastUpdated.text = binding.root.context.getString(
                    R.string.last_updated_format,
                    timeText
                )
            } else {
                binding.tvTemperature.text = "--°C"
                binding.tvPh.text = "--"
                binding.tvTds.text = "--"
                binding.tvLastUpdated.text = binding.root.context.getString(R.string.no_data_available)
            }
        }

        private fun convertMessageToString(message: HomeViewModel.Message): String {
            return when (message) {
                is HomeViewModel.Message.ResourceString -> {
                    if (message.args.isNotEmpty()) {
                        binding.root.context.getString(message.resId, *message.args.toTypedArray())
                    } else {
                        binding.root.context.getString(message.resId)
                    }
                }
                is HomeViewModel.Message.PlainString -> message.message
            }
        }
    }

    class DeviceDiffCallback : DiffUtil.ItemCallback<DeviceListItem>() {
        override fun areItemsTheSame(oldItem: DeviceListItem, newItem: DeviceListItem): Boolean {
            return oldItem.device.id == newItem.device.id
        }

        override fun areContentsTheSame(oldItem: DeviceListItem, newItem: DeviceListItem): Boolean {
            return oldItem.device.deviceName == newItem.device.deviceName &&
                    oldItem.device.location == newItem.device.location &&
                    oldItem.device.isOnline == newItem.device.isOnline &&
                    oldItem.connectionStatus == newItem.connectionStatus &&
                    oldItem.sensorData?.temperature == newItem.sensorData?.temperature &&
                    oldItem.sensorData?.pH == newItem.sensorData?.pH &&
                    oldItem.sensorData?.tds == newItem.sensorData?.tds &&
                    oldItem.sensorData?.timestamp == newItem.sensorData?.timestamp
        }

        override fun getChangePayload(oldItem: DeviceListItem, newItem: DeviceListItem): Any? {
            if (oldItem.connectionStatus != newItem.connectionStatus &&
                oldItem.device == newItem.device &&
                oldItem.sensorData == newItem.sensorData) {
                return "STATUS_ONLY"
            }
            return null
        }
    }
}