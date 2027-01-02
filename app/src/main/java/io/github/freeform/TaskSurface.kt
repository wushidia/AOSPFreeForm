package io.github.freeform

import android.app.ActivityManager.RunningTaskInfo
import android.graphics.Rect
import android.graphics.RectF
import android.view.SurfaceControl
import kotlin.math.max
import kotlin.math.roundToInt

data class Transform(
    val sc: SurfaceControl,
    val token: Any,
    val x: Float,
    val y: Float,
    val sx: Float,
    val sy: Float,
    val shadow: Float,
    val layer: Int,
    val crop: Rect,
    val radius: Float,
    val alpha: Float,
    val visible: Boolean,
    val flymePin: Boolean,
    val normalTask: RunningTaskInfo?,
) {
    val localRadius get() = radius * 2 / (sx + sy)

    // Shell transactions always receive the whole snapshot. Only consecutive
    // frames owned by the same animator can inherit unchanged properties.
    fun applyTo(t: SurfaceControl.Transaction, previous: Transform? = null) {
        if (!sc.isValid) return
        val old = previous?.takeIf { it.sc === sc }
        if (old?.crop != crop) t.setCrop(sc, crop)
        if (old?.sx != sx || old.sy != sy) t.setScale(sc, sx, sy)
        if (old?.x != x || old.y != y) t.setPosition(sc, x, y)
        if (old?.layer != layer) t.setLayer(sc, layer)
        if (old?.alpha != alpha) t.setAlpha(sc, alpha)
        if (old?.visible != visible) t.setVisibility(sc, visible)
        if (old?.localRadius != localRadius) t.call("setCornerRadius", sc, localRadius)
        if (old?.shadow != shadow) t.call("setShadowRadius", sc, shadow)
    }
}

internal fun FloatingTask.surfaceFrame(frame: RectF, parked: Boolean, previous: Transform?): Transform {
    // Published crops are read by Shell. Never mutate one after publication.
    val cropToFrame = expanding || notificationOpening
    val client = clientFrame?.crop
    val crop = when {
        cropToFrame && client != null -> Rect(client)
        client != null -> client
        !cropToFrame && previous != null && previous.crop.left == 0 && previous.crop.top == 0 &&
            previous.crop.right == logical.width() && previous.crop.bottom == logical.height() -> previous.crop
        else -> Rect(0, 0, logical.width(), logical.height())
    }
    val w = crop.width()
    val h = crop.height()
    if (moving && host.config.flyme && mode != Mode.PINNED) {
        radius = flymeRadius(frame)
        if (mode == Mode.NORMAL && !flymeBarActive) {
            val ratio = (frame.width() / normal.width()).coerceIn(0f, 1f)
            decorAlpha = ((ratio - .65f) / .35f).coerceIn(0f, 1f)
        }
    }
    val sx = frame.width() / w
    val sy = frame.height() / h
    // The app has already laid out for the destination. Reveal it without stretching.
    val zoom = max(sx, sy)
    if (host.config.flyme && expanding) {
        val visibleWidth = (box.width() / zoom).roundToInt().coerceIn(1, w)
        val visibleHeight = (box.height() / zoom).roundToInt().coerceIn(1, h)
        val left = (w - visibleWidth) / 2
        // Reveal the fullscreen layout from the top rather than clipping
        // the app's toolbar out of the first frames on tall displays.
        crop.set(left, 0, left + visibleWidth, visibleHeight)
    } else if (cropToFrame) {
        crop.inset(
            ((w - box.width() / zoom) / 2).roundToInt(),
            ((h - box.height() / zoom) / 2).roundToInt(),
        )
    }
    val scaleX = if (cropToFrame) zoom else sx
    val scaleY = if (cropToFrame) zoom else sy
    return Transform(
        leash,
        token,
        frame.left - crop.left * scaleX,
        frame.top - crop.top * scaleY,
        scaleX,
        scaleY,
        if (host.relays.containsKey(id)) 0f
        else
            dp(60) *
                (1 + border / 3) *
                (1 - cover) *
                alpha *
                host.recents.reveal(id) *
                (1 - caption.backdropAlpha),
        layer,
        crop,
        if (parked) flymeRadius(frame) else radius,
        if (parked) 0f else alpha,
        if (closingNormal) alpha > 0f else visible || exiting,
        host.config.flyme && visiblePin,
        info.takeIf { mode == Mode.NORMAL && !expanding },
    )
}

// Both themes submit the task, its caption and any page clip together. Shell
// can rewrite an unchanged crop while it owns the animation hierarchy.
internal fun FloatingTask.applyFrame(t: SurfaceControl.Transaction, frame: Transform, previous: Transform? = null) {
    val transitioning = host.transitionTargets.update(t, frame, closingNormal)
    frame.applyTo(t, if (closingNormal || transitioning) null else previous)
    caption.apply(t, frame)
    if (closingNormal) commitClose(t)
}

internal val FloatingTask.syncDecor: Boolean
    get() = closingNormal || host.config.flyme && (decorAlpha > 0f || flymeHandle != null || flymeBarToPin) ||
        snapshot != null || notificationOpening || host.recents.reveal(id) != 1f

internal fun SurfaceControl.Transaction.submit(host: Windows, sync: Boolean, highRate: Boolean) {
    if (sync && host.decor.rootSurfaceControl?.applyTransactionOnDraw(this) == true) return
    if (highRate) matchAnimationFrame()
    use { it.apply() }
}
