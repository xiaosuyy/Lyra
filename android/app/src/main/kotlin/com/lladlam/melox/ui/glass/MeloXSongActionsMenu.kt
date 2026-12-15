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
import androidx.compose.ui.text.font.FontWeight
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

/**
 * ## 行手势图谱（2026-12-15 设计审计 11：同一手势三种结果 → 全仓统一）
 *
 * 歌曲行（经典资料库 / 搜索 / Sonify 列表，含歌单详情）：
 * - 点按 = 播放；
 * - 行尾常驻可见的「更多」按钮 = 打开歌曲操作菜单（[MeloXSongActionsMenu]
 *   锚定小菜单，或直接进歌曲操作 sheet，视列表而定）；
 * - 长按 = 与「更多」按钮**同一个**操作菜单（不再有长按无反应或长按做别的事）；
 * - 左/右滑 = 露出快捷动作（下一首 / 加入队列 / 收藏 / 移除等），
 *   滑出后点按才执行；全滑触发的快捷动作不得是不可逆删除。
 *
 * 歌单行（经典 / Sonify / 在线，同一语义）：
 * - 点按 = 打开歌单；
 * - 左滑 = 露出「更多」，点开是**完整**歌单操作菜单（含重命名与删除）；
 * - 长按 = 直接打开**同一个**完整操作菜单（不是只重命名、不是直接删除）；
 * - 删除/取消订阅永远先过确认（宿主的确认弹窗），菜单里点「删除」只发起确认。
 *
 * 菜单形态只有一个原语：[MeloXGlassMenu]（锚定玻璃小窗 + press-slide）。
 * 歌曲菜单、歌单菜单、排序/选择菜单都走它；选中项 = 对勾 + 加粗，
 * 不只靠颜色。设置页的值选择器保留其 morph 展开（锚点即值胶囊本身），
 * 行样式与选中语义与本原语一致。
 */
data class MeloXGlassMenuItem(
    val label: String,
    val symbol: MeloXSymbol? = null,
    /** Icon tint; [Color.Unspecified] = theme primary (brand accent for checks). */
    val tint: Color = Color.Unspecified,
    val enabled: Boolean = true,
    /** Selected option: trailing checkmark + semibold label, not color alone. */
    val checked: Boolean = false,
    /** Destructive row: label and icon in [MeloXDestructiveRed]. */
    val destructive: Boolean = false,
    /** Keep the menu open after activation (submenu toggle, async subscribe…). */
    val keepOpen: Boolean = false,
    val onClick: () -> Unit,
)

data class MeloXSongActionMenuItem(
    val label: String,
    val symbol: MeloXSymbol,
    val tint: Color = Color.Unspecified,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

/**
 * The one anchored-menu primitive: a small glass panel anchored to its
 * parent layout (right-aligned, opens below when there is room, above
 * otherwise), labels wrap, overflow scrolls, press-and-slide selection.
 * Song actions, playlist actions and selection/sort menus all render
 * through here so there is exactly one menu shape in the app.
 */
@Composable
fun MeloXGlassMenu(
    expanded: Boolean,
    items: List<MeloXGlassMenuItem>,
    onDismissRequest: () -> Unit,
    opaque: Boolean = false,
    header: (@Composable () -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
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
    val currentItems by rememberUpdatedState(items)
    val currentDismiss by rememberUpdatedState(onDismissRequest)
    val shape = RoundedCornerShape(20.dp)
    val transformOrigin = remember { TransformOrigin(1f, 0f) }
    val textMeasurer = rememberTextMeasurer()
    val menuWidth = remember(items, density, textMeasurer) {
        val labelWidthPx = items.maxOfOrNull { item ->
            textMeasurer.measure(
                text = item.label,
                style = MeloXTypography.body,
                maxLines = 1,
                softWrap = false
            ).size.width
        } ?: 0
        val hasIcon = items.any { it.symbol != null }
        val hasCheck = items.any { it.checked }
        val horizontalPaddingPx = with(density) {
            (16.dp * 2 + (if (hasIcon) 20.dp + 12.dp else 0.dp) +
                (if (hasCheck) 20.dp + 12.dp else 0.dp)).roundToPx()
        }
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
                    .heightIn(max = 380.dp)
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
                header?.invoke()
                val slideState = rememberMeloXPressSlideMenuState()
                MeloXPressSlideMenu(
                    state = slideState,
                    onActivate = { index ->
                        currentItems.getOrNull(index)?.takeIf { it.enabled }?.let { item ->
                            if (!item.keepOpen) currentDismiss()
                            item.onClick()
                        }
                    },
                ) {
                    items.forEachIndexed { index, item ->
                        MeloXGlassMenuActionRow(
                            title = item.label,
                            modifier = Modifier.meloXPressSlideItem(slideState, index, item.enabled),
                            enabled = item.enabled,
                            showTopSeparator = index > 0,
                            titleColor = if (item.destructive) MeloXDestructiveRed else Color.Unspecified,
                            titleFontWeight = if (item.checked) FontWeight.SemiBold else null,
                            icon = item.symbol?.let { symbol ->
                                {
                                    MeloXSymbolIcon(
                                        symbol,
                                        Modifier.width(20.dp),
                                        when {
                                            item.destructive -> MeloXDestructiveRed
                                            item.tint == Color.Unspecified ->
                                                MaterialTheme.colorScheme.primary
                                            else -> item.tint
                                        },
                                        iconSize = 20.sp,
                                    )
                                }
                            },
                            trailing = if (item.checked) {
                                {
                                    MeloXSymbolIcon(
                                        MeloXSymbol.Check,
                                        Modifier.width(20.dp),
                                        MeloXBrandRed,
                                        iconSize = 17.sp,
                                    )
                                }
                            } else {
                                null
                            },
                        )
                    }
                }
                footer?.invoke()
            }
        }
    }
}

/**
 * 歌曲「更多」菜单：[MeloXGlassMenu] 的歌曲行预设（每行必带图标）。
 */
@Composable
fun MeloXSongActionsMenu(
    expanded: Boolean,
    actions: List<MeloXSongActionMenuItem>,
    onDismissRequest: () -> Unit,
    opaque: Boolean = false,
) {
    MeloXGlassMenu(
        expanded = expanded,
        items = actions.map { action ->
            MeloXGlassMenuItem(
                label = action.label,
                symbol = action.symbol,
                tint = action.tint,
                enabled = action.enabled,
                onClick = action.onClick,
            )
        },
        onDismissRequest = onDismissRequest,
        opaque = opaque,
    )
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
    titleColor: Color = Color.Unspecified,
    titleFontWeight: FontWeight? = null,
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
                        role = androidx.compose.ui.semantics.Role.Button,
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
            fontWeight = titleFontWeight,
            color = (if (titleColor == Color.Unspecified) {
                MaterialTheme.colorScheme.onSurface
            } else {
                titleColor
            }).copy(alpha = contentAlpha),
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