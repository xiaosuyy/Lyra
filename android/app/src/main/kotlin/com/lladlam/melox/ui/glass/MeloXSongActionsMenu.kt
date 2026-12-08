package com.lladlam.melox.ui.glass

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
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
        val horizontalPaddingPx = with(density) { (16.dp * 2 + 20.dp + 12.dp).roundToPx() }
        with(density) {
            (labelWidthPx + horizontalPaddingPx).toDp().coerceIn(96.dp, 288.dp)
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
            Column(
                modifier = Modifier
                    .width(menuWidth)
                    .heightIn(max = 360.dp)
                    .meloXGlassSurface(
                        shape = shape,
                        material = MeloXGlassMaterial.Regular,
                        tint = Color.Transparent,
                        surfaceColor = if (opaque) {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        } else {
                            meloXGlassMenuSurfaceColor()
                        },
                        spec = MeloXFrostedGlassSpec,
                    )
                    .clip(shape)
                    .border(0.5.dp, meloXGlassPopupRimColor(), shape)
                    .verticalScroll(scrollState),
            ) {
                val slideState = rememberMeloXPressSlideMenuState()
                MeloXPressSlideMenu(
                    state = slideState,
                    onActivate = { index ->
                        currentActions.getOrNull(index)?.takeIf { it.enabled }?.let { item ->
                            currentDismiss()
                            item.onClick()
                        }
                    },
                ) {
                    actions.forEachIndexed { index, item ->
                        MeloXGlassMenuActionRow(
                            title = item.label,
                            modifier = Modifier.meloXPressSlideItem(slideState, index, item.enabled),
                            enabled = item.enabled,
                            showTopSeparator = index > 0,
                            icon = {
                                MeloXSymbolIcon(
                                    item.symbol,
                                    Modifier.width(20.dp),
                                    if (item.tint == Color.Unspecified) MaterialTheme.colorScheme.primary else item.tint,
                                    iconSize = 20.sp,
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Row for anchored "more" menus. Leading glyph, then the label immediately
 * after it (left-aligned) so short options do not trail a dead gap; a trailing
 * slot (checkmark) stays pinned to the panel's right edge.
 */
@Composable
internal fun MeloXGlassMenuActionRow(
    title: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    showTopSeparator: Boolean = false,
    onClick: (() -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val contentAlpha = if (enabled) 1f else 0.38f
    val separatorColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .drawBehind {
                if (showTopSeparator) {
                    drawLine(
                        color = separatorColor,
                        start = Offset(16.dp.toPx(), 0f),
                        end = Offset(size.width - 16.dp.toPx(), 0f),
                        strokeWidth = 1.dp.toPx(),
                    )
                }
            }
            .then(
                if (onClick != null && enabled) {
                    Modifier.clickable(
                        interactionSource = null,
                        indication = null,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                }
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            icon()
            Spacer(Modifier.width(12.dp))
        }
        Text(
            text = title,
            style = MeloXTypography.body.inheritAmbientFamily(),
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha),
            textAlign = TextAlign.Start,
            modifier = Modifier.weight(1f),
        )
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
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