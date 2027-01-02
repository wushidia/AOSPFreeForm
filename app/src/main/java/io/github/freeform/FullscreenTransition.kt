package io.github.freeform

import android.app.ActivityManager.RunningTaskInfo
import android.graphics.Insets
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.util.Log
import android.view.Surface
import android.view.SurfaceControl
import android.view.SurfaceControl.Transaction
import android.view.WindowInsets
import java.lang.reflect.Proxy
import java.util.concurrent.Executor
import kotlin.math.roundToInt

private const val CHANGE = 6

// Shell owns the live fullscreen task. Only its temporary parent follows the gesture.
internal class FullscreenTransition(
    private val source: Transform,
    private val offset: Point,
    val target: Rect,
    insets: Insets,
    val move: FlymeMove?,
    private val endRadius: Float = 0f,
) {
    // A portrait client can be taller than its landscape destination. Keep the
    // visible gesture frame intact while fitting its crop inside the new buffer.
    private val fit = maxOf(
        1f,
        source.crop.width().toFloat() / target.width(),
        source.crop.height().toFloat() / target.height(),
    )
    private val width = source.crop.width() / fit
    private val height = source.crop.height() / fit
    // Start at the same content origin and reveal the display insets with the crop.
    private val left = minOf(insets.left.toFloat(), target.width() - width)
    private val top = minOf(insets.top.toFloat(), target.height() - height)
    private val cx = source.x + source.crop.exactCenterX() * source.sx
    private val cy = source.y + source.crop.exactCenterY() * source.sy
    private val localRadius = source.radius * 2 / ((source.sx + source.sy) * fit)
    private val from = RectF(source.crop).apply {
        set(left * source.sx, top * source.sy, right * source.sx, bottom * source.sy)
        offset(source.x, source.y)
    }
    private val to = RectF(target)

    fun frame(box: RectF, size: Float, position: Float): Transform {
        val sx: Float
        val sy: Float
        val w: Float
        val h: Float
        val radius: Float
        if (move == null) {
            // Hyper springs the top edge and size independently. Fill the animated
            // bounds with the final app buffer without stretching its contents.
            box.interpolate(from, to, position, size)
            sx = maxOf(box.width() / to.width(), box.height() / to.height())
            sy = sx
            w = box.width() / sx
            h = box.height() / sy
            radius = mix(source.radius, endRadius, size)
                .coerceIn(0f, minOf(box.width(), box.height()) / 2f)
        } else {
            sx = mix(source.sx * fit, 1f, size)
            sy = mix(source.sy * fit, 1f, size)
            w = mix(width, to.width(), size)
            h = mix(height, to.height(), size)
            val x = mix(cx, to.centerX(), position)
            val y = mix(cy, to.centerY(), position)
            box.set(x - w * sx / 2, y - h * sy / 2, x + w * sx / 2, y + h * sy / 2)
            radius = mix(localRadius * (sx + sy) / 2, endRadius, position)
                .coerceIn(0f, minOf(box.width(), box.height()) / 2f)
        }
        val cropX = left * (1 - size)
        val cropY = top * (1 - size)
        return source.copy(
            x = box.left - offset.x - cropX * sx,
            y = box.top - offset.y - cropY * sy,
            sx = sx,
            sy = sy,
            crop = Rect(
                cropX.roundToInt(), cropY.roundToInt(),
                (cropX + w).roundToInt(), (cropY + h).roundToInt(),
            ),
            radius = radius,
            shadow = source.shadow * (1 - size * 2f).coerceAtLeast(0f),
            alpha = mix(source.alpha, 1f, size),
        )
    }
}

