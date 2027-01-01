package io.github.freeform

import android.app.ActivityManager.RunningTaskInfo
import android.graphics.*
import android.os.Handler
import android.util.SparseArray
import java.util.Optional

data class Pane(val id: Int, val position: Int, val bounds: RectF, val focused: Boolean)

class Split(private val host: Windows) {
    // Android 17 sends the old pair out in a follow-up TRANSIT_SPLIT_CANCEL.
    // Only bring the root forward if both stages are replacing children.
    internal fun installPairSwitch(entry: Entry, loader: ClassLoader) {
        val shell = "com.android.wm.shell."
        val coordinator = loader.loadClass(shell + "splitscreen.StageCoordinator")
        val operator = coordinator.declaredFields.firstOrNull { it.name == "mStageOrderOperator" }
            ?.apply { isAccessible = true }
        val transitions = shell + "transition.Transitions"
        val start = loader.loadClass(transitions).getDeclaredMethod(
            "startTransition", Int::class.javaPrimitiveType,
            Class.forName("android.window.WindowContainerTransaction"),
            loader.loadClass(transitions + "\$TransitionHandler"),
        )
        entry.hook(start).intercept { chain ->
            val handler = chain.getArg(2)
            if (chain.getArg(0) == 1026 && host.config.enabled && handler?.javaClass == coordinator) {
                val wct = chain.getArg(1)!!
                val stages = operator?.get(handler)?.call("getActiveStages") as? List<*>
                    ?: listOf(handler.field("mMainStage"), handler.field("mSideStage"))
                if (replacesPair(wct, stages)) {
                    val root = handler.field("mSplitRootTaskInfo") as RunningTaskInfo
                    wct.call("reorder", root.tokenHandle, true)
                }
            }
            chain.proceed()
        }
    }

    private fun replacesPair(wct: Any, stages: List<*>): Boolean {
        if (stages.size != 2) return false
        val removed = (wct.call("getHierarchyOps") as List<*>).mapNotNull { op ->
            if (op!!.call("isReparent") == true && op.call("getNewParent") == null &&
                op.call("getToTop") == false) op.call("getContainer") else null
        }
        return stages.all { stage ->
            val children = stage!!.field("mChildrenTaskInfo") as SparseArray<*>
            val leaving = (0 until children.size()).count { i ->
                children.valueAt(i)!!.field("token")!!.call("asBinder") in removed
            }
            leaving in 1 until children.size()
        }
    }

    private val controller by lazy {
        val component = host.wmComponent ?: return@lazy null
        val impl =
            (component.call("getSplitScreen") as Optional<*>).orElse(null) ?: return@lazy null
        impl.field("this$0")
    }
    private val main
        get() = controller!!.field("mMainHandler") as Handler

    private val stage
        get() = controller!!.field("mStageCoordinator")!!

    var panes = listOf<Pane>()
    private var managed = emptyMap<Int, RunningTaskInfo>()

    fun resume(ids: IntArray) {
        if (ids.isEmpty() || !host.config.enabled) return
        val pair = host.recentTasks().filter { it.taskId in ids && it.mode == 6 && it.isVisible }
        if (pair.size == 2) {
            updateActivities(pair)
            refresh()
        }
    }

    // A pane may switch activities without changing its task or its bounds.
    private fun updateActivities(next: List<RunningTaskInfo>) {
        val current = next.associateBy { it.taskId }
        for ((id, old) in managed) {
            if (id !in current && id !in host.tasks)
                change(old.tokenHandle) { fullscreenActivities(false) }
        }
        for ((id, info) in current) {
            val old = managed[id]
            if (
                old == null ||
                    old.tokenHandle != info.tokenHandle ||
                    old.topActivity != info.topActivity ||
                    old.numActivities != info.numActivities
            )
                change(info.tokenHandle) { fullscreenActivities(true) }
        }
        managed = current
    }

