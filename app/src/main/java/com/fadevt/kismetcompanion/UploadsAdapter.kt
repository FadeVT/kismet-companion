package com.fadevt.kismetcompanion

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.fadevt.kismetcompanion.databinding.ItemUploadBinding
import java.text.NumberFormat

class UploadsAdapter : ListAdapter<UploadTransaction, UploadsAdapter.VH>(DIFF) {

    class VH(val binding: ItemUploadBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemUploadBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(b)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val tx = getItem(position)
        val ctx = holder.itemView.context
        val b = holder.binding

        val colorRes = when (tx.status) {
            UploadTransaction.Status.SUCCESS -> R.color.status_ok
            UploadTransaction.Status.FAILED -> R.color.status_error
            in UploadTransaction.Status.IN_PROGRESS -> R.color.signal_medium
            else -> R.color.status_neutral
        }
        val tint = ContextCompat.getColor(ctx, colorRes)

        b.upStatusIcon.imageTintList = android.content.res.ColorStateList.valueOf(tint)
        b.upStatusText.setTextColor(tint)
        b.upStatusText.text = tx.humanReadableStatus
        b.upTransid.text = tx.transid.ifBlank { "—" }

        b.upProgress.text = when {
            tx.status == UploadTransaction.Status.QUEUED && tx.wait > 0 -> "(#${tx.wait})"
            tx.status == UploadTransaction.Status.SUCCESS -> "100%"
            tx.status == UploadTransaction.Status.FAILED -> ""
            tx.percentDone > 0 -> "${tx.percentDone}%"
            else -> ""
        }
        b.upProgress.setTextColor(tint)

        b.upFileName.text = "${tx.fileName.ifBlank { "—" }}  •  ${humanSize(tx.fileSize)}"

        b.upWifiCounts.text = formatCounts(tx.newWifi, tx.newWifiGps, tx.totalWifi, tx.totalWifiGps)
        b.upBtCounts.text = formatCounts(tx.newBt, tx.newBtGps, tx.totalBt, tx.totalBtGps)
        b.upCellCounts.text = formatCounts(tx.newCell, tx.newCellGps, tx.totalCell, tx.totalCellGps)
    }

    private fun formatCounts(new: Long, newGps: Long, total: Long, totalGps: Long): String {
        val n = NumberFormat.getIntegerInstance()
        return "new ${n.format(new)} (gps ${n.format(newGps)})  •  total ${n.format(total)} (gps ${n.format(totalGps)})"
    }

    private fun humanSize(bytes: Long): String {
        if (bytes <= 0) return "—"
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        return when {
            mb >= 1 -> "%.1f MB".format(mb)
            kb >= 1 -> "%.1f KB".format(kb)
            else -> "$bytes B"
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<UploadTransaction>() {
            override fun areItemsTheSame(oldItem: UploadTransaction, newItem: UploadTransaction) =
                oldItem.transid == newItem.transid

            override fun areContentsTheSame(oldItem: UploadTransaction, newItem: UploadTransaction) =
                oldItem == newItem
        }
    }
}
