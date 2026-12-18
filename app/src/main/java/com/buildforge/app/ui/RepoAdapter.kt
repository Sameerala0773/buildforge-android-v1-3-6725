package com.buildforge.app.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.buildforge.app.databinding.ItemRepoBinding
import com.buildforge.app.model.GitHubRepo

class RepoAdapter(
    private val onClick: (GitHubRepo) -> Unit
) : RecyclerView.Adapter<RepoAdapter.RepoViewHolder>() {

    private val items = mutableListOf<GitHubRepo>()

    fun submitList(newItems: List<GitHubRepo>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RepoViewHolder {
        val binding = ItemRepoBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return RepoViewHolder(binding)
    }

    override fun onBindViewHolder(holder: RepoViewHolder, position: Int) {
        val item = items[position]
        holder.binding.tvRepoName.text = item.fullName
        val visibility = if (item.isPrivate) "Private" else "Public"
        val lang = if (item.language.isNotEmpty()) item.language else "—"
        holder.binding.tvRepoMeta.text = "$lang • $visibility • ${item.defaultBranch}"
        holder.binding.root.setOnClickListener { onClick(item) }
    }

    override fun getItemCount(): Int = items.size

    class RepoViewHolder(val binding: ItemRepoBinding) : RecyclerView.ViewHolder(binding.root)
}
