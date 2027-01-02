package io.github.freeform

import android.view.Choreographer
import android.view.Surface
import android.view.SurfaceControl.Transaction

// Input and ValueAnimator run before the insets animation phase. Flush there so
// ViewRoot can still collect the controls and task transaction in this vsync.
private const val BEFORE_TRAVERSAL = 2 // Choreographer.CALLBACK_INSETS_ANIMATION
private val postCallback = Choreographer::class.java.methods.firstOrNull {
    it.name == "postCallback" && it.parameterCount == 3
}

// Main thread only. Shell reads the latest immutable frame from Windows.transforms
// even when several MOVE events are still waiting for one surface placement.
internal class FlymeSurface(private val host: Windows) : Runnable {
    private val choreographer = Choreographer.getInstance()
    private val pending = mutableListOf<FloatingTask>()
    // Entries own the frame-rate vote. A null frame keeps the vote while a new
    // gesture or transition takes over and needs to write all properties again.
    private val animating = mutableMapOf<FloatingTask, Transform?>()
    private var scheduled = false
    private var batching = false
    private var direct: Transaction? = null

    fun interrupt(task: FloatingTask) {
        if (task in animating) animating[task] = null
    }

    // Caption and transition observers can report the same handoff. Reapply
    // the latest frame once, even when Shell rewrote a stationary task.
    fun restore(task: FloatingTask) {
        interrupt(task)
        enqueue(task, true)
    }

    fun submit(task: FloatingTask, motion: Boolean) {
        if (!motion) interrupt(task)
        enqueue(task, motion && task.animatingFrame)
    }

    private fun enqueue(task: FloatingTask, defer: Boolean) {
        if (task !in pending) pending.add(task)
        if (batching) return
        if (!defer || postCallback == null) {
            flush()
        } else if (!scheduled) {
            scheduled = true
            postCallback.invoke(choreographer, BEFORE_TRAVERSAL, this, null)
        }
    }

    fun batch(action: () -> Unit) {
        if (batching) return action()
        batching = true
        try {
            action()
        } finally {
            batching = false
            flush()
        }
    }

    override fun run() {
        scheduled = false
        flush()
    }

    private fun flush() {
        if (pending.isEmpty()) return
        val decor = host.decor
        val sync = pending.any { it.syncDecor }
        // ViewRoot takes ownership of on-draw transactions. Only reuse our own.
        val transaction = if (sync) Transaction() else direct ?: Transaction().also { direct = it }
        var highRate = false
        var updateRegions = false
        for (task in pending) {
            val frame = host.transforms[task.id] ?: continue
            if (host.tasks[task.id] !== task || frame.sc !== task.leash || !frame.sc.isValid) continue
            // Compare with the last submitted frame, never an intermediate MOVE.
            val previous = if (task.animatingFrame && !task.closingNormal) animating[task] else null
            frame.applyTo(transaction, previous)
            task.caption.apply(transaction, frame)
            if (task.flymeOpening && task.dimsBackground) decor.dim.onOpening(task, transaction)
            if (task.flymeBarToPin) {
                decor.dim.onBarToPin(task, transaction)
                decor.handles.onPinLayerChanged(transaction)
            }
            if (task.closingNormal) {
                decor.dim.onClosing(task, transaction)
                task.commitClose(transaction)
            }
            if (task.mode == Mode.PINNED) decor.handles.onPinned(task.leash, transaction)
            if (task.animatingFrame) {
                highRate = true
                if (task !in animating) {
                    transaction.setFrameRate(frame.sc, decor.animationRate(),
                        Surface.FRAME_RATE_COMPATIBILITY_DEFAULT, Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS)
                }
                animating[task] = frame
            } else if (task in animating) {
                transaction.clearFrameRate(frame.sc)
                animating.remove(task)
            }
            if (decor.needsRegions(task)) updateRegions = true
        }
        pending.clear()
        if (sync) transaction.submit(host, true, highRate)
        else {
            if (highRate) transaction.matchAnimationFrame()
            transaction.apply()
        }
        decor.flymeFrameChanged(updateRegions)
    }

    fun forget(task: FloatingTask) {
        pending.remove(task)
        if (task !in animating) return
        animating.remove(task)
        if (task.leash.isValid) Transaction().use { it.clearFrameRate(task.leash).apply() }
    }

    fun release() {
        if (scheduled) choreographer.call("removeCallbacks", BEFORE_TRAVERSAL, this, null)
        scheduled = false
        pending.clear()
        if (animating.isNotEmpty()) Transaction().use { t ->
            for (task in animating.keys) if (task.leash.isValid) t.clearFrameRate(task.leash)
            t.apply()
            animating.clear()
        }
        direct?.close()
        direct = null
    }
}
