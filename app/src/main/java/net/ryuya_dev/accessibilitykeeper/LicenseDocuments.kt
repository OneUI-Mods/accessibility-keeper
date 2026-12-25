package net.ryuya_dev.accessibilitykeeper

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnNextLayout
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.R as MaterialR
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.textfield.TextInputEditText
import java.io.IOException
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONException

internal object LicenseDocuments {
    fun show(context: Context) {
        context.startActivity(Intent(context, LicenseDocumentsActivity::class.java))
    }
}

class LicenseDocumentsActivity : AppCompatActivity() {
    private sealed interface Row

    private data class Heading(val title: Int) : Row

    private data class Document(
        val id: String,
        val title: String,
        val license: String,
        val asset: String,
        val version: String = "",
        val notice: String = "",
    ) : Row {
        fun matches(query: String) =
            title.contains(query, ignoreCase = true) ||
                id.contains(query, ignoreCase = true) ||
                license.contains(query, ignoreCase = true) ||
                version.contains(query, ignoreCase = true)
    }

    private lateinit var toolbar: MaterialToolbar
    private lateinit var catalog: View
    private lateinit var reader: NestedScrollView
    private lateinit var search: TextInputEditText
    private lateinit var body: TextView
    private var selected: Document? = null
    private val io = Executors.newSingleThreadExecutor { task -> Thread(task, "LicenseReader") }
    // アセットは種類が限られているため、画面を閉じるまで同じファイルの本文を共有する。
    private val texts = mutableMapOf<String, String>()
    private var requestId = 0
    private var bodyLoaded = false
    private var pendingState: Bundle? = null
    private var showingNotice = false
    private var offsets = IntArray(2)
    private val detailBack =
        object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() = back()
        }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_licenses)
        configureWindow()
        toolbar = findViewById(R.id.license_toolbar)
        toolbar.setNavigationOnClickListener { back() }
        onBackPressedDispatcher.addCallback(this, detailBack)
        catalog = findViewById(R.id.license_catalog)
        reader = findViewById(R.id.license_reader)
        search = findViewById(R.id.license_search)
        body = findViewById(R.id.license_text)
        val list = findViewById<RecyclerView>(R.id.license_list)
        val adapter = CatalogAdapter()
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        list.itemAnimator = null
        search.setText(state?.getString("query").orEmpty())
        pendingState = state
        findViewById<TextView>(R.id.license_summary).setText(R.string.license_loading)
        io.execute {
            val documents =
                try {
                    loadDocuments()
                } catch (_: IOException) {
                    emptyList()
                } catch (_: JSONException) {
                    emptyList()
                }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                pendingState = null
                showCatalog(adapter, documents, state)
            }
        }
    }

    private fun showCatalog(adapter: CatalogAdapter, documents: List<Document>, state: Bundle?) {
        val summary = findViewById<TextView>(R.id.license_summary)
        if (documents.isEmpty()) {
            summary.setText(R.string.license_cannot_read)
            return
        }
        summary.text = getString(R.string.catalog_summary, documents.size)
        findViewById<View>(R.id.license_field).isVisible = documents.size >= 4
        val (app, libraries) = documents.partition { it.id == "project" }
        fun filter() {
            val query = search.text.toString().trim()
            val rows = mutableListOf<Row>()
            fun section(heading: Int, entries: List<Document>) {
                val matches = entries.filter { it.matches(query) }
                if (matches.isEmpty()) return
                rows.add(Heading(heading))
                rows.addAll(matches)
            }
            section(R.string.license_app_section, app)
            section(R.string.license_libraries_section, libraries)
            findViewById<View>(R.id.license_empty).isVisible = rows.isEmpty()
            adapter.submitList(rows)
        }
        filter()
        search.doAfterTextChanged { filter() }
        val id = state?.getString("library") ?: intent.getStringExtra("library")
        documents.firstOrNull { it.id == id }?.let { open(it, state) }
    }

    override fun onDestroy() {
        requestId++
        io.shutdownNow()
        super.onDestroy()
    }

    private fun configureWindow() {
        val frame = findViewById<View>(R.id.license_frame)
        val column = findViewById<View>(R.id.license_column)
        val surface = MaterialColors.getColor(frame, MaterialR.attr.colorSurface)
        val light = ColorUtils.calculateLuminance(surface) > 0.5
        WindowCompat.getInsetsController(window, frame).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
        ViewCompat.setOnApplyWindowInsetsListener(frame) { view, insets ->
            val types =
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime()
            val safe = insets.getInsets(types)
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        frame.addOnLayoutChangeListener { view, left, _, right, _, _, _, _, _ ->
            val available = right - left - view.paddingLeft - view.paddingRight
            val width = if (available > dp(704)) dp(704) else -1
            if (column.layoutParams.width != width) {
                column.layoutParams = column.layoutParams.apply { this.width = width }
            }
        }
        ViewCompat.requestApplyInsets(frame)
    }

    private fun loadDocuments(): List<Document> {
        val catalog = JSONArray(read("legal/libraries.json"))
        return List(catalog.length()) { index ->
            val row = catalog.getJSONObject(index)
            val id = row.getString("id")
            Document(
                id = id,
                title =
                    when (id) {
                        "project" -> getString(R.string.app_name)
                        else -> row.getString("title")
                    },
                license = row.getString("license"),
                asset = row.getString("asset"),
                version =
                    if (id == "project") BuildConfig.VERSION_NAME else row.optString("version"),
                notice = row.optString("notice"),
            )
        }
    }

    private fun read(path: String) = assets.open(path).bufferedReader().use { it.readText() }

    private class Holder(view: View) : RecyclerView.ViewHolder(view)

    private object RowDiff : DiffUtil.ItemCallback<Row>() {
        override fun areItemsTheSame(oldItem: Row, newItem: Row): Boolean =
            if (oldItem is Document && newItem is Document) oldItem.id == newItem.id
            else oldItem == newItem

        override fun areContentsTheSame(oldItem: Row, newItem: Row): Boolean = oldItem == newItem
    }

    private inner class CatalogAdapter : ListAdapter<Row, Holder>(RowDiff) {
        init {
            // 非同期の一覧取得が終わってからスクロール位置を復元する。
            stateRestorationPolicy = StateRestorationPolicy.PREVENT_WHEN_EMPTY
        }

        override fun getItemViewType(position: Int): Int =
            if (getItem(position) is Heading) R.layout.license_section else R.layout.license_row

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(layoutInflater.inflate(viewType, parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val row = holder.itemView
            when (val item = checkNotNull(getItem(position))) {
                is Heading -> (row as TextView).setText(item.title)
                is Document -> {
                    row.findViewById<TextView>(R.id.entry_name).text = item.title
                    badge(
                        row.findViewById(R.id.entry_badge),
                        item.license,
                        MaterialR.attr.colorSecondaryContainer,
                    )
                    row.findViewById<TextView>(R.id.entry_version).apply {
                        text = item.version
                        isVisible = item.version.isNotBlank()
                    }
                    row.setOnClickListener { open(item) }
                }
            }
        }
    }

    private fun badge(label: TextView, value: String, color: Int) {
        label.text = value
        label.background =
            GradientDrawable().apply {
                cornerRadius = dp(999).toFloat()
                setColor(MaterialColors.getColor(label, color))
            }
    }

    private fun open(item: Document, state: Bundle? = null) {
        if (selected != null) return
        selected = item
        detailBack.isEnabled = !intent.hasExtra("library")
        search.clearFocus()
        WindowCompat.getInsetsController(window, search).hide(WindowInsetsCompat.Type.ime())
        catalog.isVisible = false
        reader.isVisible = true
        toolbar.title = item.title
        val copy = toolbar.menu.add(R.string.license_copy_action)
        copy.setIcon(R.drawable.ic_license_copy)
        copy.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        copy.setOnMenuItemClickListener {
            getSystemService(ClipboardManager::class.java)?.let { clipboard ->
                clipboard.setPrimaryClip(ClipData.newPlainText(item.title, body.text.toString()))
                Toast.makeText(this, R.string.license_copied, Toast.LENGTH_SHORT).show()
            }
            true
        }
        findViewById<TextView>(R.id.reader_title).text = item.title
        badge(findViewById(R.id.reader_badge), item.license, MaterialR.attr.colorPrimaryContainer)
        findViewById<TextView>(R.id.reader_meta).apply {
            text =
                listOf(
                        item.version,
                        if (item.id == "project") packageName else item.id,
                    )
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
        }
        offsets = state?.getIntArray("offsets") ?: IntArray(2)
        showingNotice = item.notice.isNotBlank() && state?.getBoolean("notice") == true
        val tabs = findViewById<MaterialButtonToggleGroup>(R.id.reader_tabs)
        tabs.clearOnButtonCheckedListeners()
        tabs.isVisible = item.notice.isNotBlank()
        tabs.check(if (showingNotice) R.id.reader_notice else R.id.reader_license)
        fun display() {
            val request = ++requestId
            val tab = tabIndex()
            val notice = showingNotice
            bodyLoaded = false
            copy.isEnabled = false
            body.setText(R.string.license_loading)
            io.execute {
                val text =
                    try {
                        when {
                            !notice -> texts.getOrPut(item.asset) { read(item.asset) }
                            item.notice.startsWith("legal/") ->
                                texts.getOrPut(item.notice) { read(item.notice) }
                            else -> item.notice
                        }
                    } catch (_: IOException) {
                        null
                    }
                runOnUiThread {
                    // 前のタブや、一覧に戻る前に要求した本文で表示を上書きしない。
                    if (request != requestId || isFinishing || isDestroyed) return@runOnUiThread
                    body.text = text ?: getString(R.string.license_cannot_read)
                    copy.isEnabled = text != null
                    reader.doOnNextLayout {
                        if (request == requestId) {
                            reader.scrollTo(0, offsets[tab])
                            bodyLoaded = true
                        }
                    }
                    reader.requestLayout()
                }
            }
        }
        tabs.addOnButtonCheckedListener { _, id, checked ->
            if (checked) {
                if (bodyLoaded) offsets[tabIndex()] = reader.scrollY
                showingNotice = id == R.id.reader_notice
                display()
            }
        }
        display()
    }

    private fun tabIndex() = if (showingNotice) 1 else 0

    private fun back() {
        if (!detailBack.isEnabled) {
            finish()
            return
        }
        requestId++
        selected = null
        detailBack.isEnabled = false
        toolbar.menu.clear()
        toolbar.setTitle(R.string.licenses)
        reader.isVisible = false
        catalog.isVisible = true
    }

    override fun onSaveInstanceState(out: Bundle) {
        out.putString("query", search.text.toString())
        val pending = pendingState
        out.putString("library", selected?.id ?: pending?.getString("library"))
        if (selected != null) {
            if (bodyLoaded) offsets[tabIndex()] = reader.scrollY
            out.putIntArray("offsets", offsets)
            out.putBoolean("notice", showingNotice)
        } else if (pending != null) {
            out.putIntArray("offsets", pending.getIntArray("offsets"))
            out.putBoolean("notice", pending.getBoolean("notice"))
        }
        super.onSaveInstanceState(out)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
}
