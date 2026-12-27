package io.github.freeform

import android.app.ActivityManager.RunningTaskInfo
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.Drawable
import android.os.*
import android.view.*
import java.util.WeakHashMap
import kotlin.math.*

fun selectSplit(view: View, container: Any) {
    // Quickstep can infer the stage only on large screens. The left target selects
    // STAGE_POSITION_TOP_OR_LEFT on both phone orientations.
    val event =
        view.javaClass.classLoader!!
            .loadClass("com.android.launcher3.logging.StatsLogManager\$LauncherEvent")
            .getField("LAUNCHER_OVERVIEW_ACTIONS_SPLIT")
            .get(null)
    view.call("initiateSplitSelect", container, 0, event)
}

private fun RectF.inner(ratio: Float): RectF {
    val w = min(width() * 5 / 6, height() * .84f * ratio)
    val h = w / ratio
    return RectF(centerX() - w / 2, centerY() - h / 2, centerX() + w / 2, centerY() + h / 2)
}

class Cards {
    var wall: Bitmap? = null
    private val frames = linkedMapOf<Int, Bundle>()
    private val bound = WeakHashMap<View, Drawable>()

    private var recentsView = java.lang.ref.WeakReference<View>(null)

    fun background(intent: Intent) {
        val id = intent.getIntExtra("id", -1)
        frames[id] = intent.extras!!
        if (frames.size > 8) frames.remove(frames.keys.first())
        val card = recentsView.get()?.call("getTaskViewByTaskId", id) as? View
        if (card != null) bind(card)
    }

    fun remove(ids: IntArray) {
        for (id in ids) frames.remove(id)
    }

    fun save(state: Bundle) {
        state.putBundle(
            "frames",
            Bundle().apply { frames.forEach { (id, data) -> putBundle(id.toString(), data) } },
        )
    }

    fun install(entry: Entry, taskView: Class<*>, saved: Bundle?) {
        saved?.getBundle("frames")?.let { data ->
            for (id in data.keySet()) frames[id.toInt()] = data.getBundle(id)!!
        }
        // The inset preview is only for overview. Quickstep cross-fades the snapshot
        // with a fullscreen leash, so keeping the inset here draws the app twice.
        for (method in taskView.declaredMethods.filter { it.name == "launchWithAnimation" }) {
            entry.hook(method).intercept { chain ->
                val result = chain.proceed()
                if (result != null && (frames.isNotEmpty() || bound.isNotEmpty())) {
                    val card = chain.thisObject as View
                    // A task can move to front before isVisible becomes true. Drop
                    // its stored preview too, so the next bind uses the new snapshot.
                    remove(card.call("getTaskIds") as IntArray)
                    bind(card)
                }
                result
            }
        }
        val tracker = taskView.classLoader!!.loadClass("com.android.quickstep.TopTaskTracker")
        for (m in tracker.declaredMethods) when (m.name) {
            "onTaskRemoved" ->
                entry.hook(m).intercept { chain ->
                    val id = chain.getArg(0) as Int
                    frames.remove(id)
                    chain.proceed()
                }
            "onTaskMovedToFront" ->
                if (m.parameterTypes[0] == RunningTaskInfo::class.java)
                    entry.hook(m).intercept { chain ->
                        val info = chain.getArg(0) as RunningTaskInfo
                        if (info.mode == 1 && info.isVisible) frames.remove(info.taskId)
                        chain.proceed()
                    }
        }
    }

    fun clear() {
        for ((view, drawable) in bound) view.overlay.remove(drawable)
        bound.clear()
        frames.clear()
    }

    fun refresh(recents: View) {
        recentsView = java.lang.ref.WeakReference(recents)
        if (frames.isNotEmpty()) {
            val tasks = atm.call("getTasks", 100, false, false, 0) as List<*>
            for (item in tasks) {
                val task = item as RunningTaskInfo
                val b = frames[task.taskId] ?: continue
                if (
                    task.tokenHandle != b.getParcelable("token", Parcelable::class.java) ||
                        task.isVisible
                )
                    frames.remove(task.taskId)
            }
        }
        for (card in recents.call("getTaskViews") as Iterable<*>) bind(card as View)
    }

    fun bind(card: View) {
        for (container in card.call("getTaskContainers") as List<*>) {
            val snapshot = container!!.call("getSnapshotView") as View
            bound.remove(snapshot)?.let { snapshot.overlay.remove(it) }
            if (frames.isEmpty()) continue
            val id = container.call("getTask")!!.field("key")!!.field("id") as Int
            val frame = frames[id] ?: continue
            val thumb = frame.getParcelable("frame", Bitmap::class.java) ?: continue
            val ratio = frame.getFloat("ratio")
            val overlay =
                object : Drawable() {
                    private val ink = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                    private val view = java.lang.ref.WeakReference(snapshot)

                    override fun draw(c: Canvas) {
                        val tile = view.get() ?: return
                        val r = RectF(0f, 0f, tile.width.toFloat(), tile.height.toFloat())
                        backdrop(c, r, ink)
                        val inner = r.inner(ratio)
                        c.preview(thumb, inner, inner.width() * .074f, ink)
                    }

                    override fun setAlpha(alpha: Int) {}

                    override fun setColorFilter(filter: ColorFilter?) {}

                    @Deprecated("Drawable") override fun getOpacity() = PixelFormat.OPAQUE
                }
            val size = card.resources.displayMetrics
            overlay.setBounds(0, 0, size.widthPixels, size.heightPixels)
            bound[snapshot] = overlay
            snapshot.overlay.add(overlay)
        }
    }

    private fun backdrop(c: Canvas, r: RectF, p: Paint) {
        p.color = 0xff444c58.toInt()
        val bitmap = wall
        if (bitmap != null) c.drawBitmap(bitmap, null, r, p) else c.drawRect(r, p)
        p.shader =
            LinearGradient(
                0f,
                r.top,
                0f,
                r.bottom,
                0x99081523.toInt(),
                0x66ededf0,
                Shader.TileMode.CLAMP,
            )
        c.drawRect(r, p)
        p.shader = null
    }
}
