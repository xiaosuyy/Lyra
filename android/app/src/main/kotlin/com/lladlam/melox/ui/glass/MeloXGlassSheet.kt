package com.lladlam.melox.ui.glass

import android.os.Build
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.kyant.backdrop.backdrops.emptyBackdrop
import com.lladlam.melox.ui.animation.meloXPanelEnter
import com.lladlam.melox.ui.animation.meloXPanelExit
import com.lladlam.melox.ui.theme.isMeloXDarkTheme
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Nesting depth of glass overlays (dialog/sheet) at this point in the tree. */
val LocalMeloXOverlayDepth = compositionLocalOf { 0 }

/**
 * Scrim alpha for an overlay at [depth]. The first overlay dims the page by
 * 0.42; a nested one only adds 0.18 so two stacked scrims land near 0.52
 * total instead of compounding to ~0.66 and burying the panel underneath.
 */
internal fun meloXOverlayScrimAlpha(depth: Int): Float = if (depth <= 0) 0.42f else 0.18f

/**
 * Floating iOS 26-style Action Sheet / Context Menu surface.
 *
 * The scrim, bottom spacing, grabber and material treatment intentionally live
 * here so every action surface has the same native-component silhouette.
 */
@Composable
fun MeloXGlassSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    /** When false, scrim tap, back press and drag-to-dismiss are all ignored. */
    dismissible: Boolean = true,
    /** While busy (e.g. a save is in flight) dismissal is blocked like [dismissible]=false. */
    busy: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val visibility = remember { MutableTransitionState(false) }
    LaunchedEffect(visible) {
        visibility.targetState = visible
    }
    val canDismiss = dismissible && !busy
    val currentCanDismiss by rememberUpdatedState(canDismiss)
    val requestDismiss = { if (currentCanDismiss) onDismiss() }
    val overlayDepth = LocalMeloXOverlayDepth.current
    val dark = isMeloXDarkTheme()
    // ⚠ 必须用门控判定，不能用 `LocalMeloXBackdrop.current != null`：后者在「无硬件加速」
    //   时仍为 true ⇒ 会选半透明 tint 但一次玻璃都不画 ⇒ 模态下内容叠在
    //   页面上不可读（正是下面注释要避免的那种情况）。
    val hasBackdrop = meloXGlassAvailable()
    // Reference recipe for every surface that opens over the page: the no-WebGL
    // fallback of liquidglass.onemorethink.dev is an 86% fill (white on light,
    // black on dark) over a 16px frost with a hairline rim. 86% is what keeps
    // stacked second/third-level sheets from reading the page through them.
    val sheetTint = if (hasBackdrop) Color.Transparent else Color.Unspecified
    val sheetSurface = when {
        hasBackdrop && dark -> Color.Black.copy(alpha = 0.86f)
        hasBackdrop -> Color.White.copy(alpha = 0.86f)
        dark -> Color.Black
        else -> Color.White
    }
    if (visibility.currentState || visibility.targetState) {
        Dialog(
            onDismissRequest = requestDismiss,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
                dismissOnBackPress = canDismiss,
                // The full-screen scrim below owns outside taps.
                dismissOnClickOutside = false,
            ),
        ) {
            ConfigureEdgeToEdgeDialogWindow()
            val scope = rememberCoroutineScope()
            val dragOffset = remember { Animatable(0f) }
            var sheetHeight by remember { mutableIntStateOf(0) }
            val density = LocalDensity.current
            val flingVelocity = with(density) { 800.dp.toPx() }
            val currentOnDismiss by rememberUpdatedState(onDismiss)
            LaunchedEffect(visible) { if (visible) dragOffset.snapTo(0f) }

            // Snap back when released early; dismiss once dragged past ~30% of
            // the panel or flicked downwards.
            val settle: (Float) -> Unit = { velocityY ->
                if (!dragOffset.isRunning && dragOffset.value > 0f) {
                    val dismiss = currentCanDismiss &&
                        (velocityY > flingVelocity || dragOffset.value > sheetHeight * 0.30f)
                    scope.launch {
                        if (dismiss) {
                            dragOffset.animateTo(
                                targetValue = sheetHeight.toFloat().coerceAtLeast(1f),
                                animationSpec = tween(180, easing = FastOutLinearInEasing),
                            )
                            currentOnDismiss()
                        } else {
                            dragOffset.animateTo(0f, spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow))
                        }
                    }
                }
            }

            // Bodies scroll with verticalScroll; at the top the leftover
            // downward delta arrives here instead of turning into overscroll,
            // which is what moves the whole sheet down.
            val nestedScrollConnection = object : NestedScrollConnection {
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    if (source != NestedScrollSource.UserInput || dragOffset.isRunning) return Offset.Zero
                    if (available.y == 0f) return Offset.Zero
                    if (available.y > 0f) {
                        val next = dragOffset.value + available.y
                        if (next <= 0f) return Offset.Zero
                        scope.launch { dragOffset.snapTo(next) }
                        return Offset(0f, available.y)
                    }
                    if (dragOffset.value <= 0f) return Offset.Zero
                    val next = (dragOffset.value + available.y).coerceAtLeast(0f)
                    scope.launch { dragOffset.snapTo(next) }
                    return Offset(0f, available.y)
                }

                override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                    settle(available.y)
                    return Velocity.Zero
                }
            }

            AnimatedVisibility(
                visibleState = visibility,
                enter = meloXPanelEnter(initialScale = 0.97f),
                exit = meloXPanelExit(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        // 0.18 read as "the page is still there". 0.42 + the 86%
                        // panel is the same coverage the centered dialog uses;
                        // nested sheets dim less (see meloXOverlayScrimAlpha).
                        .background(Color.Black.copy(alpha = meloXOverlayScrimAlpha(overlayDepth)))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = requestDismiss,
                        )
                        ,
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    // A standard bottom sheet: full width, flush with the bottom
                    // edge, rounded only at the top. The navigation-bar inset is
                    // padding inside the panel so the glass still reaches the
                    // screen bottom behind the system bar.
                    Column(
                        modifier = modifier
                            // Cap the width so tablets / landscape do not stretch
                            // the sheet edge to edge; phones stay full width.
                            .widthIn(max = 560.dp)
                            .fillMaxWidth()
                            .onSizeChanged { sheetHeight = it.height }
                            .offset { IntOffset(0, dragOffset.value.roundToInt()) }
                            .meloXGlassSurface(
                                shape = MeloXShapes.sheet,
                                material = MeloXGlassMaterial.Regular,
                                tint = sheetTint,
                                surfaceColor = sheetSurface,
                                spec = MeloXFrostedGlassSpec,
                            )
                            // The glass surface does not clip children; scrolling
                            // sheet bodies would otherwise paint over the corners.
                            .clip(MeloXShapes.sheet)
                            .border(0.5.dp, meloXGlassPopupRimColor(), MeloXShapes.sheet)
                            .navigationBarsPadding()
                            .imePadding()
                            .nestedScroll(nestedScrollConnection)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {},
                            ),
                    ) {
                        CompositionLocalProvider(LocalMeloXOverlayDepth provides overlayDepth + 1) {
                        SheetGrabber(
                            onDrag = { delta ->
                                val next = (dragOffset.value + delta).coerceAtLeast(0f)
                                scope.launch { dragOffset.snapTo(next) }
                            },
                            onDragStopped = settle,
                        )
                        content()
                        }
                    }
                }
            }
        }
    }
}

