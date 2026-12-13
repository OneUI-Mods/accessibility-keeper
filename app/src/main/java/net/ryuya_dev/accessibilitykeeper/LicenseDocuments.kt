package net.ryuya_dev.accessibilitykeeper

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.widget.LinearLayout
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
import com.google.android.material.R as MaterialR
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.divider.MaterialDivider
import com.google.android.material.textfield.TextInputEditText
import java.io.IOException
import org.json.JSONArray
import org.json.JSONException

internal object LicenseDocuments {
    fun show(context: Context) {
        context.startActivity(Intent(context, LicenseDocumentsActivity::class.java))
    }
}

class LicenseDocumentsActivity : AppCompatActivity() {
    private data class Document(
        val id: String,
        val title: String,
        val license: String,
        val asset: String,
        val version: String = "",
        val notice: String = "",
    ) {
        fun matches(query: String) =
            title.contains(query, ignoreCase = true) ||
                id.contains(query, ignoreCase = true) ||
                license.contains(query, ignoreCase = true) ||
                version.contains(query, ignoreCase = true)
    }

    private lateinit var toolbar: MaterialToolbar
    private lateinit var catalog: NestedScrollView
    private lateinit var reader: NestedScrollView
    private lateinit var search: TextInputEditText
    private lateinit var body: TextView
    private var selected: Document? = null
    private var catalogOffset = 0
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
        val documents =
            try {
                loadDocuments()
            } catch (_: IOException) {
                emptyList()
            } catch (_: JSONException) {
                emptyList()
            }
        val summary = findViewById<TextView>(R.id.license_summary)
        if (documents.isEmpty()) {
            summary.setText(R.string.license_cannot_read)
            findViewById<View>(R.id.license_field).isVisible = false
            return
        }
        summary.text = getString(R.string.catalog_summary, documents.size)
        findViewById<View>(R.id.license_field).isVisible = documents.size >= 4
        search.setText(state?.getString("query").orEmpty())
        val (app, libraries) = documents.partition { it.id == "project" }
        val filterApp = section(R.string.license_app_section, app)
        val filterLibraries = section(R.string.license_libraries_section, libraries)
        fun filter() {
            val query = search.text.toString().trim()
            val hasApp = filterApp(query)
            val hasLibraries = filterLibraries(query)
            findViewById<View>(R.id.license_empty).isVisible = !hasApp && !hasLibraries
        }
        filter()
        search.doAfterTextChanged { filter() }
        catalogOffset = state?.getInt("catalogOffset") ?: 0
        catalog.doOnNextLayout { catalog.scrollTo(0, catalogOffset) }
        val id = state?.getString("library") ?: intent.getStringExtra("library")
        documents.firstOrNull { it.id == id }?.let { open(it, state) }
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

    // 検索時は行を再生成せず、一致する項目の間だけに区切り線を表示する。
    private fun section(heading: Int, entries: List<Document>): (String) -> Boolean {
        val list = findViewById<LinearLayout>(R.id.license_list)
        val group = layoutInflater.inflate(R.layout.license_section, list, false)
        group.findViewById<TextView>(R.id.section_heading).setText(heading)
        val rows = group.findViewById<LinearLayout>(R.id.section_rows)
        list.addView(group)
        val items = entries.map { item ->
            val divider =
                MaterialDivider(this).apply {
                    dividerInsetStart = dp(16)
                    dividerInsetEnd = dp(16)
                }
            val row = layoutInflater.inflate(R.layout.license_row, rows, false)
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
            rows.addView(divider)
            rows.addView(row)
            Triple(item, divider, row)
        }
        return { query ->
            var found = false
            for ((item, divider, row) in items) {
                row.isVisible = item.matches(query)
                divider.isVisible = found && row.isVisible
                found = found || row.isVisible
            }
            group.isVisible = found
            found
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
        if (state == null) catalogOffset = catalog.scrollY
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
            try {
                body.text =
                    when {
                        !showingNotice -> read(item.asset)
                        item.notice.startsWith("legal/") -> read(item.notice)
                        else -> item.notice
                    }
                copy.isEnabled = true
            } catch (_: IOException) {
                body.setText(R.string.license_cannot_read)
                copy.isEnabled = false
            }
            reader.doOnNextLayout { reader.scrollTo(0, offsets[tabIndex()]) }
            reader.requestLayout()
        }
        tabs.addOnButtonCheckedListener { _, id, checked ->
            if (checked) {
                offsets[tabIndex()] = reader.scrollY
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
        selected = null
        detailBack.isEnabled = false
        toolbar.menu.clear()
        toolbar.setTitle(R.string.licenses)
        reader.isVisible = false
        catalog.isVisible = true
        catalog.doOnNextLayout { catalog.scrollTo(0, catalogOffset) }
    }

    override fun onSaveInstanceState(out: Bundle) {
        out.putString("query", search.text.toString())
        out.putInt("catalogOffset", if (selected == null) catalog.scrollY else catalogOffset)
        out.putString("library", selected?.id)
        if (selected != null) {
            offsets[tabIndex()] = reader.scrollY
            out.putIntArray("offsets", offsets)
            out.putBoolean("notice", showingNotice)
        }
        super.onSaveInstanceState(out)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
}
