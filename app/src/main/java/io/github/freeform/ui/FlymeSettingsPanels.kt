package io.github.freeform.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import io.github.freeform.FlymeAlphabetIndex
import io.github.freeform.flymeAlphabet
import androidx.compose.ui.graphics.toArgb
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.compose.ui.viewinterop.AndroidView
import io.github.freeform.Config
import io.github.freeform.R
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text

@Composable
internal fun FlymeTopBar(title: String, back: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(64.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(52.dp).clickable(onClick = back), contentAlignment = Alignment.Center) {
            Image(painterResource(R.drawable.mz_titlebar_ic_back_state_drawable), "返回")
        }
        Text(title, fontSize = 20.sp, fontWeight = FontWeight.Medium,
            color = colorResource(R.color.fd_sys_color_on_surface_default), modifier = Modifier.padding(start = 6.dp))
    }
}

@Composable
internal fun FlymeScenes(config: Config, edit: (Config) -> Unit, back: () -> Unit) {
    val muted = colorResource(R.color.fd_sys_color_on_surface_variant_default)
    var choosingMode by remember { mutableStateOf(false) }
    val mode = if (config.separateNotification) 1 else 0
    if (choosingMode) FlymeChoiceDialog(
        title = FOREGROUND_NOTIFICATION,
        items = notificationModes,
        selectedIndex = mode,
        dismiss = { choosingMode = false },
        onSelect = { edit(config.copy(separateNotification = it == 1)) },
    )
    Column(Modifier.fillMaxSize().background(colorResource(R.color.fd_sys_color_surface_default)).systemBarsPadding()) {
        FlymeTopBar("轻量打开", back)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Text("选择使用小窗打开的场景", color = muted, fontSize = 13.sp,
                modifier = Modifier.padding(bottom = 16.dp))
            val choices = listOf(
                Triple("竖屏打开通知", R.drawable.lightweight_open_vertical_notification, config.flymePortraitNotification),
                Triple("横屏打开通知", R.drawable.lightweight_open_horizontal_notification, config.flymeLandscapeNotification),
                Triple("分享时使用小窗", R.drawable.lightweight_open_share_to, config.openShare),
                Triple("登录时使用小窗", R.drawable.lightweight_open_jump_to_other, config.openLogin),
            )
            choices.chunked(2).forEachIndexed { y, pair ->
                Row(Modifier.padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    pair.forEachIndexed { x, (label, icon, checked) ->
                        Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                            .background(colorResource(R.color.fd_sys_color_surface_container_lowest_default))
                            .clickable {
                                edit(when (y * 2 + x) {
                                    0 -> config.copy(flymePortraitNotification = !checked)
                                    1 -> config.copy(flymeLandscapeNotification = !checked)
                                    2 -> config.copy(openShare = !checked)
                                    else -> config.copy(openLogin = !checked)
                                })
                            }.padding(top = 15.dp, bottom = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Image(painterResource(icon), null, Modifier.size(60.dp, 108.dp))
                            Text(label, fontSize = 13.sp, color = colorResource(R.color.fd_sys_color_on_surface_default),
                                modifier = Modifier.padding(top = 9.dp, bottom = 11.dp))
                            AndroidView(factory = { context ->
                                android.widget.ImageView(context).apply {
                                    setImageResource(R.drawable.mz_btn_check_multiple_state_drawable)
                                }
                            }, modifier = Modifier.size(24.dp), update = { view ->
                                view.setImageState(if (checked) intArrayOf(android.R.attr.state_checked) else intArrayOf(), true)
                            })
                        }
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(colorResource(R.color.fd_sys_color_surface_container_lowest_default))
                    .clickable { choosingMode = true }.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(FOREGROUND_NOTIFICATION, fontSize = 17.sp, fontWeight = FontWeight.Medium,
                        color = colorResource(R.color.fd_sys_color_on_surface_default))
                    Text(config.notificationSummary, color = muted, fontSize = 14.sp)
                }
                Text(notificationModes[mode], color = muted, fontSize = 14.sp)
                Image(painterResource(R.drawable.mz_preference_dropdown), null)
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun MenuIcon(menu: FlymeMenu, app: MenuEntry, selected: Boolean, onClick: () -> Unit) {
    val image = key(menu, app) {
        produceState(menu.icons.get(app.pkg)) {
            if (value == null) value = menu.icon(app)
        }
    }
    Column(Modifier.fillMaxWidth().height(91.dp).clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(66.dp, 60.dp), contentAlignment = Alignment.Center) {
            image.value?.let { Image(it, null, Modifier.size(48.dp)) }
            Image(painterResource(if (selected) R.drawable.app_launcher_item_remove_icon else R.drawable.app_launcher_item_add_icon),
                if (selected) "移除" else "添加", Modifier.size(17.dp).align(Alignment.TopEnd))
        }
        Text(app.label, fontSize = 12.sp, color = colorResource(R.color.fd_sys_color_on_surface_default),
            maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun FlymeMenuPage(menu: FlymeMenu?, config: Config, edit: (Config) -> Unit, back: () -> Unit) {
    if (menu == null) {
        Column(Modifier.fillMaxSize().background(colorResource(R.color.fd_sys_color_surface_bright_default)).systemBarsPadding()) {
            FlymeTopBar("菜单管理", back)
        }
        return
    }
    val entries = menu.entries
    val actions = menu.actions
    var functions by remember { mutableStateOf(false) }
    val selected = remember(menu, config.flymeApps) { config.flymeApps.mapNotNull(menu.byPkg::get) }
    val groups = remember(entries, config.flymeApps, functions) {
        (if (functions) actions else entries).filterNot { it.pkg in config.flymeApps }.groupBy { it.section }.toSortedMap(compareBy { flymeAlphabet.indexOf(it) })
    }
    val positions = remember(groups) {
        var pos = 2
        groups.mapValues { (_, apps) -> pos.also { pos += 1 + (apps.size + 3) / 4 } }
    }
    val muted = colorResource(R.color.fd_sys_color_on_surface_variant_default)
    val state = rememberLazyListState()
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().background(colorResource(R.color.fd_sys_color_surface_bright_default)).systemBarsPadding()) {
        FlymeTopBar("菜单管理", back)
        Box(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), state = state) {
                item {
                    Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("已添加", color = muted, fontSize = 14.sp, modifier = Modifier.weight(1f))
                        Text("长按拖动图标以排序", color = muted, fontSize = 13.sp)
                    }
                    BoxWithConstraints(Modifier.fillMaxWidth().heightIn(min = 92.dp)) {
                        val cell = maxWidth / 4
                        if (selected.isEmpty()) Text("点击下方图标添加应用", color = muted, fontSize = 14.sp, modifier = Modifier.align(Alignment.Center))
                        selected.forEachIndexed { index, app -> key(app.pkg) {
                            var delta by remember { mutableStateOf(Offset.Zero) }
                            Box(Modifier.offset(cell * (index % 4), 92.dp * (index / 4)).width(cell)
                                .zIndex(if (delta != Offset.Zero) 1f else 0f)
                                .graphicsLayer {
                                    translationX = delta.x; translationY = delta.y
                                    scaleX = if (delta != Offset.Zero) 1.1f else 1f; scaleY = scaleX
                                }.pointerInput(config.flymeApps, cell) {
                                    detectDragGesturesAfterLongPress(onDragCancel = { delta = Offset.Zero }, onDragEnd = {
                                        val column = ((index % 4) + .5f + delta.x / size.width).toInt().coerceIn(0, 3)
                                        val line = ((index / 4) + .5f + delta.y / 92.dp.toPx()).toInt().coerceAtLeast(0)
                                        val to = (line * 4 + column).coerceAtMost(selected.lastIndex)
                                        val order = config.flymeApps.toMutableList()
                                        val target = order.indexOf(selected[to].pkg)
                                        order.remove(app.pkg); order.add(target, app.pkg)
                                        delta = Offset.Zero
                                        edit(config.copy(flymeApps = order))
                                    }) { change, distance -> change.consume(); delta += distance }
                                }) { MenuIcon(menu, app, true) { edit(config.copy(flymeApps = config.flymeApps - app.pkg)) } }
                        } }
                        Spacer(Modifier.height(92.dp * ((selected.size + 3) / 4)))
                    }
                    Spacer(Modifier.padding(vertical = 18.dp).fillMaxWidth().height(1.dp).background(muted.copy(alpha = .1f)))
                }
                stickyHeader {
                    Row(Modifier.fillMaxWidth().background(colorResource(R.color.fd_sys_color_surface_bright_default))
                        .height(54.dp).padding(horizontal = 42.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        listOf("应用", "功能").forEachIndexed { i, title ->
                            val active = functions == (i == 1)
                            Box(Modifier.weight(1f).height(39.dp).background(colorResource(if (active) R.color.fd_sys_color_primary_blue
                                else R.color.fd_sys_color_surface_default), RoundedCornerShape(22.dp)).clickable {
                                    functions = i == 1
                                    scope.launch { state.scrollToItem(0) }
                                }, contentAlignment = Alignment.Center) {
                                Text(title, fontSize = 13.sp, color = if (active) androidx.compose.ui.graphics.Color.White
                                    else colorResource(R.color.fd_sys_color_on_surface_default))
                            }
                        }
                    }
                }
                if (functions && actions.isEmpty()) item {
                    Text("未安装微信或支付宝", fontSize = 14.sp, color = muted, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp))
                }
                groups.forEach { (letter, apps) ->
                    item { Text(letter, color = muted, fontSize = 14.sp, modifier = Modifier.padding(start = 4.dp, top = 18.dp, bottom = 14.dp)) }
                    items(apps.chunked(4)) { line ->
                        Row(Modifier.fillMaxWidth().padding(bottom = 17.dp)) {
                            for (app in line) key(app.pkg) {
                                Box(Modifier.weight(1f)) { MenuIcon(menu, app, false) { edit(config.copy(flymeApps = config.flymeApps + app.pkg)) } }
                            }
                            repeat(4 - line.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
            if (!functions) {
                val blue = colorResource(R.color.fd_sys_color_primary_blue)
                AndroidView(
                    modifier = Modifier.align(Alignment.CenterEnd).width(24.dp).fillMaxHeight(.78f),
                    factory = { FlymeAlphabetIndex(it, muted.toArgb(), blue.toArgb()) },
                    update = { rail ->
                        rail.jump = { letter ->
                            val target = if (letter == "★") 0 else positions[letter]
                            if (target != null) scope.launch { state.scrollToItem(target) }
                        }
                    },
                )
            }
        }
    }
}

@Composable
internal fun FlymeChoiceDialog(
    title: String,
    items: List<String>,
    selectedIndex: Int,
    dismiss: () -> Unit,
    onSelect: (Int) -> Unit,
) {
    val ink = colorResource(R.color.fd_sys_color_on_surface_default)
    val blue = colorResource(R.color.fd_sys_color_primary_blue)
    androidx.compose.ui.window.Dialog(
        onDismissRequest = dismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val window = (androidx.compose.ui.platform.LocalView.current.parent as androidx.compose.ui.window.DialogWindowProvider).window
        SideEffect {
            window.setGravity(android.view.Gravity.BOTTOM)
            window.setDimAmount(.10f)
        }
        Column(Modifier.padding(18.dp).widthIn(max = 480.dp)
            .fillMaxWidth().background(colorResource(R.color.fd_sys_color_surface_container_lowest_default), RoundedCornerShape(16.dp))) {
            Text(title, fontSize = 19.sp, fontWeight = FontWeight.Medium, color = ink, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 36.dp, bottom = 24.dp))
            var selected by remember { mutableIntStateOf(selectedIndex) }
            LaunchedEffect(selected) {
                if (selected != selectedIndex) {
                    kotlinx.coroutines.delay(200) // finish the single-choice check stroke
                    dismiss()
                    onSelect(selected)
                }
            }
            items.forEachIndexed { index, name ->
                AndroidView(
                    modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                    factory = { ctx ->
                        val row = android.view.View.inflate(ctx, R.layout.mz_select_dialog_singlechoice, null)
                            as android.widget.CheckedTextView
                        row.text = name
                        row.isChecked = selected == index
                        row.jumpDrawablesToCurrentState()
                        row.setOnClickListener {
                            if (index == selectedIndex) dismiss() else selected = index
                        }
                        row
                    },
                    update = { it.isChecked = selected == index },
                )
            }
            Spacer(Modifier.height(12.dp))
            Spacer(Modifier.padding(horizontal = 24.dp).fillMaxWidth().height(.5.dp)
                .background(colorResource(R.color.fd_sys_color_surface_container_low_default)))
            Text("取消", fontSize = 16.sp, color = blue, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().clickable(onClick = dismiss).padding(vertical = 18.dp))
        }
    }
}
