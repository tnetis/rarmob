package app.rarmob.ui

import android.content.Context
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.TextView
import app.rarmob.R
import app.rarmob.util.FormatUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class BrowserItem(
    val name: String,
    val documentId: String,
    val uri: Uri,
    val isDirectory: Boolean,
    val size: Long,
    val lastModified: Long
)

class BrowserAdapter(private val context: Context) : BaseAdapter() {
    private val inflater = LayoutInflater.from(context)
    private val dateFormat = SimpleDateFormat("dd/MM/yyyy h:mm a", Locale.US).apply {
        timeZone = TimeZone.getDefault()
    }
    private var items: List<BrowserItem> = emptyList()
    private var selectedUri: String? = null

    fun submit(newItems: List<BrowserItem>) {
        items = newItems
        notifyDataSetChanged()
    }

    fun setSelected(uri: String?) {
        selectedUri = uri
        notifyDataSetChanged()
    }

    override fun getCount(): Int = items.size

    override fun getItem(position: Int): BrowserItem = items[position]

    override fun getItemId(position: Int): Long = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val view = convertView ?: inflater.inflate(R.layout.item_browser, parent, false)
        val item = items[position]
        val icon = view.findViewById<ImageView>(R.id.ivBrowserIcon)
        val name = view.findViewById<TextView>(R.id.tvBrowserName)
        val meta = view.findViewById<TextView>(R.id.tvBrowserMeta)
        val checkbox = view.findViewById<CheckBox>(R.id.cbBrowserSelect)

        if (item.isDirectory) {
            icon.setImageResource(R.drawable.ic_folder_yellow)
            icon.clearColorFilter()
        } else {
            icon.setImageResource(R.drawable.ic_file)
            val colorRes = if (isArchiveName(item.name)) {
                R.color.file_icon
            } else {
                R.color.file_icon_dim
            }
            icon.setColorFilter(context.getColor(colorRes))
        }

        name.text = item.name
        meta.text = buildMeta(item)
        checkbox.isChecked = !item.isDirectory && item.uri.toString() == selectedUri
        return view
    }

    private fun buildMeta(item: BrowserItem): String {
        val parts = ArrayList<String>(2)
        if (item.isDirectory) {
            parts.add(context.getString(R.string.folder_label))
        } else if (item.size >= 0L) {
            parts.add(FormatUtils.formatBytes(item.size))
        }
        if (item.lastModified > 0L) {
            parts.add(dateFormat.format(Date(item.lastModified)))
        }
        return parts.joinToString(" \u00b7 ")
    }

    private fun isArchiveName(name: String): Boolean {
        val lower = name.lowercase(Locale.US)
        return ARCHIVE_EXTENSIONS.any { lower.endsWith(it) }
    }

    private companion object {
        val ARCHIVE_EXTENSIONS = listOf(
            ".zip", ".rar", ".7z", ".tar", ".gz", ".bz2", ".xz", ".zst",
            ".tgz", ".tbz2", ".txz", ".jar", ".cbz", ".cbr"
        )
    }
}
