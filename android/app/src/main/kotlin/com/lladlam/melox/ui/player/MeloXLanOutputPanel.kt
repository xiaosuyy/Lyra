package com.lladlam.melox.ui.player

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lladlam.melox.R
import com.lladlam.melox.dlna.DlnaDevice
import com.lladlam.melox.dlna.DlnaDiscovery
import com.lladlam.melox.dlna.DlnaSession
import com.lladlam.melox.miplay.MiPlaySession
import com.lladlam.melox.usb.MeloXUsbAudioSession
import androidx.compose.runtime.DisposableEffect
import com.lladlam.melox.lan.MeloXLanConnectResult
import com.lladlam.melox.lan.MeloXLanDevice
import com.lladlam.melox.lan.MeloXLanOutputMode
import com.lladlam.melox.lan.MeloXLanPermissions
import com.lladlam.melox.lan.MeloXLanRuntime
import com.lladlam.melox.lan.MeloXLanSession
import com.lladlam.melox.ui.glass.MeloXGlassButton
import com.lladlam.melox.ui.glass.MeloXGlassButtonStyle
import androidx.compose.runtime.CompositionLocalProvider
import com.lladlam.melox.ui.glass.LocalMeloXOverlayDepth
import com.lladlam.melox.ui.glass.MeloXGlassDialog
import com.lladlam.melox.ui.glass.MeloXGlassTextField
import com.lladlam.melox.ui.glass.MeloXShapes
import com.lladlam.melox.ui.glass.MeloXSymbol
import com.lladlam.melox.ui.glass.MeloXSymbolIcon
import com.lladlam.melox.ui.glass.MeloXBrandRed
import com.lladlam.melox.ui.glass.MeloXDialogButtonTier
import com.lladlam.melox.ui.glass.MeloXGlassDialogScaffold
import com.lladlam.melox.ui.glass.meloXLiquidButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch


/**
 * Output-panel palette (local tokens). The panel is dark glass over artwork
 * in both themes, so its foregrounds intentionally do not follow the theme;
 * dialogs opened from it use theme colors via the dialog scaffold instead.
 */
private val LanPanelForeground = Color.White
private val LanPanelForegroundSoft = Color.White.copy(alpha = .75f)
private val LanPanelForegroundMuted = Color.White.copy(alpha = .62f)
private val LanPanelForegroundFaint = Color.White.copy(alpha = .55f)
private val LanPanelRowSurface = Color.Black.copy(alpha = .40f)
private val LanPanelSelectedSurface = Color(0xFFFFFDEB)
private val LanPanelSelectedForeground = Color.Black
private val LanPanelError = Color(0xFFFFB4AB)

