package io.github.freeform

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.util.Log
import io.github.libxposed.api.XposedModule
import java.util.Collections
import java.util.WeakHashMap

private const val PLAYER_STATE_STARTED = 2
private const val PROCESS_STATE_FOREGROUND_SERVICE = 4

// FlymePinWindowInfo.isMinimize and FlymeTaskExt.mDeferResume are independent.
// A parked game still resumes, but its window must not hold the screen on.
private val minimized = Collections.synchronizedMap(WeakHashMap<Any, Boolean>())

private fun Any.isMiniTask() =
    field("mIsFocusable") == false &&
        call("inFreeformWindowingMode") == true &&
        call("isAlwaysOnTop") == true &&
        call("getDisplayId") == 0 &&
        call("getActivityType") == 1

internal fun activeMiniPlayers(context: Context): List<AudioPlaybackConfiguration>? =
    runCatching { context.getSystemService(AudioManager::class.java).activePlaybackConfigurations }
        .onFailure { Log.w(TAG, "Cannot read MINI playback", it) }
        .getOrNull()

// FlymeWeltWindowControllerImpl.canBeDeferResume checks playback without testing volume.
// Match the player process too, since a package can play audio from a second process.
private fun canDeferResume(record: Any, players: List<AudioPlaybackConfiguration>?): Boolean {
    val app = (record.field("info") as ActivityInfo).applicationInfo
    if (app.declaresGame || players == null) return false
    val processes = record.field("mAtmService")!!.field("mProcessMap")!!
    return players.none { player ->
        if (player.call("getClientUid") != app.uid || player.call("getPlayerState") != PLAYER_STATE_STARTED)
            return@none false
        val process = processes.call("getProcess", player.call("getClientPid")) ?: return@none false
        process.field("mUid") == app.uid && process.call("containsPackage", app.packageName) == true &&
            process.call("hasForegroundServices") == false &&
            process.call("getCurrentProcState") != PROCESS_STATE_FOREGROUND_SERVICE
    }
}

// Called under the WM lock. Keep the Task visible and pause only its resumed activity.
internal fun updateMiniState(task: Any, parked: Boolean, players: List<AudioPlaybackConfiguration>?) {
    val previous = if (parked) minimized[task] else minimized.remove(task)
    if (!parked && previous == null) return
    if (!task.isMiniTask()) return
    val record = task.call("topRunningActivity") ?: return
    val defer = parked && canDeferResume(record, players)
    if (parked && previous == defer) return
    if (parked) minimized[task] = defer
    Log.i(TAG, "MINI task=${task.field("mTaskId")} minimized=$parked deferResume=$defer")
    if (defer) {
        val fragment = record.call("getTaskFragment") ?: return
        if (fragment.call("getResumedActivity") === record)
            fragment.call("startPausing", false, null, "pinWindowToMini")
    } else if (previous == true && record.call("isVisibleRequested") == true &&
        task.call("shouldSleepOrShutDownActivities") == false && record.call("isKeyguardLocked") == false) {
        task.call("resumeTopActivityUncheckedLocked", null, null, false)
    }
    task.field("mWmService")!!.field("mWindowPlacerLocked")!!.call("requestTraversal")
}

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
    fun mini(record: Any?): Any? {
        val task = record?.call("getTask") ?: return null
        return task.takeIf { it.isMiniTask() && prefs.getBoolean("enabled", true) }
    }

    fun canResume(record: Any): Boolean {
        val task = mini(record) ?: return false
        return minimized[task] != true &&
            record.call("isVisibleRequested") == true &&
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

    // FlymeWindowManagerInjectImpl.isWinKeepScreenOn. WM has already considered
    // the windows underneath, so leave their keep-screen-on requests intact.
    val holder = display.declaredFields.firstOrNull { it.name == "mTmpHoldScreenWindow" }
        ?.apply { isAccessible = true }
    val finish = display.declaredMethods.firstOrNull { it.name == "finishHoldScreenUpdate" }
    if (holder != null && finish != null) hook(finish).intercept { chain ->
        if (minimized.isNotEmpty()) {
            val task = holder.get(chain.thisObject)?.call("getTask")
            if (task != null && minimized.containsKey(task) && task.isMiniTask())
                holder.set(chain.thisObject, null)
        }
        chain.proceed()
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
