package com.example.banyuapplication.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.cardview.widget.CardView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.banyuapplication.R
import com.example.banyuapplication.model.Notification
import java.util.Date

class NotificationAdapter(
    private val onItemClick: (Notification) -> Unit,
    private val onDismissClick: (Notification) -> Unit,
    private val formatTime: (Date?) -> String
) : ListAdapter<Notification, NotificationAdapter.NotificationViewHolder>(DIFF_CALLBACK) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): NotificationViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_notification, parent, false)
        return NotificationViewHolder(view)
    }

    override fun onBindViewHolder(holder: NotificationViewHolder, position: Int) {
        val notification = getItem(position)
        holder.bind(notification)
    }

    inner class NotificationViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val cardNotification: CardView = itemView.findViewById(R.id.card_notification)
        private val tvDeviceName: TextView = itemView.findViewById(R.id.tv_device_name)
        private val iconContainer: CardView = itemView.findViewById(R.id.icon_container)
        private val ivIcon: ImageView = itemView.findViewById(R.id.iv_notification_icon)
        private val tvTitle: TextView = itemView.findViewById(R.id.tv_notification_title)
        private val tvMessage: TextView = itemView.findViewById(R.id.tv_notification_message)
        private val tvTime: TextView = itemView.findViewById(R.id.tv_notification_time)
        private val btnDismiss: ImageView = itemView.findViewById(R.id.btn_dismiss_notification)

        fun bind(notification: Notification) {
            tvTitle.text = notification.getDisplayTitle(itemView.context)
            tvMessage.text = notification.getDisplayMessage(itemView.context)

            // Format timestamp
            tvTime.text = formatTime(notification.timestamp)

            // Handle device name display
            if (notification.deviceName.isNullOrEmpty()) {
                tvDeviceName.visibility = View.GONE
            } else {
                tvDeviceName.visibility = View.VISIBLE
                tvDeviceName.text = notification.deviceName
            }

            // Set parameter styling
            setParameterStyle(notification)

            // Set click listeners
            itemView.setOnClickListener { onItemClick(notification) }
            btnDismiss.setOnClickListener { onDismissClick(notification) }
        }

        private fun setParameterStyle(notification: Notification) {
            // Tentukan warna berdasarkan parameter dan status read
            val (backgroundColor, iconColor) = when (notification.parameter.lowercase()) {
                "temperature" -> {
                    if (!notification.read) {
                        Pair(R.color.read_bg, R.color.temperature_color)
                    } else {
                        Pair(R.color.gray, R.color.temperature_color)
                    }
                }
                "ph" -> {
                    if (!notification.read) {
                        Pair(R.color.read_bg, R.color.ph_color)
                    } else {
                        Pair(R.color.gray, R.color.ph_color)
                    }
                }
                "tds" -> {
                    if (!notification.read) {
                        Pair(R.color.read_bg, R.color.tds_color)
                    } else {
                        Pair(R.color.gray, R.color.tds_color)
                    }
                }
                else -> Pair(R.color.gray, R.color.primary)
            }

            // Set background kartu
            cardNotification.setCardBackgroundColor(
                ContextCompat.getColor(itemView.context, backgroundColor)
            )

            // ✅ FIXED: Use notification's own method for icon
            ivIcon.setImageResource(notification.getParameterIcon())
            ivIcon.setColorFilter(
                ContextCompat.getColor(itemView.context, iconColor)
            )
        }
    }

    companion object {
        private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<Notification>() {
            override fun areItemsTheSame(oldItem: Notification, newItem: Notification): Boolean {
                return oldItem.id == newItem.id
            }

            override fun areContentsTheSame(oldItem: Notification, newItem: Notification): Boolean {
                // Penting: periksa perubahan status read juga
                return oldItem == newItem && oldItem.read == newItem.read
            }
        }
    }
}