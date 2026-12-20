package io.github.freeform.ui

import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.freeform.Config
import io.github.freeform.R
import io.github.libxposed.service.XposedService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType

@Composable
fun HomePage(
    config: Config,
    service: XposedService?,
    onShowTutorial: () -> Unit,
    bottomPadding: Dp,
) {
    val context = LocalContext.current
    val model by produceState(Build.MODEL) {
        value = withContext(Dispatchers.IO) { readDeviceModel() }
    }
    val packageInfo = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0) }
    val systemVersion = remember {
        val api = "${Build.VERSION.SDK_INT}.${Build.getMinorSdkVersion(Build.VERSION.SDK_INT_FULL)}"
        if (Build.VERSION.PREVIEW_SDK_INT != 0) {
            "${Build.VERSION.CODENAME} Preview (API $api)"
        } else {
            "${Build.VERSION.RELEASE} (API $api)"
        }
    }
    val targets = remember(service) { service?.runningTargets.orEmpty() }

    MiuixPage(title = "首页", bottomPadding = bottomPadding) {
        item(key = "module_status") {
            InstallXStatusCard(
                active = config.enabled && service != null,
                connected = service != null,
                processCount = targets.size,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
            )
        }
        item(key = "device_info") {
            Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                BasicComponent(title = "机型", summary = model)
                BasicComponent(title = "系统", summary = systemVersion)
                BasicComponent(
                    title = "模块版本",
                    summary = "${packageInfo.versionName} (${packageInfo.longVersionCode})",
                )
                BasicComponent(
                    title = "默认窗口",
                    summary = "宽 ${config.width}% · 高 ${config.height}% · 显示 ${config.density}%",
                )
            }
        }
        item(key = "learn_more") {
            Card(
                modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp),
                onClick = onShowTutorial,
                showIndication = true,
                pressFeedbackType = PressFeedbackType.Tilt,
            ) {
                BasicComponent(
                    title = "了解自由窗口",
                    summary = "查看小窗和侧边栏操作教程",
                    endActions = {
                        Icon(AppSymbols.Link, contentDescription = null)
                    },
                )
            }
        }
    }
}

@Composable
private fun InstallXStatusCard(
    active: Boolean,
    connected: Boolean,
    processCount: Int,
    modifier: Modifier = Modifier,
) {
    val dark = LocalAppDarkMode.current
    val state = if (active) RunState.Running else RunState.Stopped
    val containerColor = if (active) {
        StatusColors.runStateContainer(RunState.Running)
    } else if (dark) {
        Color(0xFF381A1A)
    } else {
        Color(0xFFFAEEEE)
    }
    val textColor = MiuixTheme.colorScheme.onSurface
    val descriptionColor = textColor.copy(alpha = .8f)
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.defaultColors(color = containerColor),
        showIndication = false,
        pressFeedbackType = PressFeedbackType.Tilt,
    ) {
        Box(Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier.matchParentSize().offset(50.dp, 38.dp),
                contentAlignment = Alignment.BottomEnd,
            ) {
                if (active) {
                    Icon(
                        painter = painterResource(R.drawable.ic_status_ready),
                        contentDescription = null,
                        tint = Color(0xFF36D167),
                        modifier = Modifier.size(170.dp),
                    )
                } else {
                    Icon(
                        imageVector = AppSymbols.Info,
                        contentDescription = null,
                        tint = StatusColors.runState(state).copy(alpha = .55f),
                        modifier = Modifier.size(170.dp),
                    )
                }
            }
            Column(Modifier.fillMaxSize().padding(16.dp)) {
                Text(
                    text = when {
                        active -> "模块已激活"
                        connected -> "小窗已停用"
                        else -> "Xposed 未激活"
                    },
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = textColor,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = when {
                        active -> "系统小窗已启用，Xposed 已连接"
                        connected -> "Xposed 已连接，模块总开关当前关闭"
                        else -> "请在 LSPosed 中启用模块并设置作用域"
                    },
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = descriptionColor,
                )
                Spacer(Modifier.height(36.dp))
                Text(
                    text = if (connected) "LSPosed · $processCount 个已连接进程" else "LSPosed · 未连接",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = descriptionColor,
                )
            }
        }
    }
}

private fun readDeviceModel(): String {
    val process = ProcessBuilder("/system/bin/getprop", "ro.product.marketname").start()
    val marketName = process.inputStream.bufferedReader().use { it.readText().trim() }
    process.waitFor()
    return marketName.ifBlank { Build.MODEL }
}
