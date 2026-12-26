package io.github.freeform

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable

internal fun Drawable.launcherIcon(): Drawable {
    if (this is AdaptiveIconDrawable) return this
    // Adaptive layers draw at 150% of the mask width. Opaque tiles fill the
    // mask, while transparent artwork occupies its central 75%.
    val inset = if (fillsIconMask()) 1f / 6 else .25f
    return AdaptiveIconDrawable(ColorDrawable(Color.WHITE), InsetDrawable(this, inset))
}

// An alpha channel alone doesn't distinguish a solid tile from a cutout.
// Sample just inside the four diagonal edges of a circular mask.
private fun Drawable.fillsIconMask(): Boolean {
    val sample = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
    setBounds(0, 0, 16, 16)
    draw(Canvas(sample))
    fun covered(x: Int, y: Int) = Color.alpha(sample.getPixel(x, y)) >= 64
    return covered(2, 2) && covered(13, 2) && covered(2, 13) && covered(13, 13)
}