// Supply a handler for this single CHANGE so unrelated Shell transitions keep their own handlers.
internal fun FloatingTask.requestFullscreen(reset: Change, source: Transform) {
    val move = when {
        !host.config.flyme -> null
        mode == Mode.MINI -> FlymeMove.MINI_FULLSCREEN
        else -> FlymeMove.FULLSCREEN
    }
    val status = (info.field("requestedVisibleTypes") as Int) and WindowInsets.Type.statusBars() != 0
    val insets = if (landscape || !status) Insets.NONE else host.fullscreenInsets
    // Hyper already lays out below the local caption supplied by WindowBars.
    val above = if (move == null) source.crop.captionHeight(host.density) * 26 / 42 else 0
    val reveal = Insets.of(insets.left, (insets.top - above).coerceAtLeast(0), 0, 0)

    fun fallback(commit: Boolean) {
        host.main.post {
            if (host.tasks[id] !== this) return@post
            if (commit) reset.commit()
            dispose()
        }
    }

    runCatching {
        val transitions = host.wmComponent?.call("getShellTransitions")?.field("this$0")
            ?: return fallback(true)
        val executor = transitions.field("mMainExecutor") as Executor
        val loader = transitions.javaClass.classLoader ?: return fallback(true)
        val type = loader.loadClass("com.android.wm.shell.transition.Transitions\$TransitionHandler")

        fun finish(callback: Any, layer: SurfaceControl) {
            executor.execute {
                try {
                    callback.call("onTransitionFinished", null)
                } finally {
                    layer.release()
                }
            }
        }

        val handler = Proxy.newProxyInstance(loader, arrayOf(type)) { proxy, method, args ->
            when (method.name) {
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args!![0]
                "toString" -> "Freeform fullscreen $id"
                "startAnimation" -> {
                    val handled = runCatching {
                        val start = args!![2] as Transaction
                        val end = args[3] as Transaction
                        startFullscreen(source, reveal, move, args[1], start, end) { finish(args[4], it) }
                    }.getOrElse {
                        Log.w(TAG, "Fullscreen animation failed for $id", it)
                        false
                    }
                    if (!handled) fallback(false)
                    handled
                }
                "onTransitionConsumed" -> {
                    fallback(false)
                    null
                }
                "takeOverAnimation" -> false
                else -> null
            }
        }
        executor.execute {
            runCatching {
                checkNotNull(transitions.call("startTransition", CHANGE, reset.transaction, handler))
            }.onFailure {
                Log.w(TAG, "Fullscreen transition failed for $id", it)
                fallback(true)
            }
        }
    }.onFailure {
        Log.w(TAG, "Shell transitions unavailable for $id", it)
        fallback(true)
    }
}

private fun FloatingTask.startFullscreen(
    source: Transform,
    insets: Insets,
    move: FlymeMove?,
    info: Any,
    start: Transaction,
    finish: Transaction,
    done: (SurfaceControl) -> Unit,
): Boolean {
    if (info.call("getType") != CHANGE) return false
    val changes = info.call("getChanges") as List<*>
    val change = changes.firstOrNull {
        val task = it!!.call("getTaskInfo") as? RunningTaskInfo ?: return@firstOrNull false
        task.taskId == id && task.tokenHandle == token && task.mode == 1 && it.call("getMode") == CHANGE
    } ?: return false
    if (change.call("getStartRotation") != change.call("getEndRotation")) return false
    val target = change.call("getEndAbsBounds") as Rect
    val task = change.call("getLeash") as SurfaceControl
    if (target.isEmpty || !task.isValid) return false
    val parent = change.call("getParent")?.let { info.call("getChange", it) }
    val offset: Point
    val container: SurfaceControl
    if (parent != null) {
        val bounds = parent.call("getEndAbsBounds") as Rect
        offset = Point(bounds.left, bounds.top)
        container = parent.call("getLeash") as SurfaceControl
    } else {
        val index = info.call("findRootIndex", change.call("getEndDisplayId")) as Int
        if (index < 0) return false
        val root = info.call("getRoot", index)!!
        offset = root.call("getOffset") as Point
        container = root.call("getLeash") as SurfaceControl
    }
    val builder = SurfaceControl.Builder().setName("Freeform-$id-Fullscreen").setParent(container)
    builder.call("setEffectLayer")
    val layer = builder.build()
    val animation = FullscreenTransition(
        source.copy(sc = layer, layer = Int.MAX_VALUE), offset, target, insets, move,
        endRadius = host.displayRadius,
    )
    val crop = Rect(0, 0, target.width(), target.height())
    fun reset(t: Transaction, x: Int, y: Int) {
        t.setScale(task, 1f, 1f).setPosition(task, x.toFloat(), y.toFloat())
            .setCrop(task, crop).setAlpha(task, 1f).setVisibility(task, true)
        t.call("setCornerRadius", task, 0f)
        t.call("setShadowRadius", task, 0f)
    }
    try {
        Transaction().use { first ->
            first.reparent(task, layer)
            if (move == null) caption.hide(first)
            else first.setFrameRate(layer, FLYME_ANIMATION_RATE, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS)
            reset(first, 0, 0)
            (change.call("getSnapshot") as? SurfaceControl)?.let { first.setVisibility(it, false) }
            animation.frame(RectF(), 0f, 0f).applyTo(first)
            // WM's finish transaction already reparents the task to its permanent parent.
            val end = change.call("getEndRelOffset") as Point
            reset(finish, end.x, end.y)
            finish.reparent(layer, null)
            start.merge(first).apply()
        }
    } catch (failure: Throwable) {
        layer.release()
        throw failure
    }
    host.main.post { expandFromShell(animation) { done(layer) } }
    return true
}
