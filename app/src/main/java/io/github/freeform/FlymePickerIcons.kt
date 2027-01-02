package io.github.freeform

import android.content.*
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import kotlinx.coroutines.*
import kotlin.math.roundToInt
import androidx.core.graphics.createBitmap

// Warm the module process while the wheel opens. The activity can join a decode
// already in progress without putting bitmaps in the activity launch transaction.
class FlymePickerPreload : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val first = intent.getParcelableArrayListExtra("icons", ComponentName::class.java) ?: return
        val app = context.applicationContext as FreeformApp
        val icons = app.pickerIcons
        if (intent.getBooleanExtra("loadCatalog", false)) app.pickerCatalog().preload()
        val result = goAsync()
        CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                coroutineScope { first.forEach { launch { icons.load(it) } } }
            } finally {
                result.finish()
            }
        }
    }
}

internal class FlymePickerIcons(private val app: FreeformApp) {
    private val cache = object : LruCache<ComponentName, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: ComponentName, value: Bitmap) = value.allocationByteCount
    }
    private val decoder = Dispatchers.IO.limitedParallelism(2)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val loading = mutableMapOf<ComponentName, Deferred<Bitmap?>>()

    fun clear() {
        cache.evictAll()
        loading.clear()
    }

    suspend fun load(component: ComponentName): Bitmap? {
        cache.get(component)?.let { return it }
        val request = loading.getOrPut(component) {
            scope.async(start = CoroutineStart.LAZY) {
                val bitmap = withContext(decoder) {
                    runCatching {
                        val size = (47 * app.resources.displayMetrics.density).roundToInt()
                        val drawable = app.packageManager.getActivityIcon(component).launcherIcon()
                        createBitmap(size, size).also {
                            drawable.setBounds(0, 0, size, size)
                            drawable.draw(Canvas(it))
                            it.prepareToDraw()
                        }
                    }.getOrNull()
                }
                if (loading[component] === coroutineContext.job) {
                    loading.remove(component)
                    if (bitmap != null) cache.put(component, bitmap)
                }
                bitmap
            }
        }
        return request.await()
    }
}
