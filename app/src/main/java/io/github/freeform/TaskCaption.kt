package io.github.freeform

import android.graphics.Rect
import android.view.SurfaceControl
import android.view.SurfaceControl.Transaction
import android.view.WindowInsetsController
import kotlin.math.roundToInt

// Only the marks are overlays. Their background is the client's own system-bar area.
class TaskCaption(private val task: FloatingTask) {
    private var parent = task.leash

    private fun mark(name: String): SurfaceControl {
        val builder =
            SurfaceControl.Builder()
                .setName("Freeform-${task.id}-$name")
                .setParent(parent)
                .setHidden(true)
        builder.call("setColorLayer")
        return builder.build()
    }

    private val dots = Array(3) { mark("Dot$it") }
    private val bar = mark("Bar")
    private val roots = dots.toList() + bar
    private val fade = Motion()
    private var focused = task.info.focused && task.info.isVisible
    private var level = if (focused) 1f else 0f
    private var dotScale = 1f
    private var dotAlpha = 1f
    private var appearance = -1
    private var last: Transform? = null

    fun focus(value: Boolean) {
        if (focused == value) return
        focused = value
        val start = level
        fade.play(200) { s, end ->
            level = mix(start, if (value) 1f else 0f, if (end) 1f else sine(s / .2f))
            redraw()
        }
    }

    fun menu(scale: Float, alpha: Float) {
        dotScale = scale
        dotAlpha = alpha
        redraw()
    }

    private fun redraw() {
        val frame = last ?: return
        Transaction().use {
            apply(it, frame)
            it.apply()
        }
    }

    fun apply(t: Transaction, frame: Transform) {
        if (parent !== task.leash) {
            parent = task.leash
            for (layer in roots) t.reparent(layer, parent)
        }
        if (task.decorAlpha <= 0f || task.expanding || task.mode == Mode.PINNED) {
            if (last != null) for (layer in roots) t.setVisibility(layer, false)
            last = null
            return
        }
        val flags = task.info.taskDescription?.call("getSystemBarsAppearance") as? Int ?: 0
        if (flags != appearance) {
            appearance = flags
            for (layer in roots) {
                val light =
                    if (layer === bar) WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                    else WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                val v = if (flags and light != 0) 0f else 1f
                t.call("setColor", layer, floatArrayOf(v, v, v))
            }
        }
        val w = frame.crop.width()
        val h = frame.crop.height()
        val space = frame.crop.captionHeight(task.host.density)
        val top = space * 26 / 42
        val d = task.dp(4)
        if (last == null) {
            for (layer in roots) {
                t.setLayer(layer, 1_000_000).setVisibility(layer, true)
                t.call("setCornerRadius", layer, d / 2f)
            }
            for (dot in dots) t.setCrop(dot, Rect(0, 0, d, d))
        }
        val size = d * dotScale
        for (i in dots.indices) {
            val dot = dots[i]
            t.setPosition(
                    dot,
                    w / 2f + ((i - 1) * 2 - .5f) * size / frame.sx,
                    (top - size / frame.sy) / 2,
                )
                .setScale(dot, dotScale / frame.sx, dotScale / frame.sy)
                .setAlpha(dot, task.decorAlpha * dotAlpha * mix(77f, 166f, level) / 255)
        }
        val bw = (w * frame.sx * task.barFraction).roundToInt()
        val opacity =
            if (task.host.typing && task.info.focused) 0f
            else task.decorAlpha * mix(31f, 102f, level) / 255
        t.setPosition(bar, (w - bw / frame.sx) / 2, h - (space - top + d / frame.sy) / 2)
            .setScale(bar, 1 / frame.sx, 1 / frame.sy)
            .setCrop(bar, Rect(0, 0, bw, d))
            .setAlpha(bar, opacity)
        last = frame
    }

    fun release() {
        fade.stop()
        last = null
        Transaction().use {
            for (layer in roots) it.reparent(layer, null)
            it.apply()
        }
        for (layer in roots) layer.release()
    }
}
