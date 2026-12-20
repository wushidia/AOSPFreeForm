package io.github.freeform

import android.app.WallpaperManager
import android.content.*
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.os.*
import android.util.Log
import android.view.*

const val LAUNCHER = "com.android.launcher3"
private const val TO_SHELL = "$PACKAGE.RECENTS"
private const val TO_HOME = "$PACKAGE.QUICKSTEP"

enum class Origin {
    FULL,
    HOT,
}

// Only the initial Binder exchange crosses ActivityManager. Snapshots travel through
// ResultReceiver so their hardware buffers never become broadcast extras.
abstract class RecentsChannel(val app: android.app.Application) : BroadcastReceiver() {
    private val home = app.packageName == LAUNCHER
    private var peer: ResultReceiver? = null
    private val receiver =
        object : ResultReceiver(Handler(Looper.getMainLooper())) {
            override fun onReceiveResult(resultCode: Int, resultData: Bundle) {
                receive(Intent().replaceExtras(resultData))
            }
        }

    private fun connect(event: String) {
        app.sendBroadcast(
            Intent(if (home) TO_SHELL else TO_HOME).apply {
                setPackage(if (home) SYSTEM_UI else LAUNCHER)
                addFlags(Intent.FLAG_RECEIVER_FOREGROUND or Intent.FLAG_RECEIVER_REGISTERED_ONLY)
                putExtra("event", event)
                putExtra("receiver", receiver)
            },
            "android.permission.STATUS_BAR_SERVICE",
        )
    }

    fun listen() {
        app.registerReceiver(
            this,
            IntentFilter(if (home) TO_HOME else TO_SHELL),
            "android.permission.STATUS_BAR_SERVICE",
            null,
            Context.RECEIVER_EXPORTED,
        )
        connect(if (home) "ready" else "connect")
    }

    override fun onReceive(context: Context, intent: Intent) {
        peer = intent.getParcelableExtra("receiver", ResultReceiver::class.java)
        when (intent.getStringExtra("event")) {
            "connect" -> connect("ready")
            "ready" -> {
                connect("linked")
                receive(intent)
            }
        }
    }

    abstract fun receive(intent: Intent)

    fun signal(event: String, id: Int = -1, data: Intent.() -> Unit = {}) {
        val message =
            Intent().apply {
                putExtra("event", event)
                putExtra("id", id)
                data()
            }
        peer?.send(0, message.extras)
    }
}

fun Canvas.preview(bitmap: Bitmap?, box: RectF, radius: Float, paint: Paint) {
    save()
    clipPath(Path().apply { addRoundRect(box, radius, radius, Path.Direction.CW) })
    if (bitmap != null) {
        val source = Rect(0, 0, bitmap.width, bitmap.height)
        val targetRatio = box.width() / box.height()
        val sourceRatio = bitmap.width.toFloat() / bitmap.height
        if (sourceRatio < targetRatio) {
            source.bottom = (bitmap.width / targetRatio).toInt()
        } else if (sourceRatio > targetRatio) {
            val width = (bitmap.height * targetRatio).toInt()
            source.inset((bitmap.width - width) / 2, 0)
        }
        drawBitmap(bitmap, source, box, paint)
    } else drawColor(0xff55575c.toInt())
    restore()
}

class RecentsBridge(private val host: Windows) : RecentsChannel(host.app) {
    @Volatile var connected = false
    private var overview = false
    private val wallpaper by lazy {
        val wall =
            (app.getSystemService(WallpaperManager::class.java).drawable as? BitmapDrawable)?.bitmap
        wall?.let {
            var image = it
            for (size in listOf(360, 180, 90, 45, 22, 12)) image =
                Bitmap.createScaledBitmap(image, size, size * 2, true)
            image
        }
    }
    private val curtain =
        object : View(app) {
            val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
            val box = RectF()
            var backgroundAmount = 0f
            var border = 0f
            var image: Bitmap? = null
            var radius = 0f
            var neighbor: Bitmap? = null
            var targets = 0f