/** Centered iOS 26-style overlay for compact pickers and confirmation panels. */
@Composable
fun MeloXGlassDialog(
    visible: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    /**
     * The glass panel is capped to this fraction of the safe drawing height
     * (0.92 by default) so tall bodies scroll inside instead of pushing the
     * action row off screen. Pass null only for a panel that must size to
     * its content without any cap.
     */
    maxHeightFraction: Float? = 0.92f,
    /** When false, scrim tap and back press do not dismiss (e.g. legal consent). */
    dismissible: Boolean = true,
    /** While busy (e.g. a save is in flight) dismissal is blocked like [dismissible]=false. */
    busy: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val visibility = remember { MutableTransitionState(false) }
    LaunchedEffect(visible) {
        visibility.targetState = visible
    }
    val canDismiss = dismissible && !busy
    val currentCanDismiss by rememberUpdatedState(canDismiss)
    val requestDismiss = { if (currentCanDismiss) onDismiss() }
    val overlayDepth = LocalMeloXOverlayDepth.current
    val dark = isMeloXDarkTheme()
    // ⚠ 必须用门控判定，不能用 `LocalMeloXBackdrop.current != null`：后者在「无硬件加速」
    //   时仍为 true ⇒ 会选半透明 tint 但一次玻璃都不画 ⇒ 模态下内容叠在
    //   页面上不可读（正是下面注释要避免的那种情况）。
    val hasBackdrop = meloXGlassAvailable()
    // Same 86% fallback fill as sheets/menus.
    val dialogTint = if (hasBackdrop) Color.Transparent else Color.Unspecified
    val dialogSurface = when {
        hasBackdrop && dark -> Color.Black.copy(alpha = 0.86f)
        hasBackdrop -> Color.White.copy(alpha = 0.86f)
        dark -> Color.Black
        else -> Color.White
    }
    // 弹窗是模态层：把内容子树的背板切成空背板，玻璃控件就取样不到弹窗背后的页面，
    // 否则它们会退化成「页面内容的镜头折射窗口」（音质弹窗的「设置」直接折射出播放页
    // 的封面/歌词）。面板本身是实色 surface，仍走上面那一份取样，观感不变。
    val dialogBackdrop = emptyBackdrop()
    if (visibility.currentState || visibility.targetState) {
        Dialog(
            onDismissRequest = requestDismiss,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
                dismissOnBackPress = canDismiss,
                // The full-screen scrim below owns outside taps.
                dismissOnClickOutside = false,
            ),
        ) {
            ConfigureEdgeToEdgeDialogWindow()
            AnimatedVisibility(
                visibleState = visibility,
                enter = meloXPanelEnter(),
                exit = meloXPanelExit(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        // ⚠ 2026-09-26 由 0.22 提到 0.42：原值在浅色主题下只压掉 78% 亮度，
                        //   当面板正下方是**亮色专辑封面 / 亮色歌词底**（播放页音质弹窗最典型的
                        //   组合）时，剩下的 22% 在部分屏幕上仍读成「透过去看见后面」；
                        //   0.42f 相当于把亮度压到 58%，实测跨 CJK 字体 / 屏厂 / 亮度下都不再
                        //   出现「设置」按钮字面「飘在播放页上」的读法。
                        .background(Color.Black.copy(alpha = meloXOverlayScrimAlpha(overlayDepth)))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = requestDismiss,
                        ),
                ) {
                    // Keep every dialog inside the status/navigation safe area and
                    // leave a small visual margin on short screens.
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .safeDrawingPadding()
                            .imePadding()
                            .padding(horizontal = 28.dp, vertical = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            modifier = modifier
                                .fillMaxWidth()
                                .widthIn(max = 360.dp)
                                .then(
                                    if (maxHeightFraction != null) {
                                        Modifier.heightIn(
                                            max = maxHeight *
                                                maxHeightFraction.coerceIn(0.1f, 1f),
                                        )
                                    } else {
                                        Modifier
                                    },
                                )
                                .meloXGlassSurface(
                                    shape = RoundedCornerShape(28.dp),
                                    material = MeloXGlassMaterial.Regular,
                                    tint = dialogTint,
                                    surfaceColor = dialogSurface,
                                    spec = MeloXFrostedGlassSpec,
                                )
                                // Clip scrolling bodies to the panel corners.
                                .clip(RoundedCornerShape(28.dp))
                                .border(0.5.dp, meloXGlassPopupRimColor(), RoundedCornerShape(28.dp))
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = {},
                                )
                                .padding(horizontal = 18.dp, vertical = 18.dp),
                            content = {
                                // ⚠ 只包住 content，不能包住 Column：面板的实色 surface 挂在
                                //   Column 的 modifier 上，那份取样必须保留；这里只切断内容子树。
                                CompositionLocalProvider(
                                    LocalMeloXBackdrop provides dialogBackdrop,
                                    LocalMeloXOverlayDepth provides overlayDepth + 1,
                                ) {
                                    content()
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Compose dialogs keep their own dim and window frame; stacked sheets inherit
 * a second dim from the platform and leave the status-bar strip untouched on
 * some ROMs. Zero the platform dim (the scrim above is ours) and let the
 * window lay out edge to edge so every level covers the full screen.
 */
@Composable
private fun ConfigureEdgeToEdgeDialogWindow() {
    val view = LocalView.current
    LaunchedEffect(view) {
        val window = (view.parent as? DialogWindowProvider)?.window ?: return@LaunchedEffect
        window.setDimAmount(0f)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val attributes = window.attributes
            attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = attributes
        }
        window.setLayout(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
        )
    }
}

@Composable
private fun SheetGrabber(onDrag: (Float) -> Unit, onDragStopped: (Float) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(26.dp)
            .draggable(
                state = rememberDraggableState(onDrag),
                orientation = Orientation.Vertical,
                onDragStopped = { velocity -> onDragStopped(velocity) },
            ),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(width = 36.dp, height = 4.dp)
                .background(
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.28f),
                    shape = RoundedCornerShape(999.dp),
                ),
        )
    }
}

/**
 * Checkbox-style glass control for one-time confirmations inside dialogs
 * (consent / acknowledgement / "also clear X" options). A toggle switch
 * implies a persistent setting that takes effect immediately; a one-shot
 * choice that only arms the dialog's confirm button reads as a checkbox.
 * The whole row is tappable.
 */
@Composable
fun MeloXGlassCheckboxRow(
    text: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .semantics {
                role = Role.Checkbox
                toggleableState = ToggleableState(checked)
                if (!enabled) disabled()
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                role = Role.Checkbox,
            ) { onCheckedChange(!checked) }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(RoundedCornerShape(7.dp))
                .then(
                    if (checked) {
                        Modifier.background(MaterialTheme.colorScheme.primary)
                    } else {
                        Modifier.border(
                            1.5.dp,
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f),
                            RoundedCornerShape(7.dp),
                        )
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                MeloXSymbolIcon(
                    MeloXSymbol.Check,
                    Modifier.size(15.dp),
                    MaterialTheme.colorScheme.onPrimary,
                )
            }
        }
        Text(
            text,
            modifier = Modifier.weight(1f),
            fontSize = 14.sp,
            lineHeight = 20.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 0.88f else 0.45f),
        )
    }
}
