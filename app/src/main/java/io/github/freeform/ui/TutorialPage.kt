package io.github.freeform.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.RawRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieCompositionSpec
import com.airbnb.lottie.compose.LottieConstants
import com.airbnb.lottie.compose.rememberLottieComposition
import io.github.freeform.OPEN
import io.github.freeform.R
import io.github.freeform.SYSTEM_UI
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

private data class TutorialEntry(
    @RawRes val animation: Int,
    @DrawableRes val thumbnail: Int,
    val title: String,
    val summary: String,
)

private val tutorials = listOf(
    TutorialEntry(
        R.raw.freeform_tutorial_notification_phone,
        R.drawable.freeform_tutorial_notification,
        "悬浮通知打开小窗",
        "按住通知底部操作杆下拉",
    ),
    TutorialEntry(
        R.raw.freeform_tutorial_resize_phone,
        R.drawable.freeform_tutorial_resize,
        "缩放窗口",
        "拖拽窗口角落缩小或放大窗口",
    ),
    TutorialEntry(
        R.raw.freeform_tutorial_move_and_close_phone,
        R.drawable.freeform_tutorial_move_close,
        "移动和关闭小窗",
        "拖拽窗口顶部可移动小窗，点击窗口顶部唤出控制器关闭小窗",
    ),
    TutorialEntry(
        R.raw.freeform_tutorial_drag_phone,
        R.drawable.freeform_tutorial_drag,
        "拖拽小窗变分屏、全屏",
        "拖拽窗口到特定位置来改变形态",
    ),
    TutorialEntry(
        R.raw.freeform_tutorial_sidehide_phone,
        R.drawable.freeform_tutorial_sidehide,
        "窗口贴边收起",
        "窗口收缩为边缘图标，随时点击唤出",
    ),
    TutorialEntry(
        R.raw.freeform_tutorial_slide_phone,
        R.drawable.freeform_tutorial_slide,
        "应用缩小为迷你小窗",
        "按住窗口底部上滑至屏幕顶部，本功能仅在使用全面屏手势时生效",
    ),
)

@Composable
fun TutorialPage(onBack: () -> Unit) {
    var showingDetail by remember { mutableStateOf(false) }
    var selectedIndex by remember { mutableIntStateOf(0) }
    val scrollBehavior = MiuixScrollBehavior()
    val backdrop = rememberBlurBackdrop()
    BackHandler(showingDetail) { showingDetail = false }

    Scaffold(
        topBar = {
            BlurredBar(backdrop = backdrop, blurActive = backdrop != null) {
                AdaptiveTopAppBar(
                    title = if (showingDetail) "" else "使用教程",
                    scrollBehavior = scrollBehavior,
                    navigationIcon = {
                        TopBarIconButton(
                            onClick = { if (showingDetail) showingDetail = false else onBack() },
                            glassIcon = AppSymbols.Back,
                            contentDescription = "返回",
                        )
                    },
                )
            }
        },
    ) { innerPadding ->
        AnimatedContent(
            targetState = showingDetail,
            modifier = Modifier
                .fillMaxSize()
                .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier),
            transitionSpec = {
                if (targetState) {
                    slideInHorizontally(tween(260)) { it / 4 } + fadeIn(tween(180)) togetherWith
                        slideOutHorizontally(tween(260)) { -it / 4 } + fadeOut(tween(150))
                } else {
                    slideInHorizontally(tween(260)) { -it / 4 } + fadeIn(tween(180)) togetherWith
                        slideOutHorizontally(tween(260)) { it / 4 } + fadeOut(tween(150))
                }
            },
            label = "tutorialDetail",
        ) { detail ->
            if (!detail) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .horizontalCutoutPadding()
                        .scrollEndHaptic()
                        .overScrollVertical(scrollBehavior)
                        .nestedScroll(scrollBehavior.nestedScrollConnection),
                    contentPadding = PaddingValues(
                        top = innerPadding.calculateTopPadding() + 12.dp,
                        bottom = innerPadding.calculateBottomPadding(),
                    ),
                ) {
                    item(key = "main_animation") {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            TutorialAnimation(
                                animation = R.raw.freeform_video_phone,
                                modifier = Modifier.width(134.dp).height(264.dp),
                            )
                            Text(
                                text = "呼出侧边应用栏，点击应用打开小窗",
                                modifier = Modifier.padding(top = 8.dp),
                                fontSize = 16.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                    item(key = "tutorial_title") { SmallTitle("小窗操作教程") }
                    itemsIndexed(tutorials, key = { _, tutorial -> tutorial.animation }) { index, tutorial ->
                        Card(
                            modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp),
                            onClick = {
                                selectedIndex = index
                                showingDetail = true
                            },
                            showIndication = true,
                            pressFeedbackType = PressFeedbackType.Tilt,
                        ) {
                            BasicComponent(
                                title = tutorial.title,
                                summary = tutorial.summary,
                                startAction = {
                                    Image(
                                        painter = painterResource(tutorial.thumbnail),
                                        contentDescription = null,
                                        modifier = Modifier.width(52.dp).height(112.dp).padding(vertical = 8.dp),
                                    )
                                },
                                endActions = {
                                    Icon(
                                        imageVector = AppSymbols.Next,
                                        contentDescription = null,
                                        modifier = Modifier.size(22.dp),
                                        tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
                                    )
                                },
                            )
                        }
                    }
                    item(key = "broadcast_title") { SmallTitle("外部广播呼出小窗") }
                    item(key = "broadcast") {
                        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                            SelectionContainer {
                                Text(
                                    text = "启用模块并解锁手机后，其他应用可向 $SYSTEM_UI 发送动作为 $OPEN 的广播。发送方无需 Root 或系统权限。\n\n" +
                                        "添加名为 package 的字符串参数，值为目标应用的包名。以下 Shell 命令以系统设置为例。\n\n" +
                                        "am broadcast -a $OPEN -p $SYSTEM_UI --es package com.android.settings\n\n" +
                                        "将 com.android.settings 换成目标应用的包名。若该应用已有小窗，会恢复并置顶。",
                                    modifier = Modifier.padding(16.dp),
                                    fontSize = 14.sp,
                                    lineHeight = 22.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            }
                        }
                    }
                    item { Spacer(Modifier.height(24.dp).navigationBarsPadding()) }
                }
            } else {
                TutorialDetailPager(
                    initialPage = selectedIndex,
                    topPadding = innerPadding.calculateTopPadding(),
                    bottomPadding = innerPadding.calculateBottomPadding(),
                    scrollBehavior = scrollBehavior,
                    onPageChange = { selectedIndex = it },
                )
            }
        }
    }
}

