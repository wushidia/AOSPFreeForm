package io.github.freeform

import android.app.ActivityManager.RunningTaskInfo
import android.app.ActivityOptions
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Binder
import android.os.Parcel
import android.view.SurfaceControl
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

const val TAG = "Freeform"
const val FREEFORM = 5
private val fields = ConcurrentHashMap<Pair<Class<*>, String>, Field>()
private val methods = ConcurrentHashMap<Triple<Class<*>, String, Int>, Method>()

fun Any.field(name: String): Any? =
    fields
        .getOrPut(javaClass to name) {
            generateSequence(javaClass as Class<*>?) { it.superclass }
                .flatMap { it.declaredFields.asSequence() }
                .first { it.name == name }
                .apply { isAccessible = true }
        }
        .get(this)

fun Any.call(name: String, vararg args: Any?): Any? {
    val type = this as? Class<*> ?: javaClass
    val method =
        methods.getOrPut(Triple(type, name, args.size)) {
            generateSequence(type as Class<*>?) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .first { it.name == name && it.parameterCount == args.size }
                .apply { isAccessible = true }
        }
    return method.invoke(this, *args)
}

val RunningTaskInfo.tokenHandle
    get() = field("token")!!
val RunningTaskInfo.mode
    get() = call("getWindowingMode") as Int
val RunningTaskInfo.standard
    get() =
        call("getActivityType") == 1 &&
            field("displayId") == 0 &&
            field("userId") == android.os.Process.myUserHandle().call("getIdentifier")
val RunningTaskInfo.focused
    get() = field("isFocused") == true
internal val RunningTaskInfo.topInfo
    get() = field("topActivityInfo") as? ActivityInfo

private val organizer by lazy {
    Class.forName("android.window.WindowOrganizer").getConstructor().newInstance()
}
private val wct by lazy { Class.forName("android.window.WindowContainerTransaction") }
private val disablePip by lazy { wct.methods.find { it.name == "setDisablePip" } }
private val density by lazy { wct.methods.find { it.name == "setDensityDpi" } }
private val surfaceCopy by lazy {
    SurfaceControl::class.java.getConstructor(SurfaceControl::class.java, String::class.java)
}

fun SurfaceControl.copyForTask(): SurfaceControl = surfaceCopy.newInstance(this, TAG)

class Change(private val token: Any) {
    val transaction: Any = wct.getConstructor().newInstance()

    fun bounds(rect: Rect) {
        transaction.call("setBounds", token, rect)
    }

    fun dpi(value: Int) {
        density?.invoke(transaction, token, value)
    }

    fun mode(value: Int) {
        transaction.call("setWindowingMode", token, value)
    }

    fun fullscreen() {
        mode(1)
        bounds(Rect())
        transaction.call("setAppBounds", token, null)
    }

    fun fullscreenActivities(enabled: Boolean) {
        // The parent task keeps its actual windowing mode and bounds.
        transaction.call("setActivityWindowingMode", token, if (enabled) 1 else 0)
    }

    fun focus(value: Boolean, target: Any = token) {
        transaction.call("setFocusable", target, value)
    }

    fun top(value: Boolean) {
        transaction.call("setAlwaysOnTop", token, value)
    }

    fun order(front: Boolean) {
        transaction.call("reorder", token, front, front)
    }

    fun noPip(value: Boolean) {
        disablePip?.invoke(transaction, token, value)
    }

    fun remove() {
        if (android.os.Build.VERSION.SDK_INT >= 37)
            transaction.call("removeTask", token, true, false)
        else transaction.call("removeTask", token)
    }

