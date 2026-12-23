package io.github.freeform

import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Rect
import android.view.DisplayCutout
import android.view.WindowInsets.Type
import android.view.WindowManager.LayoutParams
import io.github.libxposed.api.XposedModule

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
    val status = Type.statusBars()
    val nav = Type.navigationBars()
    val caption = Type.captionBar()
    val ids = listOf(status, nav, caption).associateWith { source.call("createId", null, 0, it) }

    fun floating(target: Any?): Any? {
        val task = target?.call("getTask") ?: return null
        return task.takeIf {
            it.call("inFreeformWindowingMode") == true &&
                it.call("getDisplayId") == 0 &&
                it.call("isActivityTypeStandardOrUndefined") == true &&
                prefs.getBoolean("enabled", true)
        }
    }

    fun localInsets(task: Any, target: Any?, original: Any): Any {
        val out = newState.newInstance()
        copyTypes.invoke(out, original, Type.ime())
        out.call("setDisplayCutout", noCutout)
        // An immersive window owns the whole task, including stable insets.
        // Respect a visible caption even when the app hides status and navigation.
        if (target?.call("isRequestedVisible", localBarTypes) == false) return out
        val bounds = task.call("getBounds") as Rect
        val display = task.call("getDisplayContent")!!
        val density = (display.call("getConfiguration") as Configuration).densityDpi / 160f
        val space = bounds.captionHeight(density)
        val above = space * 26 / 42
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
        add(nav, bounds.bottom - (space - above), bounds.bottom)
        return out
    }

    hook(
            policy.declaredMethods.first {
                it.name == "adjustInsetsForWindow" && it.parameterCount == 3
            }
        )
        .intercept { chain ->
            val result = chain.proceed()!!
            val task = floating(chain.getArg(0)) ?: return@intercept result
            localInsets(task, chain.getArg(0), result)
        }
    hook(policy.declaredMethods.first { it.name == "getInsetsForWindowMetrics" }).intercept { chain
        ->
        val result = chain.proceed()
        val token = chain.getArg(0)?.call("asActivityRecord")
        val task = floating(token) ?: return@intercept result
        val out = chain.getArg(1)!!
        out.call("set", localInsets(task, token?.call("findMainWindow"), out))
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
