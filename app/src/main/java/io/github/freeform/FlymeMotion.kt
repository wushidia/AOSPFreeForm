package io.github.freeform

import android.graphics.RectF
import android.view.animation.PathInterpolator
import kotlin.math.*

internal const val FLYME_ANIMATION_RATE = 120f

// Unit-mass spring used by FlymePinFlingAnimationAdapter, with px/s initial velocity.
internal fun pinSpring(start: Float, end: Float, velocity: Float, seconds: Float): Float {
    val omega = sqrt(200f)
    val decay = .75f * omega
    val frequency = sqrt(200f - decay * decay)
    val offset = start - end
    val phase = frequency * seconds
    return end + exp(-decay * seconds) *
        (offset * cos(phase) + (velocity + decay * offset) / frequency * sin(phase))
}

// Timing from SunOS PopUpViewModeAnimation / PopUpViewVisibilityAnimation.
// SunOS "Mini" is our NORMAL, "Pinned" is our MINI (not the edge handle).
internal enum class FlymeMove(val millis: Long) {
    OPEN(500), CLOSE(130), DISMISS_PIN(300), PIN(520), MOVE_PIN(420), RESTORE(500),
    FULLSCREEN(420), MINI_FULLSCREEN(400), FROM_FULL(336), RESIZE(550), SLIDE_IN(400), SLIDE_OUT(200), RETURN(420);

    fun scale(s: Float): Float = when (this) {
        MINI_FULLSCREEN -> mode.at(s, .40f)
        OPEN -> open.at(s, .5f)
        CLOSE -> close.at(s, .13f)
        PIN -> pinScale.at(s, .52f)
        RESTORE -> restoreScale.at(s - .05f, .5f)
        RESIZE -> resize.at(s, .55f)
        SLIDE_IN -> spring(s, .81f, .28f)
        SLIDE_OUT -> 1f - (1f - (s / .18f).coerceAtMost(1f)).let { it * it }
        DISMISS_PIN -> mode.at(s, .30f)
        FROM_FULL -> fadeCurve(s / .336f)
        else -> mode.at(s, .42f)
    }

    fun bounds(out: RectF, from: RectF, to: RectF, s: Float, size: Float, end: Boolean) {
        if (end) {
            out.set(to)
            return
        }
        val dx = when (this) {
            MINI_FULLSCREEN -> mode.at(s, .25f)
            PIN -> mode.at(s, .42f)
            MOVE_PIN -> pinX.at(s, .42f)
            RESTORE -> ease.at(s, .30f)
            else -> size
        }
        val dy = when (this) {
            MINI_FULLSCREEN -> dx
            PIN, MOVE_PIN -> ease.at(s, .42f)
            RESTORE -> mode.at(s, .30f)
            else -> size
        }
        val x = mix(from.centerX(), to.centerX(), dx)
        val y = mix(from.centerY(), to.centerY(), dy)
        // In fullscreen the live buffer is already laid out at display size.
        // Interpolate its uniform scale and visible crop separately.
        val w: Float
        val h: Float
        if (this == FULLSCREEN || this == MINI_FULLSCREEN) {
            val startScale = max(from.width() / to.width(), from.height() / to.height())
            val zoom = mix(startScale, 1f, size)
            w = mix(from.width() / startScale, to.width(), size) * zoom
            h = mix(from.height() / startScale, to.height(), size) * zoom
        } else {
            w = mix(from.width(), to.width(), size)
            h = mix(from.height(), to.height(), size)
        }
        out.set(x - w / 2, y - h / 2, x + w / 2, y + h / 2)
    }

    fun radiusProgress(s: Float, size: Float) = when (this) {
        MINI_FULLSCREEN -> mode.at(s, .25f)
        PIN, MOVE_PIN, RESTORE -> fadeCurve(s / .336f)
        else -> size
    }

    companion object {
        private val mode = PathInterpolator(.25f, .1f, .25f, 1f)
        private val ease = PathInterpolator(.42f, 0f, .58f, 1f)
        private val open = PathInterpolator(0f, .52f, .11f, 1f)
        private val close = PathInterpolator(.08f, 0f, .83f, 1f)
        private val alpha = PathInterpolator(.33f, 0f, .66f, 1f)
        private val pinScale = PathInterpolator(.2f, 1.6f, .35f, 1.05f)
        private val pinX = PathInterpolator(.3f, 1.3f, .3f, 1f)
        private val restoreScale = PathInterpolator(.45f, 0f, .15f, 1.1f)
        private val resize = PathInterpolator(.2f, 1.3f, .35f, 1f)

        private fun PathInterpolator.at(s: Float, duration: Float) =
            getInterpolation((s / duration).coerceIn(0f, 1f))

        private fun fadeCurve(t: Float) = ((1 - kotlin.math.cos(Math.PI * t.coerceIn(0f, 1f))) / 2).toFloat()
        fun opacity(s: Float, opening: Boolean) = alpha.at(s, if (opening) .2f else .13f)
        fun pin(from: RectF, to: RectF) = if (from.width() > to.width() + 1f) PIN else MOVE_PIN
    }
}

// On-draw transactions inherit the ViewRoot timeline. Match that same vsync
// for task-only frames after the dim layer has finished animating.
private val vsyncId = android.view.Choreographer::class.java.methods.firstOrNull {
    it.name == "getVsyncId" && it.parameterCount == 0
}
internal fun android.view.SurfaceControl.Transaction.matchAnimationFrame() {
    val id = vsyncId?.invoke(android.view.Choreographer.getInstance()) as? Long ?: return
    if (id > 0) setFrameTimeline(id)
}
