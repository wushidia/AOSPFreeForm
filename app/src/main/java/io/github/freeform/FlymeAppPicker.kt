package io.github.freeform

import android.app.Activity
import android.app.BroadcastOptions
import android.content.Intent
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.*
import android.widget.*
import kotlinx.coroutines.*

internal const val FLYME_PICKER_ACTION = "$PACKAGE.FLYME_PICKER"

// SlideLaunchAppSettings runs inside a Mini task. Shell owns the window bounds,
// corner radius, input outside the client and the complete open/close animation.
class FlymeAppPicker : Activity() {
    private val app get() = application as FreeformApp
    private val ui = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var available: Map<String, PickerApp>
    private val muted by lazy { getColor(R.color.fd_sys_color_on_surface_variant_default) }
    private val blue by lazy { getColor(R.color.fd_sys_color_primary_blue) }
    private var selected = emptyList<String>()
    private var editing = false
    private var functions = false
    private var recentCleared = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        selected = (state?.getStringArray("apps") ?: intent.getStringArrayExtra("apps")).orEmpty().toList()
        editing = state?.getBoolean("editing") == true
        functions = state?.getBoolean("functions") == true
        recentCleared = state?.getBoolean("recentCleared") == true
        showPanel()
    }

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        state.putStringArray("apps", selected.toTypedArray())
        state.putBoolean("editing", editing)
        state.putBoolean("functions", functions)
        state.putBoolean("recentCleared", recentCleared)
    }

    override fun onDestroy() {
        ui.cancel()
        super.onDestroy()
    }

    private fun send(event: String, extras: Intent.() -> Unit = {}) {
        val message = Intent(FLYME_PICKER_ACTION).apply {
            setPackage(SYSTEM_UI)
            addFlags(Intent.FLAG_RECEIVER_FOREGROUND or Intent.FLAG_RECEIVER_REGISTERED_ONLY)
            putExtra("task", taskId)
            putExtra("event", event)
            extras()
        }
        sendBroadcast(message, "android.permission.STATUS_BAR_SERVICE",
            BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle())
    }

    private fun save(packages: List<String>) {
        selected = packages
        send("save") { putExtra("apps", packages.toTypedArray()) }
    }

    private fun openItem(key: String, cell: View) {
        val location = IntArray(2)
        cell.getLocationInWindow(location)
        val x = location[0].toFloat()
        val y = location[1].toFloat()
        send("launch") {
            putExtra("key", key)
            putExtra("bounds", RectF(x, y, x + cell.width, y + cell.height))
        }
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()

    private fun label(value: String, size: Float, color: Int = getColor(R.color.fd_sys_color_on_surface_default)) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
        }

    private fun showPanel() {
        val ctx = this
        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
                view.setPadding(dp(16), bars.top + dp(14), dp(10), bars.bottom + dp(8))
                insets
            }
        }
        val header = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(label(getString(R.string.flyme_more_apps), 20f).apply { typeface = android.graphics.Typeface.DEFAULT_BOLD },
            LinearLayout.LayoutParams(0, dp(42), 1f))
        val manage = label(if (editing) "完成" else "管理", 16f, blue).apply { setPadding(dp(12), 0, dp(8), 0) }
        header.addView(manage, LinearLayout.LayoutParams(-2, dp(42)))
        panel.addView(header)
        setContentView(panel)
        // AppLauncherBar prepares the catalog before the gesture. Only a cold
        // catalog (or an unusually large one) needs a local package query.
        val snapshot = intent.getBundleExtra("catalog")
        if (snapshot != null) showApps(panel, manage, snapshot.pickerApps())
        else app.pickerCatalog().load {
            if (!isFinishing && !isDestroyed) showApps(panel, manage, app.pickerCatalog().pickerEntries)
        }
    }

    private inner class Cell : LinearLayout(this@FlymeAppPicker) {
        private val icon = ImageView(context)
        private val badge = ImageView(context)
        private val title = label("", 11f).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        private var request: Job? = null
        private var key: String? = null

        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(2), dp(8), dp(2), dp(8))
            val box = FrameLayout(context)
            box.addView(icon, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER))
            box.addView(badge, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.TOP or Gravity.END))
            addView(box, dp(66), dp(60))
            addView(title, LayoutParams(-1, dp(27)))
            setOnClickListener {
                val pkg = key ?: return@setOnClickListener
                if (editing) {
                    val draft = selected.toMutableList()
                    if (!draft.remove(pkg)) draft.add(pkg)
                    save(draft)
                    rebuild()
                } else openItem(pkg, this)
            }
        }

        fun bind(pkg: String?) {
            visibility = if (pkg == null) INVISIBLE else VISIBLE
            badge.visibility = if (editing) VISIBLE else GONE
            if (editing) badge.setImageResource(if (pkg in selected) R.drawable.app_launcher_item_remove_icon
                else R.drawable.app_launcher_item_add_icon)
            if (key == pkg) return
            request?.cancel()
            key = pkg
            if (pkg == null) return
            val action = flymeActions[pkg]
            val item = available.getValue(action?.pkg ?: pkg)
            title.text = action?.title ?: item.label
            contentDescription = title.text
            if (action != null) icon.setImageResource(action.icon)
            else {
                icon.setImageDrawable(null)
                request = ui.launch { icon.setImageBitmap(app.pickerIcons.load(item.component)) }
            }
        }
    }

    private sealed interface Row {
        class Heading(val title: String) : Row
        class Cells(val keys: List<String>) : Row
        class Fixed(val view: View) : Row
    }
    private lateinit var rebuild: () -> Unit

    private fun heading(text: String, clear: Boolean = false) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(12), 0, dp(6))
        addView(label(text, 13f, muted), LinearLayout.LayoutParams(0, dp(28), 1f))
        if (text == "已添加" && editing) addView(label("长按拖动图标以排序", 12f, muted), -2, dp(28))
        if (clear) addView(label("清除", 13f, Color.RED).apply {
            setOnClickListener { recentCleared = true; rebuild() }
        }, dp(38), dp(28))
    }

    private fun showApps(panel: LinearLayout, manage: TextView, apps: List<PickerApp>) {
        available = apps.associateBy { it.pkg }
        val actions = flymeActions.filterValues { it.pkg in available }
        val recentPackages = intent.getStringArrayExtra("recent").orEmpty()
        val night = resources.configuration.isNightModeActive
        val foreground = getColor(R.color.fd_sys_color_on_surface_default)
        val body = LinearLayout(this)
        val scroll = ListView(this).apply {
            isVerticalScrollBarEnabled = false
            divider = null
            setSelector(android.R.color.transparent)
        }
        body.addView(scroll, LinearLayout.LayoutParams(0, -1, 1f))
        val index = FlymeAlphabetIndex(this, muted, blue)
        body.addView(index, LinearLayout.LayoutParams(dp(17), -1))
        panel.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        val headings = mutableMapOf<String, Int>()
        val rows = mutableListOf<Row>()
        // Like AppSettingsListAdapter, bind only the visible four-column rows.
        val adapter = object : BaseAdapter() {
            override fun getCount() = rows.size
            override fun getItem(position: Int) = rows[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getItemViewType(position: Int) =
                if (rows[position] is Row.Cells) 0 else IGNORE_ITEM_VIEW_TYPE
            override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
                val keys = when (val row = rows[position]) {
                    is Row.Fixed -> return row.view
                    is Row.Heading -> return heading(row.title, row.title == "最近")
                    is Row.Cells -> row.keys
                }
                val cells = recycled as? LinearLayout ?: LinearLayout(parent.context).apply {
                    repeat(4) { addView(Cell(), LinearLayout.LayoutParams(0, dp(108), 1f)) }
                }
                repeat(4) { (cells.getChildAt(it) as Cell).bind(keys.getOrNull(it)) }
                return cells
            }
        }
        scroll.adapter = adapter
        fun section(title: String, packages: List<String>) {
            headings[title] = rows.size
            rows += Row.Heading(title)
            for (batch in packages.chunked(4)) rows += Row.Cells(batch)
        }
        rebuild = {
            headings.clear()
            rows.clear()
            val added = selected.filter { it in available || it in actions }
            // Only sorting needs a single grid spanning all selected rows.
            if (editing) {
                rows += Row.Heading("已添加")
                val grid = FlymeSortGrid(this, dp(108), { editing }) { from, to ->
                    val draft = selected.toMutableList()
                    val target = draft.indexOf(to)
                    draft.remove(from)
                    draft.add(target, from)
                    save(draft)
                }
                for (pkg in added) grid.addCell(pkg, Cell().apply { bind(pkg) })
                if (added.isNotEmpty()) rows += Row.Fixed(grid)
            } else {
                section("已添加", added)
            }
            rows += Row.Fixed(View(this).apply {
                minimumHeight = dp(1)
                setBackgroundColor(if (night) 0xff404043.toInt() else 0xfff5f5f5.toInt())
            })
            val tabs = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(dp(22), dp(26), dp(22), dp(8)) }
            listOf("应用", "功能").forEachIndexed { tabIndex, title ->
                tabs.addView(label(title, 14f, if (functions == (tabIndex == 1)) Color.WHITE else foreground).apply {
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        setColor(if (functions == (tabIndex == 1)) blue else if (night) 0xff39393c.toInt() else 0xfff4f5f5.toInt())
                        cornerRadius = dp(20).toFloat()
                    }
                    setOnClickListener { functions = tabIndex == 1; rebuild() }
                }, LinearLayout.LayoutParams(0, dp(34), 1f).apply { marginStart = dp(4); marginEnd = dp(4) })
            }
            rows += Row.Fixed(tabs)
            if (functions) {
                section("推荐", actions.keys.filterNot { it in selected })
                if (actions.isEmpty()) rows += Row.Heading("未安装微信或支付宝")
            } else {
                val recent = recentPackages.filter { it in available && it !in selected }.take(4)
                if (!recentCleared && recent.isNotEmpty()) section("最近", recent)
                val groups = apps.filterNot { it.pkg in selected }.groupBy { it.initial }
                groups.forEach { [letter, entries] -> section(letter, entries.map { it.pkg }) }
            }
            index.visibility = if (functions) View.INVISIBLE else View.VISIBLE
            adapter.notifyDataSetChanged()
        }
        index.jump = { letter ->
            send("tick")
            val position = if (letter == "★") 0 else headings[letter]
            if (position != null) scroll.setSelectionFromTop(position, 0)
        }
        manage.setOnClickListener {
            editing = !editing
            manage.text = if (editing) "完成" else "管理"
            rebuild()
        }
        rebuild()
    }
}
