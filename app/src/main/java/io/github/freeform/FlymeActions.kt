package io.github.freeform

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.graphics.RectF
import android.net.Uri
import android.util.Log
import java.util.concurrent.ForkJoinPool
import androidx.core.net.toUri

internal data class FlymeAction(
    val pkg: String,
    val title: String,
    val shortcut: String,
    val icon: Int,
    val intent: () -> Intent,
) {
    // Keep existing wheel preferences even when the app stops publishing a shortcut.
    val key = "$pkg:$shortcut"
}

private fun wechat(title: String, type: String, icon: Int) =
    FlymeAction("com.tencent.mm", title, type, icon) {
        Intent("com.tencent.mm.ui.ShortCutDispatchAction")
            .putExtra("LauncherUI.Shortcut.LaunchType", type)
    }

private fun alipay(title: String, shortcut: String, appId: String, icon: Int) =
    FlymeAction("com.eg.android.AlipayGphone", title, shortcut, icon) {
        Intent(Intent.ACTION_VIEW, "alipays://platformapi/startapp?appId=$appId".toUri())
    }

internal val flymeActions = listOf(
    wechat("微信扫一扫", "launch_type_scan_qrcode", R.drawable.wechat_scan),
    wechat("微信收付款", "launch_type_offline_wallet", R.drawable.wechat_money),
    alipay("支付宝扫一扫", "1001", "10000007", R.drawable.alipay_scan),
    alipay("支付宝收付款", "1002", "20000056", R.drawable.alipay_pay),
).associateBy { it.key }

internal val flymePickerComponent = ComponentName(PACKAGE, FlymeAppPicker::class.java.name)

internal fun Windows.prepareFlymePicker(ready: (Array<String>) -> Unit) {
    if (flymePicker != null) return
    val apps = catalog.pickerEntries
    val loadCatalog = catalog.pickerData == null
    val selected = config.flymeApps
    val limit = tasks.size + 10
    // Keep the task query and broadcast off the wheel's first frame.
    ForkJoinPool.commonPool().execute {
        val byPackage = apps.associateBy { it.pkg }
        val recent = recentTasks(limit).mapNotNull { it.baseActivity?.packageName }.distinct()
        main.post { ready(recent.toTypedArray()) }
        val recentIcons = recent.filter { it in byPackage && it !in selected }.take(4)
        val first = (selected.asSequence() + recentIcons.asSequence() + apps.asSequence().map { it.pkg })
            .distinct().mapNotNull { byPackage[it]?.component }.take(16).toCollection(ArrayList())
        app.sendBroadcast(Intent().apply {
            setClassName(PACKAGE, FlymePickerPreload::class.java.name)
            addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            putParcelableArrayListExtra("icons", first)
            putExtra("loadCatalog", loadCatalog)
        })
    }
}

private fun Windows.openFlymePicker(origin: RectF, wheelRight: Boolean) {
    val current = flymePicker
    if (current != null) {
        raise(current)
        return
    }
    val intent = Intent().apply {
        component = flymePickerComponent
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
            Intent.FLAG_ACTIVITY_NO_ANIMATION)
        // An exiting picker still has a pending removeTask. Never reuse that task.
        if (tasks.values.any { it.isFlymePicker && it.exiting }) addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        putExtra("apps", config.flymeApps.toTypedArray())
        putExtra("recent", wheel.recentApps ?: recentTasks().mapNotNull { it.baseActivity?.packageName }
            .distinct().toTypedArray())
        catalog.pickerData?.let { putExtra("catalog", it) }
    }
    source(flymePickerComponent.className, origin, icon = true, wheelRight = wheelRight)
    app.startActivity(intent, launchOptions().toBundle())
}

// The receiver verifies the sender. Ignore stale callbacks from a previous picker.
internal fun Windows.onFlymePickerAction(intent: Intent) {
    if (!active() || !config.flyme) return
    val picker = tasks[intent.getIntExtra("task", -1)] ?: return
    if (!picker.isFlymePicker || picker.exiting) return
    when (intent.getStringExtra("event")) {
        "save" -> {
            val apps = intent.getStringArrayExtra("apps") ?: return
            saveDock(config.copy(flymeApps = apps.toList()))
        }
        "tick" -> flymeTick()
        "launch" -> {
            if (picker !== topFlymeNormal()) return
            val key = intent.getStringExtra("key") ?: return
            val cell = intent.getParcelableExtra("bounds", RectF::class.java) ?: return
            val frame = transforms[picker.id] ?: return
            val origin = RectF(frame.x + cell.left * frame.sx, frame.y + cell.top * frame.sy,
                frame.x + cell.right * frame.sx, frame.y + cell.bottom * frame.sy)
            launchFlymeItem(key, origin, picker.flymeWideRight)
        }
    }
}

internal fun Windows.launchFlymeItem(key: String?, origin: RectF, wheelRight: Boolean) {
    val action = flymeActions[key]
    try {
        if (key == null) {
            openFlymePicker(origin, wheelRight)
        } else if (action == null) {
            if (!launch(key, origin, wheelRight = wheelRight)) return
        } else {
            val open = tasks.values.lastOrNull { it.info.baseActivity?.packageName == action.pkg }
            if (open == null) source(action.pkg, origin, icon = true, wheelRight = wheelRight)
            else open.restore(wheelRight = wheelRight)
            val intent = action.intent().setPackage(action.pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val activity = intent.resolveActivityInfo(app.packageManager, 0)
            app.startActivity(intent, launchOptions(activity).toBundle())
        }
        decor.dim.holdForLaunch()
    } catch (error: ActivityNotFoundException) {
        Log.w(TAG, "Flyme launch target unavailable", error)
    } catch (error: SecurityException) {
        Log.w(TAG, "Flyme launch denied", error)
    }
}
