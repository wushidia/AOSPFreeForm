package io.github.freeform

import android.graphics.*
import kotlin.math.*

class CaptionMenu(private val host: Windows, private val changed: () -> Unit) {
    var task: FloatingTask? = null
        private set

    private var pane: Pane? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val motion = Motion()
    private val autoClose = Runnable { close() }
    private var opening = false
    private var enabled = false
    private var scale = 0f
    private var dotAlpha = 1f
    private var dotScale = 1f
    private val box = RectF()
    private var anchor = 0f

    private fun dp(n: Int) = host.density * n

    fun clear() {
        host.main.removeCallbacks(autoClose)
        motion.stop()
        task?.caption?.menu(1f, 1f)
        task = null
        pane = null
        opening = false
        scale = 0f
        dotAlpha = 1f
        dotScale = 1f
    }

    fun open(t: FloatingTask) {
        if (task !== t) task?.caption?.menu(1f, 1f)
        task = t
        pane = null
        enabled = host.split.available(t)
        animate(true, t.visual)
    }

    fun close() {
        if (opening) animate(false, box)
    }

    private fun animate(show: Boolean, b: RectF) {
        opening = show
        if (show) {
            val half = dp(if (host.config.flyme && pane == null) 88 else 134)
            val x = b.centerX().coerceIn(half, host.screen.width() - half)
            anchor =
                if (pane == null) b.top + task!!.topSpace / 2
                else max(b.top, host.safe.top.toFloat()) + dp(14)
            if (host.config.flyme && pane == null) {
                anchor = b.top + b.width() * .025f
                box.set(x - half, anchor, x + half, anchor + dp(48))
            } else box.set(x - half, anchor - dp(3), x + half, anchor + dp(49))
        }
        host.main.removeCallbacks(autoClose)
        if (show) host.main.postDelayed(autoClose, 4500)
        val v = scale
        val a = dotAlpha
        val z = dotScale
        motion.play(
            400,
            {
                if (!show) clear()
                changed()
            },
        ) { s, end ->
            scale = mix(v, if (show) 1f else 0f, if (end) 1f else spring(s, .95f, .35f))
            dotAlpha = mix(a, if (show) 0f else 1f, sine(s / .05f))
            dotScale = mix(z, if (show) 2f else 1f, if (end) 1f else spring(s, .95f, .25f))
            task?.caption?.menu(dotScale, dotAlpha)
            changed()
        }
    }

    private fun handle(p: Pane): RectF {
        val x = p.bounds.centerX()
        val y = max(p.bounds.top, host.safe.top.toFloat())
        return RectF(x - dp(35), y, x + dp(35), y + dp(28))
    }

    fun regions(region: Region) {
        for (p in host.split.panes) region.op(
            Rect().also { handle(p).roundOut(it) },
            Region.Op.UNION,
        )
        if (opening) region.op(Rect().also { box.roundOut(it) }, Region.Op.UNION)
    }

    fun touch(x: Float, y: Float): Boolean {
        if (opening) {
            val t = task
            val p = pane
            close()
            if (!box.contains(x, y)) return false
            if (host.config.flyme && t != null && p == null) {
                when (((x - box.left) * 3 / box.width()).toInt().coerceIn(0, 2)) {
                    0 -> t.exit(false)
                    1 -> t.mini(t.box.centerX() > host.screen.centerX(), host.safe.top.toFloat())
                    2 -> t.exit(true)
                }
                return true
            }
            val slot = ((x - box.centerX()) / dp(52)).roundToInt() + 2
            if (p != null) host.split.select(p, slot)
            if (t != null)
                when (slot) {
                    0 -> t.exit(false)
                    1,
                    2 ->
                        if (enabled) {
                            val target = RectF(host.screen)
                            if (host.screen.width() > host.screen.height()) {
                                if (slot == 1) target.right = target.centerX()
                                else target.left = target.centerX()
                            } else if (slot == 1) target.bottom = target.centerY()
                            else target.top = target.centerY()
                            t.exit(false, end = target, split = slot - 1)
                        }
                    4 -> t.exit(true)
                }
            return true
        }
        val hit = host.split.panes.firstOrNull { handle(it).contains(x, y) } ?: return false
        pane = hit
        task = null
        enabled = true
        animate(true, hit.bounds)
        return true
    }

    private fun dots(c: Canvas, x: Float, y: Float, color: Int, alpha: Float, selected: Boolean) {
        val radius = dp(2).roundToInt() * (if (selected) dotScale else 1f)
        paint.color = color
        paint.alpha = (166 * alpha * (if (selected) dotAlpha else 1f)).roundToInt()
        for (i in -1..1) c.drawCircle(x + i * 4 * radius, y, radius, paint)
    }

