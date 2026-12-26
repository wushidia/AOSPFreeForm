package io.github.freeform

import android.content.pm.LauncherApps
import android.graphics.RectF
import android.os.Process

internal data class FlymeAction(val pkg: String, val title: String, val shortcut: String, val icon: Int) {
    val key = "$pkg:$shortcut"
}

internal val flymeActions = listOf(
    FlymeAction("com.tencent.mm", "微信扫一扫", "launch_type_scan_qrcode", R.drawable.wechat_scan),
    FlymeAction("com.tencent.mm", "微信收付款", "launch_type_offline_wallet", R.drawable.wechat_money),
    FlymeAction("com.eg.android.AlipayGphone", "支付宝扫一扫", "1001", R.drawable.alipay_scan),
    FlymeAction("com.eg.android.AlipayGphone", "支付宝收付款", "1002", R.drawable.alipay_pay),
).associateBy { it.key }

internal fun Windows.launchFlymeItem(key: String, origin: RectF, wheelRight: Boolean) {
    val action = flymeActions[key]
    if (action == null) {
        launch(key, origin, wheelRight = wheelRight)
        return
    }
    source(action.pkg, origin, wheelRight = wheelRight)
    app.getSystemService(LauncherApps::class.java).startShortcut(
        action.pkg, action.shortcut, null, launchOptions(onRight = wheelRight).toBundle(), Process.myUserHandle(),
    )
}
