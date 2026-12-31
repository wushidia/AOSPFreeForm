package io.github.freeform

import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import kotlin.math.*

internal fun Windows.flymePinSize(logical: Rect, large: Boolean): Point {
    val short = min(screen.width(), screen.height())
    val scale = when {
        !large -> miniScaleFor(logical)
        logical.width() > logical.height() -> (short - dp(24)).toFloat() / logical.width()
        else -> short * .37f / logical.width()
    }
    return Point((logical.width() * scale).roundToInt(), (logical.height() * scale).roundToInt())
}

// FlymePinWindowInfo.getDragBound and FlymePinWindowSnapAlgorithm.getMovementBounds.
// The edges are limits on the top left of the entire MINI.
internal fun Windows.flymePinMovement(w: Int, h: Int): Rect {
    val left = dp(if (wideScreen) 36 else 12)
    val top = if (wideScreen) dp(16) else (42.67f * density).roundToInt()
    val bottom = screen.height() - dp(if (wideScreen) 16 else 110)
    return Rect(left, top, max(left, screen.width() - left - w), max(top, bottom - h))
}

// FlymePinWindowInfo.toSafeBound keeps the visible frame above the IME.
internal fun Windows.flymePinTop(top: Float, height: Float): Float =
    if (ime > 0) min(top, ime - dp(30) - height) else top

internal fun Windows.shouldMinimizePin(frame: RectF, vx: Float): Boolean {
    if (!config.edge) return false
    val width = screen.width()
    if (max(-frame.left, frame.right - width) / frame.width() <= .33f) return false
    return when {
        frame.left < 0 && vx > 0 -> vx < 1000f && frame.right / frame.width() < .33f
        frame.right > width && vx < 0 -> vx > -1000f && (width - frame.left) / frame.width() < .33f
        else -> true
    }
}

internal data class FlymePinSnap(val bounds: Rect, val minimized: Boolean, val moveHandle: Boolean = false)

// A tap on the handler sends MSG_ANIMATE_TO_CLOSEST_SNAP with the saved
// off-screen window bounds, zero velocity and the original movement limits.
internal fun Windows.flymePinSnap(
    frame: RectF,
    start: Point? = null,
    vx: Float = 0f,
    vy: Float = 0f,
    minimized: Boolean = false,
): FlymePinSnap {
    val w = frame.width().roundToInt()
    val h = frame.height().roundToInt()
    val x = frame.left.roundToInt()
    val y = frame.top.roundToInt()
    val movement = flymePinMovement(w, h)
    val target = Rect(x, y, x + w, y + h)
    fun result(moveHandle: Boolean = false): FlymePinSnap {
        val outside = target.right <= 0 || target.left >= screen.width()
        return FlymePinSnap(target, outside, outside && moveHandle)
    }
    if (start == null) {
        target.snap(movement)
        return result()
    }

    // FlymePinWindowControllerImpl.fling checks the state before the release.
    // Only a window already minimized can fling along the edge with its handler.
    val fling = hypot(vx, vy) > 1000f
    val alongEdge = minimized && fling && vy != 0f && abs(vx) / abs(vy) < .466
    if (!alongEdge && shouldMinimizePin(frame, vx)) {
        movement.left = -w
        movement.right = screen.width()
        target.snap(movement)
        return result()
    }
    if (!fling || minimized && !alongEdge) {
        target.snap(movement)
        return result()
    }

    // A fling can hide on the starting edge only. Crossing the display still
    // leaves the opposite edge available as an ordinary on-screen target.
    val extended = Rect(movement)
    if (config.edge) {
        val left = start.x - movement.left
        val right = movement.right - start.x
        if (left <= right && (left < 0 || vx < 0)) extended.left = -w
        if (right <= left && (right < 0 || vx > 0)) extended.right = screen.width()
    }
    val hit = edgeIntersect(target, extended, start, vx, vy)
    target.offsetTo(hit.x, hit.y)
    if (abs(hit.y - start.y) < h * .33f && start.y in movement.top..movement.bottom) {
        target.snap(extended)
        target.offsetTo(target.left, start.y)
        return result()
    }
    target.snap(if (alongEdge) extended else movement, cornersOnly = true)
    return result(moveHandle = alongEdge)
}

private fun Rect.snap(bounds: Rect, cornersOnly: Boolean = false) {
    val x = if (abs(left - bounds.left) <= abs(left - bounds.right)) bounds.left else bounds.right
    val y = if (abs(top - bounds.top) <= abs(top - bounds.bottom)) bounds.top else bounds.bottom
    val corner = cornersOnly || hypot((left - x).toFloat(), (top - y).toFloat()) < max(width(), height()) * .3f
    offsetTo(x, if (corner) y else top.coerceIn(bounds.top, bounds.bottom))
}

private fun Windows.edgeIntersect(frame: Rect, movement: Rect, start: Point, vx: Float, vy: Float): Point {
    val offset = (frame.height() * .35f).roundToInt()
    val edges = Rect(
        min(0, movement.left),
        minOf(0, movement.top, start.y - offset),
        max(screen.width() - frame.width(), movement.right),
        maxOf(screen.height() - frame.height(), movement.bottom, start.y + offset),
    )
    val x = frame.left
    val y = frame.top
    val edgeX = if (vx > 0) edges.right else edges.left
    val edgeY = if (vy > 0) edges.bottom else edges.top
    if (vy == 0f) return Point(edgeX, y)
    val slope = if (vx == 0f) Float.POSITIVE_INFINITY else vy / vx
    val intercept = if (vx == 0f) 0f else y - x * slope
    val horizontal = Point(if (vx == 0f) x else ((edgeY - intercept) / slope).toInt(), edgeY)

    // getEdgeIntersect: the decompiled Java loses the branch to the nearer
    // intersection when the trajectory crosses the centre of the display.
    val wide = wideScreen
    val from = if (wide) start.y else start.x
    val to = if (wide) horizontal.y else horizontal.x
    val center = if (wide) edges.centerY() else edges.centerX()
    val sameSide = (from < center && to < center) || (from > center && to > center)
    val singleColumn = movement.left == movement.right && abs(slope) > tan(PI / 6)
    val speed = if (wide) vx else vy
    val delta = if (wide) edgeX - x else edgeY - y
    val room = if (speed > 0) delta else -delta
    if (room > 0 && (sameSide || singleColumn)) {
        val deceleration = (3000f * density).toInt()
        val distance = min(room, (speed.toDouble() * speed).toInt() / (2 * deceleration))
        val travel = if (speed > 0) distance else -distance
        if (wide) horizontal.x = x + travel else horizontal.y = y + travel
        return horizontal
    }
    if (vx == 0f) return horizontal
    val vertical = Point(edgeX, (slope * edgeX + intercept).toInt())
    val dv = hypot(vertical.x.toDouble() - x, vertical.y.toDouble() - y)
    val dh = hypot(horizontal.x.toDouble() - x, horizontal.y.toDouble() - y)
    return if (dv == 0.0 || dh != 0.0 && dh < dv) horizontal else vertical
}
