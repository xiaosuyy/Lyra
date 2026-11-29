package com.lladlam.melox.ui.glass

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties

data class MeloXSongActionMenuItem(
    val label: String,
    val symbol: MeloXSymbol,
    val tint: Color = Color.Unspecified,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

/**
 * 歌曲「更多」统一菜单（对齐 Lyra 的 SongActionsMenu）：
 * 锚定在触发按钮旁的小窗，右对齐并优先向下展开，标签完整换行、溢出可滚动。
 */
@Composable
fun MeloXSongActionsMenu(
    expanded: Boolean,
    actions: List<MeloXSongActionMenuItem>,
    onDismissRequest: () -> Unit,
    opaque: Boolean = false,
) {
    val transitionState = remember { MutableTransitionState(false) }
    transitionState.targetState = expanded
    if (!transitionState.currentState && !transitionState.targetState && transitionState.isIdle) {
        return
    }

    val density = LocalDensity.current
    val gapPx = with(density) { 6.dp.roundToPx() }
    val marginPx = with(density) { 10.dp.roundToPx() }
    val positionProvider = remember(gapPx, marginPx) {
        AnchoredMenuPositionProvider(gapPx = gapPx, marginPx = marginPx)
    }

    val scrollState = rememberScrollState()
    val currentActions by rememberUpdatedState(actions)
    val currentDismiss by rememberUpdatedState(onDismissRequest)
    val shape = RoundedCornerShape(20.dp)
    val transformOrigin = remember { TransformOrigin(1f, 0f) }
    val textMeasurer = rememberTextMeasurer()
    val menuWidth = remember(actions, density, textMeasurer) {
        val labelWidthPx = actions.maxOfOrNull { item ->
            textMeasurer.measure(
                text = item.label,
                style = MeloXTypography.body,
                maxLines = 1,
                softWrap = false
            ).size.width
        } ?: 0
        val horizontalPaddingPx = with(density) { (16.dp * 2 + 20.dp + 14.dp).roundToPx() }
        with(density) {
            (labelWidthPx + horizontalPaddingPx).toDp().coerceIn(176.dp, 288.dp)
        }
    }

    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(
            focusable = true,
            dismissOnClickOutside = true,
            dismissOnBackPress = true,
            usePlatformDefaultWidth = false
        )
    ) {
        AnimatedVisibility(
            visibleState = transitionState,
            enter = fadeIn(animationSpec = tween(durationMillis = 140)) +
                scaleIn(
                    animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                    initialScale = 0.9f,
                    transformOrigin = transformOrigin
                ),
            exit = fadeOut(animationSpec = tween(durationMillis = 90)) +
                scaleOut(
                    animationSpec = tween(durationMillis = 120, easing = FastOutSlowInEasing),
                    targetScale = 0.94f,
                    transformOrigin = transformOrigin
                )
        ) {
            Surface(
                modifier = Modifier
                    .width(menuWidth)
                    .heightIn(max = 360.dp),
                shape = shape,
                color = if (opaque) {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.84f)
                },
                contentColor = MaterialTheme.colorScheme.onSurface,
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
                border = BorderStroke(
                    width = 0.5.dp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f)
                )
            ) {
                Column(
                    Modifier
                        .verticalScroll(scrollState)
                ) {
                    actions.forEachIndexed { index, item ->
                        MeloXIosListRow(
                            title = item.label,
                            leading = {
                                MeloXSymbolIcon(
                                    item.symbol,
                                    Modifier.width(20.dp),
                                    if (item.tint == Color.Unspecified) MaterialTheme.colorScheme.primary else item.tint,
                                    iconSize = 20.sp,
                                )
                            },
                            showTopSeparator = index > 0,
                            onClick = if (item.enabled) {
                                {
                                    currentDismiss()
                                    item.onClick()
                                }
                            } else null,
                        )
                    }
                }
            }
        }
    }
}

private class AnchoredMenuPositionProvider(
    private val gapPx: Int,
    private val marginPx: Int
) : PopupPositionProvider {

    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize
    ): IntOffset {
        val maxX = (windowSize.width - popupContentSize.width - marginPx)
            .coerceAtLeast(marginPx)
        val x = (anchorBounds.right - popupContentSize.width).coerceIn(marginPx, maxX)

        val maxY = (windowSize.height - popupContentSize.height - marginPx)
            .coerceAtLeast(marginPx)
        val below = anchorBounds.bottom + gapPx
        val above = anchorBounds.top - gapPx - popupContentSize.height
        val y = when {
            below <= maxY -> below
            above >= marginPx -> above
            else -> below.coerceIn(marginPx, maxY)
        }
        return IntOffset(x, y)
    }
}