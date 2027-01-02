package io.github.freeform

import android.graphics.RectF
import android.view.Display
import android.view.animation.PathInterpolator
import kotlin.math.*

// Vote only during motion, using rates the current mode can reach seamlessly.
internal fun Display?.flymeAnimationRate(): Float {
    val current = this?.mode ?: return 120f
    var rate = current.refreshRate
    for (alternative in current.alternativeRefreshRates) rate = max(rate, alternative)
    return rate
}

// FlymePinFlingAnimationAdapter runs one SpringForce per axis with px/s initial velocity.
internal class PinSpring(start: Float, private val end: Float, velocity: Float, damping: Float = .75f) {
    private val offset = start - end
    private val decay = damping * sqrt(200f)
    private val frequency = sqrt(200f * (1f - damping * damping))
    private val slope = velocity + decay * offset
    var settled = false
        private set

    fun at(seconds: Float): Float {
        if (settled) return end
        val envelope = exp(-decay * seconds)
        val distance: Float
        val speed: Float
        if (frequency == 0f) {
            // Critical damping when the MINI is moving off screen.
            distance = envelope * (offset + slope * seconds)
            speed = envelope * slope - decay * distance
        } else {
            val sin = sin(frequency * seconds)
            val cos = cos(frequency * seconds)
            distance = envelope * (offset * cos + slope / frequency * sin)
            speed = envelope * (slope * cos - frequency * offset * sin) - decay * distance
        }
        settled = abs(distance) < .75f && abs(speed) < .75f * 62.5f
        return if (settled) end else end + distance
    }
}

// Flyme 10 FlymeWindowControllerUtils restores Pin with a 50 ms start
// offset on the 500 ms scale. Flyme Mini is our NORMAL, Pin is our MINI.
internal enum class FlymeMove(val millis: Long) {
    OPEN(500), CLOSE(130), DISMISS_PIN(300), PIN(520), MOVE_PIN(420), RESTORE(550),
    FULLSCREEN(420), MINI_FULLSCREEN(400), FROM_FULL(336), RESIZE(550), SLIDE_IN(400), SLIDE_OUT(200),
    BAR_RETURN(200), RETURN(420);

    fun scale(s: Float): Float = when (this) {
        MINI_FULLSCREEN -> mode.at(s, .40f)
        OPEN -> open.at(s, .5f)
        CLOSE -> close.at(s, .13f)
        PIN -> pinScale.at(s, .52f)
        RESTORE -> restoreScale.at(s - .05f, .5f)
        RESIZE -> resize.at(s, .55f)
        SLIDE_IN -> spring(s, .81f, .28f)
        SLIDE_OUT -> 1f - (1f - (s / .18f).coerceAtMost(1f)).let { it * it }
        BAR_RETURN -> mode.at(s, .20f)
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
            PIN -> mode.at(s, .42f)
            // FlymeWindowControllerUtils uses the X overshoot only at equal
            // scale. A deep drag can leave the window smaller than its Pin.
            MOVE_PIN -> if (from.width() == to.width()) pinX.at(s, .42f) else mode.at(s, .42f)
            RESTORE -> ease.at(s, .30f)
            else -> size
        }
        val dy = when (this) {
            PIN, MOVE_PIN -> ease.at(s, .42f)
            RESTORE -> mode.at(s, .30f)
            else -> size
        }
        val x = mix(from.centerX(), to.centerX(), dx)
        val y = mix(from.centerY(), to.centerY(), dy)
        val w = mix(from.width(), to.width(), size)
        val h = mix(from.height(), to.height(), size)
        out.set(x - w / 2, y - h / 2, x + w / 2, y + h / 2)
    }

    fun radiusProgress(s: Float, size: Float) = when (this) {
        MINI_FULLSCREEN -> mode.at(s, .25f)
        PIN, MOVE_PIN, RESTORE -> fadeCurve(s / .336f)
        else -> size
    }

    companion object {
        const val OPEN_ALPHA_SECONDS = .2f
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

        private fun fadeCurve(t: Float) = ((1 - cos(Math.PI * t.coerceIn(0f, 1f))) / 2).toFloat()
        fun opacity(s: Float, opening: Boolean) = alpha.at(s, if (opening) OPEN_ALPHA_SECONDS else .13f)
        fun pin(from: RectF, to: RectF) = if (from.width() > to.width()) PIN else MOVE_PIN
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
