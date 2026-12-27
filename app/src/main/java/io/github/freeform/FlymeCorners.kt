package io.github.freeform

import android.app.BroadcastOptions
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.util.Log
import android.view.Display
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration

internal const val FLYME_CORNERS = "$PACKAGE.CORNERS"
private const val NAV_BAR_HIDDEN = 2L
private const val KEYGUARD_SHOWING = 64L

internal val SharedPreferences.flymeCornersEnabled
    get() = getBoolean("enabled", true) && getString("theme", "original") == "flyme" &&
        getBoolean("flymeCorners", true)

internal data class CornerRegions(
    val left: RectF,
    val right: RectF,
    val area: RectF?,
    val threshold: Float,
    val navHidden: Boolean,
    val receiver: ResultReceiver?,
) {
    val landscape get() = right.right > right.bottom

    // Quickstep's assistant rectangles use the full display. The one-handed
    // organizer scales the wheel into a smaller viewport on that display.
    private val inverse = area?.let { it.bottom / it.height() } ?: 1f
    private fun localX(e: MotionEvent) = (e.x - (area?.left ?: 0f)) * inverse
    private fun localY(e: MotionEvent) = (e.y - (area?.top ?: 0f)) * inverse

    fun contains(e: MotionEvent): Boolean {
        val x = localX(e)
        val y = localY(e)
        return left.contains(x, y) || right.contains(x, y)
    }

    fun local(e: MotionEvent) {
        if (area != null) e.setLocation(localX(e), localY(e))
    }
}

// Quickstep owns the gesture regions and SysUI restrictions. Publish them before
// DOWN so the input reader never has to wait for a reply from the launcher.
internal class FlymeCorners(private val home: Quickstep, private val loader: ClassLoader) {
    private val main = Handler(Looper.getMainLooper())
    private val state = loader.loadClass("com.android.quickstep.RecentsAnimationDeviceState")
    private val contract by lazy { loader.loadClass("com.android.systemui.shared.system.QuickStepContract") }
    private val repository = state.fields.firstOrNull { it.name == "REPOSITORY_INSTANCE" }
    private val flagsGetter = state.declaredMethods.firstOrNull { it.name == "getSysuiStateFlags" }
        ?.name ?: "getSysuiStateFlag"
    private val update = Runnable { sync() }
    private var regions: CornerRegions? = null
    private var detached = false

    fun install(entry: Entry) {
        for (method in state.declaredMethods) when (method.name) {
            "setSysUIStateFlags", "setSysUIStateFlagsForDisplay", "onDisplayInfoChanged",
            "setGestureBlockingTaskId" -> entry.hook(method).intercept { chain ->
                val result = chain.proceed()
                refresh()
                result
            }
            // Only rejected strokes reach Quickstep. Never turn a long press or
            // an already released swipe back into an assistant gesture.
            "canTriggerAssistantAction" -> entry.hook(method).intercept { chain ->
                val e = chain.getArg(0) as MotionEvent
                if (regions?.contains(e) == true && e.isFromSource(InputDevice.SOURCE_TOUCHSCREEN) &&
                    e.call("getDisplayId") == Display.DEFAULT_DISPLAY) false else chain.proceed()
            }
        }
        // Android 17 can inline the one-field SysUI setter in the Binder callback.
        runCatching {
            loader.loadClass("com.android.quickstep.sysuiconnection.TISBinder\$onSystemUiStateChanged\$1")
                .getDeclaredMethod("run")
        }.getOrNull()?.let { entry.deoptimize(it) }
    }

    fun refresh() {
        main.removeCallbacks(update)
        main.post(update)
    }

    fun defer(event: MotionEvent) = regions?.let { it.landscape && it.contains(event) } == true

    private fun readRegions(receiver: ResultReceiver): CornerRegions? {
        // Android 16 has a singleton, 17 has one device state per display. Read
        // the live instance even when hot reload missed its initial callbacks.
        val device = if (repository == null) state.getField("INSTANCE").get(null)!!.call("get", home.app)!!
            else repository.get(null)!!.call("get", home.app)!!.call("get", Display.DEFAULT_DISPLAY) ?: return null
        if (device.call("isFullyGesturalNavMode") != true) return null
        val helper = device.field("mRotationTouchHelper")!!
        val transformer = helper.field("mOrientationTouchTransformer")!!
        val left = RectF(transformer.field("mAssistantLeftRegion") as RectF)
        val right = RectF(transformer.field("mAssistantRightRegion") as RectF)
        if (left.isEmpty || right.isEmpty) return null
        val area = home.flymeViewport
        val scale = area?.let { it.height() / it.bottom } ?: 1f
        val threshold = if (right.right > right.bottom) ViewConfiguration.get(home.app).scaledTouchSlop.toFloat()
            else 12 * home.app.resources.displayMetrics.density * scale
        val flags = (device.call(flagsGetter) as Number).toLong()
        // Ignore only SYSUI_STATE_NAV_BAR_HIDDEN. Keep the initial value for
        // Flyme's second-swipe confirmation in fullscreen apps.
        val allowed = contract.call("isAssistantGestureDisabled", flags and NAV_BAR_HIDDEN.inv()) != true &&
            flags and KEYGUARD_SHOWING == 0L && device.call("isBubblesExpanded") != true &&
            device.call("isSystemUiDialogShowing") != true && device.call("isLockToAppActive") != true &&
            device.field("mGestureBlockingTaskId") == -1
        return CornerRegions(left, right, area, threshold, flags and NAV_BAR_HIDDEN != 0L, receiver.takeIf { allowed })
    }

    fun sync(force: Boolean = false) {
        if (detached) return
        val peer = home.peer
        val next = if (home.prefs.flymeCornersEnabled && peer != null) runCatching { readRegions(peer) }
            .onFailure { Log.w(TAG, "Quickstep cannot read Flyme corners", it) }.getOrNull() else null
        if (force || regions != next) publish(next)
    }

    private fun publish(next: CornerRegions?) {
        regions = next
        val intent = Intent(FLYME_CORNERS).apply {
            setPackage("android")
            addFlags(Intent.FLAG_RECEIVER_FOREGROUND or Intent.FLAG_RECEIVER_REGISTERED_ONLY)
            if (next != null) {
                putExtra("left", next.left)
                putExtra("right", next.right)
                putExtra("viewport", next.area)
                putExtra("threshold", next.threshold)
                putExtra("navHidden", next.navHidden)
                putExtra("receiver", next.receiver)
            }
        }
        home.app.sendBroadcast(intent, "android.permission.STATUS_BAR_SERVICE",
            BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle())
    }

    fun detach() {
        detached = true
        main.removeCallbacks(update)
        if (regions != null) publish(null)
    }
}
