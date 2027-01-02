package io.github.freeform

import android.app.ActivityManager.RunningTaskInfo
import android.content.Intent
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.os.IBinder
import android.view.SurfaceControl
import android.view.SurfaceControl.Transaction
import io.github.libxposed.api.XposedModule
import kotlin.math.roundToInt

private const val PREPARE_BACK_NAVIGATION = 13
private const val CLOSE_PREPARE_BACK_NAVIGATION = 14

internal fun Any.sameBoundsAndRotation() =
    call("getStartAbsBounds") == call("getEndAbsBounds") &&
        call("getStartRotation") == call("getEndRotation")

internal fun Windows.transitionFrame(task: RunningTaskInfo) =
    transforms[task.taskId]?.takeIf { it.token == task.tokenHandle && it.sc.isValid }

// A singleTask page can open or resume a separate freeform task. Shell may
// receive OPEN before the new leash, so identify the visible sibling first.
internal fun Windows.siblingLaunch(task: RunningTaskInfo, changes: List<*>): Boolean {
    if (changes.size != 1 || changes.first()!!.call("getParent") != null) return false
    val intent = task.baseIntent
    if (intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK == 0 || intent.action == Intent.ACTION_MAIN ||
        intent.temporaryWindow) return false
    val pkg = (task.baseActivity ?: intent.component)?.packageName ?: return false
    val current = transitionFrame(task)
    if (current != null && current.normalTask == null) return false
    return transforms.values.any { frame ->
        val other = frame.normalTask ?: return@any false
        other.taskId != task.taskId && frame.visible && frame.sc.isValid &&
            (other.topActivity ?: other.baseActivity)?.packageName == pkg
    }
}

// Render on main while Shell owns the transition leashes. Finish must stop
// all writes to those leashes before returning control to Shell.
internal class TransitionTargets {
    private val active = mutableListOf<TransitionTarget>()

    @Synchronized fun begin(targets: List<TransitionTarget>) {
        active.addAll(targets)
    }

    @Synchronized fun end(targets: List<TransitionTarget>) {
        active.removeAll(targets)
    }

    @Synchronized fun clear() = active.clear()

    @Synchronized fun ownsPage(leash: SurfaceControl) = active.any { it.ownsPage(leash) }

    @Synchronized fun update(t: Transaction, frame: Transform, closing: Boolean): Boolean {
        if (active.isEmpty()) return false
        var full = false
        for (target in active) if (target.token == frame.token) {
            if (frame.normalTask != null) full = true
            target.update(t, frame, closing)
        }
        return full
    }
}

// Shell owns both leashes. A transition containing only activities is rooted
// inside the task. If the task participates, its parent uses display coordinates.
internal class TransitionTarget(
    val id: Int,
    val token: Any,
    private val task: SurfaceControl?,
) {
    private var root: SurfaceControl? = null
    private var offset: Point? = null
    private var pages = emptyList<SurfaceControl>()
    private var closed = false

    fun attach(surface: SurfaceControl, position: Point?, start: Transaction, frame: Transform, changes: List<*>) {
        root = surface
        offset = position
        pages = changes.mapNotNull {
            if (it!!.call("getActivityComponent") != null) it.call("getLeash") as SurfaceControl else null
        }
        clip(start, frame)
    }

    fun ownsPage(leash: SurfaceControl) = pages.any { it === leash }

    fun update(t: Transaction, frame: Transform, closing: Boolean) {
        if (closing && !frame.visible) {
            closed = true
            root?.let { if (it.isValid) t.setVisibility(it, false) }
        }
        clip(t, frame)
    }

    // setupStartState may have queued show() long before this task closed.
    // A reopened window has its own current frame, even for the same token.
    fun finish(t: Transaction, frame: Transform?) {
        if (frame?.token == token) frame.applyTo(t)
        else if (closed && frame == null && task != null && task.isValid) t.setVisibility(task, false)
    }

    private fun clip(t: Transaction, frame: Transform) {
        val surface = root ?: return
        if (!surface.isValid) return
        val offset = offset
        if (offset == null) {
            t.setCrop(surface, frame.crop)
            t.call("setCornerRadius", surface, frame.localRadius)
        } else {
            val x = frame.x - offset.x
            val y = frame.y - offset.y
            val bounds = Rect(
                (x + frame.crop.left * frame.sx).roundToInt(),
                (y + frame.crop.top * frame.sy).roundToInt(),
                (x + frame.crop.right * frame.sx).roundToInt(),
                (y + frame.crop.bottom * frame.sy).roundToInt(),
            )
            t.setCrop(surface, bounds)
            t.call("setCornerRadius", surface, frame.radius)
        }
    }
}

