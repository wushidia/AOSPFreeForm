package io.github.freeform

import android.app.*
import android.app.ActivityManager.RunningTaskInfo
import android.content.pm.ResolveInfo
import android.graphics.*
import android.os.Binder
import android.os.IBinder
import android.service.notification.StatusBarNotification
import android.view.*
import android.widget.ImageView
import java.util.WeakHashMap

class Notifications(private val host: Windows) {
    private val resources by lazy { host.app.packageManager.getResourcesForApplication(PACKAGE) }
    private val buttons = WeakHashMap<ImageView, Int>()
    private lateinit var rowType: Class<*>
    private lateinit var stackType: Class<*>
    private lateinit var notificationOf: (View) -> StatusBarNotification?
    private val bubbleId = androidId("bubble_button")
    private val containerId = androidId("actions_container_layout")
    private val legacyId = androidId("actions_container")
    private val pull = NotificationPull(host)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pinned = WeakHashMap<View, Boolean>()

    private fun androidId(name: String) = host.app.resources.getIdentifier(name, "id", "android")

    private fun eligible(sbn: StatusBarNotification?): PendingIntent? {
        if (
            sbn == null ||
                !host.config.enabled ||
                !host.config.ongoingNotifications && !sbn.isClearable
        )
            return null
        val n = sbn.notification
        // Chat apps can attach bubble metadata even when this is an ordinary banner.
        val bubble = if (host.config.flyme) n.flags and Notification.FLAG_BUBBLE != 0
            else n.bubbleMetadata != null
        if (
            n.fullScreenIntent != null ||
                n.category == Notification.CATEGORY_CALL ||
                n.category == Notification.CATEGORY_ALARM ||
                bubble
        )
            return null
        return n.contentIntent?.takeIf {
            it.isActivity && it.creatorUserHandle == android.os.Process.myUserHandle()
        }
    }

    private fun isBanner(row: View): Boolean {
        if (
            row.field("mIsHeadsUp") != true ||
                row.call("isPinned") != true ||
                row.field("mHeadsupDisappearRunning") == true
        )
            return false
        // SystemUI can keep the row pinned after the notification shade opens.
        val stack = generateSequence(row.parent) { it.parent }.firstOrNull(stackType::isInstance)
        return stack?.field("mIsExpanded") == false && !row.hasWindowFocus()
    }

    private fun headsUp(row: View): StatusBarNotification? {
        if (host.config.flyme || !host.config.headsUp || !isBanner(row)) return null
        val content = row.field("mPrivateLayout") as? View ?: return null
        return notificationOf(content)?.takeIf { eligible(it) != null }
    }

    private fun unbind(button: ImageView) {
        val old = buttons.remove(button) ?: return
        button.visibility = View.GONE
        button.setOnClickListener(null)
        generateSequence(button.parent as? View) { it.parent as? View }
            .firstOrNull { it.id == containerId || it.id == legacyId }
            ?.visibility = old
    }

    private fun bind(content: View, layout: View) {
        val button = layout.findViewById<ImageView>(bubbleId) ?: return
        val container =
            layout.findViewById<View>(containerId) ?: layout.findViewById<View>(legacyId) ?: return
        unbind(button)
        if (button.visibility == View.VISIBLE) return
        if (host.config.flyme || !host.config.notification || eligible(notificationOf(content)) == null) return
        buttons[button] = container.visibility
        button.setImageDrawable(resources.getDrawable(R.drawable.ic_window, null))
        button.contentDescription = "小窗打开"
        button.setOnClickListener {
            if (host.config.flyme || !host.config.notification || !host.active()) return@setOnClickListener
            val sbn = notificationOf(content) ?: return@setOnClickListener
            val intent = eligible(sbn) ?: return@setOnClickListener
            val rect = Rect()
            if (!layout.getGlobalVisibleRect(rect)) return@setOnClickListener
            val row = content.field("mContainingNotification") as View
            if (isBanner(row)) {
                if (launch(intent, RectF(rect))) dismissBanner(row, sbn.key)
            } else {
                host.collapse()
                launch(intent, RectF(rect))
            }
        }
        button.visibility = View.VISIBLE
        container.visibility = View.VISIBLE
    }

    // Refresh existing rows too. Changing preferences does not reinflate RemoteViews.
    fun refresh() {
        finishLaunch()
        pinned.clear()
        val global = Class.forName("android.view.WindowManagerGlobal").call("getInstance")!!
        fun visit(v: View) {
            if (rowType.isInstance(v)) {
                v.invalidate()
                val content = v.field("mPrivateLayout") as? View ?: return
                for (key in listOf("mExpandedChild", "mHeadsUpChild")) (content.field(key) as? View)
                    ?.let { bind(content, it) }
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) visit(v.getChildAt(i))
        }
        for (root in global.call("getWindowViews") as List<*>) visit(root as View)
    }

