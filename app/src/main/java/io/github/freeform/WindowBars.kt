package io.github.freeform

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Handler
import android.util.Log
import android.view.DisplayCutout
import android.view.Surface
import android.view.WindowInsets.Type
import android.view.WindowManager.LayoutParams
import io.github.libxposed.api.XposedModule
import kotlin.math.roundToInt

internal val localBarTypes = Type.statusBars() or Type.navigationBars() or Type.captionBar()
private const val SUPPRESS_SCRIM = 1 // InsetsSource.FLAG_SUPPRESS_SCRIM
private const val IME_DRAWS_IME_NAV_BAR = 1 // InputMethodNavButtonFlags

private fun Any.isConversationWindow() =
    (call("getBaseIntent") as? Intent)?.identifier == CONVERSATION_ID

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
    val systemBars = loader.loadClass("com.android.internal.policy.SystemBarUtils")
    val decorInfo = loader.loadClass("com.android.server.wm.DisplayPolicy\$DecorInsets\$Info")
    val nonDecor = decorInfo.declaredFields.first {
        it.name == "mNonDecorInsets" || it.name == "mOverrideNonDecorInsets"
    }.apply { isAccessible = true }

    fun managed(task: Any) = task.call("getDisplayId") == 0 &&
        task.call("isActivityTypeStandardOrUndefined") == true &&
        prefs.getBoolean("enabled", true)

    fun floating(target: Any?) = target?.call("getTask")?.takeIf {
        it.call("inFreeformWindowingMode") == true && managed(it)
    }

    fun statusHeight(display: Any, rotation: Int): Int {
        val context = display.call("getDisplayPolicy")!!.call("getSystemUiContext")
        return systemBars.call("getStatusBarHeightForRotation", context, rotation) as Int
    }

    installWindowRotation(loader, ::floating)

    // FlymeFloatWindowInfo keeps displayFrame local. WM can still move a
    // zero-origin request below the physical status bar during resolution.
    val taskClass = loader.loadClass("com.android.server.wm.Task")
    val fragment = loader.loadClass("com.android.server.wm.TaskFragment")
    hook(fragment.getDeclaredMethod("resolveOverrideConfiguration", Configuration::class.java))
        .intercept { chain ->
            val result = chain.proceed()
            val task = chain.thisObject!!
            if (!taskClass.isInstance(task) || floating(task) == null) return@intercept result
            val flyme = prefs.getString("theme", "original") == "flyme"
            val display = task.call("getDisplayContent") ?: return@intercept result
            val area = display.call("getBounds") as Rect
            if (!flyme && area.width() <= area.height()) return@intercept result
            val config = task.call("getResolvedOverrideConfiguration") as Configuration
            val win = config.field("windowConfiguration")!!
            val bounds = win.call("getBounds") as Rect
            if (bounds.isEmpty) return@intercept result
            // A split handoff can still be in freeform with an absolute target.
            val requested = task.call("getRequestedOverrideBounds") as Rect
            if (!requested.isEmpty && requested.left == 0 && requested.top == 0) {
                val app = win.call("getAppBounds") as Rect?
                if (app != null && !app.isEmpty) app.offset(-bounds.left, -bounds.top)
                bounds.offsetTo(0, 0)
                // FlymeTaskExt sets the window rotation independently of display
                // rotation. Resolve it locally so leaving freeform clears it.
                if (task.field("mIsFocusable") == true && bounds.height() > bounds.width() &&
                    area.width() > area.height() && task.call("isOrganized") == true) {
                    val rotation = display.call("getRotation") as Int
                    win.call("setRotation", if (rotation % 2 == 0) Surface.ROTATION_90 else Surface.ROTATION_0)
                }
            }
            // Expand only the resolved portrait frame. The visible frame keeps
            // its local bar insets for both the client and the surface crop.
            if (!flyme || bounds.width() > bounds.height()) return@intercept result
            val w = minOf(area.width(), area.height())
            val h = maxOf(area.width(), area.height())
            if (bounds.width() != w) return@intercept result
            val screenRatio = bounds.height() == h
            if (!screenRatio && bounds.height() != flymeLogical(false, w, h, false, false).height() &&
                bounds.height() != flymeLogical(false, w, h, false, true).height()) return@intercept result
            val policy = display.call("getDisplayPolicy")!!
            val decor = policy.call("getDecorInsetsInfo", 0, w, h)
            val bottom = (nonDecor.get(decor) as Rect).bottom
            val top = if (screenRatio || task.isConversationWindow()) 0 else statusHeight(display, 0)
            if (!screenRatio) bounds.bottom += top + bottom
            win.call("setAppBounds", Rect(bounds.left, bounds.top + top, bounds.right, bounds.bottom - bottom))
            result
        }

    // FlymeMiniWindowControllerImpl maps both frames even while the IME is
    // hidden. A reversed animation can reuse either frame before the next layout.
    fun localIme(out: Any, task: Any, display: Any, bounds: Rect, density: Float, flyme: Boolean,
                 client: FlymeFrame?) {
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
        val window = current ?: if (client != null) {
            val geometry = flymeGeometry(bounds.width() > bounds.height(), area.width(), area.height(), density,
                screenRatio = client.crop.top == 0 && (bounds.width() == area.height() && bounds.height() == area.width() ||
                    bounds.width() == area.width() && bounds.height() == area.height()),
                size = prefs.getInt("flymeSize", FLYME_DEFAULT_SIZE),
                specialSize = client.crop.height() == (bounds.width() / .45f).roundToInt(), frame = client)
            client.imeBounds(geometry.visible, geometry.scale)
        } else ImeBounds(0f, 1f)
        val adjusted = copySource.newInstance(ime)
        if (frame != null) adjusted.call("setFrame", window.local(bounds, frame))
        if (visible != null) adjusted.call("setVisibleFrame", window.local(bounds, visible))
        out.call("addSource", adjusted)
    }

    fun taskInsets(task: Any, target: Any?, original: Any): Any {
        val floating = task.call("inFreeformWindowingMode") == true
        if (!floating && original.call("peekSource", imeId)?.call("isVisible") != true) return original
        if (!managed(task)) return original
        val display = task.call("getDisplayContent") ?: return original
        // A freeform task and its fullscreen sibling can share a process. Only
        // the task receiving input should move its editor above the keyboard.
        val imeTask = display.call("getImeInputTarget")?.call("getWindowState")?.call("getTask")
        if (!floating) {
            if (imeTask?.call("inFreeformWindowingMode") != true) return original
            return newState.newInstance().also { copyTypes.invoke(it, original, Type.ime().inv()) }
        }
        val out = newState.newInstance()
        copyTypes.invoke(out, original, if (imeTask === task) Type.ime() else 0)
        out.call("setDisplayCutout", noCutout)
        val bounds = task.call("getBounds") as Rect
        val density = (display.call("getConfiguration") as Configuration).densityDpi / 160f
        val flyme = prefs.getString("theme", "original") == "flyme"
        val conversation = task.isConversationWindow()
        val client = if (flyme) (task.call("getConfiguration") as Configuration).flymeFrame() else null
        localIme(out, task, display, bounds, density, flyme, client)
        fun add(type: Int, y: Int, bottom: Int) {
            val bar = out.call("getOrCreateSource", ids[type], type)!!
            // Keep the editor above the gesture handle without DecorView's contrast strip.
            if (conversation && type == nav) bar.call("setFlags", SUPPRESS_SCRIM, SUPPRESS_SCRIM)
            bar.call("setFrame", bounds.left, y, bounds.right, bottom)
            bar.call("setVisible", bottom > y)
            if (flyme) bar.call("setVisibleFrame", bar.call("getFrame"))
            bar.call("updateSideHint", bounds)
        }
        val area = display.call("getBounds") as Rect
        if (flyme || area.width() > area.height() && bounds.left == 0 && bounds.top == 0)
            out.call("setDisplayFrame", bounds)
        if (flyme) {
            val landscape = bounds.width() > bounds.height()
            val top = when {
                conversation -> 0
                !landscape -> client?.crop?.top?.takeIf { it > 0 } ?: statusHeight(display, 0)
                bounds.width() == maxOf(area.width(), area.height()) &&
                    bounds.height() == minOf(area.width(), area.height()) -> 0
                else -> statusHeight(display, 1)
            }
            add(status, bounds.top, bounds.top + top)
            add(nav, bounds.top + (client?.crop?.bottom ?: bounds.height()), bounds.bottom)
            return out
        }
        if (target?.call("isRequestedVisible", localBarTypes) == false) return out
        val space = bounds.captionHeight(density)
        val above = space * 26 / 42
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
            val target = chain.getArg(0)!!
            val task = target.call("getTask") ?: return@intercept result
            taskInsets(task, target, result)
        }
    hook(policy.declaredMethods.first { it.name == "getInsetsForWindowMetrics" }).intercept { chain
        ->
        val result = chain.proceed()
        val token = chain.getArg(0)?.call("asActivityRecord")
        val task = token?.call("getTask") ?: return@intercept result
        val out = chain.getArg(1)!!
        val adjusted = taskInsets(task, token.call("findMainWindow"), out)
        if (adjusted !== out) out.call("set", adjusted)
        result
    }
    installImeNavigation(loader, ::floating)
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