// Activity-only OPEN/CLOSE has no TaskInfo. Android 16 has no activity task
// id either. Only accept an unambiguous component and parent-bounds match.
private fun Windows.pageFrame(changes: List<*>): Transform? {
    if (changes.isEmpty()) return null
    if (Build.VERSION.SDK_INT >= 37) {
        fun taskId(change: Any?) = change!!.call("getActivityTransitionInfo")?.call("getTaskId") as? Int
        val id = taskId(changes.first()) ?: return null
        return transforms[id]?.takeIf { changes.all { taskId(it) == id } }
    }
    val pages = changes.map { it!!.call("getActivityComponent") ?: return null }
    val bounds = changes.first()!!.call("getEndAbsBounds") as Rect
    if (bounds.isEmpty || changes.any { it!!.call("getEndAbsBounds") != bounds }) return null
    return transforms.values.singleOrNull { frame ->
        val info = frame.normalTask ?: return@singleOrNull false
        if (!frame.visible || pages.none { it == info.topActivity || it == info.baseActivity }) return@singleOrNull false
        val window = info.field("configuration")!!.field("windowConfiguration")!!
        window.call("getBounds") == bounds
    }
}

// Shell owns both transactions. Only read the published task frames from this
// thread. A merged child keeps its own finish transaction until the parent ends.
internal fun XposedModule.installTaskTransitions(loader: ClassLoader, windows: Windows) {
    installPageAnimations(loader, windows)
    // Shell prepares the start state after notifying observers. A merge can
    // consume it before setupAnimHierarchy, which also writes the position.
    val transitions = loader.loadClass("com.android.wm.shell.transition.Transitions")
    for (method in transitions.declaredMethods) {
        if (method.name != "setupStartState" && method.name != "setupAnimHierarchy") continue
        if (method.parameterTypes.firstOrNull()?.name != "android.window.TransitionInfo" ||
            method.parameterTypes.getOrNull(1) != Transaction::class.java) continue
        hook(method).intercept { chain ->
            val result = chain.proceed()
            if (windows.config.enabled)
                windows.restoreTaskStart(chain.getArg(0)!!, chain.getArg(1) as Transaction)
            result
        }
    }
    val finishes = mutableMapOf<IBinder, MutableList<() -> Unit>>()
    val observer = loader.loadClass("com.android.wm.shell.freeform.FreeformTaskTransitionObserver")
    for (method in observer.declaredMethods) when (method.name) {
        "onTransitionReady" -> hook(method).intercept { chain ->
            val result = chain.proceed()
            val token = chain.getArg(0) as IBinder
            val info = chain.getArg(1)!!
            val start = chain.getArg(2) as? Transaction ?: return@intercept result
            val finish = chain.getArg(3) as? Transaction ?: return@intercept result
            val restore = windows.transitionFrames(info, start, finish)
            if (restore != null) finishes.getOrPut(token) { mutableListOf() }.add(restore)
            result
        }
        "onTransitionMerged", "onTransitionFinished" -> hook(method).intercept { chain ->
            val result = chain.proceed()
            val frames = finishes.remove(chain.getArg(0) as IBinder)
            if (method.name == "onTransitionMerged") {
                if (frames != null) {
                    val parent = chain.getArg(1) as IBinder
                    finishes.getOrPut(parent) { mutableListOf() }.addAll(frames)
                }
            } else {
                frames?.forEach { it() }
                windows.main.post { windows.afterTransition() }
            }
            result
        }
    }
}

// DefaultAnimationAdapter clamps each page to the physical display bottom.
// A portrait page can be taller than the whole landscape display. Keep Shell's
// own animation clip and let the task and its transition root bound the page.
private fun XposedModule.installPageAnimations(loader: ClassLoader, windows: Windows) {
    val prefix = "com.android.wm.shell.transition."
    val animator = runCatching { loader.loadClass(prefix + "DefaultSurfaceAnimator") }.getOrNull() ?: return
    for (method in animator.declaredMethods) {
        if (method.name != "buildWindowAnimation" && method.name != "buildSurfaceAnimation") continue
        val types = method.parameterTypes
        if (types.size != 10 || types[2] != SurfaceControl::class.java || types[8] != Rect::class.java ||
            types[9].name != prefix + "TransitionAnimationHelper\$RoundedContentPerDisplay") continue
        hook(method).intercept { chain ->
            if (chain.getArg(9) == null || !windows.config.enabled ||
                !windows.transitionTargets.ownsPage(chain.getArg(2) as SurfaceControl))
                return@intercept chain.proceed()
            val args = chain.args.toTypedArray()
            args[9] = null
            chain.proceed(args)
        }
    }
}

