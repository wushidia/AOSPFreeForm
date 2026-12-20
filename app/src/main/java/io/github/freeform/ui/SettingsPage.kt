package io.github.freeform.ui

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import io.github.freeform.Config
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.SmallTitle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SliderPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference

@Composable
fun SettingsPage(
    config: Config,
    edit: (Config) -> Unit,
    onShowTutorial: () -> Unit,
    onShowAbout: () -> Unit,
    bottomPadding: Dp,
) {
    MiuixPage(
        title = "设置",
        bottomPadding = bottomPadding,
    ) {
        sectionTitle("window", "窗口")
        groupedCardItems(
            keyPrefix = "window",
            items = listOf(
                CardItem("density") {
                    AdjustPreference("窗内显示大小", config.density, 70..140) {
                        edit(config.copy(density = it))
                    }
                },
                CardItem("locked") {
                    SwitchPreference(
                        title = "锁定宽高比",
                        checked = config.locked,
                        onCheckedChange = { edit(config.copy(locked = it)) },
                    )
                },
                CardItem("width") {
                    val ratio = remember(config.locked) { config.width.toFloat() / config.height }
                    AdjustPreference("宽度", config.width, 40..96) { width ->
                        if (!config.locked) {
                            edit(config.copy(width = width))
                        } else {
                            val height = (width / ratio).roundToInt().coerceIn(52, 180)
                            edit(
                                config.copy(
                                    width = (height * ratio).roundToInt().coerceIn(40, 96),
                                    height = height,
                                ),
                            )
                        }
                    }
                },
                CardItem("height") {
                    val ratio = remember(config.locked) { config.width.toFloat() / config.height }
                    AdjustPreference("高度", config.height, 52..180) { height ->
                        if (!config.locked) {
                            edit(config.copy(height = height))
                        } else {
                            val width = (height * ratio).roundToInt().coerceIn(40, 96)
                            edit(
                                config.copy(
                                    width = width,
                                    height = (width / ratio).roundToInt().coerceIn(52, 180),
                                ),
                            )
                        }
                    }
                },
            ),
        )

        sectionTitle("actions", "操作")
        groupedCardItems(
            keyPrefix = "actions",
            items = listOf(
                CardItem("edge") {
                    TogglePreference("边缘收纳", config.edge) { edit(config.copy(edge = it)) }
                },
                CardItem("openShare") {
                    TogglePreference("分享时使用小窗打开", config.openShare) {
                        edit(config.copy(openShare = it))
                    }
                },
                CardItem("openLogin") {
                    TogglePreference("调用其他应用登录时使用小窗打开", config.openLogin) {
                        edit(config.copy(openLogin = it))
                    }
                },
            ),
        )

        sectionTitle("notifications", "通知")
        groupedCardItems(
            keyPrefix = "notifications",
            items = listOf(
                CardItem("notification") {
                    TogglePreference("通知中显示小窗打开按钮", config.notification) {
                        edit(config.copy(notification = it))
                    }
                },
                CardItem("headsUp") {
                    TogglePreference("下拉悬浮通知打开小窗", config.headsUp) {
                        edit(config.copy(headsUp = it))
                    }
                },
                CardItem("ongoingNotifications") {
                    TogglePreference("允许在常驻通知中显示小窗打开按钮", config.ongoingNotifications) {
                        edit(config.copy(ongoingNotifications = it))
                    }
                },
            ),
        )

        sectionTitle("sidebar", "侧边栏")
        groupedCardItems(
            keyPrefix = "sidebar",
            outerBottomPadding = 12.dp,
            items = listOf(
                CardItem("enabled") {
                    TogglePreference("边缘滑动呼出侧边栏", config.sidebar) {
                        edit(config.copy(sidebar = it))
                    }
                },
                CardItem("side") {
                    GlassDropdownPreference(
                        title = "竖屏侧边栏位置",
                        items = listOf("左侧", "右侧"),
                        selectedIndex = if (config.right) 1 else 0,
                        onSelectedIndexChange = { edit(config.copy(right = it == 1)) },
                        backdrop = LocalPageBackdrop.current,
                    )
                },
                CardItem("position") {
                    AdjustPreference("竖屏垂直位置", config.position, 0..100) {
                        edit(config.copy(position = it))
                    }
                },
                CardItem("wideSide") {
                    GlassDropdownPreference(
                        title = "横屏侧边栏位置",
                        items = listOf("左侧", "右侧"),
                        selectedIndex = if (config.wideRight) 1 else 0,
                        onSelectedIndexChange = { edit(config.copy(wideRight = it == 1)) },
                        backdrop = LocalPageBackdrop.current,
                    )
                },
                CardItem("widePosition") {
                    AdjustPreference("横屏垂直位置", config.widePosition, 0..100) {
                        edit(config.copy(widePosition = it))
                    }
                },
                CardItem("names") {
                    TogglePreference("显示应用名称", config.names) {
                        edit(config.copy(names = it))
                    }
                },
            ),
        )

        sectionTitle("tutorial", "使用教程")
        groupedCardItems(
            keyPrefix = "tutorial",
            outerBottomPadding = 12.dp,
            items = listOf(
                CardItem("freeform") {
                    ArrowPreference(
                        title = "自由窗口",
                        summary = "小窗操作教程与动画演示",
                        onClick = onShowTutorial,
                    )
                },
            ),
        )

        sectionTitle("about", "其他")
        groupedCardItems(
            keyPrefix = "about",
            outerBottomPadding = 12.dp,
            items = listOf(
                CardItem("about") {
                    ArrowPreference(
                        title = "关于",
                        summary = "版本、项目与开源组件",
                        onClick = onShowAbout,
                    )
                },
            ),
        )
    }
}

private fun LazyListScope.sectionTitle(key: String, title: String) {
    item(key = "title:$key", contentType = "section_title") {
        SmallTitle(title)
    }
}

@Composable
private fun TogglePreference(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    SwitchPreference(title = title, checked = checked, onCheckedChange = onChange)
}

@Composable
private fun AdjustPreference(
    title: String,
    value: Int,
    range: IntRange,
    onChange: (Int) -> Unit,
) {
    SliderPreference(
        title = title,
        value = value.toFloat(),
        valueText = "$value%",
        valueRange = range.first.toFloat()..range.last.toFloat(),
        steps = range.last - range.first - 1,
        onValueChange = { onChange(it.roundToInt()) },
    )
}