            private fun target(c: Canvas, x: Float, mini: Boolean) {
                val u = minOf(width, height) / 1200f
                c.save()
                c.translate(x, 346 * u)
                c.scale(u, u)
                paint.color = Color.argb((targets * 72).toInt(), 160, 166, 174)
                c.drawCircle(0f, 0f, 75f, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 4.5f
                paint.color = Color.argb((targets * 255).toInt(), 255, 255, 255)
                if (mini) {
                    c.drawRoundRect(-23f, -29f, 23f, 29f, 7f, 7f, paint)
                    c.drawRoundRect(-4f, -18f, 12f, 7f, 3f, 3f, paint)
                } else {
                    c.drawRoundRect(-23f, -22f, 23f, -4f, 5f, 5f, paint)
                    c.drawRoundRect(-23f, 5f, 23f, 23f, 5f, 5f, paint)
                }
                paint.style = Paint.Style.FILL
                c.restore()
            }

            override fun onDraw(canvas: Canvas) {
                if (hotId >= 0) {
                    for (t in host.tasks.values) if (t.visible && t.id != hotId)
                        canvas.clipOutPath(
                            Path().apply {
                                addRoundRect(t.visual, t.radius, t.radius, Path.Direction.CW)
                            }
                        )
                }
                if (backgroundAmount > 0f) {
                    paint.alpha = (255 * backgroundAmount).toInt()
                    wallpaper?.let { canvas.drawBitmap(it, null, host.screen, paint) }
                    canvas.drawColor(Color.argb((backgroundAmount * 87).toInt(), 20, 21, 24))
                }
                if (targets > 0f) {
                    val x = minOf(width, height) * 176f / 1200
                    target(canvas, x, false)
                    target(canvas, width - x, true)
                    neighbor?.let {
                        paint.alpha = (targets * 255).toInt()
                        val rect =
                            RectF(-width * .22f, height * .172f, width * .237f, height * .599f)
                        rect.offset(-width * .25f * (1 - targets), 0f)
                        canvas.preview(it, rect, host.dp(18).toFloat(), paint)
                    }
                }
                if (border > 0f) {
                    paint.color = Color.argb((border * 78).toInt(), 255, 255, 255)
                    val r = host.dp(11) * border
                    canvas.drawRoundRect(
                        RectF(box).apply { inset(-r, -r) },
                        radius + r,
                        radius + r,
                        paint,
                    )
                }
                paint.alpha = 255
                canvas.preview(image, box, radius, paint)
            }
        }
    private val motion = Motion()
    private var showing = false
    private var attached = false
    private var hotId = -1
    private var landingTask: android.app.ActivityManager.RunningTaskInfo? = null
    private var prepared = emptyList<FloatingTask>()
    private var focusedBefore: FloatingTask? = null
    private val follow = Follow(curtain.box) { curtain.invalidate() }
    private var resized = false
    private var controlsReady = false
    private var waiting = false
    private var fading = false
    private val resizeTimeout = Runnable {
        resized()
        if (!fading) clear()
    }
    private var landed = false
    private var home = false
    private var tracking = false

    fun prepare() {
        if (!connected) {
            host.overview()
            return
        }
        prepared = host.tasks.values.filter { it.mode == Mode.NORMAL && it.visible && !it.exiting }
        focusedBefore = prepared.firstOrNull { it.info.focused }
        // Shell cancels recents if a focusable always-on-top task joins the transition.
        for (task in prepared) change(task.token) { focus(false) }
    }

    private fun release(restore: Boolean = false) {
        for (task in prepared) if (
            host.tasks[task.id] === task && task.mode == Mode.NORMAL && !task.exiting
        )
            change(task.token) { focus(true) }
        val previous = focusedBefore
        if (
            restore &&
                previous != null &&
                host.tasks[previous.id] === previous &&
                previous.visible &&
                previous.mode == Mode.NORMAL &&
                !previous.exiting
        ) {
            atm.call("setFocusedTask", previous.id)
        }
        prepared = emptyList()
        focusedBefore = null
        if (!showing) detachCurtain()
    }

    fun start() {
        listen()
    }

    fun warm() = attach()

    fun sync() {
        if (connected) signal("tasks") { putExtra("active", host.tasks.keys.toIntArray()) }
    }

    fun detach() {
        app.unregisterReceiver(this)
        clear()
    }

    fun background(task: FloatingTask) {
        // Publish through WM before the exit hides the task. Quickstep enables
        // its screenshot action from the actual snapshot, not our overlay.
        val snapshot = taskSnapshot(task.id, updateCache = true) ?: return
        if (!connected) return
        val thumb =
            if (snapshot.width <= 576) snapshot
            else
                Bitmap.createScaledBitmap(
                    snapshot,
                    576,
                    snapshot.height * 576 / snapshot.width,
                    true,
                )
        signal("background", task.id) {
            putExtra("frame", thumb)
            putExtra("token", task.token as Parcelable)
            putExtra("ratio", task.logical.width().toFloat() / task.logical.height())
        }
    }

