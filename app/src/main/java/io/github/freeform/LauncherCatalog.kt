package io.github.freeform

import android.content.*
import android.content.pm.ResolveInfo
import android.os.Bundle
import android.os.UserManager
import android.util.Log
import java.text.Collator
import java.util.concurrent.ForkJoinPool

internal fun Context.launchers() =
    packageManager
        .queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .distinctBy { it.activityInfo.packageName }
        .filter { it.activityInfo.packageName != PACKAGE }

internal fun Context.observeLaunchers(changed: (String?) -> Unit): BroadcastReceiver {
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // PACKAGE_ADDED follows a replacement once the new package is ready.
            if (intent.action == Intent.ACTION_PACKAGE_REMOVED &&
                intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
            changed(intent.data?.schemeSpecificPart)
        }
    }
    registerReceiver(receiver, IntentFilter().apply {
        addAction(Intent.ACTION_PACKAGE_ADDED)
        addAction(Intent.ACTION_PACKAGE_REMOVED)
        addAction(Intent.ACTION_PACKAGE_CHANGED)
        addDataScheme("package")
    }, Context.RECEIVER_NOT_EXPORTED)
    registerReceiver(receiver, IntentFilter(Intent.ACTION_LOCALE_CHANGED), Context.RECEIVER_NOT_EXPORTED)
    return receiver
}

internal data class PickerApp(val component: ComponentName, val label: String, val initial: String) {
    val pkg get() = component.packageName
}

// Flyme's AppLauncherBar and SlideLaunchAppSettings share a process. Pass just
// the prepared names and sections across ours, keeping ResolveInfo and icons local.
private fun List<PickerApp>.pickerData(): Bundle? {
    // Keep large catalogs out of the activity launch transaction.
    if (sumOf { it.pkg.length + it.component.className.length + it.label.length + 24 } > 96 * 1024)
        return null
    val apps = this
    return Bundle().apply {
        putParcelableArrayList("components", apps.mapTo(ArrayList()) { it.component })
        putStringArray("labels", Array(apps.size) { apps[it].label })
        putString("initials", apps.joinToString("") { it.initial })
    }
}

internal fun Bundle.pickerApps(): List<PickerApp> {
    val components = getParcelableArrayList("components", ComponentName::class.java)!!
    val labels = getStringArray("labels")!!
    val initials = getString("initials")!!
    return components.indices.map { PickerApp(components[it], labels[it], initials[it].toString()) }
}

/** Shared by the sidebar and Flyme launcher. Package work never runs on the UI thread. */
class LauncherCatalog(private val context: Context) {
    data class App(val info: ResolveInfo, val label: String, val initial: String) {
        val pkg: String get() = info.activityInfo.packageName
        internal val entry = PickerApp(ComponentName(pkg, info.activityInfo.name), label, initial)
    }
    internal var entries: List<App>? = null
        private set
    internal var pickerEntries: List<PickerApp> = emptyList()
        private set
    internal var pickerData: Bundle? = null
        private set
    private var loading = false
    private val callbacks = mutableListOf<(List<App>) -> Unit>()

    fun replacement() = LauncherCatalog(context).also { next ->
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
        if (!context.getSystemService(UserManager::class.java).isUserUnlocked) return
        loading = true
        ForkJoinPool.commonPool().execute {
            val pm = context.packageManager
            val transliterator = android.icu.text.Transliterator.getInstance("Han-Latin; Latin-ASCII; Upper")
            val result = context.launchers().map { info ->
                val label = info.loadLabel(pm).toString()
                val letter = transliterator.transliterate(label).trim().firstOrNull() ?: '#'
                App(info, label, if (letter in 'A'..'Z') letter.toString() else "#")
            }.sortedWith(compareBy(Collator.getInstance()) { it.label })
            val ordered = result.map { it.entry }.sortedBy { flymeAlphabet.indexOf(it.initial) }
            val data = ordered.pickerData()
            context.mainExecutor.execute {
                entries = result
                pickerEntries = ordered
                pickerData = data
                loading = false
                Log.i(TAG, "Launcher catalog ready, apps=${result.size}")
                val pending = callbacks.toList()
                callbacks.clear()
                pending.forEach { it(result) }
            }
        }
    }
}
