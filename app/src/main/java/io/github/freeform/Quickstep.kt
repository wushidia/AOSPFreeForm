package io.github.freeform

import android.app.ActivityManager.RunningTaskInfo
import android.app.Application
import android.content.*
import android.graphics.*
import android.os.*
import android.util.Log
import android.view.*
import java.lang.ref.WeakReference

class Quickstep(
    app: Application,
    val prefs: SharedPreferences,
    private val loader: ClassLoader,
) : RecentsChannel(app) {
    @Volatile private var active = intArrayOf()
    private var overview = WeakReference<View>(null)
    val cards = Cards()
    private val gesture = OverviewGesture(this)
    val enabled
        get() = prefs.getBoolean("enabled", true)

    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "enabled" && !enabled) {
            gesture.cancel()
            cards.clear()
        }
    }

    override fun receive(intent: Intent) {
        when (intent.getStringExtra("event")) {
            "tasks" -> {
                active = intent.getIntArrayExtra("active")!!
                cards.remove(active)
            }
            "wall" -> cards.wall = intent.getParcelableExtra("wall", Bitmap::class.java)
            "background" -> cards.background(intent)
            "home" -> {
                val recents = overview.get()
                if (recents != null && recents.isShown)
                    recents.call(
                        "startHome",
                        false,
                        Runnable { signal("restore", intent.getIntExtra("id", -1)) },
                    )
                else signal("restore", intent.getIntExtra("id", -1))
            }
        }
    }

    fun install(entry: Entry, saved: Bundle?) {
        val prefix = "com.android.quickstep."
        val recents = loader.loadClass(prefix + "views.RecentsView")
        val task = loader.loadClass(prefix + "views.TaskView")
        val launcher = loader.loadClass(prefix + "views.LauncherRecentsView")
        val state = loader.loadClass("com.android.launcher3.LauncherState")
        val overviewState = state.getField("OVERVIEW").get(null)
        val normalState = state.getField("NORMAL").get(null)
        val consumer = loader.loadClass(prefix + "inputconsumers.OtherActivityInputConsumer")
        val handler = loader.loadClass(prefix + "AbsSwipeUpHandler")
        for (m in recents.declaredMethods) when (m.name) {
            "onGestureAnimationStart" ->
                entry.hook(m).intercept { chain ->
                    val group = chain.getArg(0) ?: return@intercept chain.proceed()
                    val first = group.call("getTaskInfo1") ?: return@intercept chain.proceed()
                    if (!enabled || first.call("getWindowingMode") != FREEFORM)
                        return@intercept chain.proceed()
                    // The live surface comes from the fullscreen task. Bind the same task
                    // to the placeholder even if Quickstep cached the focused freeform.
                    val task =
                        gesture.background
                            ?: gesture.chooseBackground(active)
                            ?: return@intercept chain.proceed()
                    val args = chain.args.toTypedArray()
                    args[0] = group.javaClass.call("forFullscreenTasks", task)
                    Log.i(TAG, "overview behind freeform: ${task.taskId}")
                    chain.proceed(args)
                }
            "applyLoadPlan" ->
                entry.hook(m).intercept { chain ->
                    val ids = active
                    val plan = chain.getArg(0) as? List<*>
                    if (ids.isEmpty() || plan == null) return@intercept chain.proceed()
                    val args = chain.args.toTypedArray()
                    args[0] = plan.filterNot { group ->
                        ids.any { group!!.call("containsTask", it) == true }
                    }
                    chain.proceed(args)
                }
            "onGestureAnimationEnd" ->
                entry.hook(m).intercept { chain ->
                    val view = chain.thisObject as View
                    val end = (view.field("mCurrentGestureEndTarget") as? Enum<*>)?.name
                    val result = chain.proceed()
                    if (enabled) {
                        if (end == "RECENTS") enter(view)
                        else signal("release") { putExtra("restore", end == "LAST_TASK") }
                        gesture.finished(view, end)
                    }
                    result
                }
        }
        for (m in
            launcher.declaredMethods.filter {
                it.name == "onStateTransitionComplete" && it.parameterTypes[0] == state
            }) {
            entry.hook(m).intercept { chain ->
                val result = chain.proceed()
                if (enabled) {
                    val view = chain.thisObject as View
                    when (chain.getArg(0)) {
                        overviewState -> enter(view)
                        normalState -> {
                            overview.clear()
                            signal("left")
                            gesture.finished(view, "HOME")
                        }
                    }
                }
                result
            }
        }
        for (m in consumer.declaredMethods.filter { it.name == "onMotionEvent" }) {
            entry.hook(m).intercept { chain ->
                val e = chain.getArg(0) as MotionEvent
                if (enabled) {
                    gesture.motion(chain.thisObject!!, e)
                    if (e.actionMasked == MotionEvent.ACTION_DOWN && active.isNotEmpty())
                        gesture.chooseBackground(active)
                }
                chain.proceed()
            }
        }
        for (m in
            handler.declaredMethods.filter {
                it.name == "calculateEndTarget" && it.returnType.isEnum
            }) {
            val targets = m.returnType.enumConstants!!.associateBy { (it as Enum<*>).name }
            entry.hook(m).intercept { chain ->
                val target = gesture.end(chain.thisObject!!)
                targets[target] ?: chain.proceed()
            }
        }
        for (m in task.declaredMethods.filter { it.name == "onBind" }) {
            entry.hook(m).intercept { chain ->
                val result = chain.proceed()
                if (enabled) cards.bind(chain.thisObject as View)
                result
            }
        }
        cards.install(entry, recents, saved)
        prefs.registerOnSharedPreferenceChangeListener(listener)
        listen()
        Log.i(TAG, "Quickstep ready")
    }

    private fun enter(view: View) {
        overview = WeakReference(view)
        cards.refresh(view)
        signal("overview")
    }

    fun detach(state: Bundle) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
        app.unregisterReceiver(this)
        gesture.cancel()
        cards.save(state)
        cards.clear()
    }
}

