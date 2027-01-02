package io.github.freeform

import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import kotlin.math.roundToInt

/** Keep the moving cell and its neighbours in the picker's own render tree. */
internal class FlymeSortGrid(
    context: Context,
    private val rowHeight: Int,
    private val editing: () -> Boolean,
    private val commit: (String, String) -> Unit,
) : ViewGroup(context) {
    private val cells = mutableListOf<View>()
    private var moving: View? = null
    private var from = 0
    private var to = 0
    private var downX = 0f
    private var downY = 0f
    private val columns = 4

    fun addCell(key: String, cell: View) {
        cell.tag = key
        cells.add(cell)
        addView(cell)
        cell.setOnLongClickListener {
            if (!editing()) return@setOnLongClickListener false
            parent.requestDisallowInterceptTouchEvent(true)
            requestedFrameRate = display.flymeAnimationRate()
            moving = cell
            from = cells.indexOf(cell)
            to = from
            cell.animate().cancel()
            cell.alpha = 1f
            cell.translationZ = 1f
            cell.animate().scaleX(1.1f).scaleY(1.1f).setDuration(100).start()
            true
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val cellWidth = MeasureSpec.makeMeasureSpec(w / columns, MeasureSpec.EXACTLY)
        val cellHeight = MeasureSpec.makeMeasureSpec(rowHeight, MeasureSpec.EXACTLY)
        for (cell in cells) cell.measure(cellWidth, cellHeight)
        setMeasuredDimension(w, (cells.size + columns - 1) / columns * rowHeight)
    }

    private fun leftAt(i: Int) = i % columns * width / columns
    private fun topAt(i: Int) = i / columns * rowHeight

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        cells.forEachIndexed { i, cell ->
            val x = leftAt(i)
            val y = topAt(i)
            cell.layout(x, y, x + cell.measuredWidth, y + rowHeight)
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            downX = event.x
            downY = event.y
        }
        val cell = moving
        if (cell != null) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    cell.translationX = dx.coerceIn(-cell.left.toFloat(), (width - cell.right).toFloat())
                    cell.translationY = dy.coerceIn(-cell.top.toFloat(), (height - cell.bottom).toFloat())
                    val col = (from % columns + dx / cell.width).roundToInt().coerceIn(0, columns - 1)
                    val row = (from / columns + dy / rowHeight).roundToInt().coerceAtLeast(0)
                    preview((row * columns + col).coerceAtMost(cells.lastIndex))
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                    if (event.actionMasked == MotionEvent.ACTION_CANCEL ||
                        event.x !in 0f..width.toFloat() || event.y !in 0f..height.toFloat()) preview(from)
                    finish(cell)
                }
            }
        }
        return super.dispatchTouchEvent(event)
    }

    private fun preview(target: Int) {
        if (target == to) return
        val previous = to
        to = target
        for (i in minOf(previous, to)..maxOf(previous, to)) {
            if (i == from) continue
            val slot = when (i) {
                in (from + 1)..to -> i - 1
                in to until from -> i + 1
                else -> i
            }
            val item = cells[i]
            val x = leftAt(slot).toFloat()
            val y = topAt(slot).toFloat()
            // Enter from the row edge instead of sweeping across the other columns.
            if (item.y != y) {
                item.animate().cancel()
                item.x = x + if (slot % columns == 0) -item.width * .5f else item.width * .5f
                item.y = y
                item.alpha = 0f
            }
            item.animate().x(x).alpha(1f).setDuration(150).start()
        }
    }

    private fun finish(cell: View) {
        moving = null
        parent.requestDisallowInterceptTouchEvent(false)
        requestedFrameRate = REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
        if (to != from) {
            val destination = cells[to].tag as String
            cells.add(to, cells.removeAt(from))
            // Rebase only the shifted cells without a layout pass or an icon reload.
            for (i in minOf(from, to)..maxOf(from, to)) {
                val v = cells[i]
                val x = v.x
                val y = v.y
                v.animate().cancel()
                v.offsetLeftAndRight(leftAt(i) - v.left)
                v.offsetTopAndBottom(topAt(i) - v.top)
                v.x = x
                v.y = y
                if (v !== cell) v.animate().translationX(0f).translationY(0f).alpha(1f).setDuration(150).start()
            }
            commit(cell.tag as String, destination)
        }
        cell.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f)
            .setDuration(150).withEndAction { cell.translationZ = 0f }.start()
    }
}