    fun draw(c: Canvas) {
        for (p in host.split.panes) {
            val h = handle(p)
            dots(
                c,
                h.centerX(),
                h.centerY(),
                Color.BLACK,
                if (p.focused) 1f else .5f,
                pane?.id == p.id,
            )
        }
        if (scale < .01f) return
        c.save()
        c.scale(scale, scale, box.centerX(), anchor)
        val a = scale.coerceIn(0f, 1f)
        fun color(rgb: Int) {
            paint.color = rgb
            paint.alpha = (a * Color.alpha(rgb)).roundToInt()
        }
        val flyme = host.config.flyme && task != null && pane == null
        val night = host.app.resources.configuration.isNightModeActive
        color(if (flyme && night) 0xff29292c.toInt() else Color.WHITE)
        paint.setShadowLayer(dp(18), 0f, dp(4), 0x30000000)
        c.drawRoundRect(box, dp(if (flyme) 24 else 26), dp(if (flyme) 24 else 26), paint)
        paint.clearShadowLayer()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        color(0x0d101010)
        c.drawRoundRect(box, dp(if (flyme) 24 else 26), dp(if (flyme) 24 else 26), paint)
        paint.style = Paint.Style.FILL
        val selected = pane?.position?.plus(1) ?: 3
        val slots = if (flyme) listOf(0, 3, 4) else (0..4).toList()
        for ((index, i) in slots.withIndex()) {
            c.save()
            c.translate(if (flyme) box.left + box.width() * (index + .5f) / 3
                else box.centerX() + (i - 2) * dp(52), box.centerY())
            c.scale(host.density, host.density)
            if (flyme) {
                color(if (night) Color.WHITE else Color.BLACK)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.83333f
                when (i) {
                    0 -> for (sx in listOf(-1, 1)) for (sy in listOf(-1, 1)) {
                        val x = sx * 7.33f
                        val y = sy * 7.33f
                        val path = Path().apply {
                            moveTo(x - sx * 4.6f, y)
                            lineTo(x, y)
                            lineTo(x, y - sy * 4.6f)
                        }
                        c.drawPath(path, paint)
                    }
                    3 -> {
                        val path = Path().apply {
                            moveTo(-2.3f, -8.25f)
                            lineTo(-4.6f, -8.25f)
                            quadTo(-6.42f, -8.25f, -6.42f, -6.42f)
                            lineTo(-6.42f, 6.42f)
                            quadTo(-6.42f, 8.25f, -4.6f, 8.25f)
                            lineTo(4.6f, 8.25f)
                            quadTo(6.42f, 8.25f, 6.42f, 6.42f)
                            lineTo(6.42f, .92f)
                        }
                        c.drawPath(path, paint)
                        c.drawRoundRect(.92f, -8.25f, 6.42f, -2.75f, .46f, .46f, paint)
                    }
                    4 -> {
                        c.drawLine(-6.2f, -6.2f, 6.2f, 6.2f, paint)
                        c.drawLine(-6.2f, 6.2f, 6.2f, -6.2f, paint)
                    }
                }
                paint.style = Paint.Style.FILL
                c.restore()
                continue
            }
            if (i == selected) {
                color(0xffebf2fe.toInt())
                c.drawRoundRect(-22f, -18f, 22f, 18f, 18f, 18f, paint)
            }
            val blue = 0xff4a81f7.toInt()
            val light = if (!enabled && i in 1..2) 0xffe2e2e2.toInt() else 0xffb6b6b6.toInt()
            val dark =
                if (i == selected) blue
                else if (!enabled && i in 1..2) 0xffd0d0d0.toInt() else 0xff191919.toInt()
            color(if (i == selected) blue else light)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.5f
            c.drawRoundRect(-9f, -9f, 9f, 9f, 3f, 3f, paint)
            paint.style = Paint.Style.FILL
            color(dark)
            when (i) {
                0 -> c.drawRoundRect(-7f, -7f, 7f, 7f, 1.6f, 1.6f, paint)
                1,
                2 -> {
                    c.drawRoundRect(
                        -7f,
                        -7f,
                        7f,
                        -.7f,
                        1f,
                        1f,
                        paint.apply { color(if (i == 1) dark else light) },
                    )
                    color(if (i == 2) dark else light)
                    c.drawRoundRect(-7f, .7f, 7f, 7f, 1f, 1f, paint)
                }
                3 -> c.drawRoundRect(0f, -6.5f, 6.5f, 3.5f, 1.3f, 1.3f, paint)
                4 -> {
                    paint.strokeWidth = 2f
                    c.drawLine(-3f, -3f, 3f, 3f, paint)
                    c.drawLine(-3f, 3f, 3f, -3f, paint)
                }
            }
            c.restore()
        }
        c.restore()
    }
}
