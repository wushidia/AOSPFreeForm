package io.github.freeform

import android.content.ComponentName
import android.content.SharedPreferences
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

    // FlymeMiniWindowControllerImpl maps both frames even while the IME is
    // hidden. A reversed animation can reuse either frame before the next layout.
    fun localIme(out: Any, task: Any, display: Any, bounds: Rect, density: Float, flyme: Boolean) {
        val ime = out.call("peekSource", imeId) ?: return
        // Keep the existing policy for Mini and Pin while they yield focus.
        val normal = task.field("mIsFocusable") == true
        if (!normal && (!flyme || ime.call("isVisible") != true)) return
        val frame = (ime.call("getFrame") as Rect).takeUnless { it.isEmpty }
        val visible = (ime.call("getVisibleFrame") as Rect?)?.takeUnless { it.isEmpty }
        if (frame == null && visible == null) return
        val area = display.call("getBounds") as Rect
        // The first layout can precede Shell's task callback.
        val current = if (normal) imeBounds(task, flyme, area, bounds) else null
        val window = current ?: if (flyme) {
            val geometry = flymeGeometry(bounds.width() > bounds.height(), area.width(), area.height(), density,
                screenRatio = bounds.width() == area.height() && bounds.height() == area.width() ||
                    bounds.width() == area.width() && bounds.height() == area.height(),
                size = prefs.getInt("flymeSize", FLYME_DEFAULT_SIZE),
                specialSize = bounds.height() == (bounds.width() / .45f).roundToInt())
            ImeBounds(geometry.visible.bottom, geometry.scale)
        } else ImeBounds(0f, 1f)
        val adjusted = copySource.newInstance(ime)
        if (frame != null) adjusted.call("setFrame", window.local(bounds, frame))
        if (visible != null) adjusted.call("setVisibleFrame", window.local(bounds, visible))
        out.call("addSource", adjusted)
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
        localIme(out, task, display, bounds, density, flyme)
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