    fun detach() {
        pull.clear()
        pinned.keys.forEach { it.invalidate() }
        buttons.keys.toList().forEach(::unbind)
    }

    // PendingIntent creators need not be the package that owns the resulting task.
    private val setCookie =
        ActivityOptions::class.java.getMethod("setLaunchCookie", IBinder::class.java)
    @Volatile private var cookie: IBinder? = null
    private var source: RectF? = null
    private val timeout = Runnable { finishLaunch() }

    private fun launchOptions(rect: RectF, intent: PendingIntent, explicitLaunch: Boolean = true): android.os.Bundle {
        // For a chooser, wait for the task callback to pick the package.
        val activity = runCatching {
            val targets = intent.call("queryIntentComponents", 0) as List<*>
            (targets.singleOrNull() as? ResolveInfo)?.activityInfo
        }.getOrNull()
        // Hyper keeps its default launch frame for ordinary notifications.
        val opts = host.launchOptions(activity?.takeIf { !explicitLaunch || host.screenRatio(it.packageName, it) })
        if (explicitLaunch) opts.pendingIntentBackgroundActivityStartMode =
            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
        val token = Binder()
        setCookie.invoke(opts, token)
        source = rect
        cookie = token
        host.main.removeCallbacks(timeout)
        host.main.postDelayed(timeout, 2000)
        return opts.toBundle()
    }

    private fun launch(intent: PendingIntent, rect: RectF): Boolean {
        return try {
            intent.send(host.app, 0, null, null, null, null, launchOptions(rect, intent))
            true
        } catch (_: PendingIntent.CanceledException) {
            finishLaunch()
            false
        }
    }

    fun matches(info: RunningTaskInfo): Boolean {
        val token = cookie ?: return false
        return info.call("containsLaunchCookie", token) == true
    }

    fun take(info: RunningTaskInfo): Launch? {
        if (!matches(info)) return null
        val result = Launch(RectF(source!!), notification = true, notificationIcon = pull.icon)
        finishLaunch()
        return result
    }

    private fun finishLaunch() {
        host.main.removeCallbacks(timeout)
        cookie = null
        source = null
        pull.clear()
    }

    fun draw(canvas: Canvas) = pull.draw(canvas)

    private fun dismissBanner(row: View, key: String) {
        val manager = row.field("mHeadsUpManager")!!
        // Suppress the system fly-out. The dragged card already owns the exit.
        val remove =
            manager.javaClass.methods.firstOrNull {
                it.name == "removeNotification" && it.parameterCount == 4
            }
        if (remove != null) {
            remove.invoke(manager, key, true, false, TAG)
            return
        }
        val optimized =
            manager.javaClass.methods.firstOrNull {
                it.name == "removeNotification\$1" && it.parameterCount == 3
            }
        if (optimized != null) optimized.invoke(manager, key, TAG, false)
        else manager.call("removeNotification", key, true, TAG)
    }

    private fun flymeClickEnabled(): Boolean {
        val config = host.config
        return config.flyme && config.enabled &&
            (if (host.wideScreen) config.flymeLandscapeNotification else config.flymePortraitNotification) &&
            host.active()
    }

    // Let SystemUI validate the row, dismiss the shade and handle auto-cancel.
    // Modify only the content intent SystemUI actually sends for this click.
    private fun installFlymeClick(entry: Entry, loader: ClassLoader) {
        val click = Class.forName("com.android.systemui.statusbar.notification.NotificationClicker", false, loader)
            .getDeclaredMethod("onClick", View::class.java)
        val send = PendingIntent::class.java.declaredMethods.first {
            it.name == "sendAndReturnResult" && it.parameterCount == 7
        }
        class Click(val intent: PendingIntent)
        val pending = java.util.concurrent.atomic.AtomicReference<Click?>()
        entry.hook(click).intercept { chain ->
            pending.set(null)
            val row = chain.getArg(0) as? View
            // SystemUI unpins the banner before sending its PendingIntent.
            if (row != null && rowType.isInstance(row) && flymeClickEnabled() && isBanner(row)) {
                val layout = row.field("mPrivateLayout") as? View
                val intent = layout?.let { eligible(notificationOf(it)) }
                if (intent != null) {
                    val current = Click(intent)
                    pending.set(current)
                    host.main.postDelayed({ pending.compareAndSet(current, null) }, 1500)
                }
            }
            chain.proceed()
        }
        entry.hook(send).intercept { chain ->
            val current = pending.get()
            if (current == null || current.intent != chain.thisObject || !pending.compareAndSet(current, null) ||
                !flymeClickEnabled()) return@intercept chain.proceed()
            val args = chain.args.toTypedArray()
            val options = android.os.Bundle()
            (args[6] as? android.os.Bundle)?.let(options::putAll)
            options.putAll(launchOptions(RectF(), current.intent, explicitLaunch = false))
            args[6] = options
            chain.proceed(args)
        }
    }

