package com.gqz.githubforksync

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.gqz.githubforksync.databinding.ItemHistoryBinding

class HistoryAdapter(
    private val onSyncNow: (ManagedForkRecord) -> Unit,
    private val onOpenActions: (ManagedForkRecord) -> Unit,
    private val onOpenRepo: (ManagedForkRecord) -> Unit,
    private val onDelete: (ManagedForkRecord) -> Unit
) : RecyclerView.Adapter<HistoryAdapter.ViewHolder>() {

    private val items = mutableListOf<ManagedForkRecord>()

    fun submitList(newItems: List<ManagedForkRecord>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    inner class ViewHolder(val binding: ItemHistoryBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemHistoryBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        val modeText = if (item.forceSync) "强制对齐" else "安全合并"
        with(holder.binding) {
            tvForkName.text = item.forkFullName
            tvUpstreamInfo.text = "上游：${item.upstreamFullName}（分支：${item.defaultBranch}）"
            tvScheduleInfo.text = "${item.scheduleLabel} · $modeText · ${item.createdAt}"
            root.setOnClickListener { onOpenRepo(item) }
            btnSyncNow.setOnClickListener { onSyncNow(item) }
            btnOpenActions.setOnClickListener { onOpenActions(item) }
            btnDeleteItem.setOnClickListener { onDelete(item) }
        }
    }
}
