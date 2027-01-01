package app.rarmob.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.TextView
import app.rarmob.R
import app.rarmob.extract.ArchiveEntry
import app.rarmob.extract.PathSanitizer
import app.rarmob.util.FormatUtils

class EntryAdapter(private val context: Context) : BaseAdapter() {
    private val inflater = LayoutInflater.from(context)
    private var entries: List<ArchiveEntry> = emptyList()
    private val selectedPaths = HashSet<String>()
    private var onSelectionChanged: (() -> Unit)? = null

    fun submit(newEntries: List<ArchiveEntry>) {
        entries = newEntries
        selectedPaths.clear()
        notifyDataSetChanged()
    }

    fun setOnSelectionChanged(listener: (() -> Unit)?) {
        onSelectionChanged = listener
    }

    fun selectedPaths(): Set<String> = selectedPaths.toSet()

    fun selectedCount(): Int = selectedPaths.size

    fun toggleSelection(position: Int) {
        val entry = entries.getOrNull(position) ?: return
        if (!entry.isRegularFile) return
        val key = keyFor(entry)
        if (!selectedPaths.remove(key)) {
            selectedPaths.add(key)
        }
        notifyDataSetChanged()
        onSelectionChanged?.invoke()
    }

    override fun getCount(): Int = entries.size

    override fun getItem(position: Int): ArchiveEntry = entries[position]

    override fun getItemId(position: Int): Long = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val view = convertView ?: inflater.inflate(R.layout.item_entry, parent, false)
        val entry = entries[position]
        val iconView = view.findViewById<ImageView>(R.id.ivEntryIcon)
        val nameView = view.findViewById<TextView>(R.id.tvEntryName)
        val metaView = view.findViewById<TextView>(R.id.tvEntryMeta)
        val checkbox = view.findViewById<CheckBox>(R.id.cbEntrySelect)

        if (entry.isDirectory) {
            iconView.setImageResource(R.drawable.ic_folder_yellow)
            iconView.clearColorFilter()
        } else {
            iconView.setImageResource(R.drawable.ic_file)
            val colorRes = if (entry.isRegularFile) R.color.file_icon else R.color.file_icon_dim
            iconView.setColorFilter(context.getColor(colorRes))
        }

        nameView.text = PathSanitizer.sanitize(entry.path) ?: entry.path
        val meta = buildString {
            when {
                entry.isDirectory -> append(context.getString(R.string.directory_entry))
                !entry.isRegularFile -> append(context.getString(R.string.unsupported_entry))
                else -> append(FormatUtils.formatBytes(entry.size))
            }
            if (entry.encrypted) {
                append(" \u00b7 ")
                append(context.getString(R.string.encrypted_marker))
            }
        }
        metaView.text = meta

        val selectable = entry.isRegularFile
        checkbox.visibility = if (selectable) View.VISIBLE else View.INVISIBLE
        checkbox.isChecked = selectable && keyFor(entry) in selectedPaths
        return view
    }

    private fun keyFor(entry: ArchiveEntry): String =
        PathSanitizer.sanitize(entry.path) ?: entry.path
}
