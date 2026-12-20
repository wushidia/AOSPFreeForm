package io.github.freeform.ui

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset

val LocalHorizontalCutoutSides = staticCompositionLocalOf { WindowInsetsSides.Horizontal }

@Composable
fun rememberIsWideScreen(): Boolean {
    val containerSize = LocalContainerSize.current ?: LocalWindowInfo.current.containerSize
    val density = LocalPlatformDensity.current ?: LocalDensity.current
    return with(density) { containerSize.width.toDp() >= 600.dp }
}

@Composable
fun Modifier.sidebarStartInset(): Modifier {
    val startInset = LocalTopBarStartInset.current
    return layout { measurable, constraints ->
        val insetPx = startInset().roundToPx().coerceIn(0, constraints.maxWidth)
        if (insetPx == 0) {
            val placeable = measurable.measure(constraints)
            layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
        } else {
            val placeable = measurable.measure(constraints.offset(horizontal = -insetPx))
            layout(placeable.width + insetPx, placeable.height) {
                placeable.placeRelative(insetPx, 0)
            }
        }
    }
}

@Composable
fun Modifier.horizontalCutoutPadding(applySidebarInset: Boolean = true): Modifier = this
    .windowInsetsPadding(
        WindowInsets.displayCutout.union(WindowInsets.navigationBars).only(LocalHorizontalCutoutSides.current),
    )
    .then(if (applySidebarInset) Modifier.sidebarStartInset() else Modifier)
