package io.github.freeform

import android.animation.ArgbEvaluator
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.view.CompositionSamplingListener
import android.view.SurfaceControl
import android.view.SurfaceControl.Transaction
import android.view.animation.AccelerateDecelerateInterpolator
import java.util.function.Consumer
import kotlin.math.roundToInt

// Flyme assigns both MiniModeHandlerWindow variants to the same layer below Pin.
// Keep the screen coordinates of Controls even when the anchoring task moves or scales.
internal class FlymeHandleLayer(private val host: Windows) {
    private var layer: SurfaceControl? = null
    private var anchor: SurfaceControl? = null
    private val handles = mutableMapOf<FloatingTask, Handle>()
    private val FloatingTask.handleBounds
        get() = if (mode == Mode.PINNED) box else flymeHandle
    private val fadeCurve = AccelerateDecelerateInterpolator()
    private val colors = ArgbEvaluator()
    private var blurEnabled = false
    private val blurChanged = Consumer<Boolean> { enabled ->
        blurEnabled = enabled
        host.decor.invalidate()
    }
    var pressed: FloatingTask? = null
        set(value) {
            if (field === value) return
            field = value
            host.decor.invalidate()
        }

    private data class Frame(
        val bounds: RectF, val right: Boolean, val mini: Boolean, val density: Float,
        val scale: Float, val z: Int, val settled: Boolean,
    )

    private data class Appearance(val backdrop: Float, val blur: Boolean, val opacity: Float, val tint: Float)

    private inner class Handle(parent: SurfaceControl, task: FloatingTask, t: Transaction) {
        val blur: SurfaceControl
        val background: SurfaceControl
        val mark: SurfaceControl
        var last: Frame? = null
        var applied: Appearance? = null
        var backdrop = 1f
        var tint = 0f
        private var black = false
        private var idle = false
        private val fade = Motion()
        private val color = Motion()
        private var area: Rect? = null
        private var listener: CompositionSamplingListener? = null
        private val timeout = Runnable {
            idle = true
            fadeTo(0f)
            // MiniModeHandlerWindow starts with night mode, then follows the sampled luma.
            invert(!host.app.resources.configuration.isNightModeActive)
        }

        init {
            fun shape(suffix: String, effect: Boolean = false): SurfaceControl {
                val builder = SurfaceControl.Builder().setName("Freeform-${task.id}-Handle$suffix").setParent(parent)
                builder.call(if (effect) "setEffectLayer" else "setColorLayer")
                return builder.build().also { t.setVisibility(it, true) }
            }
            blur = shape("Blur", effect = true)
            background = shape("")
            mark = shape("Mark")
            t.call("setColor", background, floatArrayOf(77f / 255, 77f / 255, 77f / 255))
        }

        fun paint(t: Transaction, next: Appearance) {
            val old = applied
            // Keep the 30px blur independent of the #8c4d4d4d overlay's alpha.
            if (old?.blur != next.blur) t.call("setBackgroundBlurRadius", blur, if (next.blur) 30 else 0)
            if (old?.backdrop != next.backdrop) {
                t.setAlpha(blur, next.backdrop)
                t.setAlpha(background, next.backdrop * 140f / 255)
            }
            if (old?.tint != next.tint) {
                val gray = Color.red(colors.evaluate(next.tint, Color.WHITE, Color.BLACK) as Int) / 255f
                t.call("setColor", mark, floatArrayOf(gray, gray, gray))
            }
            t.setAlpha(mark, next.opacity * mix(230f, 128f, next.tint) / 255)
            applied = next
        }

        private fun fadeTo(target: Float) {
            val start = backdrop
            fade.play(300) { s, end ->
                backdrop = if (end) target else mix(start, target, fadeCurve.getInterpolation(s / .3f))
                host.decor.invalidate()
            }
        }

        private fun invert(dark: Boolean) {
            if (black == dark) return
            black = dark
            val start = tint
            val target = if (dark) 1f else 0f
            color.play(1000) { s, end ->
                tint = if (end) target else mix(start, target, s)
                host.decor.invalidate()
            }
        }

        fun sample(rect: Rect?) {
            if (area == rect) return
            stopSampling()
            if (idle) {
                idle = false
                fadeTo(1f)
                invert(false)
            }
            if (rect == null) return
            area = rect
            host.main.postDelayed(timeout, 10_000)
            // The mark stays visible after the backdrop fades. Only use samples
            // once the gray overlay no longer affects the pixels below the mark.
            val sampler = object : CompositionSamplingListener(host.app.mainExecutor) {
                override fun onSampleCollected(medianLuma: Float) {
                    if (listener === this && idle && backdrop == 0f) invert(medianLuma > .8f)
                }
            }
            listener = sampler
            CompositionSamplingListener.register(sampler, 0, mark, rect)
        }

        private fun stopSampling() {
            host.main.removeCallbacks(timeout)
            listener?.destroy()
            listener = null
            area = null
        }

        fun release(t: Transaction) {
            stopSampling()
            fade.stop()
            color.stop()
            t.reparent(blur, null).reparent(background, null).reparent(mark, null)
            blur.release()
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
        blurEnabled = host.wm.isCrossWindowBlurEnabled
        host.wm.addCrossWindowBlurEnabledListener(host.app.mainExecutor, blurChanged)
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
            val pinned = task.mode == Mode.PINNED
            val frame = Frame(RectF(bounds), task.right, task.from == Mode.MINI, host.density,
                task.handleScale, z, pinned && !task.animatingFrame && !task.exiting && pressed !== task)
            z += 3
            if (frame != handle.last) {
                position(transaction(), handle, frame)
                handle.last = frame
            }
            val opacity = if (pinned) 1f else task.handleAlpha
            val backdrop = opacity * handle.backdrop
            val appearance = Appearance(backdrop, blurEnabled && backdrop > 0f, opacity, handle.tint)
            if (appearance != handle.applied) handle.paint(transaction(), appearance)
        }
        val t = pending ?: return
        if (taskFrame != null) t.use { taskFrame.merge(it) }
        else if (host.decor.rootSurfaceControl?.applyTransactionOnDraw(t) != true) t.use { it.apply() }
    }

    private fun position(t: Transaction, handle: Handle, frame: Frame) {
        val (bounds, right, mini, density, press, z) = frame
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
        fun place(sc: SurfaceControl, x: Float, w: Float, h: Float, r: Float, layer: Int) {
            val crop = Rect(0, 0, w.roundToInt(), h.roundToInt())
            t.setLayer(sc, layer)
                .setCrop(sc, crop)
                .setScale(sc, scale * w / crop.width(), scale * h / crop.height())
                .setPosition(sc, pivot + (x - pivot) * scale, bounds.centerY() - h * scale / 2)
            t.call("setCornerRadius", sc, r)
        }
        val height = host.dp(24) * 2f
        place(handle.blur, left, width, bounds.height(), radius, z)
        place(handle.background, left, width, bounds.height(), radius, z + 1)
        place(handle.mark, cx - half, half * 2, height, half, z + 2)

        val area = if (frame.settled) Rect(
            (cx - half).roundToInt(), (bounds.centerY() - height / 2).roundToInt(),
            (cx + half).roundToInt(), (bounds.centerY() + height / 2).roundToInt(),
        ).takeIf { it.intersect(host.screen) } else null
        handle.sample(area)
    }

    fun release() {
        val parent = layer ?: return
        host.wm.removeCrossWindowBlurEnabledListener(blurChanged)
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
