package io.github.freeform

import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.widget.*


/** Corner launcher panel, based on the captured Flyme More applications panel. */
class FlymeAppPicker(private val host: Windows) {
    private var root: View? = null
    private var blurLayer: android.graphics.drawable.Drawable? = null
    private var editing = false
    private var functions = false
    private var recentCleared = false
    private var dragPackage: String? = null
    private var rebuild: (() -> Unit)? = null
    private val motion = Motion()
    private val releasePanel = Runnable { hide() }
    private var updateBadges: (() -> Unit)? = null

    fun show(wheelRight: Boolean) {
        hide()
        editing = false
        functions = false
        val catalog = host.catalog
        catalog.load { apps -> showPanel(catalog, apps, wheelRight) }
    }

    private fun showPanel(catalog: LauncherCatalog, apps: List<LauncherCatalog.App>, wheelRight: Boolean) {
        val ctx = host.app
        val resources = ctx.packageManager.getResourcesForApplication(PACKAGE)
        val available = apps.associateBy { it.pkg }
        val night = ctx.resources.configuration.isNightModeActive
        val foreground = resources.getColor(R.color.fd_sys_color_on_surface_default, null)
        val muted = resources.getColor(R.color.fd_sys_color_on_surface_variant_default, null)
        val blue = resources.getColor(R.color.fd_sys_color_primary_blue, null)
        val g = host.flymeGeometry(false, size = FLYME_DEFAULT_SIZE, onRight = wheelRight)
        val scale = g.scale
        fun dp(n: Int) = (n * host.density * scale + .5f).toInt()
        fun label(value: String, size: Float, color: Int = foreground) = TextView(ctx).apply {
            text = value
            textSize = size * scale
            setTextColor(color)
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
        }
        val geometry = g.visible
        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(10), dp(8))
            background = GradientDrawable().apply {
                setColor(resources.getColor(R.color.fd_sys_color_surface_bright_default, null))
                cornerRadius = dp(20).toFloat()
            }
            clipToOutline = true
        }
        root = panel
        val header = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(label("更多应用", 20f).apply { typeface = android.graphics.Typeface.DEFAULT_BOLD },
            LinearLayout.LayoutParams(0, dp(42), 1f))
        val manage = label("管理", 16f, blue).apply { setPadding(dp(12), 0, dp(8), 0) }
        header.addView(manage, LinearLayout.LayoutParams(-2, dp(42)))
        panel.addView(header)
        val body = LinearLayout(ctx)
        val scroll = ScrollView(ctx).apply { isVerticalScrollBarEnabled = false }
        val content = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(content)
        body.addView(scroll, LinearLayout.LayoutParams(0, -1, 1f))
        val index = FlymeAlphabetIndex(ctx, muted, blue, scale)
        body.addView(index, LinearLayout.LayoutParams(dp(17), -1))
        panel.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        val headings = mutableMapOf<String, View>()
        val badges = mutableListOf<View>()
        updateBadges = {
            badges.forEach { it.visibility = if (editing) View.VISIBLE else View.GONE }
        }
        fun launch(pkg: String, cell: View) {
            val location = IntArray(2)
            cell.getLocationOnScreen(location)
            val source = RectF(location[0].toFloat(), location[1].toFloat(),
                (location[0] + cell.width).toFloat(), (location[1] + cell.height).toFloat())
            // Keep the outgoing panel over the first task frames. Releasing
            // it immediately exposes the desktop while Shell creates the leash.
            val params = panel.layoutParams as WindowManager.LayoutParams
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            host.wm.updateViewLayout(panel, params)
            host.launchFlymeItem(pkg, source, wheelRight)
            if (root === panel) dismiss(panel, launching = true)
        }
        fun save(packages: List<String>) {
            host.saveDock(host.config.copy(flymeApps = packages))
        }
        val actions = flymeActions.filterValues { it.pkg in available }
        fun section(title: String, packages: List<String>, clear: Boolean = false) {
            val row = LinearLayout(ctx).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(12), 0, dp(6))
            }
            row.addView(label(title, 13f, muted), LinearLayout.LayoutParams(0, dp(28), 1f))
            if (title == "已添加") {
                val hint = label("长按拖动图标以排序", 12f, muted)
                hint.visibility = if (editing) View.VISIBLE else View.GONE
                badges += hint
                row.addView(hint)
            }
            if (clear) row.addView(label("清除", 13f, Color.RED).apply {
                setOnClickListener { recentCleared = true; rebuild?.invoke() }
            }, LinearLayout.LayoutParams(dp(38), dp(28)))
            content.addView(row)
            headings[title] = row
            for (batch in packages.chunked(4)) {
                val cells = LinearLayout(ctx)
                for (pkg in batch) {
                    val action = actions[pkg]
                    val item = available.getValue(action?.pkg ?: pkg)
                    val titleText = action?.title ?: item.label
                    val cell = LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER
                        setPadding(dp(2), dp(8), dp(2), dp(8))
                        contentDescription = titleText
                    }
                    val iconBox = FrameLayout(ctx)
                    val icon = ImageView(ctx)
                    iconBox.addView(icon, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER))
                    if (action != null) icon.setImageDrawable(resources.getDrawable(action.icon, null))
                    else catalog.icon(item) { bitmap -> if (root === panel) icon.setImageBitmap(bitmap) }
                    val badge = ImageView(ctx).apply {
                        visibility = if (editing) View.VISIBLE else View.GONE
                        val id = if (pkg in host.config.flymeApps) R.drawable.app_launcher_item_remove_icon else R.drawable.app_launcher_item_add_icon
                        setImageDrawable(resources.getDrawable(id, null))
                    }
                    badges += badge
                    iconBox.addView(badge, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.TOP or Gravity.RIGHT))
                    cell.addView(iconBox, dp(66), dp(60))
                    cell.addView(label(titleText, 11f).apply {
                        gravity = Gravity.CENTER
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    }, LinearLayout.LayoutParams(-1, dp(27)))
                    cell.setOnClickListener {
                        if (editing) {
                            val draft = host.config.flymeApps.toMutableList()
                            if (!draft.remove(pkg)) draft.add(pkg)
                            save(draft)
                            rebuild?.invoke()
                        } else launch(pkg, cell)
                    }
                    cell.setOnLongClickListener {
                        if (!editing || pkg !in host.config.flymeApps) false else {
                            dragPackage = pkg
                            cell.startDragAndDrop(android.content.ClipData.newPlainText("application", pkg),
                                View.DragShadowBuilder(cell), null, 0)
                        }
                    }
                    cell.setOnDragListener { _, event ->
                        when (event.action) {
                            DragEvent.ACTION_DRAG_STARTED -> editing && pkg in host.config.flymeApps
                            DragEvent.ACTION_DROP -> {
                                val from = dragPackage
                                val draft = host.config.flymeApps.toMutableList()
                                if (from != null && from != pkg && from in draft && pkg in draft) {
                                    val to = draft.indexOf(pkg)
                                    draft.remove(from)
                                    draft.add(to, from)
                                    save(draft)
                                    rebuild?.invoke()
                                }
                                true
                            }
                            DragEvent.ACTION_DRAG_ENDED -> { dragPackage = null; true }
                            else -> true
                        }
                    }
                    cells.addView(cell, LinearLayout.LayoutParams(0, dp(108), 1f))
                }
                repeat(4 - batch.size) { cells.addView(View(ctx), LinearLayout.LayoutParams(0, dp(108), 1f)) }
                content.addView(cells)
            }
        }
        rebuild = {
            content.removeAllViews()
            headings.clear()
            badges.clear()
            section("已添加", host.config.flymeApps.filter { it in available || it in actions })
            content.addView(View(ctx).apply { setBackgroundColor(if (night) 0xff404043.toInt() else 0xfff5f5f5.toInt()) },
                LinearLayout.LayoutParams(-1, dp(1)))
            val tabs = LinearLayout(ctx).apply { gravity = Gravity.CENTER; setPadding(dp(22), dp(26), dp(22), dp(8)) }
            listOf("应用", "功能").forEachIndexed { tabIndex, title ->
                tabs.addView(label(title, 14f, if (functions == (tabIndex == 1)) Color.WHITE else foreground).apply {
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        setColor(if (functions == (tabIndex == 1)) blue else if (night) 0xff39393c.toInt() else 0xfff4f5f5.toInt())
                        cornerRadius = dp(20).toFloat()
                    }
                    setOnClickListener { functions = tabIndex == 1; rebuild?.invoke() }
                }, LinearLayout.LayoutParams(0, dp(34), 1f).apply { marginStart = dp(4); marginEnd = dp(4) })
            }
            content.addView(tabs)
            if (functions) {
                val remaining = actions.keys.filterNot { it in host.config.flymeApps }
                section("推荐", remaining)
                if (actions.isEmpty()) content.addView(label("未安装微信或支付宝", 13f, muted).apply { gravity = Gravity.CENTER }, -1, dp(72))
            }
            val recent = if (recentCleared) emptyList() else host.recentTasks().mapNotNull { it.baseActivity?.packageName }
                .distinct().filter { it in available && it !in host.config.flymeApps }.take(4)
            if (!functions && recent.isNotEmpty()) section("最近", recent, true)
            val groups = apps.filterNot { it.pkg in host.config.flymeApps }.groupBy { it.initial }.toSortedMap(compareBy { flymeAlphabet.indexOf(it) })
            if (!functions) groups.forEach { (letter, entries) -> section(letter, entries.map { it.pkg }) }
            index.visibility = if (functions) View.INVISIBLE else View.VISIBLE
        }
        index.jump = { letter ->
            val heading = headings[if (letter == "★") "已添加" else letter]
            heading?.let { scroll.scrollTo(0, it.top) }
        }
        manage.setOnClickListener {
            editing = !editing
            manage.text = if (editing) "完成" else "管理"
            updateBadges?.invoke()
        }
        rebuild?.invoke()
        val lp = host.layout("FlymeApps", geometry.width().toInt(), geometry.height().toInt(),
            geometry.left.toInt(), geometry.top.toInt())
        lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv() or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        panel.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) { dismiss(panel); true } else false
        }
        panel.isFocusableInTouchMode = true
        panel.setOnKeyListener { _, key, event ->
            if (key == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) { dismiss(panel); true } else false
        }
        // Share the scrim with the next task and get the controls window
        // measured before launch, outside the first animation frame.
        host.decor.pickerDim(1f)
        host.wm.addView(panel, lp)
        panel.requestFocus()
        panel.post {
            if (root === panel && host.wm.isCrossWindowBlurEnabled) {
                val blur = panel.call("getViewRootImpl")!!.call("createBackgroundBlurDrawable") as android.graphics.drawable.Drawable
                blur.call("setBlurRadius", dp(42))
                blur.call("setCornerRadius", dp(20).toFloat())
                blur.call("setColor", if (night) 0xe629292c.toInt() else 0xeeffffff.toInt())
                blurLayer = blur
                panel.background = blur
            }
        }
        panel.alpha = 0f
        panel.scaleX = .92f
        panel.scaleY = .92f
        val curve = android.view.animation.PathInterpolator(.2f, 0f, .2f, 1f)
        panel.requestedFrameRate = FLYME_ANIMATION_RATE
        motion.play(250, { panel.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT }) { seconds, end ->
            val p = if (end) 1f else curve.getInterpolation((seconds / .25f).coerceIn(0f, 1f))
            panel.alpha = p
            panel.scaleX = .92f + .08f * p
            panel.scaleY = .92f + .08f * p
        }
    }

    private fun dismiss(panel: View, launching: Boolean = false) {
        // The blur region otherwise keeps SurfaceFlinger recomputing the new
        // task's background even after the picker surface is fully transparent.
        blurLayer?.call("setBlurRadius", 0)
        val fade = android.view.animation.AccelerateDecelerateInterpolator()
        // Composite the existing picker buffer. Relayout and redrawing the entire
        // grid alongside the new task can exceed a 120 Hz frame budget.
        val surface = runCatching {
            panel.call("getViewRootImpl")?.call("getSurfaceControl") as? SurfaceControl
        }.getOrNull()
        val startAlpha = panel.alpha
        val startScale = panel.scaleX
        panel.requestedFrameRate = FLYME_ANIMATION_RATE
        motion.play(200, {
            // Removing a large grid can stall the render thread. A launching
            // panel is already transparent, non-touchable and unfocused.
            if (launching) host.main.postDelayed(releasePanel, FlymeMove.OPEN.millis)
            else hide()
        }) { seconds, end ->
            val progress = fade.getInterpolation(seconds / .2f)
            val alpha = 1f - progress
            val scale = mix(1f, .92f, progress)
            host.decor.pickerDim(alpha)
            if (surface != null && surface.isValid) {
                SurfaceControl.Transaction().use { t ->
                    if (end) t.setVisibility(surface, false)
                    t.setAlpha(surface, alpha)
                    t.setScale(surface, scale, scale)
                    t.setPosition(surface, panel.width * (1 - scale) / 2, panel.height * (1 - scale) / 2)
                    t.matchAnimationFrame()
                    t.apply()
                }
            } else {
                panel.alpha = startAlpha * alpha
                panel.scaleX = startScale * scale
                panel.scaleY = panel.scaleX
            }
        }
    }

    fun hide() {
        val panel = root ?: return
        root = null
        blurLayer = null
        host.main.removeCallbacks(releasePanel)
        motion.stop()
        updateBadges = null
        rebuild = null
        dragPackage = null
        host.wm.removeViewImmediate(panel)
        host.decor.pickerDim(0f)
        if (host.tasks.isEmpty() && !host.split.drawing) host.decor.detach()
    }
}
