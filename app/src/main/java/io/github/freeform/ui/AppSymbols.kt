package io.github.freeform.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.Home
import androidx.compose.material.icons.twotone.RoomPreferences
import androidx.compose.material.icons.twotone.Settings
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Filter
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.icon.symbol.Link
import top.yukonga.miuix.kmp.icon.symbol.Next
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.Sort1
import top.yukonga.miuix.kmp.symbol.toImageVector

internal object AppSymbols {
    val Back by lazy { MiuixIcons.Symbol.Back.toImageVector(defaultSize = 28.dp) }
    val Close1 by lazy { MiuixIcons.Symbol.Close1.toImageVector(defaultSize = 28.dp) }
    val Filter by lazy { MiuixIcons.Symbol.Filter.toImageVector(defaultSize = 28.dp) }
    val HomeScreen = Icons.TwoTone.Home
    val Info by lazy { MiuixIcons.Symbol.Info.toImageVector(defaultSize = 28.dp) }
    val Link by lazy { MiuixIcons.Symbol.Link.toImageVector(defaultSize = 28.dp) }
    val Next by lazy { MiuixIcons.Symbol.Next.toImageVector(defaultSize = 28.dp) }
    val Refresh by lazy { MiuixIcons.Symbol.Refresh.toImageVector(defaultSize = 28.dp) }
    val Search by lazy { MiuixIcons.Symbol.Search.toImageVector(defaultSize = 28.dp) }
    val Settings = Icons.TwoTone.Settings
    val SmallWindow = Icons.TwoTone.RoomPreferences
    val Sort by lazy { MiuixIcons.Symbol.Sort1.toImageVector(defaultSize = 28.dp) }
}
