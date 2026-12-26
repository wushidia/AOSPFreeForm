package io.github.freeform.ui

import androidx.compose.ui.res.colorResource
import io.github.freeform.R
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.pager.PagerState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text

private data class FlymeLesson(val asset: String, val title: String, val description: String)
private val flymeLessons = listOf(
    FlymeLesson("gesture_open_window", "边角手势打开小窗", "从屏幕底部边角向内滑动，可展开应用列表，点击应用以小窗方式打开"),
    FlymeLesson("normal_window", "轻量小窗", "通过手势快速用小窗打开应用，点击小窗外部区域快速关闭，即用即走，方便快捷"),
    FlymeLesson("normal_switch_float_window", "小窗变迷你小窗", "从小窗底部控制器处快速上滑，可将小窗变为迷你小窗"),
    FlymeLesson("normal_switch_full_window", "小窗变全屏", "从小窗底部控制器处快速下滑，可将小窗变为全屏"),
    FlymeLesson("normal_window_hide", "小窗贴边", "从小窗底部控制器，快速向屏幕两侧滑动可将其贴边隐藏"),
    FlymeLesson("close_normal_window", "关闭轻量小窗", "点击轻量小窗以外的区域可关闭小窗"),
    FlymeLesson("float_window", "迷你小窗", "最小化窗体，方便操作背景应用，同时小窗应用继续运行"),
    FlymeLesson("float_switch_normal_window", "迷你小窗变小窗", "单击迷你小窗可变为小窗"),
    FlymeLesson("float_switch_full_window", "迷你小窗变全屏", "双击迷你小窗可变为全屏"),
    FlymeLesson("float_window_hide", "迷你小窗贴边", "拖动迷你小窗至屏幕两侧边缘，可将其贴边隐藏"),
    FlymeLesson("close_float_window", "关闭迷你小窗", "拖动迷你小窗至屏幕顶部或底部边缘，可将其关闭"),
    FlymeLesson("swipe_up_open_float_window", "上滑打开迷你小窗", "系统设置为手势导航时，将应用从屏幕底部向上滑动至顶部可打开迷你小窗"),
)

private val lessons = flymeLessons.associateBy { it.asset }
// SystemUITools DemoPreference.realData uses the gesture clip with the light-window caption.
private val demos = listOf(lessons.getValue("normal_window").copy(asset = "gesture_open_window"), lessons.getValue("float_window"))
private val chapters = listOf(
    "打开小窗" to listOf("gesture_open_window", "swipe_up_open_float_window"),
    "形态变换" to listOf("normal_switch_float_window", "normal_switch_full_window", "float_switch_full_window", "float_switch_normal_window", "float_window_hide", "normal_window_hide"),
    "关闭小窗" to listOf("close_normal_window", "close_float_window"),
).map { (title, entries) -> title to entries.map(lessons::getValue) }

@Composable
private fun FlymeSlides(items: List<FlymeLesson>, pager: PagerState, compact: Boolean, night: Boolean,
                        modifier: Modifier, indicatorStart: Int = 0, indicatorCount: Int = items.size) {
    val ink = colorResource(R.color.fd_sys_color_on_surface_default)
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        HorizontalPager(pager, Modifier.fillMaxWidth().weight(1f)) { index ->
            val item = items[index % items.size]
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(if (compact) 32.dp else 80.dp))
                FlymeDemo(item.asset, night, index == pager.currentPage, Modifier.fillMaxWidth().weight(1f))
                Spacer(Modifier.height(28.dp))
                Text(item.title, color = ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Text(item.description, color = colorResource(R.color.fd_sys_color_on_surface_variant_default), fontSize = 14.sp, lineHeight = 19.sp,
                    textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 28.dp).heightIn(min = 38.dp))
            }
        }
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            repeat(indicatorCount) { i ->
                Spacer(Modifier.size(6.dp).background(if (pager.currentPage % items.size == indicatorStart + i) Color(0xff89898e) else Color(0xffd2d2d2), CircleShape))
            }
        }
    }
}

@Composable
internal fun FlymeDemo(night: Boolean, learn: (Int) -> Unit) {
    val pager = rememberPagerState(initialPage = demos.size) { demos.size * 3 }
    var touching by remember { mutableStateOf(false) }
    LaunchedEffect(touching, pager.settledPage) {
        if (!touching) {
            val page = pager.settledPage
            if (page !in demos.size until demos.size * 2) {
                pager.scrollToPage(demos.size + page % demos.size)
            } else {
                delay(6000)
                pager.animateScrollToPage(page + 1)
            }
        }
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        FlymeSlides(demos, pager, true, night, Modifier.fillMaxWidth().height(402.dp).pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                touching = true
                do { val event = awaitPointerEvent() } while (event.changes.any { it.pressed })
                touching = false
            }
        })
        Spacer(Modifier.height(20.dp))
        Box(Modifier.size(108.dp, 26.dp).background(colorResource(R.color.fd_sys_color_primary_container_blue), CircleShape)
            .clickable { learn(pager.currentPage % demos.size) }, contentAlignment = Alignment.Center) {
            Text("学习小窗操作", color = colorResource(R.color.fd_sys_color_primary_blue), fontSize = 13.sp)
        }
        Spacer(Modifier.height(44.dp))
    }
}

@Composable
fun FlymeTutorialPage(initialPage: Int, onBack: () -> Unit) {
    val night = androidx.compose.foundation.isSystemInDarkTheme()
    val ink = colorResource(R.color.fd_sys_color_on_surface_default)
    val pages = remember { chapters.flatMap { it.second } }
    val starts = remember { chapters.runningFold(0) { offset, chapter -> offset + chapter.second.size } }
    val pager = rememberPagerState(initialPage = initialPage) { pages.size }
    val chapter = starts.indexOfLast { it <= pager.currentPage }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().background(colorResource(R.color.fd_sys_color_surface_bright_default)).systemBarsPadding()) {
        FlymeTopBar("小窗操作", onBack)
        Row(Modifier.fillMaxWidth().height(55.dp).padding(horizontal = 15.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            chapters.forEachIndexed { i, (title, _) ->
                val selected = i == chapter
                Box(Modifier.weight(1f).height(39.dp).background(if (selected) colorResource(R.color.fd_sys_color_primary_blue) else if (night) Color(0xff292929) else Color(0xfff5f5f5), CircleShape)
                    .clickable { scope.launch { pager.animateScrollToPage(starts[i]) } }, contentAlignment = Alignment.Center) {
                    Text(title, color = if (selected) Color.White else ink, fontSize = 13.sp)
                }
            }
        }
        key(night) {
            FlymeSlides(pages, pager, false, night, Modifier.fillMaxWidth().weight(1f), starts[chapter], chapters[chapter].second.size)
        }
        Spacer(Modifier.height(33.dp))
    }
}
