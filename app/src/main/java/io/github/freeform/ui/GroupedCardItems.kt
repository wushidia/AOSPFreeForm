package io.github.freeform.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun CardSegment(
    isFirst: Boolean,
    isLast: Boolean,
    modifier: Modifier = Modifier,
    color: Color = MiuixTheme.colorScheme.surfaceContainer,
    contentColor: Color = MiuixTheme.colorScheme.onSurfaceContainer,
    cornerRadius: Dp = 16.dp,
    outerTopPadding: Dp = 0.dp,
    outerBottomPadding: Dp = 0.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val topCorner = if (isFirst) cornerRadius else 0.dp
    val bottomCorner = if (isLast) cornerRadius else 0.dp
    val seamBleed = if (!isLast) {
        Modifier.drawBehind {
            val top = (size.height - 2f).coerceAtLeast(0f)
            drawRect(color, Offset(0f, top), Size(size.width, size.height - top + 2f))
        }
    } else {
        Modifier
    }
    val surface = if (isFirst || isLast) {
        Modifier.squircleSurface(color, topCorner, topCorner, bottomCorner, bottomCorner)
    } else {
        Modifier.background(color)
    }
    CompositionLocalProvider(LocalContentColor provides contentColor) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .padding(top = outerTopPadding, bottom = outerBottomPadding)
                .then(seamBleed)
                .then(surface),
            content = content,
        )
    }
}

class CardItem(
    val key: String,
    val content: @Composable ColumnScope.() -> Unit,
)

fun LazyListScope.groupedCardItems(
    keyPrefix: String,
    items: List<CardItem>,
    outerTopPadding: Dp = 0.dp,
    outerBottomPadding: Dp = 6.dp,
) {
    items.forEachIndexed { index, cardItem ->
        item(key = "$keyPrefix:${cardItem.key}", contentType = "card_row") {
            CardSegment(
                isFirst = index == 0,
                isLast = index == items.lastIndex,
                outerTopPadding = if (index == 0) outerTopPadding else 0.dp,
                outerBottomPadding = if (index == items.lastIndex) outerBottomPadding else 0.dp,
                content = cardItem.content,
            )
        }
    }
}
