package io.github.freeform

import android.graphics.*
import android.view.*
import kotlin.math.*

/** Flyme hit regions and gestures are independent of the original window controls. */
class FlymeControls(private val host: Windows) {
    private enum class Part { BAR, PIN, HANDLER, RESIZE, OUTSIDE }
    private data class Target(val task: FloatingTask, val part: Part, val box: RectF, val region: Region)
    private val targets = mutableListOf<Target>()
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val outline = Path()
    private fun outline(task: FloatingTask, bounds: RectF): Path {
        outline.rewind()
        outline.addRoundRect(bounds, task.radius, task.radius, Path.Direction.CW)
        return outline
    }
    private var target: Target? = null
    private var velocity: VelocityTracker? = null
    private val origin = RectF()
    private val goal = RectF()
    private var x = 0f
    private var y = 0f
    private var dragging = false
    private var resizeSize = 0
    private var pinchSpan = 0f
    private var pinching = false
    private var outsideTask: FloatingTask? = null
    private var outsideTime = 0L
    private var pending: FloatingTask? = null
    private val tap = Runnable { pending?.restore(); pending = null }
    private fun dp(n: Int) = host.dp(n).toFloat()

    fun forget(task: FloatingTask) {
        if (outsideTask === task) outsideTask = null
        if (target?.task === task) { target = null; dragging = false; velocity?.recycle(); velocity = null }
        if (pending === task) { host.main.removeCallbacks(tap); pending = null }
    }

    fun cancel() {
        outsideTask = null
        target?.task?.let { if (dragging) it.rollback(origin) }
        target = null
        velocity?.recycle()
        velocity = null
        dragging = false
        pinching = false
        pinchSpan = 0f
        host.main.removeCallbacks(tap)
        pending = null
    }

    // The control faces the screen centre. Use the task side, not the animated
    // frame centre, so it cannot flip during a fullscreen transition.
    private fun FloatingTask.controlX(b: RectF, offset: Float) =
        if (flymeWideRight) b.left - offset else b.right + offset

    private fun FloatingTask.bar(b: RectF): RectF {
        if (!host.wideScreen) return RectF(b.centerX() - b.width() * .20f,
            b.bottom + dp(4), b.centerX() + b.width() * .20f, b.bottom + dp(22))
        val cx = controlX(b, dp(13).toFloat())
        return RectF(cx - dp(9), b.centerY() - b.height() * .20f,
            cx + dp(9), b.centerY() + b.height() * .20f)
    }

    fun hasTargets(task: FloatingTask) = targets.any { it.task === task }

    fun regions(out: Region) {
        targets.clear()
        val occupied = Region()
        val exclusions = mutableListOf<Rect>()
        for (t in host.tasks.values.toList().asReversed()) {
            if (t.exiting || !t.visible && t.mode != Mode.PINNED) continue
            val b = t.visual
            fun add(part: Part, box: RectF) {
                val r = Region(Rect().also { box.roundOut(it) })
                r.op(occupied, Region.Op.DIFFERENCE)
                if (host.ime > 0) r.op(0, host.ime, host.screen.width(), host.screen.height(), Region.Op.DIFFERENCE)
                out.op(r, Region.Op.UNION)
                targets += Target(t, part, box, Region(r))
                if (part != Part.OUTSIDE) exclusions += Rect().also { box.roundOut(it) }
            }
            when (t.mode) {
                Mode.NORMAL -> {
                    add(Part.BAR, t.bar(b))
                    // Only claim the space outside the client, never its buttons.
                    if (host.wideScreen) for (cy in listOf(b.top, b.bottom)) {
                        val cx = t.controlX(b, dp(14))
                        add(Part.RESIZE, RectF(cx - dp(14), cy - dp(24), cx + dp(14), cy + dp(24)))
                    } else for (cx in listOf(b.left, b.right)) {
                        add(Part.RESIZE, RectF(cx - dp(24), b.bottom, cx + dp(24), b.bottom + dp(28)))
                    }
                }
                Mode.MINI -> add(Part.PIN, b)
                Mode.PINNED -> add(Part.HANDLER, b)
            }
            occupied.op(Rect().also { b.roundOut(it) }, Region.Op.UNION)
            if (t.mode == Mode.NORMAL) {
                val outside = Region(host.screen)
                outside.op(occupied, Region.Op.DIFFERENCE)
                if (host.ime > 0) outside.op(0, host.ime, host.screen.width(), host.screen.height(), Region.Op.DIFFERENCE)
                out.op(outside, Region.Op.UNION)
                // Earlier task and decoration targets retain precedence.
                targets += Target(t, Part.OUTSIDE, RectF(host.screen), Region(outside))
                break
            }
        }
        host.decor.systemGestureExclusionRects = exclusions
    }

