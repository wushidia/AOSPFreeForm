package io.github.freeform

import android.graphics.*
import android.view.*
import kotlin.math.*

/** Flyme hit regions and gestures are independent of the original window controls. */
class FlymeControls(private val host: Windows) {
    private enum class Part { BAR, PIN, HANDLER, RESIZE }
    private enum class BarState { NORMAL, MINI, FULLSCREEN }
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
    private var barState = BarState.NORMAL
    private var barPointer = 0
    private var barStartX = 0f
    private var barStartY = 0f
    private var barLast = 0f
    private var barThreshold = 0
    private var resizeSize = 0
    private var pinchSpan = 0f
    private var pinching = false
    private var pending: FloatingTask? = null
    private val tap = Runnable { pending?.restore(); pending = null }
    private fun dp(n: Int) = host.dp(n).toFloat()
    // MoveHandlerWindow reads dimensions with getDimensionPixelOffset.
    private fun barPx(n: Int) = (n * host.density).toInt()

    fun forget(task: FloatingTask) {
        if (target?.task === task) { target = null; dragging = false; velocity?.recycle(); velocity = null }
        if (pending === task) { host.main.removeCallbacks(tap); pending = null }
    }

    fun cancel() {
        target?.let {
            if (it.part == Part.BAR) it.task.returnFlymeBar()
            else if (dragging) it.task.rollback(origin)
        }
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
        val half = barPx(180) / 2f
        val depth = barPx(46)
        if (!host.wideScreen) return RectF(b.centerX() - half, b.bottom, b.centerX() + half, b.bottom + depth)
        val left = if (flymeWideRight) b.left - depth else b.right
        return RectF(left, b.centerY() - half, left + depth, b.centerY() + half)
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
                exclusions += Rect().also { box.roundOut(it) }
            }
            when (t.mode) {
                Mode.NORMAL -> {
                    // Corners win where the 180dp handler overlaps them on small windows.
                    if (host.wideScreen) for (cy in listOf(b.top, b.bottom)) {
                        val cx = t.controlX(b, dp(14))
                        add(Part.RESIZE, RectF(cx - dp(14), cy - dp(24), cx + dp(14), cy + dp(24)))
                    } else for (cx in listOf(b.left, b.right)) {
                        add(Part.RESIZE, RectF(cx - dp(24), b.bottom, cx + dp(24), b.bottom + dp(28)))
                    }
                    add(Part.BAR, t.bar(b))
                }
                Mode.MINI -> add(Part.PIN, b)
                Mode.PINNED -> add(Part.HANDLER, b)
            }
            if (t.mode == Mode.NORMAL) break
            occupied.op(Rect().also { b.roundOut(it) }, Region.Op.UNION)
        }
        host.decor.systemGestureExclusionRects = exclusions
    }

    fun draw(c: Canvas) {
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
                val scale = if (t.flymeBarActive || t.flymeExitBar != null) barFrame.width() / t.normal.width() else 1f
                val half = (barPx(96) * scale).roundToInt() * .5f * t.flymeBarScale
                val radius = (barPx(3) * scale).roundToInt() * .5f
                val thick = radius * t.flymeBarScale
                val offset = ((barPx(10) * scale).roundToInt() + radius) * (2 - t.flymeBarScale)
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

    // MoveHandlerWindow checks the previous MOVE after updating bounds and the last MOVE on UP.
    private fun checkBarState(t: FloatingTask) {
        val delta = when {
            !host.wideScreen -> barLast - y
            t.flymeWideRight -> x - barLast
            else -> barLast - x
        }
        val state = when {
            barLast != 0f && delta < -barThreshold -> BarState.MINI
            barLast != 0f && delta > barThreshold -> BarState.FULLSCREEN
            delta != 0f && abs(delta) <= barThreshold -> BarState.NORMAL
            else -> return
        }
        if (state == barState) return
        if (state != BarState.NORMAL) host.decor.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        barState = state
    }

    private fun followBar(t: FloatingTask, px: Float, py: Float) {
        if (!dragging) {
            dragging = true
            barStartX = px
            barStartY = py
        }
        val wide = host.wideScreen
        val mirror = wide && t.flymeWideRight
        val screen = host.screen
        // Measure all three shrink segments from the window's screen edge.
        // Keep raw coordinates for the release check, which handles the side itself.
        val start = when {
            !wide -> barStartY
            mirror -> screen.width() - barStartX
            else -> barStartX
        }
        val rawPosition = if (wide) px else py
        val position = if (mirror) screen.width() - rawPosition else rawPosition
        val distance = position - start
        val cross = if (wide) py - barStartY else px - barStartX
        val edge: Int
        val room: Int
        if (!wide) {
            edge = screen.height() / 2
            room = abs(screen.height() - barPx(10) - origin.bottom.roundToInt())
        } else if (mirror) {
            room = origin.left.roundToInt() - barPx(46)
            edge = (screen.width() - room) / 2
        } else {
            edge = origin.right.roundToInt() / 2
            room = screen.width() - origin.right.roundToInt()
        }
        val grow = barPx(if (wide) 100 else 50)
        val shrink = barPx(if (wide) 33 else 83)
        // Without Flyme's contact strip only the left landscape window uses 0.7.
        val first = if (wide && !mirror) .7f else .6f
        val peak = if (wide) 1.05f else 1.16f
        val maximum = if (wide) 1.15f else 1.22f
        var primary = 0f
        val scale = when {
            // Custom window sizes can leave no room for the second segment.
            distance >= grow && room <= grow -> peak
            distance >= grow -> mix(peak, maximum, (distance - grow) / (room - grow))
            distance > 0 -> mix(1f, peak, distance / grow)
            -distance < shrink -> mix(1f, first, -distance / shrink)
            position > edge -> {
                val span = start - edge - shrink
                if (abs(span) < 1f) first else mix(first, .5f, (-distance - shrink) / span)
            }
            else -> {
                val limit = barPx(if (wide) 86 else 233)
                primary = -((edge - position) / edge * (edge - limit)).roundToInt().toFloat()
                mix(.4f, .5f, position / edge)
            }
        }.coerceIn(.4f, maximum)
        val span = ((if (wide) screen.height() else screen.width()) + barPx(180)) / 2
        val lateral = sign(cross) * (abs(cross) / span * barPx(if (wide) 17 else 200)).roundToInt()
        val width = (origin.width() * scale).roundToInt()
        val height = (width / origin.width() * origin.height()).roundToInt()
        goal.set(origin)
        goal.inset((origin.width() - width) / 2, (origin.height() - height) / 2)
        if (wide) goal.offset(if (mirror) -primary else primary, lateral) else goal.offset(lateral, primary)
        t.box.set(goal)
        t.render()
        checkBarState(t)
        barLast = rawPosition
    }

    private fun releaseBar(t: FloatingTask, dx: Float, vx: Float, vy: Float) {
        // Flyme mirrors the distance for a right-hand window but always checks raw X velocity.
        val fling = 1500f
        val speed = if (host.wideScreen) vx else vy
        when {
            barState == BarState.MINI && speed <= fling -> t.flymeMini()
            barState == BarState.FULLSCREEN && speed >= -fling -> t.exit(false)
            barState == BarState.NORMAL && host.config.edge && !host.wideScreen &&
                abs(dx) > barThreshold && vx * sign(dx) >= -fling -> t.pin(dx > 0f, goal.centerY())
            else -> t.returnFlymeBar()
        }
    }

    private fun touchBar(t: FloatingTask, e: MotionEvent) {
        // Track velocity in the same display coordinates as the drag.
        val localX = e.x
        val localY = e.y
        e.setLocation(e.rawX, e.rawY)
        try {
            velocity?.addMovement(e)
        } finally {
            e.setLocation(localX, localY)
        }
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            barPointer = e.getPointerId(e.actionIndex)
            barState = BarState.NORMAL
            barLast = 0f
            barThreshold = barPx(50)
            t.startDrag(bar = true)
            return
        }
        if (!t.flymeBarActive || !t.moving) {
            forget(t)
            return
        }
        if (e.actionMasked != MotionEvent.ACTION_CANCEL && e.getPointerId(e.actionIndex) != barPointer) return
        if (e.actionMasked == MotionEvent.ACTION_CANCEL || e.flags and MotionEvent.FLAG_CANCELED != 0) {
            forget(t)
            t.returnFlymeBar()
            return
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> followBar(t, e.rawX, e.rawY)
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                velocity?.computeCurrentVelocity(1000, ViewConfiguration.get(host.app).scaledMaximumFlingVelocity.toFloat())
                val vx = velocity?.xVelocity ?: 0f
                val vy = velocity?.yVelocity ?: 0f
                val dx = e.rawX - x
                val dy = e.rawY - y
                checkBarState(t)
                val last = if (dragging) barLast - (if (host.wideScreen) x else y) else 0f
                android.util.Log.i(TAG, "Flyme release task=${t.id} part=BAR state=$barState " +
                    "lastDelta=$last threshold=$barThreshold dx=$dx dy=$dy vx=$vx vy=$vy")
                forget(t)
                releaseBar(t, dx, vx, vy)
            }
        }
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
            host.main.removeCallbacks(tap)
            if (pending != null && pending !== hit.task) tap.run()
            target = hit
            val bar = hit.part == Part.BAR
            x = if (bar) e.rawX else e.x
            y = if (bar) e.rawY else e.y
            android.util.Log.i(TAG, "Flyme down task=${hit.task.id} part=${hit.part} x=$x y=$y")
            resizeSize = host.config.flymeSize
            // A new bar gesture cancels any return and starts from the saved NORMAL bounds.
            origin.set(if (bar) hit.task.normal else hit.task.visual)
            goal.set(origin)
            dragging = false
            velocity?.recycle()
            velocity = VelocityTracker.obtain()
            if (hit.task.mode == Mode.NORMAL) host.raise(hit.task)
        }
        val hit = target ?: return true
        val t = hit.task
        if (hit.part == Part.BAR) {
            touchBar(t, e)
            return true
        }
        velocity?.addMovement(e)
        val dx = e.x - x
        val dy = e.y - y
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
                    val horizontal = if (host.wideScreen) (if (t.flymeWideRight) -dx else dx) / origin.width()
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
                } else goal.offset(dx, dy)
                t.follow.move(goal)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (hit.part == Part.PIN) {
                    velocity?.computeCurrentVelocity(1000, ViewConfiguration.get(host.app).scaledMaximumFlingVelocity.toFloat())
                } else velocity?.computeCurrentVelocity(1000)
                val vx = velocity?.xVelocity ?: 0f
                val vy = velocity?.yVelocity ?: 0f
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
                }
            }
        }
        return true
    }
}
