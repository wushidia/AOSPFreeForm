package io.github.freeform

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.view.MotionEvent
import android.content.res.Configuration
import android.graphics.Rect
import android.view.DisplayCutout
import android.view.WindowInsets.Type
import android.view.WindowManager.LayoutParams
import io.github.libxposed.api.XposedModule
import kotlin.math.roundToInt

internal val localBarTypes = Type.statusBars() or Type.navigationBars() or Type.captionBar()

// The Activity sees a fullscreen viewport, but the parent Task still owns its
// freeform mode. Physical bars belong to the display behind that task.
internal fun XposedModule.installWindowBars(loader: ClassLoader, prefs: SharedPreferences) {
    // Quickstep pilfers the app stream, but DisplayPolicy independently observes
    // swipes. A nonzero, unmapped direction disarms only this stroke, without
    // dispatching any of the four transient-bar callbacks.
    val gestures = loader.loadClass("com.android.server.wm.SystemGesturesPointerEventListener")
    hook(gestures.getDeclaredMethod("detectSwipe", MotionEvent::class.java)).intercept { chain ->
        val direction = chain.proceed() as Int
        if (direction !in 2..4) return@intercept direction
        val event = chain.getArg(0) as MotionEvent
        if (event.pointerCount != 1 || event.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER ||
            !prefs.getBoolean("enabled", true) || prefs.getString("theme", "original") != "flyme" ||
            !prefs.getBoolean("flymeCorners", true)) return@intercept direction
        val listener = chain.thisObject!!
        val context = listener.field("mContext") as Context
        if (context.display?.displayId != 0) return@intercept direction
        val density = context.resources.displayMetrics.density
        val w = listener.field("screenWidth") as Int
        val h = listener.field("screenHeight") as Int
        val x = (listener.field("mDownX") as FloatArray)[0]
        val y = (listener.field("mDownY") as FloatArray)[0]
        // Sony Quickstep gestures_assistant_width = 48dp. Leave straight bottom
        // swipes, side swipes and non-gesture navigation to the platform.
        val inward = if (x < w / 2f) event.x - x else x - event.x
        if (minOf(x, w - x) > 48 * density || h - y > 32 * density ||
            inward <= 12 * density || y - event.y <= 12 * density) return@intercept direction
        if (android.provider.Settings.Secure.getInt(context.contentResolver, "navigation_mode", 0) != 2)
            return@intercept direction
        -1
    }

    val policy = loader.loadClass("com.android.server.wm.InsetsPolicy")
    val window = loader.loadClass("com.android.server.wm.WindowState")
    val state = loader.loadClass("android.view.InsetsState")
    val newState = state.getConstructor()
    val copyTypes = state.getMethod("set", state, Int::class.javaPrimitiveType)
    val noCutout = DisplayCutout::class.java.getField("NO_CUTOUT").get(null)
    val source = loader.loadClass("android.view.InsetsSource")
    val imeId = source.getField("ID_IME").getInt(null)
    val copySource = source.getConstructor(source)
    val status = Type.statusBars()
    val nav = Type.navigationBars()
    val caption = Type.captionBar()
    val ids = listOf(status, nav, caption).associateWith { source.call("createId", null, 0, it) }
    val wechatHome = ComponentName("com.tencent.mm", "com.tencent.mm.ui.LauncherUI")

    fun floating(target: Any?): Any? {
        val task = target?.call("getTask") ?: return null
        return task.takeIf {
            it.call("inFreeformWindowingMode") == true &&
                it.call("getDisplayId") == 0 &&
                it.call("isActivityTypeStandardOrUndefined") == true &&
                prefs.getBoolean("enabled", true)
        }
    }

    fun localInsets(task: Any, target: Any?, original: Any, activity: Any?): Any {
        val out = newState.newInstance()
        copyTypes.invoke(out, original, Type.ime())
        out.call("setDisplayCutout", noCutout)
        val bounds = task.call("getBounds") as Rect
        val display = task.call("getDisplayContent")!!
        val density = (display.call("getConfiguration") as Configuration).densityDpi / 160f
        val space = bounds.captionHeight(density)
        val flyme = prefs.getString("theme", "original") == "flyme"
        // FlymeMiniWindowControllerImpl: map covered pixels back into the app's
        // logical coordinates. Never change the display's shared IME source.
        val ime = if (flyme) original.call("peekSource", imeId) else null
        if (ime != null && ime.call("isVisible") == true) {
            val area = display.call("getBounds") as Rect
            val windowFrame = flymeGeometry(bounds.width() > bounds.height(), area.width(), area.height(), density,
                screenRatio = bounds.width() == area.height() && bounds.height() == area.width() ||
                    bounds.width() == area.width() && bounds.height() == area.height(),
                size = prefs.getInt("flymeSize", FLYME_DEFAULT_SIZE),
                specialSize = bounds.height() == (bounds.width() / .45f).roundToInt())
            fun local(frame: Rect): Rect {
                val overlap = (windowFrame.visible.bottom - frame.top).coerceAtLeast(0f)
                val top = bounds.bottom - (overlap / windowFrame.scale).roundToInt()
                return Rect(bounds.left, top, bounds.right, bounds.bottom)
            }
            val adjusted = copySource.newInstance(ime)
            adjusted.call("setFrame", local(ime.call("getFrame") as Rect))
            (ime.call("getVisibleFrame") as Rect?)?.let { adjusted.call("setVisibleFrame", local(it)) }
            out.call("addSource", adjusted)
        }
        if (target?.call("isRequestedVisible", localBarTypes) == false) return out
        // With a zero top inset LauncherUI still offsets its scrolling header by
        // the display status bar height. Align the overlaid toolbar with it.
        val above = when {
            !flyme -> space * 26 / 42
            activity?.field("mActivityComponent") == wechatHome -> {
                val bar = display.field("mDisplayPolicy")!!.field("mStatusBar")
                val frame = bar?.field("mWindowFrames")?.field("mFrame") as Rect?
                frame?.height() ?: 0
            }
            else -> 0
        }
        fun add(type: Int, y: Int, bottom: Int) {
            val bar = out.call("getOrCreateSource", ids[type], type)!!
            bar.call("setFrame", bounds.left, y, bounds.right, bottom)
            bar.call("setVisible", true)
            bar.call("updateSideHint", bounds)
        }
        // Caption insets apply even outside the caption frame. A fitted dialog
        // already occupies the area between the status and navigation bars.
        val attrs = target?.field("mAttrs") as LayoutParams?
        if (attrs == null || (attrs.fitInsetsTypes == 0 && attrs.call("isFullscreen") == true))
            add(caption, bounds.top, bounds.top + above)
        add(status, bounds.top, bounds.top + above)
        if (!flyme) add(nav, bounds.bottom - (space - above), bounds.bottom)
        return out
    }

    hook(
            policy.declaredMethods.first {
                it.name == "adjustInsetsForWindow" && it.parameterCount == 3
            }
        )
        .intercept { chain ->
            val result = chain.proceed()!!
            val target = chain.getArg(0)!!
            val task = floating(target) ?: return@intercept result
            localInsets(task, target, result, target.field("mActivityRecord"))
        }
    hook(policy.declaredMethods.first { it.name == "getInsetsForWindowMetrics" }).intercept { chain
        ->
        val result = chain.proceed()
        val token = chain.getArg(0)?.call("asActivityRecord")
        val task = floating(token) ?: return@intercept result
        val out = chain.getArg(1)!!
        out.call("set", localInsets(task, token?.call("findMainWindow"), out, token))
        result
    }
    // A local visibility change need not move either physical system bar.
    hook(policy.declaredMethods.first { it.name == "onRequestedVisibleTypesChanged" }).intercept {
        chain ->
        val result = chain.proceed()
        val target = chain.getArg(0)
        if (
            (chain.getArg(1) as Int) and localBarTypes != 0 &&
                window.isInstance(target) &&
                floating(target) != null
        )
            target!!.call("notifyInsetsChanged")
        result
    }
    hook(window.getDeclaredMethod("canAffectSystemUiFlags")).intercept { chain ->
        chain.proceed() == true && floating(chain.thisObject) == null
    }
    fun immersive(policy: Any): Any? {
        val top = policy.field("mPolicy")!!.call("getTopFullscreenOpaqueWindow") ?: return null
        if (
            top.call("isRequestedVisible", nav) == true ||
                top.call("getDisplayId") != 0 ||
                top.call("inMultiWindowMode") == true ||
                !prefs.getBoolean("enabled", true)
        )
            return null
        return top
    }

    // Focus can switch before the freeform task is visible to the layout pass.
    // Keep the existing physical bar controller throughout that first frame.
    hook(policy.getDeclaredMethod("updateBarControlTarget", window)).intercept { chain ->
        if (floating(chain.getArg(0)) == null) return@intercept chain.proceed()
        val top = immersive(chain.thisObject!!) ?: return@intercept chain.proceed()
        chain.proceed(arrayOf(top))
    }

    // The legacy flag is separate from transient bars and the IME.
    val update =
        policy.declaredMethods.first {
            it.name == "updateSystemBars" &&
                it.parameterTypes.last() == Boolean::class.javaPrimitiveType
        }
    hook(update).intercept { chain ->
        val last = update.parameterCount - 1
        if (chain.getArg(last) != true || last == 2 && chain.getArg(1) == true)
            return@intercept chain.proceed()
        val top = immersive(chain.thisObject!!) ?: return@intercept chain.proceed()
        val args = chain.args.toTypedArray()
        if (floating(args[0]) != null) args[0] = top
        args[last] = false
        chain.proceed(args)
    }
}