    fun leaveOverview(id: Int): Boolean {
        if (!overview) return false
        overview = false
        signal("home", id)
        return true
    }

    override fun receive(intent: Intent) {
        val event = intent.getStringExtra("event")
        val id = intent.getIntExtra("id", -1)
        if (event == "ready") {
            connected = true
            sync()
            host.main.post { signal("wall") { putExtra("wall", wallpaper) } }
            return
        }
        if (!host.active()) return
        when (event) {
            "overview" -> {
                overview = true
                prepared = emptyList()
                focusedBefore = null
                host.overview()
            }
            "left" -> {
                overview = false
                release()
            }
            "release" -> release(intent.getBooleanExtra("restore", false))
            "restore" -> host.tasks[id]?.takeIf { it.mode == Mode.MINI }?.restore()
            "hold" ->
                begin(
                    id,
                    intent.getParcelableExtra("neighbor", Bitmap::class.java),
                    intent.getParcelableExtra("start", RectF::class.java)!!,
                )
            "move" ->
                if (hotId == id) {
                    if (!tracking) {
                        motion.stop()
                        tracking = true
                        curtain.targets = 1f
                        curtain.border = 0f
                    }
                    val x = intent.getFloatExtra("x", .5f)
                    val y = intent.getFloatExtra("y", .55f)
                    follow.move(
                        center().apply {
                            offset(
                                (x - .5f) * host.screen.width() * .76f,
                                (y - .55f) * host.screen.height() * .35f,
                            )
                        }
                    )
                }
            "hover",
            "split",
            "back" -> if (hotId == id) hover(event)
            "land" -> if (hotId == id) land()
            "cancel" -> if (hotId == id) clear()
            "mini" ->
                if (hotId == id) {
                    home = true
                    handoff()
                }
        }
    }

    private fun attach() {
        if (attached) return
        val lp = host.layout("Preview", -1, -1)
        lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        curtain.alpha = 0f
        host.wm.addView(curtain, lp)
        attached = true
    }

    private fun detachCurtain() {
        if (!attached) return
        host.wm.removeViewImmediate(curtain)
        attached = false
    }

    private fun show() {
        if (showing) return
        attach()
        curtain.alpha = 1f
        showing = true
        curtain.invalidate()
    }

    private fun center(): RectF {
        val w = host.screen.width().toFloat()
        val h = host.screen.height().toFloat()
        return RectF(.265f * w, .157f * h, .727f * w, .618f * h)
    }

    private fun begin(id: Int, neighbor: Bitmap?, start: RectF) {
        clear(keepAttached = true)
        hotId = id
        curtain.neighbor = neighbor
        curtain.image = taskSnapshot(id)
        // Match the live tile before moving it. Crossfading two different rectangles
        // shows a second row of controls while the launcher is still drawing underneath.
        val dest = center()
        curtain.box.set(start)
        curtain.radius = host.dp(20).toFloat()
        curtain.backgroundAmount = 1f
        show()
        motion.play(210) { s, end ->
            curtain.box.interpolate(start, dest, if (end) 1f else spring(s, .95f, .19f))
            curtain.targets = if (end) 1f else sine(s / .21f)
            curtain.invalidate()
        }
    }

    private fun hover(event: String) {
        tracking = false
        follow.stop()
        val w = host.screen.width().toFloat()
        val h = host.screen.height().toFloat()
        val start = RectF(curtain.box)
        val end =
            when (event) {
                "hover" -> RectF(.767f * w, .087f * h, .97f * w, .252f * h)
                "split" -> RectF(.05f * w, .065f * h, .95f * w, .47f * h)
                else -> center()
            }
        val t = curtain.targets
        val b = curtain.border
        val r = curtain.radius
        curtain.backgroundAmount = 1f
        motion.play(290) { s, last ->
            val p = if (last) 1f else spring(s, .95f, .23f)
            curtain.box.interpolate(start, end, p)
            curtain.border = mix(b, if (event == "back") 0f else 1f, sine(s / .13f))
            curtain.targets = mix(t, if (event == "back") 1f else 0f, sine(s / .13f))
            curtain.radius = mix(r, host.dp(if (event == "hover") 10 else 20).toFloat(), p)
            curtain.invalidate()
        }
    }

