package com.lladlam.melox.ui.glass

import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * Unified feedback channels (design audit 2026-12-15, confirmation/feedback slice).
 *
 * Grading rule for every destructive-ish action in the app:
 *  - irreversible  -> [MeloXGlassConfirmDialog] with `destructive = true`
 *  - reversible    -> act immediately, offer [MeloXUndoSnackbar] undo
 *  - trivial       -> act immediately, stay silent (or undo snackbar)
 * Success is never rendered through an error-styled row: inline messages carry
 * a [MeloXMessageKind] and render via [MeloXInlineMessageText]. Actionable
 * errors stay inline next to their retry affordance instead of a 2s toast.
 */
enum class MeloXMessageKind { Success, Error, Info }

data class MeloXInlineMessage(
    val text: String,
    val kind: MeloXMessageKind,
) {
    companion object {
        fun success(text: String) = MeloXInlineMessage(text, MeloXMessageKind.Success)
        fun error(text: String) = MeloXInlineMessage(text, MeloXMessageKind.Error)
        fun info(text: String) = MeloXInlineMessage(text, MeloXMessageKind.Info)
    }
}

@Composable
fun MeloXInlineMessageText(
    message: MeloXInlineMessage,
    modifier: Modifier = Modifier,
    fontSizeSp: Int = 13,
) {
    val color = when (message.kind) {
        // Success/info must never borrow the error red; a green check tone is
        // reserved for success so "已分享" can no longer read as a failure.
        MeloXMessageKind.Success -> Color(0xFF248A3D)
        MeloXMessageKind.Error -> MaterialTheme.colorScheme.error
        MeloXMessageKind.Info -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f)
    }
    Text(
        text = message.text,
        color = color,
        fontSize = fontSizeSp.sp,
        lineHeight = (fontSizeSp + 6).sp,
        modifier = modifier,
    )
}

/**
 * Single-toast channel: a new toast replaces the visible one instead of
 * queueing behind it, identical repeats inside 2s are dropped, and long text
 * automatically gets LENGTH_LONG so it can actually be read.
 */
object MeloXToast {
    private var current: Toast? = null
    private var lastText: String? = null
    private var lastAtMs: Long = 0L

    @Synchronized
    fun show(context: Context, message: String) {
        val text = message.trim()
        if (text.isEmpty()) return
        val now = System.currentTimeMillis()
        if (text == lastText && now - lastAtMs < 2_000L) return
        lastText = text
        lastAtMs = now
        current?.cancel()
        val duration = if (text.length > 28 || '\n' in text) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
        current = Toast.makeText(context.applicationContext, text, duration).also { it.show() }
    }

    fun show(context: Context, resId: Int) = show(context, context.getString(resId))
}

/**
 * Undo snackbar channel replacing success toasts for reversible destructive
 * actions (delete/remove/unfavorite/clear-history). One request at a time; a
 * newer request replaces the older one. Mount [MeloXUndoSnackbarHost] once at
 * the app root.
 */
object MeloXUndoSnackbar {
    internal data class Request(
        val id: Long,
        val message: String,
        val actionLabel: String,
        val onUndo: () -> Unit,
    )

    internal var request by mutableStateOf<Request?>(null)
        private set
    private var nextId = 0L

    fun show(message: String, actionLabel: String = "撤销", onUndo: () -> Unit) {
        request = Request(++nextId, message, actionLabel, onUndo)
    }

    fun dismiss() {
        request = null
    }
}

@Composable
fun MeloXUndoSnackbarHost(modifier: Modifier = Modifier) {
    val request = MeloXUndoSnackbar.request
    var lastRequest by androidx.compose.runtime.remember {
        mutableStateOf<MeloXUndoSnackbar.Request?>(null)
    }
    LaunchedEffect(request) { if (request != null) lastRequest = request }
    LaunchedEffect(request?.id) {
        if (request != null) {
            delay(5_000L)
            if (MeloXUndoSnackbar.request?.id == request.id) MeloXUndoSnackbar.dismiss()
        }
    }
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        AnimatedVisibility(
            visible = request != null,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 },
        ) {
            // Keep the last request composed through the exit animation.
            val shown = lastRequest ?: return@AnimatedVisibility
            Row(
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 96.dp)
                    .widthIn(max = 420.dp)
                    .fillMaxWidth()
                    .meloXGlassSurface(
                        shape = MeloXShapes.capsule,
                        material = MeloXGlassMaterial.Regular,
                    )
                    .padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = shown.message,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                MeloXGlassButton(
                    onClick = {
                        MeloXUndoSnackbar.dismiss()
                        shown.onUndo()
                    },
                    style = MeloXGlassButtonStyle.Plain,
                ) {
                    Text(
                        text = shown.actionLabel,
                        color = MeloXSystemColors.Blue,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                    )
                }
            }
        }
    }
}

/**
 * The one glass confirmation dialog: fixed title/body typography, cancel on
 * the left, verb confirm on the right, and a real destructive variant so
 * irreversible actions are red while ordinary confirms are not. While [busy]
 * the dialog cannot be dismissed and both buttons lock; [error] renders
 * inline so a failed action keeps its retry context instead of toasting.
 */
@Composable
fun MeloXGlassConfirmDialog(
    title: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    body: String? = null,
    cancelLabel: String = "取消",
    destructive: Boolean = false,
    busy: Boolean = false,
    busyLabel: String? = null,
    error: String? = null,
    confirmEnabled: Boolean = true,
    /** Keep composed with visible=false so enter/exit animations play. */
    visible: Boolean = true,
    extraContent: (@Composable ColumnScope.() -> Unit)? = null,
) {
    // One implementation: confirm is the scaffold with verb labels. Button
    // tiers match every other dialog (Plain cancel / brand-red prominent /
    // destructive red); busy locks dismissal; error stays inline for retry.
    MeloXGlassDialog(
        visible = visible,
        onDismiss = { if (!busy) onDismiss() },
        modifier = modifier,
        maxHeightFraction = 0.92f,
        busy = busy,
    ) {
        MeloXGlassDialogScaffold(
            title = title,
            body = body?.takeIf(String::isNotBlank),
            cancelText = cancelLabel,
            onCancel = onDismiss,
            confirmText = if (busy) (busyLabel ?: "$confirmLabel…") else confirmLabel,
            onConfirm = onConfirm,
            confirmTier = if (destructive) {
                MeloXDialogButtonTier.Destructive
            } else {
                MeloXDialogButtonTier.BorderedProminent
            },
            confirmEnabled = confirmEnabled,
            busy = busy,
            bodyContent = if (extraContent == null && error.isNullOrBlank()) {
                null
            } else {
                {
                    extraContent?.invoke(this)
                    if (!error.isNullOrBlank()) {
                        Spacer(Modifier.height(10.dp))
                        MeloXInlineMessageText(MeloXInlineMessage.error(error))
                    }
                }
            },
        )
    }
}
