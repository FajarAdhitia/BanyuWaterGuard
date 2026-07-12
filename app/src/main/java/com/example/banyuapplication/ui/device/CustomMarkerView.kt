package com.example.banyuapplication.ui.device

import android.content.Context
import android.widget.TextView
import com.example.banyuapplication.R
import com.github.mikephil.charting.components.MarkerView
import com.github.mikephil.charting.data.Entry
import com.github.mikephil.charting.highlight.Highlight
import com.github.mikephil.charting.utils.MPPointF
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CustomMarkerView(context: Context, layoutResource: Int) : MarkerView(context, layoutResource) {
    private val tvDate: TextView = findViewById(R.id.tv_marker_date)
    private val tvValue: TextView = findViewById(R.id.tv_marker_value)
    private val dateFormat = SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault())

    // This method is called every time the MarkerView is redrawn
    override fun refreshContent(entry: Entry, highlight: Highlight) {
        // Get the original timestamp from the entry's data property
        val timestamp = entry.data as? Long

        if (timestamp != null) {
            // Use the actual timestamp stored in the entry
            tvDate.text = dateFormat.format(Date(timestamp))
        } else {
            // Default formatting if timestamp isn't available
            tvDate.text = "Data point"
        }

        // Format value based on dataset
        val dataSetIndex = highlight.dataSetIndex
        when (dataSetIndex) {
            0 -> tvValue.text = String.format("%.1f°C", entry.y) // Temperature
            1 -> tvValue.text = String.format("pH: %.1f", entry.y) // pH
            2 -> tvValue.text = String.format("%d ppm", entry.y.toInt()) // TDS
        }

        super.refreshContent(entry, highlight)
    }

    override fun getOffset(): MPPointF {
        // Center the marker on top of the highlighted value
        return MPPointF((-(width / 2)).toFloat(), (-height - 10).toFloat())
    }
}