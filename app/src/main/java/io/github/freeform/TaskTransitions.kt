package io.github.freeform

import android.app.ActivityManager.RunningTaskInfo
import android.os.IBinder
import android.view.SurfaceControl
import android.view.SurfaceControl.Transaction
import io.github.libxposed.api.XposedModule

internal fun Any.sameBoundsAndRotation() =
    call("getStartAbsBounds") == call("getEndAbsBounds") &&
        call("getStartRotation") == call("getEndRotation")

internal fun Windows.transitionFrame(task: RunningTaskInfo) =
    transforms[task.taskId]?.takeIf { it.token == task.tokenHandle && it.sc.isValid }

// Shell owns both transactions. Only read the published task frames from this
// thread. A merged child keeps its own finish transaction until the parent ends.
internal fun XposedModule.installTaskTransitions(loader: ClassLoader, windows: Windows) {
    // Shell prepares the start state after notifying observers. A merge can
    // consume it before setupAnimHierarchy, which also writes the position.
    val transitions = loader.loadClass("com.android.wm.shell.transition.Transitions")
    for (method in transitions.declaredMethods) {
        if (method.name != "setupStartState" && method.name != "setupAnimHierarchy") continue
        if (method.parameterTypes.firstOrNull()?.name != "android.window.TransitionInfo" ||
            method.parameterTypes.getOrNull(1) != Transaction::class.java) continue
        hook(method).intercept { chain ->
            val result = chain.proceed()
            if (windows.config.enabled && windows.config.flyme)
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
            if (method.name == "onTransitionMerged" && windows.config.flyme) {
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
            if ((mode == 1 || mode == 3) && iconLaunch(task)) {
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
    // WM can reassign root layers even for a page handoff or an empty TO_FRONT.
    val flyme = config.enabled && config.flyme && type in 0..6 &&
        (info.call("getRootCount") == 0 || info.call("findRootIndex", 0) != -1)
    val pins = if (flyme && transforms.isNotEmpty())
        transforms.entries.mapNotNullTo(mutableSetOf()) { [id, frame] -> if (frame.flymePin) id else null }
    else null
    var participants: MutableMap<Int, Any>? = null
    var rootOwner: Transform? = null
    for (change in changes) {
        val task = change!!.call("getTaskInfo") as? RunningTaskInfo ?: continue
        val mode = change.call("getMode") as Int
        if (!pins.isNullOrEmpty()) {
            // A stationary Pin can itself parent two changing activities.
            if (mode == 6 && accepts(task) && change.sameBoundsAndRotation() && change.ownsAnimationRoot(changes)) {
                rootOwner = transitionFrame(task)?.takeIf { it.visible }
            } else pins.remove(task.taskId)
        }
        if (task.mode != FREEFORM) continue
        if (flyme && (mode == 1 || mode == 3 || mode == 6) && task.standard) {
            if (participants == null) participants = mutableMapOf()
            participants[task.taskId] = task.tokenHandle
        }
        main.post { transition(task, mode == 1 || mode == 3) }
    }
    // A fullscreen task can enter MINI after the recents transition starts.
    if (type in 1021..1022) {
        return { for (frame in transforms.values) if (frame.visible) frame.applyTo(finish) }
    }
    if (!pins.isNullOrEmpty()) {
        if (rootOwner != null && info.call("getRootCount") == 1) {
            val root = info.call("getRoot", 0)!!.call("getLeash") as SurfaceControl
            if (root.isValid) start.setLayer(root, rootOwner.layer)
        }
        applyFlymePinLayers(start, pins)
    }
    if (participants == null && pins.isNullOrEmpty()) return null
    // The onTaskChanging frame can predate a drag or leash replacement. Leave
    // closing and fullscreen tasks to WM, and reject recycled task IDs.
    return {
        if (config.flyme) {
            participants?.forEach { [id, token] ->
                val frame = transforms[id]
                if (frame?.token == token) frame.applyTo(finish)
            }
            if (!pins.isNullOrEmpty()) applyFlymePinLayers(finish, pins)
        }
    }
}
