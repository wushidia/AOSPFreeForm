package io.github.freeform

import android.app.ActivityManager.RunningTaskInfo
import android.graphics.Insets
import android.graphics.Matrix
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

internal class RotationSetup(
    val delta: Int,
    val oldW: Float,
    val oldH: Float,
    val targetW: Float,
    val targetH: Float,
    val startCx: Float,
    val startCy: Float,
    val startAngle: Float,
    val s0: Float,
    val cropW0: Float,
    val cropH0: Float,
    val startRadius: Float,
    val rotLayer: SurfaceControl?,
) {
    val matrix = Matrix()
    val rotMatrix = Matrix()
    val values = FloatArray(9)

    init {
        rotMatrix.reset()
        when (delta) {
            1 -> {
                rotMatrix.postRotate(-90f)
                rotMatrix.postTranslate(0f, oldW)
            }
            3 -> {
                rotMatrix.postRotate(90f)
                rotMatrix.postTranslate(oldH, 0f)
            }
            2 -> {
                rotMatrix.postRotate(180f)
                rotMatrix.postTranslate(oldW, oldH)
            }
        }
    }
}

// Shell owns the live fullscreen task. Only its temporary parent follows the gesture.
internal class FullscreenTransition(
    private val source: Transform,
    private val offset: Point,
    val target: Rect,
    insets: Insets,
    val move: FlymeMove?,
    private val rotation: RotationSetup? = null,
) {
    val rotating get() = rotation != null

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
            radius = source.radius * (1 - size)
        } else {
            sx = mix(source.sx * fit, 1f, size)
            sy = mix(source.sy * fit, 1f, size)
            w = mix(width, to.width(), size)
            h = mix(height, to.height(), size)
            val x = mix(cx, to.centerX(), position)
            val y = mix(cy, to.centerY(), position)
            box.set(x - w * sx / 2, y - h * sy / 2, x + w * sx / 2, y + h * sy / 2)
            radius = localRadius * (1 - position) * (sx + sy) / 2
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
            shadow = source.shadow * (1 - size),
            alpha = mix(source.alpha, 1f, size),
        )
    }

    fun applyFrame(t: Transaction, box: RectF, size: Float, position: Float): Transform {
        // Keep the child task locked at identity inside our temporary EffectLayer so a
        // queued applyTransactionOnDraw frame from Controls cannot re-apply the old mini
        // scale/position and cause a double-scaled shrink + empty shadow + final snap.
        val rot = rotation ?: return frame(box, size, position).also { it.applyTo(t) }
        val layer = source.sc
        val p = size.coerceIn(0f, 1f)
        // Align orientation early while the window is still small so the full-width
        // landscape frame never swings sideways through the narrower display height.
        val rotP = (p * 1.35f).coerceIn(0f, 1f)
        val rotEase = rotP * rotP * (3f - 2f * rotP)
        val s = mix(rot.s0, 1f, p)
        val cx = mix(rot.startCx, rot.targetW / 2f, p)
        val cy = mix(rot.startCy, rot.targetH / 2f, p)
        val angle = rot.startAngle * (1f - rotEase)
        val radius = rot.startRadius * (1f - p)
            .coerceIn(0f, minOf(rot.targetW * s, rot.targetH * s) / 2f)
        if (layer.isValid) {
            rot.matrix.reset()
            rot.matrix.postTranslate(-rot.targetW / 2f, -rot.targetH / 2f)
            rot.matrix.postScale(s, s)
            rot.matrix.postRotate(angle)
            rot.matrix.postTranslate(cx - offset.x, cy - offset.y)
            t.call("setMatrix", layer, rot.matrix, rot.values)
            t.setCrop(layer, Rect(0, 0, target.width(), target.height()))
                .setLayer(layer, Int.MAX_VALUE)
                .setAlpha(layer, mix(source.alpha, 1f, p))
                .setVisibility(layer, true)
            t.call("setCornerRadius", layer, (radius / s.coerceAtLeast(0.01f)).coerceAtLeast(0f))
            t.call("setShadowRadius", layer, 0f)
        }
        rot.rotLayer?.takeIf { it.isValid }?.let { snap ->
            val snapAlpha = (1f - p * p).coerceIn(0f, 1f)
            t.call("setMatrix", snap, rot.rotMatrix, rot.values)
            t.setLayer(snap, Int.MAX_VALUE - 1)
                .setAlpha(snap, snapAlpha)
                .setVisibility(snap, snapAlpha > 0.005f)
        }
        box.set(cx - rot.targetW * s / 2f, cy - rot.targetH * s / 2f, cx + rot.targetW * s / 2f, cy + rot.targetH * s / 2f)
        return source.copy(
            x = cx - offset.x,
            y = cy - offset.y,
            sx = s,
            sy = s,
            crop = Rect(0, 0, target.width(), target.height()),
            radius = radius,
            shadow = 0f,
            alpha = mix(source.alpha, 1f, p),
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
    val startRot = change.call("getStartRotation") as Int
    val endRot = change.call("getEndRotation") as Int
    val rotDelta = (endRot - startRot + 4) % 4
    val rotationSetup = if (rotDelta != 0) {
        val targetW = target.width().toFloat()
        val targetH = target.height().toFloat()
        val oldW = if (rotDelta == 1 || rotDelta == 3) targetH else targetW
        val oldH = if (rotDelta == 1 || rotDelta == 3) targetW else targetH
        val srcW = source.crop.width() * source.sx
        val srcH = source.crop.height() * source.sy
        val srcCx = source.x + source.crop.exactCenterX() * source.sx
        val srcCy = source.y + source.crop.exactCenterY() * source.sy
        val (startCx, startCy, startAngle) = when (rotDelta) {
            1 -> Triple(srcCy, oldW - srcCx, -90f)
            3 -> Triple(oldH - srcCy, srcCx, 90f)
            else -> Triple(oldW - srcCx, oldH - srcCy, 180f)
        }
        val s0 = minOf(srcW / targetW, srcH / targetH).coerceIn(0.05f, 1f)
        val flagIsDisplay = runCatching {
            Class.forName("android.window.TransitionInfo").getField("FLAG_IS_DISPLAY").getInt(null)
        }.getOrDefault(1)
        val rotLayer = changes.firstOrNull {
            it != null &&
                it.call("getTaskInfo") == null &&
                ((it.call("getFlags") as Int) and flagIsDisplay) != 0 &&
                it.call("getSnapshot") is SurfaceControl
        }?.call("getSnapshot") as? SurfaceControl
        RotationSetup(
            delta = rotDelta,
            oldW = oldW,
            oldH = oldH,
            targetW = targetW,
            targetH = targetH,
            startCx = startCx,
            startCy = startCy,
            startAngle = startAngle,
            s0 = s0,
            cropW0 = targetW,
            cropH0 = targetH,
            startRadius = source.radius,
            rotLayer = rotLayer?.takeIf { it.isValid },
        )
    } else null
    val builder = SurfaceControl.Builder().setName("Freeform-$id-Fullscreen").setParent(container)
    builder.call("setEffectLayer")
    val layer = builder.build()
    val animation = FullscreenTransition(
        source.copy(sc = layer, layer = Int.MAX_VALUE), offset, target, insets, move,
        rotation = rotationSetup,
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
            rotationSetup?.rotLayer?.takeIf { it.isValid }?.let { snap ->
                runCatching {
                    first.reparent(snap, container)
                    finish.setAlpha(snap, 0f).setVisibility(snap, false).reparent(snap, null)
                }.onFailure {
                    Log.w(TAG, "RotationLayer reparent failed for $id", it)
                }
            }
            animation.applyFrame(first, RectF(), 0f, 0f)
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
