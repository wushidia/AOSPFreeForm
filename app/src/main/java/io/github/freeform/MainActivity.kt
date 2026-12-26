package io.github.freeform

import android.os.Bundle
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.freeform.ui.AboutPage
import io.github.freeform.ui.AppSymbols
import io.github.freeform.ui.AppsPage
import io.github.freeform.ui.HomePage
import io.github.freeform.ui.LocalAppDarkMode
import io.github.freeform.ui.LocalAppMonetEnabled
import io.github.freeform.ui.LocalBlurEnabled
import io.github.freeform.ui.LocalContainerSize
import io.github.freeform.ui.LocalPlatformDensity
import io.github.freeform.ui.LocalTopLayer
import io.github.freeform.ui.MishkaTheme
import io.github.freeform.ui.PageBackdropBox
import io.github.freeform.ui.SettingsPage
import io.github.freeform.ui.TopLayer
import io.github.freeform.ui.TopLayerHost
import io.github.freeform.ui.TutorialPage
import io.github.freeform.ui.TopLayerState
import io.github.freeform.ui.rememberBlurBackdrop
import io.github.libxposed.service.XposedService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.glass.GlassNavigationBar
import top.yukonga.miuix.kmp.glass.GlassNavigationItem
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PagerGestureNestedScrollConnection
import top.yukonga.miuix.kmp.utils.PagerInterceptionMode
import top.yukonga.miuix.kmp.utils.PagerNavigationSpringSpec
import top.yukonga.miuix.kmp.utils.pagerGestureOverride
import top.yukonga.miuix.kmp.utils.springAnimateToPage

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Keep the system splash until the first real preferences are composed.
        val decor = window.decorView
        val startup = ViewTreeObserver.OnPreDrawListener { false }
        decor.viewTreeObserver.addOnPreDrawListener(startup)
        setContent {
            val service by (application as FreeformApp).service.collectAsState()
            var waiting by remember { mutableStateOf(service == null) }
            if (waiting) {
                if (service == null) {
                    // An inactive module never receives onServiceBind.
                    LaunchedEffect(Unit) {
                        kotlinx.coroutines.delay(1000)
                        waiting = false
                    }
                    return@setContent
                }
                SideEffect { waiting = false }
            }
            DisposableEffect(Unit) {
                decor.viewTreeObserver.removeOnPreDrawListener(startup)
                onDispose { }
            }
            val dark = isSystemInDarkTheme()
            MishkaTheme(dark) {
                val prefs = remember(service) {
                    service?.getRemotePreferences(GROUP)
                        ?: getSharedPreferences(GROUP, MODE_PRIVATE)
                }
                var config by remember(prefs) { mutableStateOf(Config.load(prefs)) }
                DisposableEffect(prefs) {
                    val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { p, _ ->
                        config = Config.load(p)
                    }
                    prefs.registerOnSharedPreferenceChangeListener(listener)
                    onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
                }
                val density = LocalDensity.current
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    CompositionLocalProvider(
                        LocalAppDarkMode provides dark,
                        LocalAppMonetEnabled provides false,
                        LocalPlatformDensity provides density,
                        LocalContainerSize provides IntSize(constraints.maxWidth, constraints.maxHeight),
                        LocalBlurEnabled provides true,
                        LocalContentColor provides MiuixTheme.colorScheme.onBackground,
                    ) {
                        FreeformContent(
                            config = config,
                            service = service,
                            edit = {
                                config = it
                                it.save(prefs)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FreeformContent(config: Config, service: XposedService?, edit: (Config) -> Unit) {
    val topLayer = remember { TopLayerState() }
    Scaffold(containerColor = Color.Transparent, contentWindowInsets = WindowInsets(0)) {
        CompositionLocalProvider(LocalTopLayer provides topLayer) {
            Box(Modifier.fillMaxSize()) {
                PageBackdropBox(Modifier.fillMaxSize()) {
                    if (config.flyme) io.github.freeform.ui.FlymeModulePage(config, edit)
                    else MainPage(config, service, edit)
                }
                TopLayerHost(topLayer)
            }
        }
    }
}

@Composable
private fun MainPage(config: Config, service: XposedService?, edit: (Config) -> Unit) {
    val pagerState = rememberPagerState(pageCount = { 3 })
    val mainPagerState = rememberMainPagerState(pagerState)
    LaunchedEffect(pagerState.currentPage) { mainPagerState.syncPage() }
    var tutorialOpen by remember { mutableStateOf(false) }
    var aboutOpen by remember { mutableStateOf(false) }
    val uriHandler = LocalUriHandler.current
    BackHandler(mainPagerState.selectedPage != 0 && !tutorialOpen && !aboutOpen) {
        mainPagerState.animateToPage(0)
    }
    BackHandler(tutorialOpen) { tutorialOpen = false }
    BackHandler(aboutOpen) { aboutOpen = false }

    val navigationItems = remember {
        listOf(
            GlassNavigationItem(AppSymbols.HomeScreen, "首页", "首页"),
            GlassNavigationItem(AppSymbols.SmallWindow, "小窗应用", "小窗应用"),
            GlassNavigationItem(AppSymbols.Settings, "设置", "设置"),
        )
    }
    val bottomBarBackdrop = rememberBlurBackdrop()
    val pagerFlingBehavior = PagerDefaults.flingBehavior(
        state = pagerState,
        snapAnimationSpec = PagerNavigationSpringSpec,
    )

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        bottomBar = {
            GlassNavigationBar(
                items = navigationItems,
                selectedIndex = mainPagerState.selectedPage,
                onSelect = { mainPagerState.animateToPage(it) },
                backdrop = bottomBarBackdrop,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
            )
        },
    ) { padding ->
        HorizontalPager(
            modifier = Modifier
                .fillMaxSize()
                .then(if (bottomBarBackdrop != null) Modifier.layerBackdrop(bottomBarBackdrop) else Modifier)
                .pagerGestureOverride(
                    pagerState = pagerState,
                    flingBehavior = pagerFlingBehavior,
                    mode = PagerInterceptionMode.CrossAxis,
                ),
            state = pagerState,
            userScrollEnabled = false,
            pageNestedScrollConnection = PagerGestureNestedScrollConnection,
            verticalAlignment = Alignment.Top,
            flingBehavior = pagerFlingBehavior,
            overscrollEffect = null,
        ) { page ->
            when (page) {
                0 -> HomePage(config, service, { tutorialOpen = true }, padding.calculateBottomPadding())
                1 -> AppsPage(config, edit, padding.calculateBottomPadding())
                else -> SettingsPage(
                    config = config,
                    edit = edit,
                    onShowTutorial = { tutorialOpen = true },
                    onShowAbout = { aboutOpen = true },
                    bottomPadding = padding.calculateBottomPadding(),
                )
            }
        }
    }
    TopLayer {
        AnimatedVisibility(
            visible = tutorialOpen,
            modifier = Modifier.fillMaxSize(),
            enter = slideInHorizontally(
                animationSpec = spring(dampingRatio = .86f, stiffness = 380f),
            ) { it / 5 } + fadeIn(tween(180)),
            exit = slideOutHorizontally(tween(220)) { it / 4 } + fadeOut(tween(160)),
        ) {
            TutorialPage(onBack = { tutorialOpen = false })
        }
        AnimatedVisibility(
            visible = aboutOpen,
            modifier = Modifier.fillMaxSize(),
            enter = slideInHorizontally(
                animationSpec = spring(dampingRatio = .86f, stiffness = 380f),
            ) { it / 5 } + fadeIn(tween(180)),
            exit = slideOutHorizontally(tween(220)) { it / 4 } + fadeOut(tween(160)),
        ) {
            AboutPage(
                onBack = { aboutOpen = false },
                onOpenUrl = { uriHandler.openUri(it) },
            )
        }
    }
}

@Stable
private class MainPagerState(
    val pagerState: PagerState,
    private val coroutineScope: CoroutineScope,
) {
    var selectedPage by mutableIntStateOf(pagerState.currentPage)
        private set
    private var navJob: Job? = null
    private var isNavigating = false

    fun animateToPage(targetIndex: Int) {
        if (targetIndex == selectedPage) return
        navJob?.cancel()
        selectedPage = targetIndex
        isNavigating = true
        navJob = coroutineScope.launch {
            val myJob = coroutineContext.job
            try {
                pagerState.springAnimateToPage(targetIndex)
            } finally {
                if (navJob == myJob) {
                    isNavigating = false
                    if (pagerState.currentPage != targetIndex) selectedPage = pagerState.currentPage
                }
            }
        }
    }

    fun syncPage() {
        if (!isNavigating && selectedPage != pagerState.currentPage) selectedPage = pagerState.currentPage
    }
}

@Composable
private fun rememberMainPagerState(
    pagerState: PagerState,
    coroutineScope: CoroutineScope = rememberCoroutineScope(),
): MainPagerState = remember(pagerState, coroutineScope) {
    MainPagerState(pagerState, coroutineScope)
}