/** Always composed by the app host; only discovery is scoped to panel visibility. */
@Composable
internal fun MeloXLanOutputPanel(
    visible: Boolean,
    state: MeloXPlaybackUiState,
    outputName: String,
    onLocalOptions: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var devices by remember { mutableStateOf<List<MeloXLanDevice>>(emptyList()) }
    var renderers by remember { mutableStateOf<List<DlnaDevice>>(emptyList()) }
    var scanningDlna by remember { mutableStateOf(false) }
    var pinTarget by remember { mutableStateOf<MeloXLanDevice?>(null) }
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var provideAudio by remember { mutableStateOf(true) }
    var allowDlnaDirect by remember { mutableStateOf(DlnaSession.allowDirectUrl(context)) }
    var allowLegacyPin by remember { mutableStateOf(MeloXLanRuntime.allowLegacyPinAuth(context)) }
    var permissionGranted by remember { mutableStateOf(MeloXLanPermissions.has(context)) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permissionGranted = it
    }
    DisposableEffect(visible) {
        if (visible) MeloXUsbAudioSession.refreshDevices(context)
        MiPlaySession.setPanelVisible(context, visible)
        onDispose { MiPlaySession.setPanelVisible(context, false) }
    }
    LaunchedEffect(visible) {
        if (visible) {
            permissionGranted = MeloXLanPermissions.has(context)
            if (!permissionGranted) permissionLauncher.launch(MeloXLanPermissions.permission())
        } else {
            pinTarget = null
            pin = ""
        }
    }
    LaunchedEffect(visible, permissionGranted) {
        if (!visible || !permissionGranted) return@LaunchedEffect
        MeloXLanRuntime.ensureStarted(context)
        while (true) {
            try {
                devices = MeloXLanRuntime.scan(context)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = resources.getString(R.string.lan_scan_failed)
            }
            delay(2_000L)
        }
    }

    LaunchedEffect(visible, permissionGranted) {
        if (!visible || !permissionGranted) return@LaunchedEffect
        val known = linkedMapOf<String, Pair<DlnaDevice, Long>>()
        try {
            while (true) {
                scanningDlna = true
                try {
                    val found = DlnaDiscovery.scan(context)
                    val now = android.os.SystemClock.elapsedRealtime()
                    found.forEach { known[it.id] = it to now }
                    known.entries.removeAll { now - it.value.second > 180_000L }
                    renderers = known.values.map { it.first }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { error = failure.message }
                scanningDlna = false
                delay(5_000)
            }
        } finally { scanningDlna = false }
    }

    fun connect(device: MeloXLanDevice, suppliedPin: String? = null) {
        if (MeloXLanSession.busy || MiPlaySession.busy || DlnaSession.busy) return
        error = null
        scope.launch {
            try {
                when (MeloXLanSession.connect(context, device, suppliedPin)) {
                    MeloXLanConnectResult.Connected -> { pinTarget = null; pin = "" }
                    MeloXLanConnectResult.PinRequired -> { pinTarget = device; pin = "" }
                    MeloXLanConnectResult.Failed -> {
                        error = when (MeloXLanSession.lastConnectError) {
                            "legacy_required" ->
                                "对方是旧版协议，需要明文 PIN 兼容：请开启下方「兼容旧版明文 PIN」后重试（对方设备也需开启）。"
                            "locked" -> "PIN 尝试次数过多，对方已暂时锁定，请稍后再试。"
                            "trust_needs_reconfirm" ->
                                "对方保存的是旧版信任记录，请在对方设置的局域网里重新信任这台设备。"
                            else -> resources.getString(R.string.lan_connect_failed)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { error = resources.getString(R.string.lan_connect_failed) }
        }
    }

    fun startAction(failure: Int, action: suspend () -> Boolean) {
        if (MeloXLanSession.busy || MiPlaySession.busy || DlnaSession.busy) return
        error = null
        scope.launch {
            try {
                if (action()) onDismiss() else error = resources.getString(failure)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { error = resources.getString(failure) }
        }
    }

    val connection = MeloXLanSession.client
    val peer = MeloXLanSession.device
    val mode = MeloXLanSession.mode
    val guestTogether = MeloXLanRuntime.guestTogether
    val connected = connection != null && peer != null && !DlnaSession.active && !MiPlaySession.active && !MeloXUsbAudioSession.active
    // Discovery ids are ephemeral/rotating; dedupe by endpoint so a
    // connected device does not reappear as a second entry after rotation.
    val shownDevices = (MeloXLanSession.connections.map { it.device } + devices)
        .distinctBy { "${it.address}:${it.port}" }
    MeloXAudioOutputPlaybackPanel(
        visible = visible,
        state = state,
        outputName = MeloXUsbAudioSession.device?.productName ?: MiPlaySession.device?.name ?: DlnaSession.device?.name ?: outputName,
        localSelected = mode == MeloXLanOutputMode.Local && !DlnaSession.active && !MiPlaySession.active && !MeloXUsbAudioSession.active,
        onOutputClick = {
            if (MeloXUsbAudioSession.active) scope.launch { MeloXUsbAudioSession.stop() }
            else if (MiPlaySession.active) MiPlaySession.disconnect()
            else if (DlnaSession.active) scope.launch { DlnaSession.disconnect() }
            else if (mode == MeloXLanOutputMode.Local) onLocalOptions()
            else scope.launch { MeloXLanSession.useLocal() }
        },
        onDismiss = onDismiss,
        actions = {
            if (MiPlaySession.available) {
                Text(stringResource(R.string.miplay_devices), color = LanPanelForegroundMuted,
                    fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp, bottom = 6.dp))
                val xiaomiDevices = (listOfNotNull(MiPlaySession.device) + MiPlaySession.devices).distinctBy { it.id }
                xiaomiDevices.forEach { renderer ->
                    val active = MiPlaySession.device?.id == renderer.id
                    val foreground = if (active) LanPanelSelectedForeground else LanPanelForeground
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(22.dp))
                            .meloXLiquidButton(shape = RoundedCornerShape(22.dp),
                                surfaceColor = if (active) LanPanelSelectedSurface else LanPanelRowSurface)
                            .semantics { selected = active }
                            .clickable(enabled = MiPlaySession.ready && !MiPlaySession.busy && !MeloXLanSession.busy && !DlnaSession.busy, role = Role.Button) {
                                scope.launch { if (MiPlaySession.cast(renderer)) onDismiss() }
                            }.padding(horizontal = 18.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MeloXSymbolIcon(MeloXSymbol.Devices, Modifier.size(24.dp), if (active) MeloXBrandRed else foreground)
                        Column(Modifier.weight(1f).padding(start = 16.dp)) {
                            Text(renderer.name, color = foreground, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(renderer.room.ifBlank { "MiPlay" }, color = foreground.copy(alpha = .55f), fontSize = 10.sp)
                        }
                    }
                }
                if (xiaomiDevices.isEmpty()) Text(stringResource(R.string.miplay_searching),
                    color = LanPanelForegroundMuted, fontSize = 11.sp)
                if (MiPlaySession.active) LanOutputAction(stringResource(R.string.miplay_disconnect), !MiPlaySession.busy, Modifier.fillMaxWidth()) {
                    MiPlaySession.disconnect()
                }
                MiPlaySession.error?.let { Text(it, color = LanPanelError, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp)) }
            }
            if (connected) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LanOutputAction(stringResource(R.string.lan_transfer), !MeloXLanSession.busy, Modifier.weight(1f)) {
                        startAction(R.string.lan_transfer_failed) { MeloXLanSession.transfer() }
                    }
                    LanOutputAction(stringResource(R.string.lan_cast), !MeloXLanSession.busy, Modifier.weight(1f), textColor = if (mode == MeloXLanOutputMode.Cast) MeloXBrandRed else Color.Unspecified) {
                        startAction(R.string.lan_cast_failed) { MeloXLanSession.cast(context) }
                    }
                    LanOutputAction(stringResource(R.string.lan_together), !MeloXLanSession.busy, Modifier.weight(1f), textColor = if (mode == MeloXLanOutputMode.Together) MeloXBrandRed else Color.Unspecified) {
                        startAction(R.string.lan_together_failed) { MeloXLanSession.together(context, provideAudio) }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 6.dp).clip(MeloXShapes.capsule)
                        .clickable(enabled = !MeloXLanSession.busy) { provideAudio = !provideAudio }
                        .padding(horizontal = 4.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MeloXSymbolIcon(
                        if (provideAudio) MeloXSymbol.CheckCircle else MeloXSymbol.Circle,
                        Modifier.size(18.dp), LanPanelForegroundSoft,
                    )
                    Text(stringResource(R.string.lan_relay_audio), color = LanPanelForegroundSoft, fontSize = 11.sp, modifier = Modifier.padding(start = 8.dp))
                }
                Spacer(Modifier.height(12.dp))
            }
            if (mode == MeloXLanOutputMode.Together || guestTogether) {
                LanOutputAction(stringResource(R.string.lan_together_stop), !MeloXLanSession.busy, Modifier.fillMaxWidth()) {
                    if (guestTogether) MeloXLanRuntime.stopGuestTogether()
                    else scope.launch { MeloXLanSession.useLocal() }
                }
                Spacer(Modifier.height(12.dp))
            }
        },
        devices = {
            UsbAudioOutputRows(onDismiss)
            shownDevices.forEach { device ->
                Spacer(Modifier.height(8.dp))
                val active = peer != null && peer.address == device.address && peer.port == device.port &&
                    mode != MeloXLanOutputMode.Local
                val foreground = if (active) LanPanelSelectedForeground else LanPanelForeground
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp))
                        .meloXLiquidButton(
                            shape = RoundedCornerShape(22.dp),
                            surfaceColor = if (active) LanPanelSelectedSurface else LanPanelRowSurface,
                        )
                        .semantics { selected = active }
                        .clickable(enabled = !MeloXLanSession.busy, role = Role.Button) {
                            if (MeloXLanSession.connections.any {
                                    it.isConnected && it.device.address == device.address &&
                                        it.device.port == device.port
                                }) {
                                startAction(R.string.lan_cast_failed) {
                                    MeloXLanSession.connect(context, device, null)
                                    MeloXLanSession.mode == MeloXLanOutputMode.Cast || MeloXLanSession.cast(context)
                                }
                            } else connect(device)
                        }
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MeloXSymbolIcon(MeloXSymbol.Devices, Modifier.size(24.dp), if (active) MeloXBrandRed else foreground)
                    Column(Modifier.weight(1f).padding(start = 16.dp)) {
                        Text(device.name, color = foreground, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${device.address}:${device.port}" + if (peer != null && peer.address == device.address && peer.port == device.port) " · ${stringResource(R.string.lan_connected)}" else "",
                            color = foreground.copy(alpha = .55f), fontSize = 10.sp,
                        )
                    }
                }
            }
            Text(
                stringResource(R.string.dlna_devices), color = LanPanelForegroundMuted,
                fontSize = 11.sp, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp),
            )
            val dlnaDevices = (listOfNotNull(DlnaSession.device) + renderers).distinctBy { it.id }
            dlnaDevices.forEach { renderer ->
                val active = DlnaSession.device?.id == renderer.id
                val foreground = if (active) LanPanelSelectedForeground else LanPanelForeground
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(22.dp))
                        .meloXLiquidButton(shape = RoundedCornerShape(22.dp),
                            surfaceColor = if (active) LanPanelSelectedSurface else LanPanelRowSurface)
                        .semantics { selected = active }
                        .clickable(enabled = !DlnaSession.busy && !MeloXLanSession.busy && !MiPlaySession.busy, role = Role.Button) {
                            scope.launch {
                                if (active || DlnaSession.cast(context, renderer)) onDismiss()
                            }
                        }.padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MeloXSymbolIcon(MeloXSymbol.Devices, Modifier.size(24.dp), if (active) MeloXBrandRed else foreground)
                    Column(Modifier.weight(1f).padding(start = 16.dp)) {
                        Text(renderer.name, color = foreground, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOf(renderer.manufacturer, renderer.model).filter { it.isNotBlank() }.distinct().joinToString(" · "),
                            color = foreground.copy(alpha = .55f), fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (dlnaDevices.isEmpty()) Text(
                stringResource(if (scanningDlna) R.string.dlna_searching else R.string.dlna_empty),
                color = LanPanelForegroundMuted, fontSize = 11.sp,
            )
            if (DlnaSession.active) LanOutputAction(stringResource(R.string.dlna_disconnect), !DlnaSession.busy, Modifier.fillMaxWidth()) {
                scope.launch { DlnaSession.disconnect() }
            }
            DlnaSession.error?.let { Text(it, color = LanPanelError, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp)) }
            // Direct signed URL is explicit opt-in only; default is the
            // UUID+IP-bound local proxy.
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp).clip(MeloXShapes.capsule)
                    .clickable {
                        allowDlnaDirect = !allowDlnaDirect
                        DlnaSession.setAllowDirectUrl(context, allowDlnaDirect)
                    }
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MeloXSymbolIcon(
                    if (allowDlnaDirect) MeloXSymbol.CheckCircle else MeloXSymbol.Circle,
                    Modifier.size(18.dp), LanPanelForegroundSoft,
                )
                Text(
                    "DLNA 直交原始链接（不推荐，链接可被重放）",
                    color = LanPanelForegroundSoft, fontSize = 11.sp,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            MeloXLanRuntime.castError?.let {
                Text("投屏失败：$it", color = LanPanelError, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp).clip(MeloXShapes.capsule)
                    .clickable {
                        allowLegacyPin = !allowLegacyPin
                        MeloXLanRuntime.setAllowLegacyPinAuth(context, allowLegacyPin)
                    }
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MeloXSymbolIcon(
                    if (allowLegacyPin) MeloXSymbol.CheckCircle else MeloXSymbol.Circle,
                    Modifier.size(18.dp), LanPanelForegroundSoft,
                )
                Text(
                    "兼容旧版明文 PIN（不推荐，仅旧设备需要时开启）",
                    color = LanPanelForegroundSoft, fontSize = 11.sp,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.lan_pairing_pin, MeloXLanRuntime.pin(context)), color = LanPanelForegroundFaint, fontSize = 11.sp)
                if (connected) {
                    Text(
                        stringResource(R.string.lan_close_device), color = LanPanelForegroundSoft, fontSize = 11.sp,
                        modifier = Modifier.clip(MeloXShapes.capsule).clickable(enabled = !MeloXLanSession.busy) { MeloXLanSession.disconnect() }.padding(10.dp),
                    )
                }
            }
            error?.let { Text(it, color = LanPanelError, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp)) }
        },
    )

    CompositionLocalProvider(LocalMeloXOverlayDepth provides 1) {
    MeloXGlassDialog(
        visible = visible && pinTarget != null,
        onDismiss = { pinTarget = null; pin = "" },
        busy = MeloXLanSession.busy,
    ) {
        MeloXGlassDialogScaffold(
            title = stringResource(R.string.lan_pin_title),
            body = stringResource(R.string.lan_pin_hint, pinTarget?.name.orEmpty()),
            cancelText = stringResource(R.string.action_cancel),
            onCancel = { pinTarget = null; pin = "" },
            confirmText = stringResource(R.string.lan_connect),
            confirmTier = MeloXDialogButtonTier.BorderedProminent,
            confirmEnabled = pin.length in 4..6,
            busy = MeloXLanSession.busy,
            onConfirm = { pinTarget?.let { connect(it, pin) } },
        ) {
            Spacer(Modifier.height(12.dp))
            MeloXGlassTextField(
                value = pin,
                onValueChange = { pin = it.filter(Char::isDigit).take(6) },
                placeholder = { Text(stringResource(R.string.lan_pin_hint_short)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            )
            error?.let {
                Text(
                    it,
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
    }

}

/**
 * Resident at the app root (mounted in MeloXApp), NOT inside the output
 * panel: sensitive inbound LAN requests must be confirmable whatever
 * screen is showing, otherwise untrusted peers always time out.
 */
@Composable
internal fun MeloXLanConfirmationDialog() {
    // Local confirmation for sensitive inbound LAN actions from
    // untrusted peers (force queue change / cast receive / together join).
    val pendingConfirmation = MeloXLanRuntime.pendingConfirmation
    val context = LocalContext.current
    MeloXGlassDialog(
        visible = pendingConfirmation != null,
        onDismiss = { MeloXLanRuntime.resolveConfirmation(false) },
    ) {
        val request = pendingConfirmation?.request
        val identifiedRequest = request?.takeIf { it.identified }
        MeloXGlassDialogScaffold(
            title = "局域网设备请求",
            body = buildString {
                append(request?.deviceName?.ifBlank { "MeloX" } ?: "MeloX")
                append(
                    when (request?.action) {
                        "transfer" -> " 想把播放队列切换到这台设备"
                        "cast.start" -> " 想投屏到这台设备"
                        "together.start" -> if (request.detail == "relay") {
                            " 想一起听并提供音频中继"
                        } else {
                            " 想一起听"
                        }
                        else -> " 想控制这台设备"
                    },
                )
                append("。允许吗？")
            },
            cancelText = "拒绝",
            onCancel = { MeloXLanRuntime.resolveConfirmation(false) },
            confirmText = "允许一次",
            confirmTier = MeloXDialogButtonTier.BorderedProminent,
            onConfirm = { MeloXLanRuntime.resolveConfirmation(true) },
        ) {
            if (identifiedRequest != null) {
                // Theme-aware bordered button: bare white text was
                // unreadable on the light-theme glass dialog.
                MeloXGlassButton(
                    onClick = {
                        MeloXLanRuntime.trustPeer(
                            context, identifiedRequest.deviceId, identifiedRequest.deviceName, "android",
                        )
                        MeloXLanRuntime.resolveConfirmation(true)
                    },
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    style = MeloXGlassButtonStyle.Bordered,
                    shape = MeloXShapes.capsule,
                ) {
                    Text(
                        "允许并信任此设备（以后免确认，可在设置中撤销）",
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun LanOutputAction(label: String, enabled: Boolean, modifier: Modifier, textColor: Color = Color.Unspecified, onClick: () -> Unit) {
    MeloXGlassButton(onClick = onClick, enabled = enabled, modifier = modifier, style = MeloXGlassButtonStyle.Bordered, shape = MeloXShapes.capsule) {
        Text(label, color = textColor, fontSize = 12.sp, maxLines = 1)
    }
}
