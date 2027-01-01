package io.github.freeform

import android.content.*
import android.graphics.RectF
import android.os.*
import android.util.Log
import android.view.Display
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import io.github.libxposed.api.XposedModule
import kotlin.math.abs
import kotlin.math.hypot

private const val PASS_TO_USER = 0x40000000 // WindowManagerPolicyConstants.FLAG_PASS_TO_USER
private const val CORNER_WAIT = 80L // SystemGesture.dispatcherWaitToCheckSystemGesture
@Volatile private var cornerInput: FlymeCornerInput? = null

// A Quickstep monitor can only cancel a DOWN already delivered to the app.
// Hold just the corner stream before dispatch, without blocking the input reader.
private class FlymeCornerInput(private val service: Any) : BroadcastReceiver() {
    private val context = service.field("mContext") as Context
    private val launcher = context.recentsPackage
    private val handler = service.field("mHandler") as Handler
    private val lock = service.field("mInputFilterLock")!!
    private val native = service.field("mNative")!!
    private val host = service.javaClass.classLoader!!.loadClass("${service.javaClass.name}\$InputFilterHost")
        .getDeclaredConstructor(service.javaClass).apply { isAccessible = true }.newInstance(service)
    private var regions: CornerRegions? = null
    private var binder: IBinder? = null
    private var stroke: Stroke? = null
    private var detached = false

    fun start(requestRegions: Boolean) {
        context.registerReceiver(this, IntentFilter(FLYME_CORNERS), "android.permission.STATUS_BAR_SERVICE",
            handler, Context.RECEIVER_EXPORTED)
        if (requestRegions) context.sendBroadcast(Intent(TO_HOME).apply {
            setPackage(launcher)
            addFlags(Intent.FLAG_RECEIVER_FOREGROUND or Intent.FLAG_RECEIVER_REGISTERED_ONLY)
            putExtra("event", "corners")
        }, "android.permission.STATUS_BAR_SERVICE")
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (sentFromPackage != launcher) return
        val left = intent.getParcelableExtra("left", RectF::class.java)
        val right = intent.getParcelableExtra("right", RectF::class.java)
        val next = if (left == null || right == null) null else CornerRegions(
            left, right, intent.getParcelableExtra("viewport", RectF::class.java),
            intent.getFloatExtra("threshold", 0f), intent.getBooleanExtra("navHidden", false),
            intent.getParcelableExtra("receiver", ResultReceiver::class.java),
        )
        val peer = (next?.receiver?.field("mReceiver") as? IInterface)?.asBinder()
        synchronized(lock) {
            if (detached) return
            if (binder != peer || regions?.area != next?.area || regions?.right != next?.right)
                stroke?.cancel()
            regions = next
            binder = peer
            updateFilter()
        }
    }

    // Changing the native switch resets the dispatcher's active pointers. Leave
    // accessibility installed and keep the switch stable across SysUI flag changes.
    fun updateFilter() {
        synchronized(lock) {
            if (service.field("mInputFilter") == null)
                native.call("setInputFilterEnabled", regions != null || stroke != null)
        }
    }

    fun detach() {
        context.unregisterReceiver(this)
        synchronized(lock) {
            detached = true
            regions = null
            binder = null
            stroke?.cancel()
            stroke = null
            updateFilter()
        }
    }

