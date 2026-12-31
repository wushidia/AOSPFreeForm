package io.github.freeform

import android.graphics.Rect
import android.graphics.RectF
import android.view.SurfaceControl
import android.view.SurfaceControl.Transaction
import kotlin.math.roundToInt

// Flyme assigns both MiniModeHandlerWindow variants to the same layer below Pin.
// Keep the screen coordinates of Controls even when the anchoring task moves or scales.
internal class FlymeHandleLayer(private val host: Windows) {
    private var layer: SurfaceControl? = null
    private var anchor: SurfaceControl? = null
    private val handles = mutableMapOf<FloatingTask, Handle>()
    private val FloatingTask.handleBounds
        get() = if (mode == Mode.PINNED) box else flymeHandle

    private data class Frame(
        val bounds: RectF, val right: Boolean, val mini: Boolean, val density: Float,
        val opacity: Float, val scale: Float, val z: Int,
    )

    private class Handle(parent: SurfaceControl, task: FloatingTask, t: Transaction) {
        private fun shape(parent: SurfaceControl, name: String, gray: Float, t: Transaction): SurfaceControl {
            val builder = SurfaceControl.Builder().setName(name).setParent(parent)
            builder.call("setColorLayer")
            return builder.build().also {
                t.call("setColor", it, floatArrayOf(gray, gray, gray))
                t.setVisibility(it, true)
            }
        }

        val background = shape(parent, "Freeform-${task.id}-Handle", 77f / 255, t)
        val mark = shape(parent, "Freeform-${task.id}-HandleMark", 1f, t)
        var last: Frame? = null

        fun release(t: Transaction) {
            t.reparent(background, null).reparent(mark, null)
            background.release()
            mark.release()
        }
    }

    private fun attach(): Transaction? {
        val root = host.decor.rootSurfaceControl ?: return null
        val builder = SurfaceControl.Builder().setName("Freeform-FlymeHandles").setHidden(true)
        builder.call("setContainerLayer")
        val parent = builder.build()
        val transaction = root.buildReparentTransaction(parent)
        if (transaction == null) {
            parent.release()
            return null
        }
        layer = parent
        return transaction.setVisibility(parent, true)
    }

    // finishPin sends the task to the back before Controls draws again. Move the
    // handlers off its leash in the same transaction that hides the MINI.
    fun onPinned(leash: SurfaceControl, t: Transaction) {
        if (anchor === leash) update(t)
    }

    fun update(taskFrame: Transaction? = null) {
        val tasks = host.tasks.values
        if (tasks.none { it.handleBounds != null }) return release()
        var pending = if (layer == null) attach() else null
        val parent = layer ?: return
        fun transaction() = pending ?: Transaction().also { pending = it }

        // FloatingTask assigns task layers in insertion order. Anchor below the lowest
        // visible MINI, including the one being pulled out of its own handler.
        val next = tasks.firstOrNull {
            it.mode == Mode.MINI && (it.visible || it.exiting) && it.leash.isValid
        }?.leash
        if (pending != null || anchor !== next) {
            if (next != null) transaction().call("setRelativeLayer", parent, next, -1)
            else transaction().setLayer(parent, -1)
            anchor = next
        }
        handles.entries.removeAll { (task, handle) ->
            val remove = host.tasks[task.id] !== task || task.handleBounds == null
            if (remove) handle.release(transaction())
            remove
        }
        var z = 0
        for (task in tasks) {
            val bounds = task.handleBounds ?: continue
            val handle = handles.getOrPut(task) { Handle(parent, task, transaction()) }
            val frame = Frame(RectF(bounds), task.right, task.from == Mode.MINI, host.density,
                if (task.mode == Mode.PINNED) 1f else task.handleAlpha, task.handleScale, z)
            z += 2
            if (frame == handle.last) continue
            position(transaction(), handle, frame)
            handle.last = frame
        }
        val t = pending ?: return
        if (taskFrame != null) t.use { taskFrame.merge(it) }
        else if (host.decor.rootSurfaceControl?.applyTransactionOnDraw(t) != true) t.use { it.apply() }
    }

    private fun position(t: Transaction, handle: Handle, frame: Frame) {
        val (bounds, right, mini, density, opacity, press, z) = frame
        val scale = if (mini) press else 1f
        val radius = host.dp(11).toFloat()
        val width = if (mini) host.dp(34).toFloat() else bounds.width() + radius
        val left = if (right) bounds.left else bounds.right - width
        val half = if (mini) host.dp(3) / 2f else density * 1.5f
        val cx = when {
            !mini -> if (right) bounds.right - radius else bounds.left + radius
            right -> left + radius + half
            else -> left + width - radius - half
        }
        val pivot = left + width / 2
        fun place(sc: SurfaceControl, x: Float, w: Float, h: Float, r: Float, alpha: Float, layer: Int) {
            val crop = Rect(0, 0, w.roundToInt(), h.roundToInt())
            t.setLayer(sc, layer)
                .setCrop(sc, crop)
                .setScale(sc, scale * w / crop.width(), scale * h / crop.height())
                .setPosition(sc, pivot + (x - pivot) * scale, bounds.centerY() - h * scale / 2)
                .setAlpha(sc, opacity * alpha)
            t.call("setCornerRadius", sc, r)
        }
        place(handle.background, left, width, bounds.height(), radius, 140f / 255, z)
        place(handle.mark, cx - half, half * 2, host.dp(24) * 2f, half, 230f / 255, z + 1)
    }

    fun release() {
        val parent = layer ?: return
        Transaction().use { t ->
            for (handle in handles.values) handle.release(t)
            t.reparent(parent, null).apply()
        }
        handles.clear()
        parent.release()
        layer = null
        anchor = null
    }
}