    fun available(task: FloatingTask) =
        controller != null &&
            task.info.field("supportsMultiWindow") == true &&
            host.recentTasks().any {
                it.taskId != task.id &&
                    it.standard &&
                    it.isVisible &&
                    it.mode == 1 &&
                    it.field("supportsMultiWindow") == true
            }

    private var frame: Bitmap? = null
    private var frameTask = -1
    private var returning = false
    private val frameRect = RectF()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val fade = Motion()
    val drawing
        get() = panes.isNotEmpty() || frame != null

    // Keep the departing pane visible while Shell reparents its live surface.
    private fun hold(id: Int, rect: RectF) {
        fade.stop()
        host.main.removeCallbacks(release)
        frame = taskSnapshot(id) ?: return
        frameRect.set(rect)
        frameTask = id
        paint.alpha = 255
        host.decor.invalidate()
        host.main.postDelayed(release, 850)
    }

    fun draw(c: Canvas) {
        frame?.let { c.drawBitmap(it, null, frameRect, paint) }
    }

    fun takeFrame(id: Int): Bitmap? {
        if (id != frameTask) return null
        host.main.removeCallbacks(release)
        fade.stop()
        return frame.also { frame = null }
    }

    private val release = Runnable {
        fade.play(
            130,
            {
                frame = null
                if (panes.isEmpty() && host.tasks.isEmpty()) host.decor.detach()
            },
        ) { s, _ ->
            paint.alpha = (255 * (1 - sine(s / .13f))).toInt()
            host.decor.invalidate()
        }
    }

    fun enter(info: RunningTaskInfo, position: Int, target: RectF, reset: Change) {
        val id = info.taskId
        returning = false
        hold(id, target)
        managed = managed + (id to info)
        main.post { controller!!.call("moveToStage", id, position, reset.transaction) }
        refresh()
    }

    private val sync = Runnable {
        val infos =
            host
                .recentTasks()
                .filter { it.standard && it.mode == 6 && it.isVisible }
                .takeIf { pair -> pair.size == 2 && pair.any { it.taskId in managed } }
                .orEmpty()
        updateActivities(infos)
        panes = infos.map { task ->
            val config = task.field("configuration")!!.field("windowConfiguration")!!
            val b = RectF(config.call("getBounds") as android.graphics.Rect)
            val pos = if (host.screen.width() > host.screen.height()) b.left > 0 else b.top > 0
            Pane(task.taskId, if (pos) 1 else 0, b, task.focused)
        }
        if (
            !returning &&
                panes.any { it.id == frameTask } &&
                frame != null &&
                host.main.hasCallbacks(release)
        ) {
            host.main.removeCallbacks(release)
            release.run()
        }
        if (drawing) host.decor.attach() else if (host.tasks.isEmpty()) host.decor.detach()
        host.decor.changed()
    }

    fun clear() {
        updateActivities(emptyList())
        fade.stop()
        frame = null
        host.main.removeCallbacks(release)
        host.main.removeCallbacks(sync)
        panes = emptyList()
        if (host.tasks.isEmpty()) host.decor.detach()
    }

    fun refresh() {
        if (managed.isEmpty()) return
        host.main.removeCallbacks(sync)
        host.main.postDelayed(sync, 180)
    }

    fun select(pane: Pane, slot: Int) {
        val other = panes.firstOrNull { it.id != pane.id } ?: return
        val id = pane.id
        when (slot) {
            0 -> main.post { controller!!.call("moveTaskToFullscreen", id) }
            1,
            2 -> if (slot - 1 != pane.position) main.post { stage.call("switchSplitPosition", TAG) }
            3,
            4 -> {
                returning = slot == 3
                val task = managed[id]
                if (returning) hold(id, pane.bounds)
                main.post { controller!!.call("moveTaskToFullscreen", other.id) }
                if (slot == 3)
                    host.main.postDelayed(
                        {
                            host.source(id, pane.bounds)
                            atm.call(
                                "startActivityFromRecents",
                                id,
                                host.taskOptions(task).toBundle(),
                            )
                        },
                        500,
                    )
            }
        }
        refresh()
    }
}
