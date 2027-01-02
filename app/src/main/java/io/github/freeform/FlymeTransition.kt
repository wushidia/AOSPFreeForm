package io.github.freeform

import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.min

// A change is separate from the settled mode. For example, a shrinking NORMAL
// already has MINI focus policy while its last NORMAL frame is still visible.
internal enum class TaskChange {
    SETTLE, OPEN, NOTIFICATION, FROM_FULL, TO_MINI, RESTORE, TO_HANDLE, FROM_HANDLE, BAR_RETURN, CLOSE;

    val launch get() = this == OPEN || this == NOTIFICATION
}

// Keep Flyme 10's time curves. Only the animation's private copies of the
// endpoints can move off screen or shrink. The saved destination stays intact.
internal class FlymeTransition(
    task: FloatingTask,
    kind: TaskChange,
    target: RectF,
    private val barToPin: Boolean,
) {
    val start = RectF(task.box)
    val end = RectF(target)
    val move = when {
        kind == TaskChange.NOTIFICATION -> null // Uses the notification card spring.
        kind == TaskChange.TO_HANDLE && task.mode != Mode.PINNED -> FlymeMove.SLIDE_OUT
        kind == TaskChange.FROM_HANDLE -> FlymeMove.SLIDE_IN
        kind == TaskChange.CLOSE && task.mode == Mode.MINI -> FlymeMove.DISMISS_PIN
        kind == TaskChange.CLOSE -> FlymeMove.CLOSE
        kind == TaskChange.OPEN && task.mode == Mode.NORMAL -> FlymeMove.OPEN
        kind == TaskChange.FROM_FULL -> FlymeMove.FROM_FULL
        kind == TaskChange.RESTORE -> FlymeMove.RESTORE
        kind == TaskChange.TO_MINI -> FlymeMove.pin(start, end)
        kind == TaskChange.BAR_RETURN -> FlymeMove.BAR_RETURN
        abs(start.width() - end.width()) > 1f -> FlymeMove.RESIZE
        else -> FlymeMove.RETURN
    }
    private val parked = kind == TaskChange.TO_HANDLE
    val handle: RectF?
    val exitBar = if (kind == TaskChange.TO_MINI && task.decorAlpha > 0f) RectF(start) else null
    private val initialRadius: Float
    private val targetRadius: Float

    init {
        fun RectF.slideOutside() = offsetTo(if (task.right) task.host.screen.width().toFloat() else -width(), top)
        handle = when (move) {
            FlymeMove.SLIDE_OUT -> RectF(end).also {
                end.set(start)
                end.slideOutside()
            }
            FlymeMove.SLIDE_IN -> RectF(start).also {
                start.set(end)
                start.slideOutside()
            }
            else -> null
        }
        initialRadius = min(task.radius, min(start.width(), start.height()) / 2)
        if (move == FlymeMove.OPEN) {
            start.set(end)
            start.inset(end.width() * .05f, end.height() * .05f)
        }
        if (move == FlymeMove.CLOSE) end.inset(end.width() * .05f, end.height() * .05f)
        targetRadius = if (task.mode == Mode.PINNED) task.dp(9).toFloat() else flymeRadius(end)
    }

    fun radius(box: RectF, seconds: Float, size: Float): Float {
        if (barToPin) return flymeRadius(box)
        val progress = move?.radiusProgress(seconds, size) ?: size
        val radius = if (handle != null) targetRadius else mix(initialRadius, targetRadius, progress)
        return radius.coerceIn(0f, min(box.width(), box.height()) / 2)
    }

    fun opacity(from: Float, seconds: Float, cover: Float) = when (move) {
        FlymeMove.OPEN -> mix(from, 1f, FlymeMove.opacity(seconds, true))
        FlymeMove.CLOSE -> from * (1 - FlymeMove.opacity(seconds, false))
        FlymeMove.DISMISS_PIN -> from
        FlymeMove.SLIDE_IN, FlymeMove.SLIDE_OUT -> 1f
        else -> if (parked) 1 - cover else mix(from, 1f, sine(seconds / .15f))
    }
}

internal fun flymeRadius(frame: RectF) = min(frame.width(), frame.height()) / 16f
