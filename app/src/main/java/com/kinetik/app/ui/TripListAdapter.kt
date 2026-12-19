package com.kinetik.app.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.kinetik.app.R
import com.kinetik.app.data.TripSummary
import com.kinetik.app.tracking.BatteryTelemetry
import com.kinetik.app.tracking.TrackingService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TripListAdapter(
    private val onClick: (TripSummary) -> Unit
) : RecyclerView.Adapter<TripListAdapter.VH>() {

    private val items = ArrayList<TripSummary>()
    private val dateFmt = SimpleDateFormat("dd MMM · HH:mm", Locale.getDefault())

    fun submit(list: List<TripSummary>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_trip, parent, false)
        return VH(v, onClick)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(items[position], dateFmt)
    }

    override fun getItemCount(): Int = items.size

    class VH(itemView: View, private val onClick: (TripSummary) -> Unit) :
        RecyclerView.ViewHolder(itemView) {
        private val tvTitle: TextView = itemView.findViewById(R.id.tvTripTitle)
        private val tvMeta: TextView = itemView.findViewById(R.id.tvTripMeta)
        private val tvBadge: TextView = itemView.findViewById(R.id.tvTripBadge)

        fun bind(item: TripSummary, dateFmt: SimpleDateFormat) {
            tvTitle.text = item.title
            val dist = TrackingService.formatDistance(item.distanceM)
            val dur = TrackingService.formatDuration(item.durationMs)
            val avg = String.format(Locale.US, "%.1f", item.avgSpeedKmh)
            val max = String.format(Locale.US, "%.1f", item.maxSpeedKmh)
            val batt = BatteryTelemetry.formatCompact(item.batteryStartPct, item.batteryEndPct)
            val battSuffix = if (batt != null) {
                " · ${itemView.context.getString(R.string.label_battery)} $batt"
            } else {
                ""
            }
            tvMeta.text = "$dist · $dur · AVG $avg · MAX $max km/h\n${dateFmt.format(Date(item.startedAtMs))} · ${maxOf(1, item.blobBytes / 1024)} KB$battSuffix"
            tvBadge.visibility = if (item.isSaved) View.VISIBLE else View.GONE
            itemView.setOnClickListener { onClick(item) }
        }
    }
}