private class OverviewGesture(private val host: Quickstep) {
    private var handler: Any? = null
    private var root: ViewGroup? = null
    private val main = Handler(Looper.getMainLooper())
    private var taskId = -1
    var background: RunningTaskInfo? = null
        private set

    fun chooseBackground(ids: IntArray): RunningTaskInfo? {
        val live = atm.call("getTasks", ids.size + 4, false, false, 0) as List<*>
        background =
            live.filterIsInstance<RunningTaskInfo>().firstOrNull {
                it.isVisible && it.mode == 1 && it.standard && it.taskId !in ids
            }
        return background
    }

    private var target = 0
    private var chosen = 0
    private var entered = false
    private var armed = false
    private var anchor = 0f
    private var downX = 0f
    private var downY = 0f
    private val show = Runnable {
        val recents = handler?.field("mRecentsView") as? ViewGroup ?: return@Runnable
        if (!recents.isAttachedToWindow) return@Runnable
        val handles = handler!!.field("mRemoteTargetHandles") as Array<*>
        val simulator = handles.singleOrNull()?.call("getTaskViewSimulator") ?: return@Runnable
        val start = RectF(simulator.call("getCurrentRect") as RectF)
        if (start.isEmpty) return@Runnable
        root = recents
        armed = true
        val current = recents.call("getRunningTaskView") as? View
        val next = recents.getChildAt(recents.indexOfChild(current) + 1)
        val neighbor =
            if (next != null && current != null && current.javaClass.isInstance(next))
                next.call("getFirstTaskContainer")?.call("getThumbnail") as? Bitmap
            else null
        host.signal("hold", taskId) {
            putExtra("neighbor", neighbor)
            putExtra("start", start)
        }
    }

    fun motion(consumer: Any, e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancel()
                downX = e.x
                downY = e.y
            }
            MotionEvent.ACTION_MOVE -> {
                if (e.pointerCount != 1) {
                    cancel()
                    return
                }
                val interaction = consumer.field("mInteractionHandler") ?: return
                val view = interaction.field("mRecentsView") as? View ?: return
                val w = view.rootView.width
                val h = view.rootView.height
                if (w == 0 || h == 0) return
                if (!armed) {
                    if (downY - e.y < h * .20f) return
                    handler = interaction
                    val state = consumer.field("mGestureState")!!
                    taskId =
                        background?.taskId
                            ?: state.call("getRunningTask")?.call("getTaskId") as? Int
                            ?: -1
                    if (taskId < 0) return
                    val corner = e.x > w * .68f && e.x - downX > w * .08f && e.y < h * .43f
                    val paused = interaction.field("mHasMotionEverBeenPaused") == true
                    if (corner || paused) {
                        main.removeCallbacks(show)
                        show.run()
                    } else if (
                        e.y > h * .28f &&
                            (!main.hasCallbacks(show) || kotlin.math.abs(e.y - anchor) > h * .05f)
                    ) {
                        main.removeCallbacks(show)
                        anchor = e.y
                        main.postDelayed(show, 165)
                    }
                    if (!armed) return
                }
                val next =
                    when {
                        e.y > h * .25f -> 0
                        e.x > w * .70f -> 1
                        e.x < w * .30f -> -1
                        else -> 0
                    }
                if (target == 0 && next == 0) {
                    host.signal("move", taskId) {
                        putExtra("x", e.x / w)
                        putExtra("y", e.y / h)
                    }
                    return
                }
                if (target == next) return
                target = next
                if (next != 0) {
                    entered = true
                    root?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                host.signal(
                    when (next) {
                        1 -> "hover"
                        -1 -> "split"
                        else -> "back"
                    },
                    taskId,
                )
            }
            MotionEvent.ACTION_UP -> {
                if (armed) host.signal(if (target == 1) "land" else "cancel", taskId)
                hide()
                chosen = target
                if (chosen != 0) main.postDelayed(expire, 1500)
            }
            MotionEvent.ACTION_CANCEL -> cancel()
        }
    }

    private val expire = Runnable { cancel() }

    fun end(interaction: Any): String? {
        if (interaction !== handler || !entered) return null
        return if (chosen == 1) "HOME" else "RECENTS"
    }

    fun finished(recents: View, end: String?) {
        if (armed || main.hasCallbacks(show)) cancel()
        if (chosen == 1 && end == "HOME") {
            host.signal("mini", taskId)
        } else if (chosen == -1 && end == "RECENTS") {
            val id = taskId
            recents.post {
                val task = recents.call("getTaskViewByTaskId", id) ?: return@post
                task.call("getFirstTaskContainer")?.let { selectSplit(recents, it) }
            }
        } else {
            if (chosen == 0) cancel()
            return
        }
        target = 0
        cancel()
    }

    private fun hide() {
        main.removeCallbacks(show)
        root = null
        armed = false
    }

    fun cancel() {
        if (armed || target == 1) host.signal("cancel", taskId)
        hide()
        main.removeCallbacks(expire)
        target = 0
        chosen = 0
        entered = false
        background = null
        handler = null
    }
}