    var pickerDim = 0f

    fun draw(c: Canvas) {
        val light = host.tasks.values.lastOrNull { (it.visible || it.exiting) && it.flymeDim > 0f }
        val dim = max(pickerDim, light?.flymeDim ?: 0f)
        if (dim > 0f) {
            c.save()
            if (host.ime > 0) c.clipRect(0, 0, host.screen.width(), host.ime)
            for (t in host.tasks.values) if (t.visible) c.clipOutPath(outline(t, t.visual))
            c.drawColor(Color.argb((51 * dim).toInt(), 0, 0, 0))
            c.restore()
            if (light != null && light.visible && light.alpha < 1f) {
                pen.color = Color.argb((51 * dim * (1f - light.alpha)).toInt(), 0, 0, 0)
                c.drawRoundRect(light.visual, light.radius, light.radius, pen)
            }
        }
        val ordered = host.tasks.values.toList().asReversed()
        for (t in ordered) {
            if (!t.visible && t.mode != Mode.PINNED && !t.exiting) continue
            val b = t.visual
            c.save()
            for (other in ordered) {
                if (other === t) break
                if (other.visible || other.mode == Mode.PINNED) c.clipOutRect(other.visual)
            }
            t.snapshot?.let { bitmap ->
                c.save()
                c.clipPath(outline(t, b))
                pen.alpha = (255 * t.snapshotAlpha).toInt()
                c.drawBitmap(bitmap, null, b, pen)
                c.restore()
            }
            if (t.notificationOpening && t.cover > .01f) {
                drawNotificationCard(c, b, t.radius, t.notificationIcon ?: t.icon,
                    t.cover, pen, host)
            }
            val handle = if (t.mode == Mode.PINNED) b else t.flymeHandle
            if (handle != null) {
                val opacity = if (t.mode == Mode.PINNED) 1f else t.handleAlpha
                pen.color = Color.argb((140 * opacity).toInt(), 77, 77, 77)
                val r = dp(11)
                val cx = if (t.right) handle.right - dp(11) else handle.left + dp(11)
                val cy = handle.centerY()
                c.drawRoundRect(if (t.right) handle.left else handle.left - r, handle.top,
                    if (t.right) handle.right + r else handle.right, handle.bottom, r, r, pen)
                pen.color = Color.WHITE
                pen.alpha = (230 * opacity).toInt()
                val half = host.density * 1.5f
                c.drawRoundRect(cx - half, cy - dp(24), cx + half, cy + dp(24), half, half, pen)
            }
            val barFrame = t.flymeExitBar ?: b
            if ((t.flymeExitBar != null || t.mode == Mode.NORMAL && !t.expanding) &&
                t.decorAlpha > 0 && (host.ime == 0 || barFrame.bottom < host.ime)) {
                val a = (255 * t.decorAlpha * t.alpha).toInt().coerceIn(0, 255)
                pen.color = Color.WHITE
                pen.alpha = a
                pen.setShadowLayer(dp(2), 0f, dp(1), 0x55000000)
                val half = dp(48) * t.flymeBarScale
                val thick = host.density * 1.5f * t.flymeBarScale
                val offset = host.density * 11.5f * (2 - t.flymeBarScale)
                val x = if (host.wideScreen) t.controlX(barFrame, offset) else barFrame.centerX()
                val y = if (host.wideScreen) barFrame.centerY() else barFrame.bottom + offset
                val rx = if (host.wideScreen) thick else half
                val ry = if (host.wideScreen) half else thick
                c.drawRoundRect(x - rx, y - ry, x + rx, y + ry, thick, thick, pen)
                if (target?.part == Part.RESIZE && target?.task === t && dragging) {
                    pen.alpha = 255
                    pen.textAlign = Paint.Align.CENTER
                    pen.textSize = dp(14)
                    if (host.wideScreen) c.drawText("$resizeSize%", t.controlX(b, dp(40)), b.centerY(), pen)
                    else c.drawText("$resizeSize%", b.centerX(), b.bottom + dp(33), pen)
                    pen.textAlign = Paint.Align.LEFT
                }
                pen.clearShadowLayer()
            }
            c.restore()
        }
    }

