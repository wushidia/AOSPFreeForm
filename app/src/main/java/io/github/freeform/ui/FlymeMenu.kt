package io.github.freeform.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ResolveInfo
import android.icu.text.Transliterator
import android.util.LruCache
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.drawable.toBitmap
import io.github.freeform.FlymeAction
import io.github.freeform.flymeActions
import io.github.freeform.flymeAlphabet
import io.github.freeform.launcherIcon
import java.text.Collator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class MenuEntry(val info: ResolveInfo, val label: String, val section: String, val action: FlymeAction? = null) {
    val pkg get() = action?.key ?: info.activityInfo.packageName
}

// One snapshot per Flyme settings session, shared across page transitions.
internal class FlymeMenu(private val context: Context) {
    private val pm = context.packageManager
    val entries: List<MenuEntry>
    val actions: List<MenuEntry>
    val byPkg: Map<String, MenuEntry>
    val icons = LruCache<String, ImageBitmap>(96)
    private val decoder = Dispatchers.IO.limitedParallelism(2)

    init {
        val latin = Transliterator.getInstance("Han-Latin; Latin-ASCII; Upper")
        val collator = Collator.getInstance()
        entries = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .distinctBy { it.activityInfo.packageName }.filter { it.activityInfo.packageName != context.packageName }
            .map { info ->
                val title = info.loadLabel(pm).toString()
                val first = latin.transliterate(title).trim().firstOrNull() ?: '#'
                MenuEntry(info, title, if (first in 'A'..'Z') first.toString() else "#")
            }.sortedWith(compareBy<MenuEntry> { flymeAlphabet.indexOf(it.section) }.thenBy(collator) { it.label })
        val launchers = entries.associateBy { it.pkg }
        actions = flymeActions.values.mapNotNull { action ->
            launchers[action.pkg]?.let { MenuEntry(it.info, action.title, "推荐", action) }
        }
        byPkg = launchers + actions.associateBy { it.pkg }
    }

    suspend fun icon(app: MenuEntry): ImageBitmap = withContext(decoder) {
        icons.get(app.pkg) ?: (app.action?.let { context.getDrawable(it.icon)!! } ?: app.info.loadIcon(pm).launcherIcon())
            .toBitmap(144, 144).asImageBitmap().also { icons.put(app.pkg, it) }
    }
}

@Composable
internal fun rememberFlymeMenu(selected: List<String>): State<FlymeMenu?> {
    val context = LocalContext.current.applicationContext
    var revision by remember { mutableIntStateOf(0) }
    DisposableEffect(context) {
        val changes = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { revision++ }
        }
        context.registerReceiver(changes, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }, Context.RECEIVER_NOT_EXPORTED)
        onDispose { context.unregisterReceiver(changes) }
    }
    return produceState<FlymeMenu?>(null, revision) {
        val menu = withContext(Dispatchers.Default) { FlymeMenu(context) }
        value = menu
        // Publish first: opening the page never waits for icon prefetch.
        withContext(Dispatchers.Default) {
            selected.take(9).mapNotNull(menu.byPkg::get).forEach { menu.icon(it) }
            menu.entries.asSequence().filterNot { it.pkg in selected }.take(16).forEach { menu.icon(it) }
        }
    }
}
