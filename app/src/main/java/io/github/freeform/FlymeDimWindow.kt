package io.github.freeform

import android.graphics.Rect
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.SurfaceControl
import android.view.View

// FlymeDimWindow and FlymeTaskDisplayArea place windowModeDim below Mini.
// Keep display coordinates from Controls, inheriting only the task's Z order.
internal class FlymeDimWindow(private val host: Windows, private val idle: () -> Unit) {
    private var layer: SurfaceControl? = null
    private var input: SurfaceControl? = null
    private var anchor: SurfaceControl? = null
    private val bounds = Rect()
    private var task: FloatingTask? = null
    private var detector: GestureDetector? = null
    private val fade = Motion()
    private var taskDim = 0f
    private var pickerDim = 0f
    private var wheelDim = 0f
    private var wheelSurface: SurfaceControl? = null
    private var appliedAlpha = 0f

    // Flyme's launcher requests the same windowModeDim as Mini. Preserve the
    // wheel's lighter standalone shade without compositing a second black layer.
    private val alpha get() = maxOf(taskDim, pickerDim, wheelDim)
    val active get() = task != null || alpha > 0f

    private fun gestures(owner: FloatingTask) =
        GestureDetector(host.app, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (!host.config.flymeDoubleTapOutside) close(e)
                return true
            }

            override fun onDoubleTapEvent(e: MotionEvent): Boolean {
                if (host.config.flymeDoubleTapOutside && e.actionMasked == MotionEvent.ACTION_DOWN)
                    close(e)
                return true
            }

