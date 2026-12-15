package com.lladlam.melox.ui.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Button tiers for dialog actions. Exactly one hierarchy per dialog:
 * [Plain] is the quiet way out (cancel), [BorderedProminent] is the primary
 * action (filled accent), [Destructive] is an irreversible action (filled
 * red). All tiers share the same 48dp height so a cancel/confirm pair never
 * mismatches.
 */
enum class MeloXDialogButtonTier {
    Plain,
    BorderedProminent,
    Destructive,
}

@Composable
fun MeloXDialogButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tier: MeloXDialogButtonTier = MeloXDialogButtonTier.Plain,
    enabled: Boolean = true,
    /** Shows a progress spinner next to the label and blocks taps. */
    busy: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val clickable = enabled && !busy
    val container = when (tier) {
        MeloXDialogButtonTier.Plain -> Color.Transparent
        MeloXDialogButtonTier.BorderedProminent -> MeloXBrandRed
        MeloXDialogButtonTier.Destructive -> MeloXDestructiveRed
    }
    val contentColor = when (tier) {
        MeloXDialogButtonTier.Plain -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f)
        MeloXDialogButtonTier.BorderedProminent -> Color.White
        MeloXDialogButtonTier.Destructive -> Color.White
    }
    Box(
        modifier = modifier
            .height(48.dp)
            .alpha(if (enabled || busy) 1f else 0.38f)
            .clip(MeloXShapes.capsule)
            .background(
                if (pressed && clickable && tier == MeloXDialogButtonTier.Plain) {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                } else {
                    container
                },
            )
            .then(
                if (pressed && clickable && tier != MeloXDialogButtonTier.Plain) {
                    Modifier.background(Color.Black.copy(alpha = 0.12f))
                } else {
                    Modifier
                },
            )
            .semantics {
                role = Role.Button
                if (!clickable) disabled()
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = clickable,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = contentColor,
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.size(8.dp))
            }
            Text(
                text,
                color = contentColor,
                fontSize = 16.sp,
                fontWeight = if (tier == MeloXDialogButtonTier.Plain) {
                    FontWeight.Medium
                } else {
                    FontWeight.SemiBold
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Standard dialog interior: title, scrollable body, action row.
 *
 * Call inside [MeloXGlassDialog] content. The body (text and/or [bodyContent]
 * slot) scrolls when tall so the actions stay reachable; spacing and type
 * sizes are fixed here so every dialog reads the same. Convention: cancel on
 * the left ([MeloXDialogButtonTier.Plain]), confirm on the right.
 */
@Composable
fun ColumnScope.MeloXGlassDialogScaffold(
    title: String? = null,
    body: String? = null,
    cancelText: String? = null,
    onCancel: (() -> Unit)? = null,
    confirmText: String? = null,
    onConfirm: (() -> Unit)? = null,
    confirmTier: MeloXDialogButtonTier = MeloXDialogButtonTier.BorderedProminent,
    confirmEnabled: Boolean = true,
    /** Blocks cancel and shows progress in the confirm button. */
    busy: Boolean = false,
    bodyContent: (@Composable ColumnScope.() -> Unit)? = null,
) {
    if (title != null) {
        Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    }
    if (body != null || bodyContent != null) {
        if (title != null) Spacer(Modifier.height(8.dp))
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            if (body != null) {
                Text(
                    body,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f),
                )
            }
            bodyContent?.invoke(this)
        }
    }
    if (cancelText != null || confirmText != null) {
        Spacer(Modifier.height(20.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (cancelText != null && onCancel != null) {
                MeloXDialogButton(
                    text = cancelText,
                    onClick = onCancel,
                    modifier = Modifier.weight(1f),
                    tier = MeloXDialogButtonTier.Plain,
                    enabled = !busy,
                )
            }
            if (confirmText != null && onConfirm != null) {
                MeloXDialogButton(
                    text = confirmText,
                    onClick = onConfirm,
                    modifier = Modifier.weight(1f),
                    tier = confirmTier,
                    enabled = confirmEnabled,
                    busy = busy,
                )
            }
        }
    }
}

/**
 * Retains the last non-null [value] so a dialog driven by nullable state
 * (`visible = value != null`) still has content to render while its exit
 * animation plays after the state is cleared.
 */
@Composable
fun <T> rememberLastNonNull(value: T?): T? {
    var last by remember { mutableStateOf<T?>(null) }
    LaunchedEffect(value) {
        if (value != null) last = value
    }
    return value ?: last
}
