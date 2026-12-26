package io.github.freeform

import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.widget.TextView
import kotlin.math.min

internal val flymeAlphabet = listOf("★") + ('A'..'Z').map(Char::toString) + "#"

/** One rail for the SystemUI panel and Compose settings. Draw the popup in the
 * window overlay so it can follow the finger without stealing grid touches. */
internal class FlymeAlphabetIndex(
    context: Context, private val muted: Int, private val blue: Int, scale: Float = 1f,
) : View(context) {
    var jump: (String) -> Unit = {}
    private val unit = resources.displayMetrics.density * scale
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val bubble = TextView(context).apply {
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        textSize = 24 * scale
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(blue) }
        alpha = 0f
    }
    private var overlayHost: ViewGroup? = null
    private var selected = -1
    private val location = IntArray(2)
    private val rootLocation = IntArray(2)

    override fun onDraw(canvas: Canvas) {
        val step = height.toFloat() / flymeAlphabet.size
        flymeAlphabet.forEachIndexed { i, label ->
            val active = i == selected
            paint.color = if (active) blue else muted
            paint.textSize = min(unit * (if (active) 14 else 10), step * .94f)
            paint.isFakeBoldText = active
            canvas.drawText(label, width / 2f, (i + .5f) * step - (paint.ascent() + paint.descent()) / 2, paint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                val root = rootView as? ViewGroup ?: return false
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    parent.requestDisallowInterceptTouchEvent(true)
                    bubble.animate().cancel()
                    if (overlayHost == null) {
                        overlayHost = root
                        root.overlay.add(bubble)
                    }
                    // Sony Launcher3 RecyclerViewFastScroller.animatePopupVisibility.
                    bubble.animate().alpha(1f).setDuration(200).start()
                    getLocationInWindow(location)
                    root.getLocationInWindow(rootLocation)
                }
                val i = (event.y / height * flymeAlphabet.size).toInt().coerceIn(flymeAlphabet.indices)
                val side = (52 * unit).toInt().coerceAtMost(height)
                val left = location[0] - rootLocation[0] - side - (8 * unit).toInt()
                val y = (event.y.toInt() - side / 2).coerceIn(0, height - side)
                val top = location[1] - rootLocation[1] + y
                if (selected != i) {
                    selected = i
                    bubble.text = flymeAlphabet[i]
                    val spec = MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY)
                    bubble.measure(spec, spec)
                    invalidate()
                    jump(flymeAlphabet[i])
                }
                bubble.layout(left, top, left + side, top + side)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent.requestDisallowInterceptTouchEvent(false)
                selected = -1
                invalidate()
                bubble.animate().cancel()
                bubble.animate().alpha(0f).setDuration(150).withEndAction { removePopup() }.start()
            }
        }
        return true
    }

    private fun removePopup() {
        overlayHost?.overlay?.remove(bubble)
        overlayHost = null
    }

    override fun onDetachedFromWindow() {
        bubble.animate().cancel()
        removePopup()
        super.onDetachedFromWindow()
    }
}
