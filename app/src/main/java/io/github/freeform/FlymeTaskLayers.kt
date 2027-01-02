package io.github.freeform

import android.content.SharedPreferences
import android.view.SurfaceControl
import io.github.libxposed.api.XposedModule

// FlymeTaskDisplayArea assigns Mini before Pin. Both are always-on-top
// freeform tasks here, so split only their slots in WM's temporary layer list.
internal fun XposedModule.installFlymeTaskLayers(loader: ClassLoader, prefs: SharedPreferences) {
    val area = loader.loadClass("com.android.server.wm.TaskDisplayArea")
    val taskClass = loader.loadClass("com.android.server.wm.Task")
    val top = area.declaredFields.firstOrNull { it.name == "mTmpAlwaysOnTopChildren" }
        ?.apply { isAccessible = true } ?: return
    val adjust = area.declaredMethods.firstOrNull {
        it.name == "adjustRootTaskLayer" && it.parameterTypes.firstOrNull() == SurfaceControl.Transaction::class.java &&
            it.parameterTypes.getOrNull(1) == ArrayList::class.java
    } ?: return

    hook(adjust).intercept { chain ->
        val displayArea = chain.thisObject!!
        val children = chain.getArg(1) as ArrayList<*>
        if (children.size < 2 || children !== top.get(displayArea) ||
            !prefs.getBoolean("enabled", true) || prefs.getString("theme", "original") != "flyme" ||
            displayArea.call("getDisplayId") != 0) return@intercept chain.proceed()

        val user = displayArea.field("mWmService")!!.field("mCurrentUserId")
        val slots = children.indices.filter { index ->
            val task = children[index]!!
            taskClass.isInstance(task) && task.field("mUserId") == user &&
                task.call("inFreeformWindowingMode") == true && task.call("getActivityType") == 1 &&
                task.call("isLeafTask") == true
        }
        if (slots.size < 2) return@intercept chain.proceed()
        val tasks = slots.map { children[it]!! }.sortedBy { it.field("mIsFocusable") == false }
        if (slots.indices.all { children[slots[it]] === tasks[it] }) return@intercept chain.proceed()

        // Keep mChildren, focus and the positions of PiP and other system tasks intact.
        val ordered = ArrayList<Any?>(children)
        for (i in slots.indices) ordered[slots[i]] = tasks[i]
        val args = chain.args.toTypedArray()
        args[1] = ordered
        chain.proceed(args)
    }
    area.declaredMethods.firstOrNull { it.name == "assignRootTaskOrdering" }?.let { deoptimize(it) }
}

// A starting-window transfer can include both pages and their stationary
// parent Task. The outer transition is OPEN even though the Task is CHANGE.
internal fun Any.ownsAnimationRoot(changes: List<*>): Boolean {
    if (call("getParent") != null) return false
    if (changes.size == 1) return true
    val token = call("getContainer") ?: return false
    return changes.all {
        it === this || it!!.call("getParent") == token && it.call("getActivityComponent") != null
    }
}
