package io.github.freeform

import android.content.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class DockPreferences : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as FreeformApp
        val result = goAsync()
        CoroutineScope(Dispatchers.Main).launch {
            try {
                val service =
                    withTimeoutOrNull(6000) { app.service.filterNotNull().first() } ?: return@launch
                val editor = service.getRemotePreferences(GROUP).edit()
                if (intent.hasExtra("position")) {
                    editor.putBoolean("right", intent.getBooleanExtra("right", true))
                    editor.putInt("position", intent.getIntExtra("position", 45))
                    editor.putBoolean("wideRight", intent.getBooleanExtra("wideRight", true))
                    editor.putInt("widePosition", intent.getIntExtra("widePosition", 45))
                }
                intent.getStringExtra("apps")?.let { editor.putString("apps", it) }
                intent.getStringExtra("flymeMenuItems")?.let { editor.putString("flymeMenuItems", it) }
                if (intent.hasExtra("flymeSize"))
                    editor.putInt("flymeSize", intent.getIntExtra("flymeSize", FLYME_DEFAULT_SIZE).coerceIn(flymeSizeRange))
                editor.apply()
            } finally {
                result.finish()
            }
        }
    }
}

fun Windows.saveDock(next: Config) {
    val msg = Intent().setClassName(PACKAGE, "$PACKAGE.DockPreferences")
    if (
        next.right != config.right ||
            next.position != config.position ||
            next.wideRight != config.wideRight ||
            next.widePosition != config.widePosition
    ) {
        // Persist the inherited pair on the first drag, before changing the legacy keys.
        msg.putExtra("position", next.position)
            .putExtra("right", next.right)
            .putExtra("widePosition", next.widePosition)
            .putExtra("wideRight", next.wideRight)
    }
    if (next.apps != config.apps) msg.putExtra("apps", next.apps.joinToString(","))
    if (next.flymeApps != config.flymeApps) msg.putExtra("flymeMenuItems", next.flymeApps.joinToString(","))
    if (next.flymeSize != config.flymeSize) msg.putExtra("flymeSize", next.flymeSize)
    config = next
    app.sendBroadcast(msg)
}
