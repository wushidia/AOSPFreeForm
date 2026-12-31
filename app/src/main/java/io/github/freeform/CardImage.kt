package io.github.freeform

import android.graphics.Bitmap
import android.os.Build

internal fun FloatingTask.visibleSnapshot(updateCache: Boolean = false): Bitmap? {
    val image = taskSnapshot(id, updateCache) ?: return null
    val frame = clientFrame ?: return image
    val crop = frame.crop
    if (image.width != crop.width() || image.height != frame.height || image.height == crop.height())
        return image
    return Bitmap.createBitmap(image, crop.left, crop.top, crop.width(), crop.height())
}

// Only ordinary windows leaving for recents publish a snapshot to the system cache.
fun taskSnapshot(id: Int, updateCache: Boolean = false): Bitmap? {
    if (Build.VERSION.SDK_INT < 37) {
        val snapshot = atm.call("takeTaskSnapshot", id, updateCache) ?: return null
        if (snapshot.call("isRealSnapshot") != true) return null
        val buffer =
            snapshot.call("getHardwareBuffer") as? android.hardware.HardwareBuffer ?: return null
        return buffer.use {
            if (it.usage and android.hardware.HardwareBuffer.USAGE_PROTECTED_CONTENT != 0L) null
            else
                Bitmap.wrapHardwareBuffer(
                    it,
                    snapshot.call("getColorSpace") as? android.graphics.ColorSpace,
                )
        }
    }
    val manager = Class.forName("android.window.TaskSnapshotManager").call("getInstance")!!
    val previous = manager.call("takeTaskSnapshot", id, updateCache) ?: return null
    try {
        if (previous.call("isRealSnapshot") != true || previous.call("hasProtectedContent") == true)
            return null
        return previous.call("wrapToBitmap") as Bitmap?
    } finally {
        previous.call("closeBuffer")
    }
}
