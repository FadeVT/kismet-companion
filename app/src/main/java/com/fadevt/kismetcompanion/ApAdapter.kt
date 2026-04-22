package com.fadevt.kismetcompanion

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.fadevt.kismetcompanion.databinding.ItemApBinding

class ApAdapter(
    private val onLongPress: (KismetAp) -> Unit = {},
) : ListAdapter<KismetAp, ApAdapter.VH>(DIFF) {

    class VH(val binding: ItemApBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemApBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(b)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val ap = getItem(position)
        val ctx = holder.itemView.context
        val b = holder.binding

        holder.itemView.setOnLongClickListener {
            onLongPress(ap)
            true
        }

        b.signalText.text = ap.signalDbm?.toString() ?: "—"
        b.signalText.setTextColor(
            ContextCompat.getColor(ctx, signalColorRes(ap.signalDbm))
        )

        b.ssidText.text = ap.ssid

        val manuf = ap.manuf.takeIf { it.isNotBlank() } ?: "Unknown"
        b.bssidText.text = "${ap.bssid}  •  $manuf"

        val mhz = if (ap.frequencyKhz > 0) " • ${ap.frequencyKhz / 1000} MHz" else ""
        val ch = if (ap.channel.isNotBlank()) "ch ${ap.channel}" else ""
        val crypt = formatCrypt(ap.crypt)
        b.detailText.text = buildString {
            append(ch)
            append(mhz)
            if (crypt.isNotBlank()) {
                if (isNotEmpty()) append("  •  ")
                append(crypt)
            }
        }

        val now = System.currentTimeMillis() / 1000
        val ageSec = (now - ap.lastTime).coerceAtLeast(0)
        b.timeText.text = when {
            ap.lastTime == 0L -> ""
            ageSec < 60 -> "${ageSec}s"
            ageSec < 3600 -> "${ageSec / 60}m"
            else -> "${ageSec / 3600}h"
        }
    }

    private fun signalColorRes(signal: Int?): Int {
        if (signal == null) return R.color.status_neutral
        return when {
            signal >= -60 -> R.color.status_ok
            signal >= -75 -> R.color.signal_medium
            else -> R.color.status_error
        }
    }

    private fun formatCrypt(raw: String): String {
        if (raw.isBlank()) return ""
        return raw.split(Regex("[\\s,]+"))
            .filter { it.isNotBlank() }
            .joinToString("") { "[${it.uppercase()}]" }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<KismetAp>() {
            override fun areItemsTheSame(oldItem: KismetAp, newItem: KismetAp) =
                oldItem.bssid == newItem.bssid

            override fun areContentsTheSame(oldItem: KismetAp, newItem: KismetAp) =
                oldItem == newItem
        }
    }
}
