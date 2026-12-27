package io.github.freeform

import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.UserManager
import android.util.Log
import android.util.LruCache
import java.text.Collator
import java.util.concurrent.ForkJoinPool

/** Shared by the sidebar and Flyme launcher. Package work never runs on the UI thread. */
class LauncherCatalog(private val host: Windows) {
    data class App(val info: ResolveInfo, val label: String, val initial: String) {
        val pkg get() = info.activityInfo.packageName
    }
    private var entries: List<App>? = null
    private var loading = false
    private val callbacks = mutableListOf<(List<App>) -> Unit>()
    private val icons = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val requests = ArrayDeque<Pair<App, (Bitmap) -> Unit>>()
    private var decoding = 0

    // Pending pickers follow the new list. In-flight icon decodes stay in the old cache.
    fun replacement() = LauncherCatalog(host).also { next ->
        next.callbacks.addAll(callbacks)
        callbacks.clear()
    }

    fun load(ready: (List<App>) -> Unit) {
        entries?.let { ready(it); return }
        callbacks += ready
        preload()
    }

    fun preload() {
        if (entries != null || loading) return
        // Before the first unlock, PackageManager only returns Direct Boot aware launchers.
        if (!host.app.getSystemService(UserManager::class.java).isUserUnlocked) return
        loading = true
        ForkJoinPool.commonPool().execute {
            val pm = host.app.packageManager
            val transliterator = android.icu.text.Transliterator.getInstance("Han-Latin; Latin-ASCII; Upper")
            val result = host.launchers().map { info ->
                val label = info.loadLabel(pm).toString()
                val letter = transliterator.transliterate(label).trim().firstOrNull() ?: '#'
                App(info, label, if (letter in 'A'..'Z') letter.toString() else "#")
            }.sortedWith(compareBy(Collator.getInstance()) { it.label })
            host.main.post {
                if (host.catalog !== this) return@post
                entries = result
                loading = false
                Log.i(TAG, "Launcher catalog ready, apps=${result.size}")
                val pending = callbacks.toList()
                callbacks.clear()
                pending.forEach { it(result) }
            }
        }
    }

    fun icon(app: App, ready: (Bitmap) -> Unit) {
        icons.get(app.pkg)?.let { ready(it); return }
        requests.addLast(app to ready)
        decode()
    }

    private fun decode() {
        while (decoding < 2 && requests.isNotEmpty()) {
            val (app, ready) = requests.removeFirst()
            val cached = icons.get(app.pkg)
            if (cached != null) { ready(cached); continue }
            decoding++
            ForkJoinPool.commonPool().execute {
                val size = host.dp(47)
                val drawable = app.info.loadIcon(host.app.packageManager).launcherIcon()
                val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                drawable.setBounds(0, 0, size, size)
                drawable.draw(Canvas(bitmap))
                bitmap.prepareToDraw()
                host.main.post {
                    decoding--
                    icons.put(app.pkg, bitmap)
                    ready(bitmap)
                    decode()
                }
            }
        }
    }
}
