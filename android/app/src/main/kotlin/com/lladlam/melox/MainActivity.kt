package com.lladlam.melox

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import com.lladlam.melox.ui.theme.MeloXBrandLogo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import com.lladlam.melox.core.network.parseNeteaseListenTogetherInvitation
import com.lladlam.melox.platform.MeloXVolumeKeyBridge
import com.lladlam.melox.platform.lyricon.MeloXLyriconBridge
import com.lladlam.melox.platform.xiaomi.HyperOsFocusBridge
import com.lladlam.melox.ui.player.MeloXListenTogetherInviteActivity
import com.lladlam.melox.ui.player.MeloXFloatingLyricsPip
import com.lladlam.melox.ui.player.MeloXFloatingLyricsPipScreen
import com.lladlam.melox.ui.MeloXApp
import com.lladlam.melox.ui.MeloXDialogArbiter
import com.lladlam.melox.ui.glass.MeloXGlassButton
import com.lladlam.melox.ui.glass.MeloXGlassButtonStyle
import com.lladlam.melox.ui.glass.MeloXGlassDialog
import com.lladlam.melox.ui.glass.MeloXGlassConfirmDialog
import com.lladlam.melox.ui.layout.MeloXDetailPageOwner
import com.lladlam.melox.ui.layout.MeloXDetailPaneState
import com.lladlam.melox.ui.settings.MeloXSettingsPreferences
import com.lladlam.melox.ui.settings.MeloXSettingsRuntime
import com.lladlam.melox.ui.theme.MeloXTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity(), MeloXDetailPageOwner {
    override val detailPaneState = MeloXDetailPaneState()
    private var openNowPlayingRequest by mutableIntStateOf(0)
    private var openRecognitionRequest by mutableIntStateOf(0)
    private var clipboardLinkRequest by mutableStateOf<String?>(null)
    private var pendingTogetherInvite by mutableStateOf<Pair<String, String>?>(null)
    private var clipboardNoticePending by mutableStateOf(false)
    private var playbackConnectionEnabled by mutableStateOf(false)
    private var lastClipboardText: String? = null
    // SHA-256 of the clipboard text behind pendingTogetherInvite, recorded
    // as handled once the user joins/ignores so the same invite is not
    // re-shown on every foreground / process restart.
    private var pendingTogetherClipboardHash: String? = null
    private val firstDraw = CompletableDeferred<Unit>()
    private var clipboardScanJob: Job? = null
    private val pipModeState = mutableStateOf(false)
    private val floatingLyricsPipHandler: (com.lladlam.melox.playback.MeloXPlaybackService) -> Boolean =
        { service -> requestFloatingLyricsPip(service) }

    /** Installs the service → PiP bridge used by the notification's floating-lyrics action. */
    private fun requestFloatingLyricsPip(service: com.lladlam.melox.playback.MeloXPlaybackService): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        if (isInPictureInPictureMode) {
            moveTaskToBack(true)
            return true
        }
        // Explicit PiP request wins over the overlay window: never stack both.
        stopService(
            Intent(this, com.lladlam.melox.platform.floating.MeloXFloatingLyricsService::class.java),
        )
        MeloXFloatingLyricsPip.reportPlaying(service.isPlaybackActive())
        return runCatching {
            enterPictureInPictureMode(
                MeloXFloatingLyricsPip.params(this, service.isPlaybackActive()),
            )
        }.isSuccess
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Overlay and PiP are mutually exclusive presentations of floating
        // lyrics. Only auto-enter PiP when PiP mode is selected; in overlay
        // mode the overlay service alone shows lyrics outside the app.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            MeloXSettingsRuntime.floatingLyricsEnabled && !isInPictureInPictureMode &&
            MeloXFloatingLyricsPip.pipModeSelected(this)
        ) {
            runCatching {
                enterPictureInPictureMode(
                    MeloXFloatingLyricsPip.params(this, MeloXFloatingLyricsPip.lastKnownPlaying),
                )
            }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pipModeState.value = isInPictureInPictureMode
    }


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        savedInstanceState?.getParcelableArrayList<Intent>("melox_detail_pages")?.let(detailPaneState::restorePages)
        val coldStart = savedInstanceState == null
        val returnFromBackground = coldStart &&
            System.currentTimeMillis() - MeloXAppVisibility.lastBackgroundedAtMs(this) <= RETURN_FROM_BACKGROUND_WINDOW_MS
        enableEdgeToEdge()
        consumePlaybackIntent(intent)
        MeloXSettingsPreferences.initializeCritical(this)
        completeAfterFirstDraw()
        MeloXFloatingLyricsPip.install(floatingLyricsPipHandler)
        // Keep PiP remote actions (play/pause icon) in sync with playback.
        MeloXFloatingLyricsPip.onPlayingChanged = { isPlaying ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isInPictureInPictureMode) {
                runCatching {
                    setPictureInPictureParams(MeloXFloatingLyricsPip.params(this, isPlaying))
                }
            }
        }

        setContent {
            MeloXTheme {
                val mainPageState = rememberSaveableStateHolder()
                var splashVisible by remember { mutableStateOf(coldStart && !returnFromBackground && !pipModeState.value) }
                val pageAlpha by animateFloatAsState(
                    targetValue = if (splashVisible) 0f else 1f,
                    animationSpec = tween(350),
                    label = "melox-start-page",
                )
                val splashAlpha by animateFloatAsState(
                    targetValue = if (splashVisible) 1f else 0f,
                    animationSpec = tween(350),
                    label = "melox-start-icon",
                )
                LaunchedEffect(coldStart, returnFromBackground, pipModeState.value) {
                    // 冷启 splash 停留 1000ms：盖住首帧组合 + 暖机（JIT/类加载/首次布局）成本，
                    // 避免迷你栏冷启后的第一次动画在暖机未完成时直接暴露给用户。不要为了「冷启更快」
                    // 缩短这里——那是把卡顿提前暴露，不是消除。要治本得修迷你栏首动画本身的卡顿。
                    if (coldStart && !returnFromBackground && !pipModeState.value) delay(1000L)
                    splashVisible = false
                }
                Box(Modifier.fillMaxSize()) {
                    if (pipModeState.value) {
                        MeloXFloatingLyricsPipScreen(Modifier.fillMaxSize())
                    } else {
                     Box(Modifier.fillMaxSize().alpha(pageAlpha)) {
                        mainPageState.SaveableStateProvider("main") {
                         MeloXApp(
                            openNowPlayingRequest = openNowPlayingRequest,
                            openRecognitionRequest = openRecognitionRequest,
                            clipboardLinkRequest = clipboardLinkRequest,
                            onClipboardLinkConsumed = { clipboardLinkRequest = null },
                            playbackConnectionEnabled = playbackConnectionEnabled,
                         )
                        }
                    }
                    // One-time legal consent (privacy policy + disclaimer),
                    // restored: shown until the current legal version is
                    // accepted; declining exits the app.
                    var legalConsentGiven by remember {
                        mutableStateOf(
                            MeloXSettingsPreferences.string(
                                this@MainActivity, "legal_consent_version", "",
                            ) == com.lladlam.melox.ui.legal.MELOX_LEGAL_VERSION,
                        )
                    }
                    // Dialog arbiter: legal consent is top priority and
                    // gates every other app-root dialog; the together
                    // invite queues behind forced update / account change
                    // / LAN (published by MeloXApp). See MeloXDialogArbiter.
                    SideEffect {
                        MeloXDialogArbiter.setPending(
                            MeloXDialogArbiter.Slot.Legal,
                            !legalConsentGiven && !pipModeState.value,
                        )
                        MeloXDialogArbiter.setPending(
                            MeloXDialogArbiter.Slot.ClipboardTogether,
                            pendingTogetherInvite != null,
                        )
                    }
                    // Legal consent waits for the splash to finish instead
                    // of covering it; it remains top priority while waiting.
                    run {
                        com.lladlam.melox.ui.legal.MeloXFirstLaunchLegalConsent(
                            visible = !legalConsentGiven && !pipModeState.value && !splashVisible,
                            onAgree = {
                                MeloXSettingsPreferences.setString(
                                    this@MainActivity,
                                    "legal_consent_version",
                                    com.lladlam.melox.ui.legal.MELOX_LEGAL_VERSION,
                                )
                                legalConsentGiven = true
                            },
                            onDecline = {
                                // Declining must also stop background
                                // playback/floating services, not just
                                // close the activity.
                                runCatching {
                                    stopService(
                                        Intent(
                                            this@MainActivity,
                                            com.lladlam.melox.playback.MeloXPlaybackService::class.java,
                                        ),
                                    )
                                }
                                runCatching {
                                    stopService(
                                        Intent(
                                            this@MainActivity,
                                            com.lladlam.melox.platform.floating.MeloXFloatingLyricsService::class.java,
                                        ),
                                    )
                                }
                                finish()
                            },
                            onOpenProject = {
                                runCatching {
                                    startActivity(
                                        Intent(
                                            Intent.ACTION_VIEW,
                                            android.net.Uri.parse(
                                                "https://github.com/xiaosuyy/Lyra",
                                            ),
                                        ),
                                    )
                                }
                            },
                        )
                    }
                    // Clipboard together-invite always needs confirmation
                    // (this is the single confirmation: the invite activity
                    // joins directly, it does not ask again); the first
                    // clipboard detection also explains the feature. Queued
                    // behind legal / forced update / account change / LAN
                    // by the dialog arbiter, and held until splash ends.
                    val togetherInviteTop = pendingTogetherInvite != null &&
                        legalConsentGiven && !splashVisible &&
                        !MeloXDialogArbiter.hasHigherPending(
                            MeloXDialogArbiter.Slot.ClipboardTogether,
                        )
                    if (togetherInviteTop) pendingTogetherInvite?.let { (roomId, inviterId) ->
                        fun dismissTogetherInvite() {
                            pendingTogetherClipboardHash?.let { hash ->
                                MeloXSettingsPreferences.setString(
                                    this@MainActivity, "clipboard_together_handled_hash", hash,
                                )
                            }
                            pendingTogetherInvite = null
                            pendingTogetherClipboardHash = null
                            clipboardNoticePending = false
                        }
                        MeloXGlassDialog(
                            visible = true,
                            onDismiss = { dismissTogetherInvite() },
                        ) {
                            Text(
                                if (clipboardNoticePending) "剪贴板链接识别" else "一起听邀请",
                                style = MaterialTheme.typography.titleLarge,
                            )
                            Text(
                                (if (clipboardNoticePending) {
                                    "Lyra 检测到剪贴板中的链接并可帮你打开（可在设置中关闭「剪贴板链接」）。\n\n"
                                } else "") +
                                    "检测到一起听邀请链接，是否加入该房间？",
                                modifier = Modifier.padding(top = 8.dp),
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.64f),
                            )
                            Row(
                                modifier = Modifier
                                    .align(Alignment.CenterHorizontally)
                                    .padding(top = 18.dp),
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                MeloXGlassButton(
                                    onClick = { dismissTogetherInvite() },
                                    modifier = Modifier.widthIn(min = 96.dp),
                                    style = MeloXGlassButtonStyle.Plain,
                                ) { Text("忽略", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                Spacer(Modifier.width(10.dp))
                                MeloXGlassButton(
                                    onClick = {
                                        dismissTogetherInvite()
                                        MeloXListenTogetherInviteActivity.launch(
                                            this@MainActivity, roomId, inviterId,
                                            alreadyConfirmed = true,
                                        )
                                    },
                                    modifier = Modifier.widthIn(min = 96.dp),
                                    style = MeloXGlassButtonStyle.BorderedProminent,
                                ) { Text("加入", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            }
                        }
                    }
                    if (splashAlpha > 0f) {
                        MeloXBrandLogo(
                            boxSize = 104.dp,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .alpha(splashAlpha),
                        )
                    }
                    }
                }
            }
        }

        lifecycleScope.launch {
            firstDraw.await()
            delay(100L)
            playbackConnectionEnabled = true
        }

        lifecycleScope.launch {
            firstDraw.await()
            delay(250L)
            MeloXSettingsPreferences.initialize(this@MainActivity)
        }

        // Lyricon registers a cross-process provider. Starting it before
        // setContent delayed the first frame and left a white window on cold
        // launch. Listen Together is intentionally not started here: its UI or
        // an incoming invitation creates the coordinator only when needed.
        lifecycleScope.launch {
            firstDraw.await()
            delay(500L)
            runCatching { MeloXLyriconBridge.start(applicationContext) }
                .onFailure { android.util.Log.w("MeloXStartup", "Skipping optional Lyricon initialization", it) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putParcelableArrayList("melox_detail_pages", detailPaneState.savePages())
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumePlaybackIntent(intent)
    }

    /**
     * 实体音量键**只观察、不消费**（2026-10-07）。
     *
     * vivo 上硬件音量键不发 `VOLUME_CHANGED_ACTION`（本仓库 2026-10-06 实测），
     * 播放页只能靠 `MeloXPlayerUi` 里那条 150ms 轮询得知音量变了 ⇒ 按键后条最多滞后 150ms
     * 才起步，观感就是"顿一下才滑"。这里把按键信号同步推给 UI，把延迟压到 ≈1 帧。
     *
     * ⚠ 一律 `return super.onKeyDown(...)`（**绝不 return true**）：
     *   音量键的真正处理在 system_server 的 `interceptKeyBeforeQueueing`，早于事件投递给 App
     *   ⇒ 我们在这里读到的已是**调完之后**的音量；一旦消费掉事件，反而会打断系统的音量 HUD。
     *   而且这件事**必须在音量调到边界后也有信号**（越界按键在系统侧音量值不变），
     *   只能靠按键事件本身来识别 —— 这也是"过冲拉长"能做到的前提。
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        //⚠ `repeatCount` 必须透传：长按时系统会自动重复发 onKeyDown（repeatCount 递增），
        //   而物理上只有**一次**手指按下。UI 侧靠它区分"新手势"与"同一手势的重复"，
        //   否则长按到极限会反复累加蓄力 ⇒ 条二次拉伸（iOS 不会，见 Bridge 注释）。
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP ->
                MeloXVolumeKeyBridge.onVolumeKeyDown(MeloXVolumeKeyBridge.DIRECTION_UP, event.repeatCount)
            KeyEvent.KEYCODE_VOLUME_DOWN ->
                MeloXVolumeKeyBridge.onVolumeKeyDown(MeloXVolumeKeyBridge.DIRECTION_DOWN, event.repeatCount)
        }
        return super.onKeyDown(keyCode, event)
    }

    /**
     * 松开的信号专供"过冲拉长"回弹（iOS 的橡皮筋是抬手即回，不靠超时猜）。
     * 同样只观察、不消费。
     */
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> MeloXVolumeKeyBridge.onVolumeKeyUp(MeloXVolumeKeyBridge.DIRECTION_UP)
            KeyEvent.KEYCODE_VOLUME_DOWN -> MeloXVolumeKeyBridge.onVolumeKeyUp(MeloXVolumeKeyBridge.DIRECTION_DOWN)
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onResume() {
        super.onResume()
        // Optional compatibility must not prevent startup, including when the ROM
        // cannot link a vendor SDK class. The bridge also checks the feature switch.
        lifecycleScope.launch {
            firstDraw.await()
            delay(500L)
            if (!com.lladlam.melox.ui.settings.MeloXSettingsPreferences.boolean(
                    applicationContext, "hyperos_super_island_enabled", false,
                )) return@launch
            runCatching { HyperOsFocusBridge.prepareShizukuCompatibility(this@MainActivity) }
                .onFailure { android.util.Log.w("MeloXStartup", "Skipping optional Super Island initialization", it) }
        }

        lifecycleScope.launch {
            firstDraw.await()
            delay(1200L)
            // No sync before legal consent is accepted.
            if (MeloXSettingsPreferences.string(
                    applicationContext, "legal_consent_version", "",
                ) != com.lladlam.melox.ui.legal.MELOX_LEGAL_VERSION
            ) return@launch
            runCatching { com.lladlam.melox.core.sync.webdav.WebDavSyncManager.get(applicationContext).maybeAutoSync() }
                .onFailure { android.util.Log.w("MeloXStartup", "Skipping WebDAV auto sync", it) }
        }

        clipboardScanJob?.cancel()
        clipboardScanJob = lifecycleScope.launch {
            firstDraw.await()
            delay(100L)
            if (!com.lladlam.melox.ui.settings.MeloXSettingsRuntime.clipboardLinksEnabled) return@launch
            // No clipboard reading before legal consent is accepted.
            if (MeloXSettingsPreferences.string(
                    applicationContext, "legal_consent_version", "",
                ) != com.lladlam.melox.ui.legal.MELOX_LEGAL_VERSION
            ) return@launch
            val manager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val text = manager.primaryClip?.getItemAt(0)?.text?.toString()?.trim().orEmpty()
            if (text.isNotBlank() && text != lastClipboardText) {
                lastClipboardText = text
                val together = parseNeteaseListenTogetherInvitation(text)
                if (together != null) {
                    val hash = clipboardTextHash(text)
                    // Same invite already joined/ignored (possibly in a
                    // previous process): never re-show it.
                    if (hash == MeloXSettingsPreferences.string(
                            applicationContext, "clipboard_together_handled_hash", "",
                        )
                    ) return@launch
                    pendingTogetherClipboardHash = hash
                }
                if (together != null) {
                    // Never auto-join from the clipboard: confirm first, and
                    // explain the feature the first time it triggers.
                    if (!MeloXSettingsPreferences.boolean(
                            applicationContext, "clipboard_notice_shown", false,
                        )
                    ) {
                        MeloXSettingsPreferences.setBoolean(
                            applicationContext, "clipboard_notice_shown", true,
                        )
                        clipboardNoticePending = true
                    }
                    pendingTogetherInvite = together.roomId to together.inviterId
                    return@launch
                }
                if (!MeloXSettingsPreferences.boolean(
                        applicationContext, "clipboard_notice_shown", false,
                    )
                ) {
                    MeloXSettingsPreferences.setBoolean(
                        applicationContext, "clipboard_notice_shown", true,
                    )
                    clipboardNoticePending = true
                }
                clipboardLinkRequest = text
            }
        }
    }

    override fun onPause() {
        super.onPause()
    }

    override fun onDestroy() {
        MeloXFloatingLyricsPip.onPlayingChanged = null
        MeloXFloatingLyricsPip.uninstall(floatingLyricsPipHandler)
        super.onDestroy()
    }

    private fun completeAfterFirstDraw() {
        val decorView = window.decorView
        val listener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (decorView.viewTreeObserver.isAlive) {
                    decorView.viewTreeObserver.removeOnPreDrawListener(this)
                }
                decorView.post {
                    firstDraw.complete(Unit)
                }
                return true
            }
        }
        decorView.viewTreeObserver.addOnPreDrawListener(listener)
    }

    private fun consumePlaybackIntent(intent: Intent?) {
        when (intent?.action) {
            ACTION_OPEN_NOW_PLAYING -> openNowPlayingRequest += 1
            ACTION_OPEN_RECOGNITION -> openRecognitionRequest += 1
        }
    }

    private fun clipboardTextHash(text: String): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    companion object {
        const val ACTION_OPEN_NOW_PLAYING =
            "com.lladlam.melox.action.OPEN_NOW_PLAYING"
        const val ACTION_OPEN_RECOGNITION =
            "com.lladlam.melox.action.OPEN_RECOGNITION"
        /** Cold starts within this window of the last backgrounding are treated as returns, not fresh launches. */
        private const val RETURN_FROM_BACKGROUND_WINDOW_MS = 15L * 60L * 1000L
    }
}
