package com.buildforge.app.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.buildforge.app.databinding.ItemWorkflowRunBinding
import com.buildforge.app.model.WorkflowRun

class WorkflowRunAdapter(
    private val onWatch: (WorkflowRun) -> Unit,
    private val onDownloadInstall: (WorkflowRun) -> Unit,
    private val onSaveApk: (WorkflowRun) -> Unit
) : RecyclerView.Adapter<WorkflowRunAdapter.RunViewHolder>() {

    private val items = mutableListOf<WorkflowRun>()

    fun submitList(newItems: List<WorkflowRun>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RunViewHolder {
        val binding = ItemWorkflowRunBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return RunViewHolder(binding)
    }

    override fun onBindViewHolder(holder: RunViewHolder, position: Int) {
        val run = items[position]
        holder.binding.tvRunTitle.text = "#${run.runNumber} • ${run.name} (${run.headBranch})"
        val conclusion = if (run.conclusion.isNotEmpty()) " • ${run.conclusion}" else ""
        holder.binding.tvRunStatus.text = "${run.status}$conclusion"
        holder.binding.btnWatchRun.setOnClickListener { onWatch(run) }
        holder.binding.btnDownloadInstall.setOnClickListener { onDownloadInstall(run) }
        holder.binding.btnSaveRunApk.setOnClickListener { onSaveApk(run) }
    }

    override fun getItemCount(): Int = items.size

    class RunViewHolder(val binding: ItemWorkflowRunBinding) : RecyclerView.ViewHolder(binding.root)
}
