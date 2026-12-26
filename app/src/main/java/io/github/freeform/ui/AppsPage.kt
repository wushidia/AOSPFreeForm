package io.github.freeform.ui

import android.app.BroadcastOptions
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import io.github.freeform.APP_LIST
import io.github.freeform.Config
import io.github.freeform.SYSTEM_UI
import io.github.freeform.launcherIcon
import java.text.Collator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.DropdownDefaults
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.InputField
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.popup.OverlayDropdownPopup
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

private enum class AppSort { Relevance, Name, PackageName, InstallTime, UpdateTime }

private data class LauncherApp(
    val pkg: String,
    val label: String,
    val system: Boolean,
    val firstInstallTime: Long,
    val lastUpdateTime: Long,
)

@Composable
fun AppsPage(
    config: Config,
    edit: (Config) -> Unit,
    bottomPadding: Dp,
) {
    val context = LocalContext.current
    val scrollBehavior = MiuixScrollBehavior()
    val appBarConnection = rememberPullRefreshAppBarConnection(scrollBehavior)
    val backdrop = rememberBlurBackdrop()
    val listState = rememberLazyListState()
    val listPrefs = remember { context.getSharedPreferences("app_list", Context.MODE_PRIVATE) }
    var entries by remember { mutableStateOf<List<LauncherApp>?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var searchExpanded by remember { mutableStateOf(false) }
    var sortOpen by remember { mutableStateOf(false) }
    var sortHeld by remember { mutableStateOf(false) }
    var filterOpen by remember { mutableStateOf(false) }
    var filterHeld by remember { mutableStateOf(false) }
    var showSystem by remember { mutableStateOf(listPrefs.getBoolean("show_system", false)) }
    var sort by remember {
        mutableStateOf(AppSort.entries[listPrefs.getInt("sort", 0).coerceIn(AppSort.entries.indices)])
    }
    var reversed by remember { mutableStateOf(listPrefs.getBoolean("reversed", false)) }
    val touched = remember { mutableStateSetOf<String>() }
    val collator = remember { Collator.getInstance() }

    fun request() {
        if (refreshing) return
        refreshing = true
        context.requestApps {
            entries = it
            Handler(Looper.getMainLooper()).postDelayed({ refreshing = false }, 450)
        }
    }

    LaunchedEffect(Unit) {
        context.requestApps { entries = it }
    }
    LaunchedEffect(query, showSystem, sort, reversed) {
        if (listState.layoutInfo.totalItemsCount > 0) listState.scrollToItem(0)
    }

    val apps = remember(entries, config.apps, query, showSystem, sort, reversed, touched.size, collator) {
        val comparator = when (sort) {
            AppSort.Name -> compareBy<LauncherApp, String>(collator) { it.label }
            AppSort.PackageName -> compareBy { it.pkg }
            AppSort.InstallTime -> compareByDescending<LauncherApp> { it.firstInstallTime }
                .thenBy(collator) { it.label }
            AppSort.UpdateTime -> compareByDescending<LauncherApp> { it.lastUpdateTime }
                .thenBy(collator) { it.label }
            AppSort.Relevance -> compareBy(collator) { it.label }
        }
        entries.orEmpty()
            .asSequence()
            .filter { it.label.contains(query, true) || it.pkg.contains(query, true) }
            .filter { showSystem || !it.system || it.pkg in config.apps || it.pkg in touched }
            .sortedWith(comparator)
            .toList()
            .let { if (reversed) it.reversed() else it }
            .let { sorted -> sorted.partition { it.pkg in config.apps }.let { it.first + it.second } }
    }

    Scaffold(
        topBar = {
            BlurredBar(backdrop = backdrop, blurActive = backdrop != null) {
                AdaptiveTopAppBar(
                    title = "小窗应用",
                    scrollBehavior = scrollBehavior,
                    actions = {
                        Row {
                            Box {
                                IconButton(
                                    onClick = {
                                        sortHeld = true
                                        sortOpen = true
                                    },
                                    holdDownState = sortHeld,
                                ) {
                                    Icon(
                                        imageVector = AppSymbols.Sort,
                                        contentDescription = "排序",
                                        modifier = Modifier.size(26.dp),
                                        tint = if (sort != AppSort.Relevance || reversed) {
                                            MiuixTheme.colorScheme.primary
                                        } else {
                                            MiuixTheme.colorScheme.onSurface
                                        },
                                    )
                                }
                                OverlayDropdownPopup(
                                    entries = listOf(
                                        DropdownEntry(
                                            AppSort.entries.map { option ->
                                                DropdownItem(
                                                    text = when (option) {
                                                        AppSort.Relevance -> "按选择排序"
                                                        AppSort.Name -> "按名称"
                                                        AppSort.PackageName -> "按包名"
                                                        AppSort.InstallTime -> "按安装时间"
                                                        AppSort.UpdateTime -> "按更新时间"
                                                    },
                                                    selected = sort == option,
                                                    onClick = {
                                                        sort = option
                                                        listPrefs.edit().putInt("sort", option.ordinal).apply()
                                                    },
                                                )
                                            },
                                        ),
                                        DropdownEntry(
                                            listOf(
                                                DropdownItem(
                                                    text = "反向排序",
                                                    selected = reversed,
                                                    onClick = {
                                                        reversed = !reversed
                                                        listPrefs.edit().putBoolean("reversed", reversed).apply()
                                                    },
                                                ),
                                            ),
                                        ),
                                    ),
                                    show = sortOpen,
                                    onDismiss = { sortOpen = false },
                                    onDismissFinished = { sortHeld = false },
                                    maxHeight = null,
                                    dropdownColors = DropdownDefaults.dropdownColors(),
                                    renderInRootScaffold = false,
                                    collapseOnSelection = true,
                                )
                            }
                            Spacer(Modifier.size(8.dp))
                            Box {
                                IconButton(
                                    onClick = {
                                        filterHeld = true
                                        filterOpen = true
                                    },
                                    holdDownState = filterHeld,
                                ) {
                                    Icon(
                                        imageVector = AppSymbols.Filter,
                                        contentDescription = "过滤应用",
                                        modifier = Modifier.size(26.dp),
                                        tint = if (showSystem) {
                                            MiuixTheme.colorScheme.primary
                                        } else {
                                            MiuixTheme.colorScheme.onSurface
                                        },
                                    )
                                }
                                OverlayDropdownPopup(
                                    entry = DropdownEntry(
                                        listOf(
                                            DropdownItem(
                                                text = "显示系统应用",
                                                selected = showSystem,
                                                onClick = {
                                                    showSystem = !showSystem
                                                    listPrefs.edit().putBoolean("show_system", showSystem).apply()
                                                },
                                            ),
                                        ),
                                    ),
                                    show = filterOpen,
                                    onDismiss = { filterOpen = false },
                                    onDismissFinished = { filterHeld = false },
                                    maxHeight = null,
                                    dropdownColors = DropdownDefaults.dropdownColors(),
                                    renderInRootScaffold = false,
                                )
                            }
                        }
                    },
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding()),
        ) {
            InputField(
                query = query,
                onQueryChange = { query = it },
                onSearch = {},
                expanded = searchExpanded,
                onExpandedChange = { searchExpanded = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
                label = "",
            )
            PullToRefresh(
                isRefreshing = refreshing,
                onRefresh = { request() },
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(top = 6.dp),
                refreshTexts = listOf("下拉刷新", "松开刷新", "正在刷新…", "刷新成功"),
                onPullProgress = { scrollBehavior.state.overscrollOffset = 0f },
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier)
                        .horizontalCutoutPadding()
                        .scrollEndHaptic()
                        .nestedScroll(appBarConnection),
                    overscrollEffect = null,
                    contentPadding = PaddingValues(bottom = bottomPadding),
                ) {
                    if (entries == null) {
                        item(key = "loading") {
                            Box(Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) {
                                InfiniteProgressIndicator()
                            }
                        }
                    } else {
                        items(apps, key = { it.pkg }, contentType = { "app" }) { app ->
                            AppItem(
                                app = app,
                                checked = app.pkg in config.apps,
                                onToggle = {
                                    touched += app.pkg
                                    edit(
                                        config.copy(
                                            apps = if (app.pkg in config.apps) config.apps - app.pkg else config.apps + app.pkg,
                                        ),
                                    )
                                },
                            )
                        }
                        item { Spacer(Modifier.height(24.dp).navigationBarsPadding()) }
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberPullRefreshAppBarConnection(scrollBehavior: ScrollBehavior): NestedScrollConnection {
    val connection = scrollBehavior.nestedScrollConnection
    return remember(connection) {
        object : NestedScrollConnection by connection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (
                    source == NestedScrollSource.UserInput &&
                    available.y > 0f &&
                    scrollBehavior.state.heightOffset == 0f
                ) {
                    return Offset.Zero
                }
                return connection.onPreScroll(available, source)
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 0f) return Offset.Zero
                return connection.onPostScroll(consumed, available, source)
            }
        }
    }
}

@Composable
private fun AppItem(app: LauncherApp, checked: Boolean, onToggle: () -> Unit) {
    Card(
        modifier = Modifier
            .padding(horizontal = 12.dp)
            .padding(bottom = 12.dp),
    ) {
        BasicComponent(
            title = app.label,
            summary = app.pkg,
            startAction = { AppIcon(app.pkg) },
            endActions = {
                Checkbox(
                    state = if (checked) ToggleableState.On else ToggleableState.Off,
                    onClick = onToggle,
                )
            },
            onClick = onToggle,
        )
    }
}

@Composable
private fun AppIcon(pkg: String) {
    val context = LocalContext.current
    val icon by produceState<ImageBitmap?>(null, pkg) {
        value = withContext(Dispatchers.IO) {
            context.packageManager.getApplicationIcon(pkg).launcherIcon().toBitmap(112, 112).asImageBitmap()
        }
    }
    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
        icon?.let { Image(it, contentDescription = null, modifier = Modifier.size(48.dp)) }
    }
}

private fun Context.requestApps(receive: (List<LauncherApp>) -> Unit) {
    val callback = object : ResultReceiver(Handler(Looper.getMainLooper())) {
        override fun onReceiveResult(code: Int, data: Bundle) {
            val packages = data.getStringArray("packages")!!
            val labels = data.getStringArray("labels")!!
            val systems = data.getBooleanArray("system")!!
            val installed = data.getLongArray("installed")!!
            val updated = data.getLongArray("updated")!!
            receive(
                packages.indices.map {
                    LauncherApp(packages[it], labels[it], systems[it], installed[it], updated[it])
                },
            )
        }
    }
    val intent = Intent(APP_LIST).setPackage(SYSTEM_UI).putExtra("result", callback)
    sendBroadcast(
        intent,
        null,
        BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle(),
    )
}
