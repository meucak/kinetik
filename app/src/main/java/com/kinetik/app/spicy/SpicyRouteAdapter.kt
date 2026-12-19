package com.kinetik.app.spicy

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.kinetik.app.R
import com.kinetik.app.tracking.TrackingService

class SpicyRouteAdapter(
    private val onStart: (SpicyRoutePlan) -> Unit,
    private val onOpen: (SpicyRoutePlan) -> Unit,
    private val onDelete: (SpicyRoutePlan) -> Unit
) : RecyclerView.Adapter<SpicyRouteAdapter.VH>() {

    private var items: List<SpicyRoutePlan> = emptyList()

    fun submit(list: List<SpicyRoutePlan>) {
        items = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_spicy_route, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class VH(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvName: TextView = itemView.findViewById(R.id.tvSpicyItemName)
        private val tvMode: TextView = itemView.findViewById(R.id.tvSpicyItemMode)
        private val tvMeta: TextView = itemView.findViewById(R.id.tvSpicyItemMeta)
        private val btnStart: Button = itemView.findViewById(R.id.btnSpicyItemStart)
        private val btnOpen: Button = itemView.findViewById(R.id.btnSpicyItemOpen)
        private val btnDelete: Button = itemView.findViewById(R.id.btnSpicyItemDelete)

        fun bind(plan: SpicyRoutePlan) {
            val ctx = itemView.context
            tvName.text = plan.name
            tvMode.text = ctx.getString(
                if (plan.travelMode == SpicyTravelMode.BIKE) R.string.spicy_mode_bike else R.string.spicy_mode_walk
            )
            val distStr = TrackingService.formatDistance(plan.distanceM)
            val etaStr = TrackingService.formatDuration(plan.estimatedDurationSec * 1000L)
            val runsStr = ctx.getString(R.string.spicy_run_count, plan.runCount)
            tvMeta.text = "$distStr · $etaStr · ${plan.similarityPct}% · $runsStr"

            btnStart.setOnClickListener { onStart(plan) }
            btnOpen.setOnClickListener { onOpen(plan) }
            btnDelete.setOnClickListener { onDelete(plan) }
        }
    }
}
