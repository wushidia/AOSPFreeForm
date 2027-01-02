package io.github.freeform

import android.graphics.Rect
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.SurfaceControl
import android.view.SurfaceControl.Transaction
import android.view.View

private const val NORMAL_DIM = .25f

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
    private var openingFrom: Float? = null
    private var waitingForTask = false
    private val releaseLaunch = Runnable {
        waitingForTask = false
        fadeTo(0f)
    }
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

    private fun attach(frame: Transaction?): SurfaceControl? {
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
            if (frame != null) frame.merge(it) else it.apply()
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
        val before = alpha
        pickerDim = fraction * NORMAL_DIM
        if (before != alpha) update()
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
        val before = alpha
        val moved = wheelSurface !== surface
        wheelSurface = surface
        wheelDim = amount
        if (waitingForTask) taskDim = maxOf(taskDim, wheelDim)
        if (moved || before != alpha) update()
    }

    // Bridge Flyme's two dim requests across Shell's asynchronous task delivery.
    // Allow one OPEN duration for launches that never produce a visible task.
    fun holdForLaunch() {
        if (task != null) return
        fade.stop()
        taskDim = alpha
        waitingForTask = true
        host.main.removeCallbacks(releaseLaunch)
        host.main.postDelayed(releaseLaunch, FlymeMove.OPEN.millis)
    }

    fun onOpening(owner: FloatingTask, frame: Transaction) {
        if (task === owner && openingFrom == null) return
        if (host.topFlymeNormal() === owner) update(owner, frame)
    }

    // Hand off the dim and input with the first shrinking frame, while the
    // departing NORMAL still draws below every previously settled Pin.
    fun onBarToPin(owner: FloatingTask, frame: Transaction) {
        if (task !== owner) return
        host.applyFlymePinLayers(frame)
        update(host.topFlymeNormal(), frame)
    }

    // Move the existing shade with the first closing frame. Its brightness and
    // input surface stay unchanged until the last normal window goes away.
    fun onClosing(owner: FloatingTask, frame: Transaction) {
        if (task !== owner) return
        val next = host.topFlymeNormal() ?: return
        task = next
        detector = gestures(next)
        anchor = next.leash
        host.transforms[next.id]?.applyTo(frame)
        frame.call("setRelativeLayer", layer, next.leash, -1)
    }

    fun update() = update(host.topFlymeNormal(), null)

    private fun update(top: FloatingTask?, frame: Transaction?) {
        if (top == null && !active && appliedAlpha == 0f && anchor == null) return
        val dim = layer ?: attach(frame) ?: return
        val previous = task
        if (top != null && top !== previous && (previous == null || top.flymeOpening)) {
            host.main.removeCallbacks(releaseLaunch)
            waitingForTask = false
            fade.stop()
            taskDim = alpha
            openingFrom = if (top.flymeOpening && taskDim < NORMAL_DIM) taskDim else null
        }
        // A late ViewRoot or visibility callback joins the current OPEN frame.
        // If another motion interrupts OPEN, finish the shade with that frame.
        openingFrom?.let { from ->
            val progress = top?.flymeOpenProgress ?: 1f
            if (top != null) taskDim = maxOf(taskDim, mix(from, NORMAL_DIM, progress))
            if (progress >= 1f) openingFrom = null
        }
        // FlymeTaskDisplayArea keeps the dim in the task stack. The closing
        // NORMAL lasts 130 ms, but the shade can outlive its leash by 70 ms.
        val normal = top?.leash ?: anchor?.takeIf { surface ->
            taskDim > 0f && surface.isValid &&
                host.tasks.values.any { it.leash === surface && it.mode == Mode.NORMAL }
        }
        // Controls and the wheel are overlays above every task. While only
        // Pins remain, put the shade below the lowest Pin and its handles (-1).
        val pin = if (normal == null && active) host.lowestFlymePin() else null
        val next = normal ?: pin?.leash ?: wheelSurface?.takeIf { it.isValid }
        val resize = bounds != host.screen
        // Prepare the hidden input surface while the launcher is up.
        val needsInput = input == null && (top != null || wheelSurface != null || pickerDim > 0f)
        if (top === previous && anchor === next && !resize && !needsInput) {
            applyAlpha(dim, frame)
            return
        }
        host.recents.deferRecents = top != null && host.wideScreen
        if (needsInput) attachInput(dim)
        task = top
        detector = top?.let(::gestures)
        bounds.set(host.screen)
        anchor = next
        val t = frame ?: Transaction()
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
        applyAlpha(dim, t)
        if (frame == null) t.use { it.apply() }
        if (top == null && previous != null) fadeTo(0f)
        else if (top != null && previous == null && openingFrom == null && taskDim < NORMAL_DIM)
            fadeTo(NORMAL_DIM)
    }

    // Keep the independent 200 ms fade for restore and the 130 ms task close.
    private fun fadeTo(to: Float) {
        val from = alpha
        fade.play(200, { if (!active) idle() }) { seconds, end ->
            taskDim = if (end) to else mix(from, to, seconds / .2f)
            if (end && to == 0f && active) update() else layer?.let { applyAlpha(it) }
        }
    }

    private fun applyAlpha(dim: SurfaceControl, frame: Transaction? = null) {
        val amount = alpha
        if (amount == appliedAlpha) return
        val t = frame ?: Transaction()
        if ((amount > 0f) != (appliedAlpha > 0f)) t.setVisibility(dim, amount > 0f)
        t.setAlpha(dim, amount)
        appliedAlpha = amount
        if (frame == null) t.use {
            it.matchAnimationFrame()
            it.apply()
        }
    }

    fun release() {
        host.recents.deferRecents = false
        fade.stop()
        host.main.removeCallbacks(releaseLaunch)
        waitingForTask = false
        openingFrom = null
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
            Transaction().use { it.reparent(dim, null).apply() }
            dim.release()
        }
        input?.release()
        input = null
        layer = null
    }
}