    fun filter(e: MotionEvent, flags: Int): Boolean = synchronized(lock) {
        if (!e.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) return false
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            val next = regions ?: return false
            val receiver = next.receiver ?: return false
            if (flags and PASS_TO_USER == 0 || e.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER ||
                !next.contains(e) || e.call("getDisplayId") != Display.DEFAULT_DISPLAY ||
                binder?.isBinderAlive != true) return false
            stroke?.let {
                if (it.device != e.deviceId) return false
                it.cancel()
            }
            stroke = Stroke(next, receiver, e)
        }
        val current = stroke ?: return false
        if (e.deviceId != current.device || e.downTime != current.downTime) return false
        val end = e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL
        current.motion(e, flags)
        if (end) {
            stroke = null
            if (regions == null) updateFilter()
        }
        true
    }

    private enum class State { PENDING, WHEEL, APP, CANCELLED }

    private inner class Stroke(val owner: CornerRegions, val receiver: ResultReceiver, down: MotionEvent) {
        val device = down.deviceId
        val downTime = down.downTime
        private val x = down.x
        private val y = down.y
        private val pending = mutableListOf<Pair<MotionEvent, Int>>()
        private var state = State.PENDING
        private val timeout = Runnable {
            synchronized(lock) { if (stroke === this && state == State.PENDING) release() }
        }

        private fun shouldClaim(e: MotionEvent): Boolean {
            val dx = e.x - x
            val dy = e.y - y
            val threshold = owner.threshold
            // WindowModeGestureListener skips the angle check in landscape.
            if (owner.landscape) return hypot(dx, dy) > threshold
            return dy < -threshold && abs(dx) > threshold && hypot(dx, dy) > threshold * 2
        }

        fun motion(e: MotionEvent, flags: Int) {
            when (state) {
                State.APP -> dispatch(e, flags)
                State.CANCELLED -> e.recycle()
                State.WHEEL -> {
                    if (e.pointerCount > 1 || flags and PASS_TO_USER == 0) {
                        e.action = MotionEvent.ACTION_CANCEL
                        state = State.CANCELLED
                    }
                    send(e)
                }
                State.PENDING -> {
                    pending += e to flags
                    when {
                        flags and PASS_TO_USER == 0 || e.actionMasked == MotionEvent.ACTION_CANCEL -> cancel()
                        e.actionMasked == MotionEvent.ACTION_DOWN -> handler.postAtTime(timeout, downTime + CORNER_WAIT)
                        e.actionMasked != MotionEvent.ACTION_MOVE || e.eventTime - downTime > CORNER_WAIT -> release()
                        shouldClaim(e) -> {
                            handler.removeCallbacks(timeout)
                            state = State.WHEEL
                            send(pending.first().first)
                            for (i in 1 until pending.lastIndex) pending[i].first.recycle()
                            pending.clear()
                            send(e)
                        }
                    }
                }
            }
        }

        fun cancel() {
            when (state) {
                State.PENDING -> {
                    handler.removeCallbacks(timeout)
                    for ((event, _) in pending) event.recycle()
                    pending.clear()
                }
                State.WHEEL -> send(MotionEvent.obtain(downTime, SystemClock.uptimeMillis(),
                    MotionEvent.ACTION_CANCEL, x, y, 0))
                State.APP, State.CANCELLED -> return
            }
            state = State.CANCELLED
        }

        private fun release() {
            handler.removeCallbacks(timeout)
            state = State.APP
            for ((event, flags) in pending) dispatch(event, flags)
            pending.clear()
        }

        // Android verifies the pointer sequence separately for filtered input.
        // Keep the entire released stream on that path, including the final UP.
        private fun dispatch(e: MotionEvent, flags: Int) {
            val filter = service.field("mInputFilter")
            try {
                if (filter != null) {
                    filter.call("filterInputEvent", e, flags)
                    return // InputFilter now owns the event.
                }
                host.call("sendInputEvent", e, flags)
            } catch (error: ReflectiveOperationException) {
                Log.w(TAG, "Cannot release Flyme corner", error)
            }
            e.recycle()
        }

        private fun send(e: MotionEvent) {
            handler.post {
                owner.local(e)
                receiver.send(0, Bundle().apply {
                    putString("event", "flyme-corner")
                    putParcelable("motion", e)
                    if (e.actionMasked == MotionEvent.ACTION_DOWN) putBoolean("navHidden", owner.navHidden)
                })
                e.recycle()
            }
        }
    }
}

internal fun XposedModule.installFlymeCornerInput(loader: ClassLoader, prefs: SharedPreferences) {
    val service = loader.loadClass("com.android.server.input.InputManagerService")
    fun attach(instance: Any, requestRegions: Boolean) {
        runCatching { FlymeCornerInput(instance).also { it.start(requestRegions) } }
            .onSuccess { cornerInput = it }
            .onFailure { Log.w(TAG, "Cannot attach Flyme corner input", it) }
    }
    val filter = service.getDeclaredMethod("filterInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
    hook(filter).intercept { chain ->
        val event = chain.getArg(0)
        if (event is MotionEvent && cornerInput?.filter(event, chain.getArg(1) as Int) == true) false
        else chain.proceed()
    }
    hook(service.declaredMethods.first { it.name == "setInputFilter" }).intercept { chain ->
        val result = chain.proceed()
        if (chain.getArg(0) == null) cornerInput?.updateFilter()
        result
    }
    // Hot reload joins a running service. At boot, wait for systemRunning
    // without blocking system_server on a service it has yet to publish.
    val current = Class.forName("android.os.ServiceManager").call("checkService", Context.INPUT_SERVICE)
    if (current != null) attach(current, prefs.flymeCornersEnabled)
    else hook(service.getDeclaredMethod("systemRunning")).intercept { chain ->
        val result = chain.proceed()
        attach(chain.thisObject!!, requestRegions = false)
        result
    }
}

internal fun detachFlymeCornerInput() {
    cornerInput?.detach()
    cornerInput = null
}
