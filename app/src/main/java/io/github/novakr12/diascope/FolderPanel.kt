package io.github.novakr12.diascope

import android.app.Activity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val DEEPEST_INDENT = 8

class FolderPanel(
    private val activity: Activity,
    private val scope: CoroutineScope,
    private val gallery: Gallery,
    private val selected: String,
    private val onChosen: (FolderRow) -> Unit,
    private val onChange: () -> Unit,
) {
    private val panel = BottomPanel(activity, R.layout.panel_folders)
    private val adapter = FolderAdapter(selected, ::choose, ::toggle)
    private var tree: FolderTree? = null

    fun show() {
        val isComputer = gallery is ComputerGallery
        panel.view.findViewById<TextView>(R.id.foldersTitle)
            .setText(if (isComputer) R.string.folders else R.string.albums)
        val list = panel.view.findViewById<RecyclerView>(R.id.folderList)
        list.adapter = adapter
        list.itemAnimator = null
        val foot = panel.view.findViewById<View>(R.id.computerFoot)
        foot.isVisible = isComputer
        if (gallery is ComputerGallery) {
            foot.findViewById<TextView>(R.id.computerName).text = gallery.address.toString()
            foot.findViewById<View>(R.id.changeComputer).setOnClickListener {
                panel.dismiss()
                onChange()
            }
        }
        panel.show()
        val job = scope.launch {
            val problem = panel.view.findViewById<View>(R.id.foldersProblem)
            val folders = withContext(Dispatchers.IO) { runCatching { gallery.folders() }.getOrNull() }
            panel.view.findViewById<View>(R.id.foldersSpinner).isVisible = false
            problem.isVisible = folders == null
            if (folders == null) return@launch
            val rootName = activity.getString(if (isComputer) R.string.all_media else R.string.all_albums)
            tree = FolderTree(folders, rootName).also { it.openTo(selected) }
            showRows()
            if (gallery is ComputerGallery) showStatus(gallery)
        }
        panel.setOnDismissListener { job.cancel() }
    }

    private suspend fun showStatus(gallery: ComputerGallery) {
        val status = withContext(Dispatchers.IO) { runCatching { gallery.status() }.getOrNull() } ?: return
        val counts = activity.getString(R.string.computer_counts, countLabel(status.photos), countLabel(status.videos))
        val text = panel.view.findViewById<TextView>(R.id.computerCounts)
        text.isVisible = true
        text.text = listOf(counts, status.root).filter(String::isNotEmpty).joinToString("\n")
    }

    private fun showRows() = adapter.submitList(tree?.rows())

    private fun choose(row: FolderRow) {
        panel.dismiss()
        onChosen(row)
    }

    private fun toggle(row: FolderRow) {
        tree?.toggle(row)
        showRows()
    }
}

private class FolderAdapter(
    private val selected: String,
    private val onChosen: (FolderRow) -> Unit,
    private val onToggled: (FolderRow) -> Unit,
) : ListAdapter<FolderRow, FolderAdapter.Holder>(Differences) {
    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val arrow: ImageButton = view.findViewById(R.id.folderArrow)
        val name: TextView = view.findViewById(R.id.folderName)
        val count: TextView = view.findViewById(R.id.folderCount)
        val indent: View = view.findViewById(R.id.folderIndent)
        val step = view.resources.getDimensionPixelSize(R.dimen.folder_indent)
    }

    private object Differences : DiffUtil.ItemCallback<FolderRow>() {
        override fun areItemsTheSame(old: FolderRow, new: FolderRow) = old.path == new.path
        override fun areContentsTheSame(old: FolderRow, new: FolderRow) = old == new
    }

    override fun onCreateViewHolder(parent: ViewGroup, type: Int) =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_folder, parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val row = getItem(position)
        val context = holder.itemView.context
        holder.indent.updateLayoutParams { width = holder.step * minOf(row.depth, DEEPEST_INDENT) }
        holder.name.text = row.name
        holder.count.text = countLabel(row.count)
        holder.itemView.isSelected = row.path == selected
        holder.arrow.isInvisible = !row.hasChildren
        holder.arrow.setImageResource(if (row.isOpen) R.drawable.ic_down else R.drawable.ic_right)
        holder.arrow.contentDescription =
            context.getString(if (row.isOpen) R.string.close_folder else R.string.open_folder, row.name)
        holder.itemView.setOnClickListener { onChosen(row) }
        holder.arrow.setOnClickListener { onToggled(row) }
    }
}