    // SunOS WindowResizingAlgorithm.MiniWindowDrag. Use the visible starting
    // frame so an interrupted restore or custom window size has no jump.
    private fun followBar(distance: Float, cross: Float, mirror: Boolean) {
        val wide = host.wideScreen
        val screen = host.screen
        val start = if (mirror) screen.width() - x else if (wide) x else y
        val extent = if (mirror) screen.width() - origin.left else origin.right
        val edge = if (wide) extent * .5f else screen.exactCenterY()
        val grow = dp(if (wide) 100 else 50)
        val shrink = dp(if (wide) 33 else 83)
        val room = if (wide) screen.width() - extent else screen.height() - dp(10) - origin.bottom
        val first = if (wide) .7f else .6f
        val peak = if (wide) 1.05f else 1.16f
        val position = start + distance
        fun part(n: Float, d: Float) = (n / max(1f, d)).coerceIn(0f, 1f)
        val factor = when {
            distance >= grow -> mix(peak, if (wide) 1.15f else 1.22f, part(distance - grow, room - grow))
            distance > 0 -> mix(1f, peak, distance / grow)
            -distance < shrink -> mix(1f, first, -distance / shrink)
            position > edge -> mix(first, .5f, part(-distance - shrink, start - edge - shrink))
            else -> mix(.4f, .5f, part(position, edge))
        }
        val scale = minOf(factor, screen.width() / origin.width(), screen.height() / origin.height())
        goal.inset(origin.width() * (1 - scale) / 2, origin.height() * (1 - scale) / 2)
        val primary = part(edge - position, edge) * (dp(if (wide) 86 else 233) - edge)
        val span = ((if (wide) screen.height() else screen.width()) + dp(180)) / 2
        val lateral = (cross / span).coerceIn(-1f, 1f) * dp(if (wide) 17 else 200)
        if (wide) goal.offset(if (mirror) -primary else primary, lateral) else goal.offset(lateral, primary)
    }

    private fun releasePin(t: FloatingTask, vx: Float, vy: Float) {
        val center = host.screen.centerX()
        val right = goal.centerX() > center
        val outside = (if (right) goal.right - host.screen.width() else -goal.left) / goal.width()
        val inward = if (right) -vx else vx
        // FlymePinWindowControllerImpl.shouldMinimize lets a pull back into the
        // display cancel hiding, unless it's slow and less than 33% is visible.
        val hide = outside > .33f && (inward <= 0f || inward < 1000f && 1f - outside < .33f)

        val fling = hypot(vx, vy) > 1000f
        val deceleration = 3000f * host.density
        val y = goal.top + if (fling) vy * abs(vy) / (2 * deceleration) else 0f
        val horizontal = fling && abs(vx) > abs(vy)
        val sameRow = abs(y - origin.top) < goal.height() * .33f
        val projectedLeft = goal.left + if (fling) vx * abs(vx) / (2 * deceleration) else 0f
        val projectedRight = projectedLeft + goal.width()
        // Flyme's flingToSnapTarget only extends the starting edge offscreen.
        val outward = horizontal && sameRow && (origin.centerX() > center) == right &&
            inward < 0f && if (right) projectedLeft > host.screen.width() else projectedRight < 0f
        if (host.config.edge && (hide || outward)) {
            t.pin(right, goal.centerY())
            return
        }
        val x = goal.centerX() + if (fling) vx * abs(vx) / (2 * deceleration) else 0f
        t.flingMini(if (horizontal) vx > 0f else x > center,
            if (horizontal && sameRow) origin.top else y, vx, vy)
    }