            private fun close(e: MotionEvent) {
                if (task !== owner || !owner.dimsBackground) return
                val edge = host.dp(10)
                if (e.x < edge || e.y < edge || e.x >= bounds.width() - edge ||
                    e.y >= bounds.height() - edge) return
                // FlymeMiniWindowControllerImpl.handleTouchForMoveBack uses physical pixels.
                val frame = owner.visual
                frame.inset(-30f, -30f)
                if (!frame.contains(e.x, e.y)) owner.exit(true)
            }
        })

    private fun attach(): SurfaceControl? {
        val root = host.decor.rootSurfaceControl ?: return null
        val builder = SurfaceControl.Builder().setName("Freeform-FlymeDim").setHidden(true)
        builder.call("setColorLayer")
        val dim = builder.build()
        val transaction = root.buildReparentTransaction(dim)
        if (transaction == null) {
            dim.release()
            return null
        }
        transaction.use {
            it.call("setColor", dim, floatArrayOf(0f, 0f, 0f))
            it.apply()
        }
        layer = dim
        return dim
    }

    private fun attachInput(dim: SurfaceControl) {
        val token = host.decor.rootSurfaceControl?.inputTransferToken ?: return
        val builder = SurfaceControl.Builder().setName("Freeform-FlymeDimInput")
            .setParent(dim).setHidden(true)
        builder.call("setContainerLayer")
        val surface = builder.build()
        host.wm.registerUnbatchedSurfaceControlInputReceiver(token, surface, host.main.looper) { e ->
            if (e !is MotionEvent) false
            else {
                detector?.onTouchEvent(e)
                true
            }
        }
        input = surface
    }

    fun picker(fraction: Float) {
        pickerDim = fraction * .25f
        update()
    }

    fun wheel(view: View?) {
        // The wheel is a separate window. A negative layer inside Controls alone
        // cannot order the dim against a newly attached wheel.
        val surface = view?.let {
            wheelSurface?.takeIf { it.isValid }
                ?: (it.call("getViewRootImpl")?.call("getSurfaceControl") as? SurfaceControl)
                    ?.takeIf { it.isValid }
        }
        val amount = if (view == null || surface == null) 0f else view.alpha * .20f
        if (wheelDim == amount && wheelSurface === surface) return
        wheelSurface = surface
        wheelDim = amount
        update()
    }

    // Move the existing shade with the first closing frame. Its brightness and
    // input surface stay unchanged until the last normal window goes away.
    fun onClosing(owner: FloatingTask, frame: SurfaceControl.Transaction) {
        if (task !== owner) return
        val next = host.topFlymeNormal() ?: return
        task = next
        detector = gestures(next)
        anchor = next.leash
        host.transforms[next.id]?.applyTo(frame)
        frame.call("setRelativeLayer", layer, next.leash, -1)
    }

    fun update() {
        val top = host.topFlymeNormal()
        if (top == null && !active && appliedAlpha == 0f && anchor == null) return
        val dim = layer ?: attach() ?: return
        val previous = task
        // FlymeTaskDisplayArea keeps the dim in the task stack. The closing
        // NORMAL lasts 130 ms, but the shade can outlive its leash by 70 ms.
        val normal = top?.leash ?: anchor?.takeIf { surface ->
            taskDim > 0f && surface.isValid &&
                host.tasks.values.any { it.leash === surface && it.mode == Mode.NORMAL }
        }
        // Controls and the wheel are overlays above every task. While only
        // Pins remain, put the shade below the lowest Pin and its handles (-1).
        val pin = if (normal == null && active) host.tasks.values.firstOrNull { it.visiblePin } else null
        val next = normal ?: pin?.leash ?: wheelSurface?.takeIf { it.isValid }
        val resize = bounds != host.screen
        val needsInput = top != null && input == null
        if (top === previous && anchor === next && !resize && !needsInput) {
            applyAlpha(dim)
            return
        }
        host.recents.deferRecents = top != null && host.wideScreen
        if (needsInput) attachInput(dim)
        task = top
        detector = top?.let(::gestures)
        bounds.set(host.screen)
        anchor = next
        SurfaceControl.Transaction().use { t ->
            // WM can reassign the existing Pin layers when another task opens.
            // Restore them together with the shade, before either animation draws.
            if (top != null && top !== previous) {
                if (previous?.mode == Mode.MINI) t.setLayer(top.leash, top.layer)
                for (other in host.tasks.values) if (other.visiblePin) t.setLayer(other.leash, other.layer)
            }
            if (next != null) t.call("setRelativeLayer", dim, next, if (pin != null) -2 else -1)
            else t.setLayer(dim, -1)
            t.setCrop(dim, bounds)
            input?.let { t.setCrop(it, bounds).setVisibility(it, top != null) }
            appliedAlpha = alpha
            t.setAlpha(dim, appliedAlpha).setVisibility(dim, appliedAlpha > 0f)
            t.apply()
        }
        if ((top == null) == (previous == null)) return
        // Flyme Dimmer.AlphaAnimationSpec runs independently of the task's 130 ms close.
        val from = alpha
        val to = if (top != null) .25f else 0f
        fade.play(200, { if (!active) idle() }) { seconds, end ->
            taskDim = if (end) to else mix(from, to, seconds / .2f)
            if (end && top == null && active) update() else applyAlpha(dim)
        }
    }

    private fun applyAlpha(dim: SurfaceControl) {
        if (alpha == appliedAlpha) return
        appliedAlpha = alpha
        SurfaceControl.Transaction().use {
            it.setAlpha(dim, appliedAlpha).setVisibility(dim, appliedAlpha > 0f)
            it.matchAnimationFrame()
            it.apply()
        }
    }

    fun release() {
        host.recents.deferRecents = false
        fade.stop()
        task = null
        detector = null
        anchor = null
        bounds.setEmpty()
        taskDim = 0f
        pickerDim = 0f
        wheelDim = 0f
        wheelSurface = null
        appliedAlpha = 0f
        input?.let { host.wm.unregisterSurfaceControlInputReceiver(it) }
        layer?.let { dim ->
            SurfaceControl.Transaction().use { it.reparent(dim, null).apply() }
            dim.release()
        }
        input?.release()
        input = null
        layer = null
    }
}
