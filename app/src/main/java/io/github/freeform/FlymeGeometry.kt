package io.github.freeform

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.RectF
import kotlin.math.*

internal data class FlymeGeometry(val logical: Rect, val visible: RectF, val scale: Float)

// WM supplies both frames in display coordinates. The task leash crops in
// buffer coordinates, while the IME overlaps the scaled, uncropped display.
internal data class FlymeFrame(val height: Int, val crop: Rect) {
    fun imeBounds(visible: RectF, scale: Float): ImeBounds {
        val top = visible.top - (crop.top * scale).roundToInt()
        return ImeBounds(top + (height * scale).roundToInt(), scale)
    }
}

internal fun Configuration.flymeFrame(): FlymeFrame? {
    val window = field("windowConfiguration")!!
    val bounds = window.call("getBounds") as Rect
    val app = window.call("getAppBounds") as Rect? ?: return null
    if (app.isEmpty || !bounds.contains(app) || app.width() != bounds.width()) return null
    return FlymeFrame(bounds.height(), Rect(app).apply { offset(-bounds.left, -bounds.top) })
}

internal fun flymeLogical(landscape: Boolean, sw: Int, sh: Int, screenRatio: Boolean, specialSize: Boolean): Rect {
    val short = min(sw, sh)
    val long = max(sw, sh)
    return when {
        !landscape && specialSize -> Rect(0, 0, short, (short / .45f).roundToInt())
        screenRatio -> if (landscape) Rect(0, 0, long, short) else Rect(0, 0, short, long)
        landscape -> Rect(0, 0, (short * 1.77778f).roundToInt(), short)
        else -> Rect(0, 0, short, (short / .58f).roundToInt())
    }
}

// FlymeWindowModeConfig.isUnResizeApp; use Android's game category in place
// of FlymePackageCategoryCache on non-Meizu devices.
private val screenRatioPackages = setOf(
    "com.meizu.media.camera", "com.meitu.meiyancamera", "vStudio.Android.Camera360",
    "com.campmobile.snowcamera", "com.linecorp.b612.android", "com.android.bankabc",
)

internal fun ActivityInfo?.flymeScreenRatio() = this != null &&
    (packageName in screenRatioPackages || applicationInfo.category == ApplicationInfo.CATEGORY_GAME)

// MEIZU_FLAG_WM_SPECIAL_SIZE belongs to IntentExt, not Intent.flags.
private val intentExtension = Intent::class.java.declaredFields.firstOrNull { it.name == "mExt" }
    ?.apply { isAccessible = true }
internal fun Intent.flymeSpecialSize(): Boolean {
    val ext = intentExtension?.get(this) ?: return false
    return ext.javaClass.name == "android.content.IntentExt" && (ext.field("mMeizuFlags") as Int) and 32768 != 0
}

// Flyme 12.6 com.flyme.runtime/service-flyme.jar, FlymeFloatWindowInfo and
// FlymeMiniWindowInfo. Resource values come from this ROM's framework-res.apk.
// This maps the visible client rectangle to our existing task transform pipeline.
internal fun Windows.flymeGeometry(landscape: Boolean, screenRatio: Boolean = false,
                                   specialSize: Boolean = false,
                                   size: Int = config.flymeSize, onRight: Boolean = false,
                                   frame: FlymeFrame? = null): FlymeGeometry {
    val mirror = wideScreen && config.flymeRightWindow && onRight
    return flymeGeometry(
        landscape, screen.width(), screen.height(), density,
        if (mirror) flymeCutoutInsets.right else flymeCutoutInsets.left,
        (if (mirror) flymeNavigationInsets.right else flymeNavigationInsets.left) > 0,
        screenRatio, specialSize, size = size, onRight = mirror, frame = frame,
        leftLeaning = wideScreen && !landscape && android.provider.Settings.System.getInt(
            app.contentResolver, "notification_show_contact_list", 1) == 0 &&
            android.provider.Settings.System.getInt(app.contentResolver, "window_mode_show_payment", 0) == 0,
    )
}

internal fun flymeGeometry(landscape: Boolean, sw: Int, sh: Int, density: Float,
                          cutout: Int = 0, navigationOnLeft: Boolean = false,
                          screenRatio: Boolean = false, specialSize: Boolean = false,
                          leftLeaning: Boolean = false, size: Int = FLYME_DEFAULT_SIZE,
                          onRight: Boolean = false, frame: FlymeFrame? = null): FlymeGeometry {
    fun dp(value: Int) = (density * value).roundToInt()
    val logical = flymeLogical(landscape, sw, sh, screenRatio, specialSize)
    // Screen-ratio tasks keep their full buffer size even when the bottom is clipped.
    val visibleHeight = if (screenRatio && frame?.height == logical.height() &&
        frame.crop.width() == logical.width()) frame.crop.height() else logical.height()
    val ratio = logical.width().toFloat() / visibleHeight
    val w: Int
    val h: Int
    val x: Int
    when {
        !landscape && sw <= sh -> {
            w = if (specialSize) dp(280) else (logical.width() * .8f).roundToInt()
            h = if (specialSize) (w / ratio).roundToInt() else (visibleHeight * .8f).roundToInt()
            x = ((sw - w) * .5f).roundToInt()
        }
        !landscape -> {
            val y = dp(9)
            h = sh - y * 2
            w = (h * ratio).roundToInt()
            val offset = when {
                leftLeaning -> if (cutout > dp(30)) 5.6f else 33.6f
                cutout > dp(30) && !navigationOnLeft -> 65.6f
                else -> 73.6f
            }
            x = cutout + (offset * density).roundToInt()
        }
        sw <= sh -> {
            x = dp(12)
            w = sw - x * 2
            h = (w / ratio).roundToInt()
        }
        else -> {
            w = sh - dp(12) * 2
            h = (w / ratio).roundToInt()
            x = dp(36)
        }
    }
    // Keep the app viewport fixed. Size is the portrait width percentage,
    // applied proportionally to the other layouts within their available space.
    val maxWidth = if (sw <= sh) sw - dp(16) else sw - x - dp(24)
    val maxHeight = sh - dp(if (sw <= sh) 52 else 18)
    val factor = minOf(size.coerceIn(flymeSizeRange).toFloat() / FLYME_DEFAULT_SIZE,
        maxWidth.toFloat() / w, maxHeight.toFloat() / h)
    val width = w * factor
    val height = h * factor
    val left = if (sw <= sh) (sw - width) / 2 else if (onRight) sw - x - width else x.toFloat()
    val top = if (sw <= sh) (sh - height) * (if (landscape) .45f else .4f)
        else (sh - height) / 2
    val b = RectF(left, top, left + width, top + height)
    return FlymeGeometry(logical, b, width / logical.width())
}
