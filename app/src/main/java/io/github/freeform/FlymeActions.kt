package io.github.freeform

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.RectF
import android.net.Uri
import android.util.Log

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
        Intent(Intent.ACTION_VIEW, Uri.parse("alipays://platformapi/startapp?appId=$appId"))
    }

internal val flymeActions = listOf(
    wechat("微信扫一扫", "launch_type_scan_qrcode", R.drawable.wechat_scan),
    wechat("微信收付款", "launch_type_offline_wallet", R.drawable.wechat_money),
    alipay("支付宝扫一扫", "1001", "10000007", R.drawable.alipay_scan),
    alipay("支付宝收付款", "1002", "20000056", R.drawable.alipay_pay),
).associateBy { it.key }

internal fun Windows.launchFlymeItem(key: String, origin: RectF, wheelRight: Boolean) {
    val action = flymeActions[key]
    try {
        if (action == null) {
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
