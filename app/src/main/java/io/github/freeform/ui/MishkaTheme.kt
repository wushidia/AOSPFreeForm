package io.github.freeform.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeColorSpec
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.theme.ThemePaletteStyle

val LocalAppDarkMode = staticCompositionLocalOf { false }
val LocalAppMonetEnabled = staticCompositionLocalOf { false }
val LocalPlatformDensity = staticCompositionLocalOf<Density?> { null }
val LocalContainerSize = staticCompositionLocalOf<IntSize?> { null }

@Composable
fun MishkaTheme(isDark: Boolean, content: @Composable () -> Unit) {
    val controller = remember(isDark) {
        ThemeController(
            colorSchemeMode = if (isDark) ColorSchemeMode.Dark else ColorSchemeMode.Light,
            colorSpec = ThemeColorSpec.Spec2025,
            paletteStyle = ThemePaletteStyle.TonalSpot,
        )
    }
    MiuixTheme(controller = controller, content = content)
}

enum class RunState { Running, Stopped }

object StatusColors {
    @Composable
    @ReadOnlyComposable
    fun runState(state: RunState): Color = when (state) {
        RunState.Running -> if (LocalAppDarkMode.current) Color(0xFF81C784) else Color(0xFF4CAF50)
        RunState.Stopped -> if (LocalAppDarkMode.current) Color(0xFFEF9A9A) else Color(0xFFE53935)
    }

    @Composable
    @ReadOnlyComposable
    fun runStateContainer(state: RunState): Color = when (state) {
        RunState.Running -> if (LocalAppDarkMode.current) Color(0xFF1A3825) else Color(0xFFDFFAE4)
        RunState.Stopped -> if (LocalAppDarkMode.current) Color(0xFF3A2020) else Color(0xFFFDE8E8)
    }
}
