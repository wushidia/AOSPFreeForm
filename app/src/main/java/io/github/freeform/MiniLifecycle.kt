package io.github.freeform

import android.content.SharedPreferences
import io.github.libxposed.api.XposedModule

// FlymeWeltWindowControllerImpl.isAlwaysFocusableFix lets a visible Pin resume.
// TaskDisplayArea skips it during focus selection and windowsAreFocusable
// stays false so the task below keeps input.
internal fun XposedModule.installMiniLifecycle(loader: ClassLoader, prefs: SharedPreferences) {
    val prefix = "com.android.server.wm."
    val activity = loader.loadClass(prefix + "ActivityRecord")
    val taskClass = loader.loadClass(prefix + "Task")
    val fragment = loader.loadClass(prefix + "TaskFragment")
    val area = loader.loadClass(prefix + "TaskDisplayArea")
    val display = loader.loadClass(prefix + "DisplayContent")
    val service = loader.loadClass(prefix + "ActivityTaskManagerService")

    // FloatingTask.mini and the Recents handoff both clear task focus.
    // Moving to the edge handle also clears always-on-top.
    fun mini(record: Any?): Any? {
        val task = record?.call("getTask") ?: return null
        return task.takeIf {
            it.field("mIsFocusable") == false &&
                it.call("inFreeformWindowingMode") == true &&
                it.call("isAlwaysOnTop") == true &&
                it.call("getDisplayId") == 0 &&
                it.call("getActivityType") == 1 &&
                prefs.getBoolean("enabled", true)
        }
    }

    fun canResume(record: Any): Boolean {
        val task = mini(record) ?: return false
        return record.call("isVisibleRequested") == true &&
            record.call("canReceiveKeys") == true &&
            task.call("topRunningActivity") === record &&
            task.call("shouldSleepOrShutDownActivities") == false &&
            record.call("isKeyguardLocked") == false
    }

    // Resolve the required hooks together before changing focus policy.
    val searches =
        listOf(
            area.getDeclaredMethod("getFocusedRootTask"),
            area.getDeclaredMethod(
                "getNextFocusableRootTask",
                taskClass,
                Boolean::class.javaPrimitiveType,
            ),
            area.declaredMethods.first {
                it.name == "positionChildTaskAt" && it.parameterTypes.getOrNull(1) == taskClass
            },
            area.getDeclaredMethod("topRunningActivity", Boolean::class.javaPrimitiveType),
            taskClass.getDeclaredMethod("getNextFocusableTask", Boolean::class.javaPrimitiveType),
            service.getDeclaredMethod("focusTopTask", Int::class.javaPrimitiveType),
            service.getDeclaredMethod("setFocusedTask", Int::class.javaPrimitiveType, activity),
        )
    val focusedApp = display.getDeclaredMethod("setFocusedApp", activity)
    val windowFocus =
        activity.getDeclaredMethod("windowsAreFocusable", Boolean::class.javaPrimitiveType)
    val moveToTop = activity.getDeclaredMethod("moveFocusableActivityToTop", String::class.java)
    val focusable = activity.getDeclaredMethod("isFocusable")

    // focusTopTask calls setFocusedTask after the search. The latter can
    // resume other tasks, so keep the search restriction out of that call.
    val selectingFocus = ThreadLocal<Boolean>()
    for (method in searches) {
        val search = method.name != "setFocusedTask"
        hook(method).intercept { chain ->
            val previous = selectingFocus.get()
            if (previous == search) return@intercept chain.proceed()
            selectingFocus.set(search)
            try {
                chain.proceed()
            } finally {
                if (previous == null) selectingFocus.remove() else selectingFocus.set(previous)
            }
        }
    }

    hook(focusedApp).intercept { chain ->
        if (mini(chain.getArg(0)) != null) false else chain.proceed()
    }
    hook(windowFocus).intercept { chain ->
        chain.proceed() == true && mini(chain.thisObject) == null
    }
    hook(moveToTop).intercept { chain ->
        if (mini(chain.thisObject) != null) false else chain.proceed()
    }
    hook(focusable).intercept { chain ->
        if (chain.proceed() == true) return@intercept true
        selectingFocus.get() != true && canResume(chain.thisObject!!)
    }

    // ART can inline isFocusable into both the pause and resume paths.
    for (method in activity.declaredMethods) when (method.name) {
        "shouldPauseActivity", "shouldBeResumed", "shouldResumeActivity", "makeActiveIfNeeded" ->
            deoptimize(method)
    }
    for (method in fragment.declaredMethods) when (method.name) {
        "isTopActivityFocusable", "canBeResumed", "isFocusableAndVisible" -> deoptimize(method)
        else -> if (method.name.startsWith("lambda\$topRunningActivity\$")) deoptimize(method)
    }
}