private fun Windows.restoreTaskStart(info: Any, start: Transaction) {
    if (info.call("getType") as Int !in 0..6) return
    val changes = info.call("getChanges") as List<*>
    for (change in changes) {
        val task = change!!.call("getTaskInfo") as? RunningTaskInfo ?: continue
        if (!accepts(task) || change.call("getParent") != null) continue
        val mode = change.call("getMode")
        val frame = transitionFrame(task)
        if (frame == null) {
            // Keep the unscaled starting window hidden until main publishes
            // the first frame, including when Shell merges this OPEN.
            if ((mode == 1 || mode == 3) && (iconLaunch(task) || siblingLaunch(task, changes))) {
                val leash = change.call("getLeash") as SurfaceControl
                if (leash.isValid) start.setAlpha(leash, 0f)
            }
            continue
        }
        if (frame.normalTask == null) continue
        when (mode) {
            1, 3 -> frame.applyTo(start)
            6 -> if (change.sameBoundsAndRotation()) frame.applyTo(start)
        }
    }
}

private fun Windows.transitionFrames(info: Any, start: Transaction, finish: Transaction): (() -> Unit)? {
    val type = info.call("getType") as Int
    if (type == 1021 && transforms.isNotEmpty()) main.post { recents.warm() }
    val changes = info.call("getChanges") as List<*>
    // A cancelled back gesture can merge an empty close-prepare into the
    // preview. Keep its finish on the parent and leave cross-task back to Shell.
    val back = type == PREPARE_BACK_NAVIGATION || type == CLOSE_PREPARE_BACK_NAVIGATION
    val managed = config.enabled && (type in 0..6 || back && changes.none { it!!.call("getTaskInfo") != null }) &&
        (info.call("getRootCount") == 0 || info.call("findRootIndex", 0) != -1)
    // WM can reassign root layers even for a page handoff or an empty TO_FRONT.
    val pins = if (managed && !back && config.flyme && transforms.isNotEmpty())
        transforms.entries.mapNotNullTo(mutableSetOf()) { [id, frame] -> if (frame.flymePin) id else null }
    else null
    val participants = mutableListOf<TransitionTarget>()
    var rootOwner: Transform? = null
    var hasTask = false
    for (change in changes) {
        val task = change!!.call("getTaskInfo") as? RunningTaskInfo ?: continue
        hasTask = true
        val mode = change.call("getMode") as Int
        // A stationary task can itself parent two changing activities.
        if (managed && mode == 6 && accepts(task) && change.sameBoundsAndRotation() && change.ownsAnimationRoot(changes)) {
            rootOwner = transitionFrame(task)?.takeIf { it.visible }
        } else pins?.remove(task.taskId)
        if (task.mode != FREEFORM) continue
        if (managed && (mode == 1 || mode == 3 || mode == 6) && task.standard) {
            participants += TransitionTarget(task.taskId, task.tokenHandle, change.call("getLeash") as SurfaceControl)
        }
        main.post { transition(task, mode == 1 || mode == 3) }
    }
    // A fullscreen task can enter MINI after the recents transition starts.
    if (type in 1021..1022) {
        return { for (frame in transforms.values) if (frame.visible) frame.applyTo(finish) }
    }
    if (managed && transforms.isNotEmpty() && info.call("getRootCount") == 1) {
        if (!hasTask && transforms.values.any { it.normalTask != null }) {
            val frame = pageFrame(changes)
            if (frame?.normalTask != null && frame.visible && frame.sc.isValid) {
                rootOwner = frame
                participants += TransitionTarget(frame.normalTask.taskId, frame.token, null)
                if (back) frame.applyTo(start) else start.setCrop(frame.sc, frame.crop)
            }
        }
        val owner = rootOwner
        if (owner != null) {
            val root = info.call("getRoot", 0)!!
            val surface = root.call("getLeash") as SurfaceControl
            if (hasTask && surface.isValid && !pins.isNullOrEmpty()) start.setLayer(surface, owner.layer)
            if (owner.normalTask != null && surface.isValid && (!hasTask || changes.size > 1)) {
                val offset = if (hasTask) root.call("getOffset") as Point else null
                participants.singleOrNull()?.attach(surface, offset, start, owner, changes)
            }
        }
    }
    if (!pins.isNullOrEmpty()) applyFlymePinLayers(start, pins)
    if (participants.isEmpty() && pins.isNullOrEmpty()) return null
    transitionTargets.begin(participants)
    // A drag, close or leash replacement can invalidate the frame that was
    // current at onTaskChanging. Resolve each participant again at finish.
    return {
        transitionTargets.end(participants)
        if (config.enabled) {
            for (target in participants) target.finish(finish, transforms[target.id])
            if (!pins.isNullOrEmpty()) applyFlymePinLayers(finish, pins)
        }
    }
}
