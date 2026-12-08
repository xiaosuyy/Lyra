package com.lladlam.melox.ui.glass

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * iOS-style press-and-slide selection for anchored menus.
 *
 * A normal tap activates immediately. Holding still past the long-press
 * timeout "picks up" a glass highlight; sliding moves it between rows with a
 * spring, and releasing activates the row under the finger. Dragging straight
 * away (before the timeout) is left untouched so tall menus still scroll.
 */
@Stable
class MeloXPressSlideMenuState internal constructor() {
    private var container: LayoutCoordinates? = null
    private val rows = mutableStateMapOf<Int, RowRegistration>()

    var pressed by mutableStateOf(false)
        private set

    var activeIndex by mutableIntStateOf(-1)
        private set

    internal var activeRect by mutableStateOf(Rect.Zero)
        private set

    internal fun attachContainer(coords: LayoutCoordinates) {
        container = coords
    }

    internal fun register(index: Int, enabled: Boolean, coords: LayoutCoordinates) {
        rows[index] = RowRegistration(enabled, coords)
    }

    internal fun isEnabled(index: Int): Boolean = rows[index]?.enabled == true

    internal fun hitIndex(position: Offset): Int {
        for ((index, row) in rows) {
            if (!row.enabled) continue
            val rect = localRect(index) ?: continue
            if (rect.contains(position)) return index
        }
        return -1
    }

    internal fun begin(index: Int) {
        pressed = true
        setActive(index)
    }

    internal fun setActive(index: Int) {
        activeIndex = index
        if (index >= 0) localRect(index)?.let { activeRect = it }
    }

    internal fun end() {
        pressed = false
        activeIndex = -1
    }

    private fun localRect(index: Int): Rect? {
        val container = container ?: return null
        val row = rows[index] ?: return null
        if (!container.isAttached || !row.coords.isAttached) return null
        return container.localBoundingBoxOf(row.coords)
    }

    private class RowRegistration(val enabled: Boolean, val coords: LayoutCoordinates)
}

@Composable
fun rememberMeloXPressSlideMenuState(): MeloXPressSlideMenuState =
    remember { MeloXPressSlideMenuState() }

/** Registers a menu row with the press-slide engine. */
fun Modifier.meloXPressSlideItem(
    state: MeloXPressSlideMenuState,
    index: Int,
    enabled: Boolean = true,
): Modifier = onGloballyPositioned { state.register(index, enabled, it) }

@Composable
fun MeloXPressSlideMenu(
    state: MeloXPressSlideMenuState,
    onActivate: (Int) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val latestOnActivate by rememberUpdatedState(onActivate)
    Box(
        modifier = modifier
            .onGloballyPositioned { state.attachContainer(it) }
            .pointerInput(state) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val startIndex = state.hitIndex(down.position)
                    if (startIndex < 0) return@awaitEachGesture

                    // Watch phase: nothing is consumed, so a plain tap selects
                    // immediately and a straight drag keeps scrolling the menu.
                    val longPress = awaitLongPressOrCancellation(down.id)
                    if (longPress == null) {
                        val up = currentEvent.changes.firstOrNull { it.id == down.id }
                        if (up != null && !up.pressed) {
                            val index = state.hitIndex(up.position)
                            if (index >= 0 && state.isEnabled(index)) latestOnActivate(index)
                        }
                        return@awaitEachGesture
                    }

                    // Hold phase: the highlight is picked up and follows the
                    // finger, consuming movement so the menu does not scroll.
                    state.begin(startIndex)
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        change.consume()
                        val index = state.hitIndex(change.position)
                        if (change.pressed) {
                            if (index != state.activeIndex) state.setActive(index)
                        } else {
                            if (index >= 0 && state.isEnabled(index)) latestOnActivate(index)
                            break
                        }
                    }
                    state.end()
                }
            },
    ) {
        // Rows must stack vertically; a bare Box would overlap every child.
        Column {
            content()
        }
        PressSlideHighlight(state)
    }
}

@Composable
private fun PressSlideHighlight(state: MeloXPressSlideMenuState) {
    val density = LocalDensity.current
    val spec = spring<Float>(
        dampingRatio = 0.82f,
        stiffness = Spring.StiffnessMediumLow,
    )
    val left by animateFloatAsState(state.activeRect.left, spec, label = "slideLeft")
    val top by animateFloatAsState(state.activeRect.top, spec, label = "slideTop")
    val width by animateFloatAsState(state.activeRect.width, spec, label = "slideWidth")
    val height by animateFloatAsState(state.activeRect.height, spec, label = "slideHeight")
    val visible = state.pressed && state.activeIndex >= 0
    val alpha by animateFloatAsState(if (visible) 1f else 0f, tween(90), label = "slideAlpha")
    if (alpha <= 0.001f || width <= 0f || height <= 0f) return

    val shape = RoundedCornerShape(12.dp)
    val base = MaterialTheme.colorScheme.onSurface
    Box(
        Modifier
            .offset { IntOffset(left.roundToInt(), top.roundToInt()) }
            .size(
                with(density) { width.toDp() },
                with(density) { height.toDp() },
            )
            .background(base.copy(alpha = 0.10f * alpha), shape)
            .border(0.6.dp, base.copy(alpha = 0.18f * alpha), shape),
    )
}
