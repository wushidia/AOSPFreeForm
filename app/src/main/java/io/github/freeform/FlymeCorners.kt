package io.github.freeform

import android.graphics.PointF
import android.graphics.RectF
import android.util.Log
import android.view.MotionEvent
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.hypot

// Keep the assistant consumer's original delegate for vertical navigation and Back.
internal fun installFlymeCorners(entry: Entry, home: Quickstep, loader: ClassLoader) {
    val owner = runCatching {
        loader.loadClass("com.android.quickstep.inputconsumers.AssistantInputConsumer")
    }.getOrNull() ?: return
    // Quickstep sees physical display pixels. The overlay is transformed by
    // the one-handed organizer, so feed it unscaled local coordinates once.
    fun RectF.local(event: MotionEvent): MotionEvent {
        val inverse = bottom / height()
        return MotionEvent.obtain(event).apply { setLocation((event.x - left) * inverse, (event.y - top) * inverse) }
    }
    data class Stroke(val down: PointF, val area: RectF?, var claimed: Boolean = false, var cancelled: Boolean = false)
    val strokes = WeakHashMap<Any, Stroke>()
    // QuickStepContract.SYSUI_STATE_NAV_BAR_HIDDEN on the initial down. The
    // player can reveal transient bars before the diagonal stroke is claimed.
    val navHidden = 2L
    var hiddenDown = -1L
    // Assistant availability must not decide whether the Flyme launcher exists.
    // Preserve Quickstep's lock-task and system gesture restrictions.
    val state = runCatching { loader.loadClass("com.android.quickstep.RecentsAnimationDeviceState") }.getOrNull()
    state?.declaredMethods?.firstOrNull { it.name == "canTriggerAssistantAction" && it.parameterCount == 1 }?.let { m ->
        entry.hook(m).intercept { chain ->
            val enabled = home.enabled && home.prefs.getString("theme", "original") == "flyme" &&
                home.prefs.getBoolean("flymeCorners", true)
            if (!enabled) return@intercept chain.proceed()
            val device = chain.thisObject!!
            val flags = (device.call("getSysuiStateFlags") as Number).toLong()
            val contract = loader.loadClass("com.android.systemui.shared.system.QuickStepContract")
            val event = chain.getArg(0) as MotionEvent
            val area = home.flymeViewport
            if (area != null && !area.contains(event.x, event.y)) return@intercept false
            val local = area?.local(event) ?: event
            val corner = device.field("mRotationTouchHelper")!!.call("touchInAssistantRegion", local) == true
            if (local !== event) local.recycle()
            if (!corner) return@intercept false
            // Only the wheel may start with hidden navigation. Keep all other
            // restrictions and leave the delegate's real SysUI flags untouched.
            hiddenDown = if (flags and navHidden != 0L) event.downTime else -1L
            contract.call("isAssistantGestureDisabled", flags and navHidden.inv()) != true &&
                device.call("isLockToAppActive") != true
        }
    }
    val method = owner.getDeclaredMethod("onMotionEvent", MotionEvent::class.java)
    entry.hook(method).intercept { chain ->
        val consumer = chain.thisObject!!
        val e = chain.getArg(0) as MotionEvent
        val enabled = home.enabled && home.prefs.getString("theme", "original") == "flyme" &&
            home.prefs.getBoolean("flymeCorners", true)
        fun send(event: MotionEvent) {
            val local = strokes[consumer]?.area?.local(event) ?: event
            home.signal("flyme-corner") {
                putExtra("motion", local)
                if (event.actionMasked == MotionEvent.ACTION_DOWN) putExtra("navHidden", event.downTime == hiddenDown)
            }
            if (local !== event) local.recycle()
        }
        if (!enabled || (e.actionMasked != MotionEvent.ACTION_DOWN && strokes[consumer]?.area != home.flymeViewport)) {
            val stroke = strokes[consumer]
            if (stroke != null) {
                if (stroke.claimed && !stroke.cancelled) {
                    val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                    send(cancel)
                    cancel.recycle()
                    stroke.cancelled = true
                }
                if (e.actionMasked in listOf(MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL)) strokes.remove(consumer)
                if (stroke.claimed) return@intercept null
                return@intercept (consumer.field("mDelegate")!!).call("onMotionEvent", e)
            }
            return@intercept chain.proceed()
        }
        if (e.actionMasked == MotionEvent.ACTION_DOWN)
            strokes[consumer] = Stroke(PointF(e.x, e.y), home.flymeViewport)
        val stroke = strokes[consumer] ?: return@intercept chain.proceed()
        if (stroke.cancelled) {
            if (e.actionMasked in listOf(MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL)) strokes.remove(consumer)
            return@intercept null
        }
        val dx = e.x - stroke.down.x
        val dy = e.y - stroke.down.y
        val threshold = home.app.resources.displayMetrics.density * 12 * (stroke.area?.let { it.height() / it.bottom } ?: 1f)
        if (!stroke.claimed && e.actionMasked == MotionEvent.ACTION_MOVE &&
            dy < -threshold && abs(dx) > threshold && hypot(dx, dy) > threshold * 2) {
            // DelegateInputConsumer.setActive cancels the delegate and pilfers pointers.
            consumer.call("setActive", e)
            stroke.claimed = true
            val down = MotionEvent.obtain(e.downTime, e.downTime,
                MotionEvent.ACTION_DOWN, stroke.down.x, stroke.down.y, e.metaState)
            send(down)
            down.recycle()
            Log.i(TAG, "Flyme corner claimed x=${stroke.down.x}")
        }
        if (stroke.claimed) send(e)
        else (consumer.field("mDelegate")!!).call("onMotionEvent", e)
        if (e.actionMasked in listOf(MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL)) {
            strokes.remove(consumer)
        } else if (e.pointerCount > 1 && stroke.claimed) {
            val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
            send(cancel)
            cancel.recycle()
            stroke.cancelled = true
        }
        null
    }
}