// Flyme's server treats Mini activities as multi-window even when clients
// see fullscreen. Keep that distinction at the two fixed-rotation decisions.
private fun XposedModule.installWindowRotation(loader: ClassLoader, floating: (Any?) -> Any?) {
    val display = loader.loadClass("com.android.server.wm.DisplayContent")
    val activity = loader.loadClass("com.android.server.wm.ActivityRecord")
    for (method in display.declaredMethods) when (method.name) {
        "rotationForActivityInDifferentOrientation" -> if (method.parameterTypes.singleOrNull() == activity) {
            hook(method).intercept { chain ->
                // BackNavigationController prepares the returning activity before
                // Shell sees the gesture. A rotation leash here rotates it twice.
                if (floating(chain.getArg(0))?.field("mIsFocusable") == true) -1 else chain.proceed()
            }
        }
        "applyFixedRotationForNonTopVisibleActivityIfNeeded" -> if (method.parameterCount == 2 &&
            method.parameterTypes[0] == activity) {
            hook(method).intercept { chain ->
                if (floating(chain.getArg(0))?.field("mIsFocusable") == true) null else chain.proceed()
            }
        }
        "rotateInDifferentOrientationIfNeeded" -> deoptimize(method)
    }
}

private fun XposedModule.installImeNavigation(loader: ClassLoader, floating: (Any?) -> Any?) {
    val displayClass = loader.loadClass("com.android.server.wm.DisplayContent")
    val taskClass = loader.loadClass("com.android.server.wm.Task")
    val prefix = "com.android.server.inputmethod."
    val service = loader.loadClass(prefix + "InputMethodManagerService")
    val localServices = loader.loadClass("com.android.server.LocalServices")
    val internal = loader.loadClass(prefix + "InputMethodManagerInternal")
    val lock = loader.loadClass(prefix + "ImfLock")
    val services = Class.forName("android.os.ServiceManager")
    val current = services.call("checkService", Context.WINDOW_SERVICE)
    val windowManager by lazy { current ?: services.call("checkService", Context.WINDOW_SERVICE) }

    fun Any.orientation() = (call("getConfiguration") as Configuration).orientation
    fun Any.imeWindow() = call("getImeInputTarget")?.call("getWindowState")

    // FlymeInputMethodControllerImpl uses display orientation. A portrait editor
    // can stay portrait for the entire time its display is in landscape.
    val flags = service.getDeclaredMethod(
        "getInputMethodNavButtonFlagsLocked", loader.loadClass(prefix + "UserData"),
    )
    hook(flags).intercept { chain ->
        val original = chain.proceed() as Int
        if (original and IME_DRAWS_IME_NAV_BAR == 0) return@intercept original
        // startInput can precede WM's setImeInputTarget. Use the editor IMMS
        // is binding now, even when both windows belong to the same process.
        val token = chain.getArg(0)!!.field("mImeBindingState")?.field("mFocusedWindow")
            ?: return@intercept original
        val wm = windowManager ?: return@intercept original
        synchronized(wm.field("mGlobalLock")!!) {
            val target = wm.call("getInputTargetFromWindowTokenLocked", token)?.call("getWindowState")
            val task = floating(target) ?: return@intercept original
            if (task.field("mIsFocusable") == true &&
                task.call("getDisplayContent")?.orientation() == Configuration.ORIENTATION_LANDSCAPE
            ) original and IME_DRAWS_IME_NAV_BAR.inv() else original
        }
    }
    for (method in service.declaredMethods) when (method.name) {
        "initializeImeLocked", "attachNewInputLocked", "sendOnNavButtonFlagsChangedLocked" ->
            deoptimize(method)
    }

    // Like FlymeInputMethodQsManagerService, leave the WM lock before taking
    // ImfLock. Recompute the flags for the current editor when the post runs.
    fun refresh(display: Any) {
        val manager = localServices.call("getService", internal)?.field("this$0") ?: return
        val user = display.field("mWmService")!!.field("mCurrentUserId")
        (manager.field("mHandler") as Handler).post {
            runCatching {
                synchronized(lock) {
                    manager.call("sendOnNavButtonFlagsChangedLocked", manager.call("getUserData", user))
                }
            }.onFailure { Log.w(TAG, "Cannot refresh IME navigation", it) }
        }
    }

    // Switching editors can leave the keyboard open at exactly the same height.
    hook(displayClass.declaredMethods.first { it.name == "setImeInputTarget" }).intercept { chain ->
        val display = chain.thisObject!!
        val old = display.imeWindow()
        val result = chain.proceed()
        val next = display.imeWindow()
        if (old !== next && (floating(old) != null || floating(next) != null)) {
            old?.call("notifyInsetsChanged")
            next?.call("notifyInsetsChanged")
            if (display.orientation() == Configuration.ORIENTATION_LANDSCAPE) refresh(display)
        }
        result
    }
    hook(displayClass.getDeclaredMethod("onConfigurationChanged", Configuration::class.java))
        .intercept { chain ->
            val display = chain.thisObject!!
            val old = display.orientation()
            val result = chain.proceed()
            if (old != display.orientation() && floating(display.imeWindow()) != null) refresh(display)
            result
        }
    // Expanding or shrinking the same task need not change the input target.
    hook(taskClass.getDeclaredMethod("onConfigurationChanged", Configuration::class.java))
        .intercept { chain ->
            val task = chain.thisObject!!
            val old = task.call("inFreeformWindowingMode")
            val result = chain.proceed()
            if (old != task.call("inFreeformWindowingMode") && task.call("getDisplayId") == 0) {
                val display = task.call("getDisplayContent")
                if (display?.orientation() == Configuration.ORIENTATION_LANDSCAPE &&
                    display.imeWindow()?.call("getTask") === task) refresh(display)
            }
            result
        }
    // Hot reload can join a running input session without another startInput.
    if (current != null) synchronized(current.field("mGlobalLock")!!) {
        val display = current.call("getDefaultDisplayContentLocked") ?: return
        if (floating(display.imeWindow()) != null) refresh(display)
    }
}