    fun touch(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            val hit = targets.firstOrNull { it.region.contains(e.x.toInt(), e.y.toInt()) } ?: return false
            if (hit.part == Part.OUTSIDE) {
                target = hit
                x = e.x
                y = e.y
                dragging = false
                return true
            }
            outsideTask = null
            android.util.Log.i(TAG, "Flyme down task=${hit.task.id} part=${hit.part} x=${e.x} y=${e.y}")
            host.main.removeCallbacks(tap)
            if (pending != null && pending !== hit.task) tap.run()
            target = hit
            x = e.x
            y = e.y
            resizeSize = host.config.flymeSize
            origin.set(hit.task.visual)
            goal.set(origin)
            dragging = false
            velocity?.recycle()
            velocity = VelocityTracker.obtain()
            if (hit.task.mode == Mode.NORMAL) host.raise(hit.task)
        }
        val hit = target ?: return true
        val t = hit.task
        if (hit.part == Part.OUTSIDE) {
            if (hypot(e.x - x, e.y - y) > ViewConfiguration.get(host.app).scaledTouchSlop) dragging = true
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
                target = null
                if (dragging || e.actionMasked == MotionEvent.ACTION_CANCEL) outsideTask = null
                else if (!host.config.flymeDoubleTapOutside ||
                    (outsideTask === t && e.eventTime - outsideTime <= ViewConfiguration.getDoubleTapTimeout())) {
                    outsideTask = null
                    t.exit(true)
                } else {
                    outsideTask = t
                    outsideTime = e.eventTime
                }
                dragging = false
            }
            return true
        }
        val dx = e.x - x
        val dy = e.y - y
        val mirror = host.wideScreen && t.flymeWideRight
        val barDelta = if (mirror) -dx else if (host.wideScreen) dx else dy
        val barCross = if (host.wideScreen) dy else dx
        velocity?.addMovement(e)
        if (e.actionMasked == MotionEvent.ACTION_POINTER_DOWN && e.pointerCount == 2 &&
            hit.part == Part.PIN) {
            pinchSpan = hypot(e.getX(1) - e.getX(0), e.getY(1) - e.getY(0)).coerceAtLeast(1f)
            origin.set(t.box)
            pinching = true
            dragging = true
            host.main.removeCallbacks(tap)
            pending = null
            t.startDrag()
            return true
        }
        if (pinching) {
            if (e.actionMasked == MotionEvent.ACTION_MOVE && e.pointerCount >= 2) {
                val span = hypot(e.getX(1) - e.getX(0), e.getY(1) - e.getY(0))
                val small = host.miniScaleFor(t.logical) * t.logical.width()
                val large = if (t.logical.width() > t.logical.height()) min(host.screen.width(), host.screen.height()) - dp(24)
                    else min(host.screen.width(), host.screen.height()) * .37f
                val factor = (span / pinchSpan).coerceIn(small / origin.width(), large / origin.width())
                val w = origin.width() * factor
                val h = origin.height() * factor
                val left = if (origin.centerX() > host.screen.centerX()) origin.right - w else origin.left
                val top = if (origin.centerY() > host.screen.centerY()) origin.bottom - h else origin.top
                goal.set(left, top, left + w, top + h)
                t.follow.move(goal)
                return true
            }
            if (e.actionMasked in listOf(MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL)) {
                t.follow.stop()
                t.moving = false
                pinching = false
                dragging = false
                target = null
                velocity?.recycle()
                velocity = null
                val larger = goal.width() > origin.width()
                if (e.actionMasked == MotionEvent.ACTION_CANCEL || t.flymePinLarge == larger) t.rollback(origin)
                else t.resizeFlymePin(larger, origin)
                return true
            }
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && hypot(dx, dy) > ViewConfiguration.get(host.app).scaledTouchSlop) {
                    dragging = true
                    t.startDrag()
                    if (pending === t) pending = null
                }
                if (!dragging) return true
                goal.set(origin)
                if (hit.part == Part.RESIZE) {
                    val horizontal = if (host.wideScreen) barDelta / origin.width()
                        else (if (x > origin.centerX()) dx else -dx) * 2 / origin.width()
                    val vertical = if (host.wideScreen) (if (y > origin.centerY()) dy else -dy) * 2 / origin.height()
                        else dy / (origin.height() * .6f)
                    val delta = if (abs(horizontal) > abs(vertical)) horizontal else vertical
                    resizeSize = (host.config.flymeSize * (1 + delta)).roundToInt().coerceIn(flymeSizeRange)
                    goal.set(t.flymeResizeFrame(resizeSize))
                } else if (hit.part == Part.HANDLER) {
                    val center = origin.centerY() + dy
                    goal.set(t.bubbleBox(t.right, if (t.from == Mode.NORMAL) center.coerceIn(
                        t.normal.top + origin.height() / 2, t.normal.bottom - origin.height() / 2) else center))
                } else if (hit.part == Part.BAR && abs(barDelta) > abs(barCross)) {
                    followBar(barDelta, barCross, mirror)
                }
                else if (hit.part == Part.BAR) goal.offset(dx, 0f)
                else goal.offset(dx, dy)
                t.follow.move(goal)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (hit.part == Part.PIN) {
                    velocity?.computeCurrentVelocity(1000, ViewConfiguration.get(host.app).scaledMaximumFlingVelocity.toFloat())
                } else velocity?.computeCurrentVelocity(1000)
                val vx = velocity?.xVelocity ?: 0f
                val vy = velocity?.yVelocity ?: 0f
                val barVelocity = if (mirror) -vx else if (host.wideScreen) vx else vy
                velocity?.recycle()
                velocity = null
                target = null
                t.follow.stop()
                t.moving = false
                if (e.actionMasked == MotionEvent.ACTION_CANCEL) {
                    if (dragging) t.rollback(origin)
                    dragging = false
                    return true
                }
                if (!dragging) {
                    when (hit.part) {
                        Part.PIN -> if (pending === t) {
                            pending = null
                            t.exit(false)
                        } else {
                            pending = t
                            host.main.postDelayed(tap, 220)
                        }
                        Part.HANDLER -> t.restore(true)
                        else -> t.render()
                    }
                    return true
                }
                dragging = false
                android.util.Log.i(TAG, "Flyme release task=${t.id} part=${hit.part} dx=$dx dy=$dy vx=$vx vy=$vy")
                val right = e.x > host.screen.centerX()
                val fling = 1500f
                val outside = max(-goal.left, goal.right - host.screen.width()) / goal.width()
                val side = (abs(vx) > fling && abs(vx) > abs(vy) || outside > .1f) && abs(dx) > abs(dy)
                when {
                    hit.part == Part.RESIZE -> {
                        if (resizeSize == host.config.flymeSize) t.rollback(origin)
                        else {
                            host.saveDock(host.config.copy(flymeSize = resizeSize))
                            host.tasks.values.forEach { it.reconfigure() }
                        }
                    }
                    hit.part == Part.HANDLER -> {
                        val inward = if (t.right) -dx else dx
                        if (inward > abs(dy) && inward > origin.width()) t.restore(true)
                        else t.pin(t.right, goal.centerY())
                    }
                    hit.part == Part.PIN && (e.y < dp(40) || e.y > host.screen.height() - dp(70)) -> {
                        val up = e.y < dp(40)
                        host.flymePinPosition = FlymePinPosition(right, if (up) 0f else 1f)
                        t.exit(true, end = RectF(goal).apply { offsetTo(left, if (up) -height() else host.screen.height().toFloat()) })
                    }
                    hit.part == Part.PIN -> releasePin(t, vx, vy)
                    hit.part == Part.BAR && host.config.edge && !host.wideScreen && side -> t.pin(right, goal.centerY())
                    hit.part == Part.BAR && barVelocity < -fling -> t.flymeMini()
                    hit.part == Part.BAR && barVelocity > fling -> t.exit(false)
                    hit.part == Part.BAR -> t.rollback(origin)
                    else -> t.resizeTo(RectF(goal), false)
                }
            }
        }
        return true
    }
}