    // IWindowContainerTransactionCallback has one method on Android 16 and 17.
    // Use the organizer's BLAST sync group so a relaunched activity can replace
    // its old window before we present the new surface.
    fun commitWithFrame(ready: (SurfaceControl.Transaction) -> Unit) {
        val name = "android.window.IWindowContainerTransactionCallback"
        val callback =
            object : Binder() {
                override fun onTransact(
                    code: Int,
                    data: Parcel,
                    reply: Parcel?,
                    flags: Int,
                ): Boolean {
                    if (code != FIRST_CALL_TRANSACTION)
                        return super.onTransact(code, data, reply, flags)
                    data.enforceInterface(name)
                    data.readInt() // sync id
                    ready(data.readTypedObject(SurfaceControl.Transaction.CREATOR)!!)
                    return true
                }
            }
        val stub = Class.forName("$name\$Stub")
        val controller = organizer.javaClass.call("getWindowOrganizerController")!!
        controller.call("applySyncTransaction", transaction, stub.call("asInterface", callback))
    }

    fun commit() {
        organizer.call("applyTransaction", transaction)
    }
}

inline fun change(token: Any, block: Change.() -> Unit) = Change(token).apply(block).commit()

val atm by lazy { Class.forName("android.app.ActivityTaskManager").call("getService")!! }

@Suppress("UNCHECKED_CAST")
fun Windows.recentTasks(limit: Int = tasks.size + 10) =
    atm.call("getTasks", limit, false, false, 0) as List<RunningTaskInfo>

fun Windows.foreground() =
    recentTasks().firstOrNull { it.isVisible && it.focused && it.mode == 1 && it.standard }

private const val UN_RESIZE = "window_mode_un_resize"
private val screenRatioPackages = setOf(
    "com.meizu.media.camera", "com.meitu.meiyancamera", "vStudio.Android.Camera360",
    "com.campmobile.snowcamera", "com.linecorp.b612.android", "com.android.bankabc",
)

// A custom aspect ratio alone does not identify a game for MINI playback.
@Suppress("DEPRECATION")
internal val ApplicationInfo.declaresGame
    get() = category == ApplicationInfo.CATEGORY_GAME || flags and ApplicationInfo.FLAG_IS_GAME != 0

// FlymeWindowModeConfig.isUnResizeApp. An explicit false overrides the package list and games.
@Suppress("DEPRECATION")
internal fun PackageManager.screenRatio(pkg: String, activity: ActivityInfo?): Boolean {
    val fallback = activity?.applicationInfo?.takeIf { it.packageName == pkg }
    // TaskInfo normally omits application metadata.
    val info = if (fallback?.metaData != null) fallback else try {
        getApplicationInfo(pkg, PackageManager.GET_META_DATA)
    } catch (_: PackageManager.NameNotFoundException) {
        fallback
    } catch (_: SecurityException) {
        fallback
    }
    val data = info?.metaData
    if (data?.containsKey(UN_RESIZE) == true) return data.getBoolean(UN_RESIZE)
    if (pkg in screenRatioPackages) return true
    return info?.declaresGame == true
}

fun requestedDirection(request: Int?) =
    when (request) {
        0,
        6,
        8,
        11 -> 2
        1,
        7,
        9,
        12 -> 1
        else -> null
    }

internal fun screenFrame(landscape: Boolean, sw: Int, sh: Int) =
    if (landscape == (sw > sh)) Rect(0, 0, sw, sh) else Rect(0, 0, sh, sw)

fun launchFrame(screen: Rect, width: Int, height: Int, landscape: Boolean, screenRatio: Boolean): Rect {
    if (screenRatio) return screenFrame(landscape, screen.width(), screen.height())
    val unit = minOf(screen.width(), screen.height()) / 70f
    val w = (unit * width).roundToInt()
    val h = (unit * height).roundToInt()
    return if (landscape) Rect(0, 0, h, w) else Rect(0, 0, w, h)
}

fun Rect.captionHeight(density: Float) = minOf((60 * density).roundToInt(), height() / 3)

fun options(rect: Rect): ActivityOptions =
    ActivityOptions.makeBasic().apply {
        call("setLaunchWindowingMode", FREEFORM)
        launchBounds = rect
    }