    fun install(entry: Entry, loader: ClassLoader) {
        val base = "com.android.systemui.statusbar.notification.row."
        val content = loader.loadClass(base + "NotificationContentView")
        rowType = loader.loadClass(base + "ExpandableNotificationRow")
        stackType =
            loader.loadClass(
                "com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout"
            )
        entry
            .hook(stackType.getDeclaredMethod("setIsExpanded", Boolean::class.javaPrimitiveType))
            .intercept { chain ->
                val stack = chain.thisObject as ViewGroup
                val changed = stack.field("mIsExpanded") != chain.getArg(0)
                val result = chain.proceed()
                if (changed) {
                    for (i in 0 until stack.childCount) {
                        val row = stack.getChildAt(i)
                        if (rowType.isInstance(row) && row.field("mIsHeadsUp") == true)
                            row.invalidate()
                    }
                }
                result
            }
        val sbn =
            content.declaredFields.firstOrNull { it.name == "mSbn" }?.apply { isAccessible = true }
        notificationOf = { view ->
            (if (sbn != null) sbn.get(view) else view.call("getContainingRowSbn"))
                as? StatusBarNotification
        }
        val apply = content.declaredMethods.firstOrNull { it.name == "applyBubbleAction" }
        if (apply != null)
            entry.hook(apply).intercept { chain ->
                val layout = chain.getArg(0) as? View ?: return@intercept chain.proceed()
                val button = layout.findViewById<ImageView>(bubbleId)
                if (button != null) unbind(button)
                val result = chain.proceed()
                bind(chain.thisObject as View, layout)
                result
            }

        entry.hook(rowType.getDeclaredMethod("dispatchDraw", Canvas::class.java)).intercept { chain
            ->
            val row = chain.thisObject as View
            val result = chain.proceed()
            if (headsUp(row) == null) {
                pinned.remove(row)
                return@intercept result
            }
            pinned[row] = true
            val canvas = chain.getArg(0) as Canvas
            val x = row.width / 2f
            val y = (row.field("mActualHeight") as Int) - host.dp(9)
            val w = host.density * 28.5f
            val r = host.density * 1.75f
            val night = row.resources.configuration.isNightModeActive
            paint.color = if (night) 0x55ffffff else 0x33000000
            canvas.drawRoundRect(x - w, y - r, x + w, y + r, r, r, paint)
            result
        }

        // Claim a vertical drag before both the shade and HeadsUpTouchHelper can expand.
        val shade = loader.loadClass("com.android.systemui.shade.NotificationShadeWindowView")
        entry
            .hook(shade.getDeclaredMethod("dispatchTouchEvent", MotionEvent::class.java))
            .intercept { chain ->
                val event = chain.getArg(0) as MotionEvent
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    if (
                        cookie == null &&
                            host.config.headsUp &&
                            pinned.isNotEmpty() &&
                            host.active()
                    ) {
                        for (row in pinned.keys) {
                            val current = headsUp(row) ?: continue
                            if (row.isShown && pull.down(row, current, event)) break
                        }
                    }
                    return@intercept chain.proceed()
                }
                if (
                    !pull.handle(
                        event,
                        {
                            val cancel = MotionEvent.obtain(event)
                            cancel.action = MotionEvent.ACTION_CANCEL
                            chain.proceed(arrayOf(cancel))
                            cancel.recycle()
                        },
                    ) { row, key, rect ->
                        val current = headsUp(row)
                        if (
                            current?.key == key &&
                                host.active() &&
                                launch(current.notification.contentIntent, rect)
                        ) {
                            dismissBanner(row, key)
                        } else pull.clear()
                    }
                )
                    return@intercept chain.proceed()
                true
            }
        runCatching { installFlymeClick(entry, loader) }.onFailure {
            android.util.Log.w(TAG, "Flyme notification click unavailable", it)
        }
        host.main.post { refresh() }
    }
}