@Composable
private fun TutorialDetailPager(
    initialPage: Int,
    topPadding: androidx.compose.ui.unit.Dp,
    bottomPadding: androidx.compose.ui.unit.Dp,
    scrollBehavior: top.yukonga.miuix.kmp.basic.ScrollBehavior,
    onPageChange: (Int) -> Unit,
) {
    val pagerState = rememberPagerState(initialPage = initialPage, pageCount = { tutorials.size })
    val selectedDotColor = if (LocalAppDarkMode.current) Color.White else Color.Black
    val unselectedDotColor = selectedDotColor.copy(alpha = .2f)
    LaunchedEffect(pagerState.settledPage) {
        onPageChange(pagerState.settledPage)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            val entry = tutorials[page]
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .horizontalCutoutPadding()
                    .scrollEndHaptic()
                    .overScrollVertical(scrollBehavior)
                    .nestedScroll(scrollBehavior.nestedScrollConnection),
                contentPadding = PaddingValues(
                    top = topPadding + 20.dp,
                    bottom = bottomPadding + 48.dp,
                ),
            ) {
                item(key = "detail_text") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = entry.title,
                            fontSize = 28.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = entry.summary,
                            modifier = Modifier.padding(top = 6.dp),
                            fontSize = 17.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                item(key = "tutorial_player") {
                    TutorialAnimation(
                        animation = entry.animation,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(610.dp)
                            .padding(horizontal = 24.dp, vertical = 24.dp),
                    )
                }
            }
        }
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            repeat(tutorials.size) { index ->
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(
                            if (index == pagerState.currentPage) {
                                selectedDotColor
                            } else {
                                unselectedDotColor
                            },
                        ),
                )
            }
        }
    }
}

@Composable
private fun TutorialAnimation(@RawRes animation: Int, modifier: Modifier = Modifier) {
    val composition by rememberLottieComposition(LottieCompositionSpec.RawRes(animation))
    LottieAnimation(
        composition = composition,
        modifier = modifier,
        iterations = LottieConstants.IterateForever,
        contentScale = ContentScale.Fit,
    )
}
