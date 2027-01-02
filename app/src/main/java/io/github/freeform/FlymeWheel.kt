package io.github.freeform

import android.graphics.*
import android.graphics.drawable.Drawable
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import android.view.*
import android.view.animation.PathInterpolator
import kotlin.math.*

private val wheelTick = VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
private val bypass = VibrationAttributes::class.java
    .getField("FLAG_BYPASS_USER_VIBRATION_INTENSITY_OFF").getInt(null)
private val wheelTouch = VibrationAttributes.Builder()
    .setUsage(VibrationAttributes.USAGE_TOUCH)
    .setFlags(bypass, bypass)
    .build()

internal fun Windows.flymeTick() {
    if (config.flymeWheelHaptics) {
        app.getSystemService(VibratorManager::class.java).defaultVibrator.vibrate(wheelTick, wheelTouch)
    }
}

class FlymeWheel(private val host: Windows) {
    private companion object {
        const val OUTER_APPS = 5
        const val INNER_APPS = 4
    }

    private enum class State { HIDDEN, OPENING, OPEN, CLOSE_PENDING, CLOSING }
    private data class Item(val pkg: String?, val icon: Drawable, val label: String)
    private val items = mutableListOf<Item>()
    private val boxes = mutableListOf<RectF>()
    private val picker = FlymeAppPicker(host)
    private var right = false
    private var selected = -1
    private var state = State.HIDDEN
    internal val showing get() = state != State.HIDDEN
    private val interactive get() = state == State.OPENING || state == State.OPEN
    private var confirmUntil = 0L
    private var waitingForSecondStroke = false
    private var downX = 0f
    private var downY = 0f
    private val animation = Motion()
    private val timeout = Runnable { dismiss() }
    private var spin = 0f
    private var zoom = 1f
    private var reach = 1f
    private var shift = 0f
    private val fade = PathInterpolator(.33f, 0f, .67f, 1f)
    // GestureAppLauncher.B (130 + 250 ms) and its reverse (100 + 100 ms).
    private val opening = listOf(
        PathInterpolator(.24f, .17f, .53f, .82f), PathInterpolator(.24f, .74f, .53f, .92f),
        PathInterpolator(.24f, .55f, .53f, .8f), PathInterpolator(.19f, -7.6f, .48f, 1f),
        PathInterpolator(.19f, .31f, .48f, 1f), PathInterpolator(.19f, 1.23f, .67f, 1f),
    )
    private val closing = listOf(
        PathInterpolator(.17f, 0f, .53f, -6.56f), PathInterpolator(.17f, 0f, .53f, .7f),
        PathInterpolator(.33f, 0f, .53f, -.22f), PathInterpolator(.19f, -.06f, .32f, 1f),
        PathInterpolator(.19f, 0f, .32f, 1f), PathInterpolator(.19f, .06f, .32f, 1f),
    )
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val view = object : View(host.app) {
        override fun onDraw(c: Canvas) {
            // The new window's surface is valid by its first draw, even on a fast reopen.
            if (showing) host.decor.wheelDim(this)
            boxes.forEachIndexed { i, b ->
                c.save()
                val dx = wheelX - b.centerX()
                c.translate(dx * (1 - reach) + if (this@FlymeWheel.right) -shift else shift, (height - b.centerY()) * (1 - reach))
                c.rotate(spin, b.centerX(), b.centerY())
                val scale = if (selected == i) 1.18f else zoom
                c.scale(scale, scale, b.centerX(), b.centerY())
                if (selected == i) {
                    paint.color = 0x55ffffff
                    c.drawCircle(b.centerX(), b.centerY(), b.width() * .65f, paint)
                }
                val item = items[i]
                item.icon.draw(c)
                c.restore()
            }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (!interactive) return true
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    selected = boxes.indexOfFirst { it.contains(e.x, e.y) }
                    if (selected < 0) dismiss()
                    invalidate()
                }
                MotionEvent.ACTION_UP -> {
                    val index = boxes.indexOfFirst { it.contains(e.x, e.y) }
                    if (index >= 0 && index == selected) choose(index)
                }
                MotionEvent.ACTION_CANCEL -> hide()
            }
            return true
        }
    }

    private fun dp(value: Int) = host.dp(value).toFloat()

    fun motion(e: MotionEvent, navHidden: Boolean) {
        if (!host.active() || !host.config.flyme || !host.config.flymeCorners) {
            hide()
            return
        }
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            val fullscreen = navHidden || !host.wm.currentWindowMetrics.windowInsets.isVisible(WindowInsets.Type.statusBars())
            waitingForSecondStroke = fullscreen && !host.config.flymeFullscreenDirect && e.downTime > confirmUntil
            confirmUntil = if (waitingForSecondStroke) e.downTime + 2500L else 0L
            if (waitingForSecondStroke) {
                hide()
                android.widget.Toast.makeText(host.app, "再次滑动呼出轮盘", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        if (waitingForSecondStroke) return
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                hide()
                downX = e.x
                downY = e.y
                right = e.x > host.screen.centerX()
            }
            MotionEvent.ACTION_MOVE -> {
                if (!showing && hypot(e.x - downX, e.y - downY) > dp(50)) show()
                if (interactive) hover(e.x, e.y)
            }
            MotionEvent.ACTION_UP -> {
                if (interactive && selected >= 0) choose(selected)
                else if (host.config.flymeWheelDismissOnRelease) dismiss()
            }
            MotionEvent.ACTION_CANCEL -> hide()
        }
    }

    private fun show() {
        items.clear()
        val pm = host.app.packageManager
        val available = host.launchers().associateBy { it.activityInfo.packageName }
        val resources = pm.getResourcesForApplication(PACKAGE)
        host.config.flymeApps.asSequence().filter { (flymeActions[it]?.pkg ?: it) in available }
            .take(if (host.config.flymeMultiRing) OUTER_APPS + INNER_APPS else OUTER_APPS).forEach { key ->
                val action = flymeActions[key]
                if (action != null) items += Item(key, resources.getDrawable(action.icon, null), action.title)
                else {
                    val info = available.getValue(key)
                    items += Item(key, info.loadIcon(pm).launcherIcon(), info.loadLabel(pm).toString())
                }
            }
        items.add(min(OUTER_APPS, items.size), Item(null, resources.getDrawable(R.drawable.icon_gesture_more_app, null), "更多应用"))
        layout()
        val lp = host.layout("FlymeWheel", -1, -1)
        // The corner gesture keeps its original input stream until release.
        host.decor.wheelOpened()
        host.wm.addView(view, lp)
        state = State.OPENING
        animateWheel(true)
        view.contentDescription = "Flyme 应用轮盘"
        host.main.removeCallbacks(timeout)
        host.main.postDelayed(timeout, 8000)
    }

    private fun dismiss() {
        if (!interactive) return
        host.main.removeCallbacks(timeout)
        selected = -1
        // GestureAppLauncher.l queues one close while expanding and ignores repeats.
        if (state == State.OPENING) state = State.CLOSE_PENDING
        else animateWheel(false)
    }

    private fun animateWheel(enter: Boolean) {
        if (!enter) state = State.CLOSING
        val curves = if (enter) opening else closing
        val first = if (enter) .13f else .1f
        val second = if (enter) .25f else .1f
        view.requestedFrameRate = FLYME_ANIMATION_RATE
        animation.play(if (enter) 380 else 200, {
            when {
                !enter -> hide()
                state == State.CLOSE_PENDING -> animateWheel(false)
                else -> {
                    state = State.OPEN
                    view.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
                }
            }
        }) { s, _ ->
            val a = (s / first).coerceIn(0f, 1f)
            val b = ((s - first) / second).coerceIn(0f, 1f)
            val turn = curves[0].getInterpolation(a)
            val grow = curves[1].getInterpolation(a)
            val extend = curves[2].getInterpolation(a)
            val settle = curves[3].getInterpolation(b)
            val shrink = curves[4].getInterpolation(b)
            val retract = curves[5].getInterpolation(b)
            view.alpha = if (enter) fade.getInterpolation(a) else 1 - fade.getInterpolation(a)
            // A fully transparent view may skip onDraw.
            if (!enter && view.alpha == 0f) host.decor.wheelDim(view)
            spin = if (enter) -270 + 275 * turn - 5 * settle else 5 * turn - 275 * settle
            zoom = if (enter) .8f + .25f * grow - .05f * shrink else 1 + .05f * grow - .25f * shrink
            reach = if (enter) extend else 1 - retract
            shift = 18f * (extend - retract)
            view.invalidate()
        }
    }

    // Keep one origin for rendering and hit testing throughout the gesture.
    // Configuration changes dismiss the wheel and rebuild these coordinates.
    private var sideNav = false
    private var wheelX = 0f
    private fun degrees(i: Int, count: Int) = if (sideNav) 90.0 * (i + 1) / (count + 1) else 3 + 84.0 * (i + .5) / count

    private data class Ring(val radius: Float, val start: Int, val count: Int)
    private val rings = mutableListOf<Ring>()

    private fun layout() {
        boxes.clear()
        rings.clear()
        val nav = host.flymeNavigationInsets
        sideNav = host.wideScreen && (nav.right + nav.left > 0)
        wheelX = if (right) (host.screen.width() - nav.right).toFloat() else nav.left.toFloat()
        val available = min(host.screen.width() - nav.left - nav.right, host.screen.height())
        val outer = min(dp(if (sideNav) 309 else 274), available * .94f)
        val count = min(OUTER_APPS + 1, items.size) // 更多始终在外圈末尾
        rings += Ring(outer, 0, count)
        if (items.size > count) rings += Ring(outer * .67f, count, items.size - count)
        for (ring in rings) {
            val half = min(dp(22), ring.radius * .135f)
            repeat(ring.count) { slot ->
                val angle = Math.toRadians(degrees(slot, ring.count))
                val inward = sin(angle).toFloat() * ring.radius
                val x = wheelX + if (right) -inward else inward
                val y = host.screen.height() - cos(angle).toFloat() * ring.radius
                val box = RectF(x - half, y - half, x + half, y + half)
                items[ring.start + slot].icon.bounds = Rect().also(box::round)
                boxes += box
            }
        }
        selected = -1
    }

    private fun hover(x: Float, y: Float) {
        val inward = if (right) wheelX - x else x - wheelX
        val upward = host.screen.height() - y
        val distance = hypot(inward, upward)
        val angle = Math.toDegrees(atan2(inward.toDouble(), upward.toDouble()))
        val ring = rings.minBy { abs(it.radius - distance) }
        val slot = (0 until ring.count).firstOrNull {
            abs(angle - degrees(it, ring.count)) <= 45.0 / ring.count
        }
        val index = if (slot != null && distance in ring.radius - dp(24)..ring.radius + dp(38))
            ring.start + slot else -1
        if (index == selected) return
        selected = index
        if (index >= 0) host.flymeTick()
        view.invalidate()
    }

    private fun choose(index: Int) {
        val item = items.getOrNull(index) ?: return
        if (item.pkg == null) {
            hide()
            picker.show(right)
            return
        }
        val origin = RectF(boxes[index])
        // AppLauncherWindow starts Mini before asking GestureAppLauncher to
        // close. Let the new task receive touches while the icons fade out.
        val params = view.layoutParams as WindowManager.LayoutParams
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        host.wm.updateViewLayout(view, params)
        host.launchFlymeItem(item.pkg, origin, right)
        dismiss()
    }

    fun hide() {
        picker.hide()
        host.main.removeCallbacks(timeout)
        animation.stop()
        if (showing) {
            state = State.HIDDEN
            view.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
            host.decor.wheelClosed()
            host.wm.removeViewImmediate(view)
        }
        selected = -1
    }
}