    private fun land() {
        follow.stop()
        val from = RectF(curtain.box)
        val task =
            host.recentTasks().firstOrNull { it.taskId == hotId && it.standard && it.mode == 1 }
                ?: return clear()
        landingTask = task
        val dest = host.miniDestination(host.frameFor(task), true, host.safe.top.toFloat())
        val radius = curtain.radius
        curtain.targets = 0f
        motion.play(
            505,
            {
                landed = true
                handoff()
            },
        ) { s, end ->
            val p = if (end) 1f else spring(s, .95f, .4f)
            curtain.box.interpolate(from, dest, p)
            curtain.radius = mix(radius, host.dp(12).toFloat(), p)
            curtain.backgroundAmount = 1 - sine((s - .16f) / .345f)
            curtain.border = 1f - .35f * p
            curtain.invalidate()
        }
    }

    private fun handoff() {
        if (!home || !landed) return
        val task = landingTask ?: return
        Log.i(TAG, "mini from recents $hotId at ${curtain.box}")
        host.convert(task, Launch(RectF(curtain.box), null, false, Origin.HOT, curtain.image))
    }

    fun hold(source: Launch, start: () -> Unit) {
        motion.stop()
        if (source.origin == Origin.HOT || source.frame == null) {
            start()
            return
        }
        curtain.box.set(source.rect)
        curtain.image = source.frame
        curtain.radius = 0f
        curtain.backgroundAmount = 0f
        show()
        curtain.viewTreeObserver.registerFrameCommitCallback {
            if (showing && curtain.image === source.frame) start()
        }
        curtain.invalidate()
    }

    fun reveal(id: Int) = if (id == hotId && landed) 1f - curtain.alpha else 1f

    fun resizeSignal(
        task: android.app.ActivityManager.RunningTaskInfo
    ): SurfaceControl.Transaction {
        // WM merges this with the main window's next draw. A stopped or removed
        // client can skip that draw, so do not leave the preview over the launcher.
        host.main.postDelayed(resizeTimeout, 750)
        return SurfaceControl.Transaction().addTransactionCommittedListener(host.app.mainExecutor) {
            if (landingTask === task) resized()
        }
    }

    private fun resized() {
        resized = true
        host.tasks[hotId]?.let(::visible)
    }

    private val frameReady =
        object : Runnable {
            override fun run() {
                val task = host.tasks[hotId]
                if (task == null || !resized || !controlsReady || fading || !task.visible) {
                    waiting = false
                    return
                }
                val frame = taskSnapshot(task.id, updateCache = true)
                if (
                    frame != null &&
                        frame.width == task.logical.width() &&
                        frame.height == task.logical.height()
                ) {
                    waiting = false
                    fade(task)
                } else host.main.postDelayed(this, 32)
            }
        }

    fun visible(task: FloatingTask) {
        if (task.id != hotId || !resized || !controlsReady || waiting || fading || !task.visible)
            return
        waiting = true
        frameReady.run()
    }

    private fun fade(task: FloatingTask) {
        host.main.removeCallbacks(resizeTimeout)
        fading = true
        motion.play(170, ::clear) { seconds, end ->
            val p = (seconds / .17f).coerceIn(0f, 1f)
            curtain.alpha = if (end) 0f else 1 - p * p * (3 - 2 * p)
            task.render()
        }
    }

    fun appeared(task: FloatingTask) {
        sync()
        if (task.id == hotId && landed) {
            host.decor.viewTreeObserver.registerFrameCommitCallback {
                if (host.tasks[hotId] === task) {
                    controlsReady = true
                    visible(task)
                }
            }
            host.decor.invalidate()
            return
        }
        if (!showing || task.snapshot !== curtain.image) return
        val preview = curtain.image
        host.decor.viewTreeObserver.registerFrameCommitCallback {
            if (showing && curtain.image === preview) clear()
        }
        host.decor.invalidate()
    }

    fun clear(keepAttached: Boolean = false) {
        val task = host.tasks[hotId]
        host.main.removeCallbacks(resizeTimeout)
        host.main.removeCallbacks(frameReady)
        hotId = -1
        resized = false
        controlsReady = false
        waiting = false
        fading = false
        tracking = false
        landingTask = null
        landed = false
        home = false
        follow.stop()
        curtain.targets = 0f
        curtain.neighbor = null
        motion.stop()
        if (!keepAttached) detachCurtain()
        showing = false
        curtain.alpha = if (keepAttached) 0f else 1f
        task?.render()
        curtain.border = 0f
        curtain.backgroundAmount = 0f
        curtain.image = null
    }
}
