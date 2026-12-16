package com.lladlam.melox.ui.provider

import com.lladlam.melox.ui.meloXUserMessage

import androidx.lifecycle.compose.collectAsStateWithLifecycle

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import com.lladlam.melox.R
import com.lladlam.melox.core.account.NeteaseSessionStore
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.provider.MusicProviderSelectionStore
import com.lladlam.melox.core.music.provider.ProviderAccountManager
import com.lladlam.melox.core.music.provider.ThirdPartyMusicSourceConsentStore
import com.lladlam.melox.core.provider.lxuser.LxUserSourceStore
import com.lladlam.melox.core.provider.jellyfin.JellyfinApiClient
import com.lladlam.melox.core.provider.jellyfin.JellyfinSessionStore
import com.lladlam.melox.core.provider.local.LocalMediaScanner
import com.lladlam.melox.core.provider.local.LocalMusicRepository
import com.lladlam.melox.core.provider.local.LocalScanRoot
import com.lladlam.melox.ui.MeloXBottomContentClearance
import com.lladlam.melox.ui.account.KugouLoginScreen
import com.lladlam.melox.ui.account.MeloXAccountSessionActions
import com.lladlam.melox.ui.account.RetainedInvalidation
import com.lladlam.melox.ui.account.SessionExpiry
import com.lladlam.melox.ui.account.KuwoLoginScreen
import com.lladlam.melox.ui.account.QQMusicLoginScreen
import com.lladlam.melox.ui.account.AppleMusicLoginScreen
import com.lladlam.melox.ui.account.BilibiliLoginScreen
import com.lladlam.melox.ui.account.SpotifyLoginScreen
import com.lladlam.melox.ui.account.YouTubeLoginScreen
import com.lladlam.melox.ui.glass.MeloXGlassButton
import com.lladlam.melox.ui.glass.MeloXGlassButtonStyle
import com.lladlam.melox.ui.glass.MeloXDialogButtonTier
import com.lladlam.melox.ui.glass.MeloXGlassDialog
import com.lladlam.melox.ui.glass.MeloXGlassDialogScaffold
import com.lladlam.melox.ui.glass.MeloXInlineMessage
import com.lladlam.melox.ui.glass.MeloXInlineMessageText
import com.lladlam.melox.ui.glass.rememberLastNonNull
import com.lladlam.melox.ui.glass.MeloXGlassToggle
import com.lladlam.melox.ui.glass.MeloXIosGroupedList
import com.lladlam.melox.ui.glass.MeloXIosListRow
import com.lladlam.melox.ui.glass.MeloXIosTopBar
import com.lladlam.melox.ui.glass.MeloXSymbol
import com.lladlam.melox.ui.glass.MeloXSymbolIcon
import com.lladlam.melox.ui.glass.MeloXSystemColors
import com.lladlam.melox.ui.glass.MeloXGlassTextField
import com.lladlam.melox.ui.legal.MeloXLegalDocument
import com.lladlam.melox.ui.legal.MeloXLegalDocumentDialog
import com.lladlam.melox.ui.legal.MeloXThirdPartyMusicSourceConsentDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class ServicesAccountAction { Logout, LogoutAll, LogoutPlaybackOnly, Switch }

@Composable
fun ProviderServicesScreen(
    currentSource: MusicSource,
    onSourceSelected: (MusicSource) -> Unit,
    neteaseSession: NeteaseSessionStore,
    onNeteaseLogin: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val sourceRevision by MusicProviderSelectionStore.changes.collectAsStateWithLifecycle()
    val selectedId = remember(sourceRevision) { MusicProviderSelectionStore.selectedSourceId(context) }
    val accountManager = remember(neteaseSession) {
        ProviderAccountManager(context, neteaseSessionStore = neteaseSession)
    }
    var showQQLogin by remember(currentSource) { mutableStateOf(false) }
    var showQishuiLogin by remember(currentSource) { mutableStateOf(false) }
    var showKugouLiteLogin by remember(currentSource) { mutableStateOf(false) }
    var showKuwoLogin by remember(currentSource) { mutableStateOf(false) }
    var showAppleMusicLogin by remember(currentSource) { mutableStateOf(false) }
    var showBilibiliLogin by remember(currentSource) { mutableStateOf(false) }
    var showSpotifyLogin by remember(currentSource) { mutableStateOf(false) }
    var showYouTubeLogin by remember(currentSource) { mutableStateOf(false) }
    var loginRevision by remember(currentSource) { mutableStateOf(0) }
    // 退出/过期标记变化时账号区重组（retained 缓存失效信号）。
    val retainedRevision = RetainedInvalidation.version
    var pendingAction by remember { mutableStateOf<Pair<MusicSource, ServicesAccountAction>?>(null) }
    var unifiedEnabled by remember { mutableStateOf(MusicProviderSelectionStore.unifiedEnabled(context)) }
    var unifiedSources by remember { mutableStateOf(MusicProviderSelectionStore.unifiedSources(context)) }
    var thirdPartySourcesEnabled by remember {
        mutableStateOf(
            com.lladlam.melox.playback.PlaybackFallbackModeStore
                .thirdPartyConsentCurrent(context),
        )
    }
    var membershipFallbackOnly by remember { mutableStateOf(ThirdPartyMusicSourceConsentStore.membershipFallbackOnly(context)) }
    var showThirdPartySourceConsent by remember { mutableStateOf(false) }
    var showThirdPartySourceAgreement by remember { mutableStateOf(false) }
    // Whole-row toggle taps: the switch gesture does not consume the tap, so
    // a tap on the switch can fire both switch and row. Timestamp guards
    // make the second fire a no-op, matching SettingsToggleRow.
    var lastThirdPartyToggleAt by remember { mutableStateOf(0L) }
    var lastMembershipToggleAt by remember { mutableStateOf(0L) }
    var lastUnifiedToggleAt by remember { mutableStateOf(0L) }
    fun applyThirdPartySourcesEnabled(enabled: Boolean) {
        val now = System.currentTimeMillis()
        if (now - lastThirdPartyToggleAt < 400L) return
        lastThirdPartyToggleAt = now
        if (enabled) {
            showThirdPartySourceConsent = true
        } else {
            ThirdPartyMusicSourceConsentStore.reject(context)
            thirdPartySourcesEnabled = false
        }
    }
    fun applyMembershipFallbackOnly(enabled: Boolean) {
        val now = System.currentTimeMillis()
        if (now - lastMembershipToggleAt < 400L) return
        lastMembershipToggleAt = now
        membershipFallbackOnly = enabled
        ThirdPartyMusicSourceConsentStore.setMembershipFallbackOnly(context, enabled)
    }
    fun applyUnifiedEnabled(enabled: Boolean) {
        val now = System.currentTimeMillis()
        if (now - lastUnifiedToggleAt < 400L) return
        lastUnifiedToggleAt = now
        unifiedEnabled = enabled
        MusicProviderSelectionStore.setUnifiedEnabled(context, enabled)
        unifiedSources = MusicProviderSelectionStore.unifiedSources(context)
    }
    var lxSources by remember { mutableStateOf(LxUserSourceStore.list(context)) }
    var showLxImportDialog by remember { mutableStateOf(false) }
    var lxImportUrl by remember { mutableStateOf("") }
    var lxImportMessage by remember { mutableStateOf<MeloXInlineMessage?>(null) }
    var lxImportBusy by remember { mutableStateOf(false) }
    var pendingLxDelete by remember {
        mutableStateOf<com.lladlam.melox.core.provider.lxuser.LxUserSourceRecord?>(null)
    }
    var showJellyfinDialog by remember { mutableStateOf(false) }
    var jellyfinServerUrl by remember { mutableStateOf(JellyfinSessionStore.read(context).serverUrl) }
    var jellyfinUsername by remember { mutableStateOf(JellyfinSessionStore.read(context).userName) }
    var jellyfinPassword by remember { mutableStateOf("") }
    var jellyfinError by remember { mutableStateOf<String?>(null) }
    var jellyfinBusy by remember { mutableStateOf(false) }
    var jellyfinTrustServer by remember { mutableStateOf(false) }
    var jellyfinForceTranscode by remember {
        mutableStateOf(com.lladlam.melox.core.provider.jellyfin.JellyfinPreferences.forceTranscode(context))
    }
    val localRepository = remember(context) { LocalMusicRepository(context) }
    var localTrackCount by remember { mutableStateOf(0) }
    var localScanRoots by remember { mutableStateOf(emptyList<LocalScanRoot>()) }
    var localStateRevision by remember { mutableIntStateOf(0) }
    var localScanBusy by remember { mutableStateOf(false) }
    var localScanMessage by remember { mutableStateOf<MeloXInlineMessage?>(null) }
    val scope = rememberCoroutineScope()
    val localScanner = remember(context) { LocalMediaScanner(context, localRepository) }
    fun scanLocalMusic() {
        if (localScanBusy) return
        localScanBusy = true
        localScanMessage = null
        scope.launch {
            runCatching { localScanner.scanAll() }
                .onSuccess { records ->
                    localTrackCount = records.size
                    localScanMessage = MeloXInlineMessage.success(
                        resources.getString(R.string.provider_scanned_count, records.size),
                    )
                    localStateRevision++
                }
                .onFailure {
                    localScanMessage = MeloXInlineMessage.error(
                        it.meloXUserMessage(resources.getString(R.string.provider_scan_failed)),
                    )
                }
            localScanBusy = false
        }
    }
    LaunchedEffect(localStateRevision) {
        val snapshot = withContext(Dispatchers.IO) {
            localRepository.tracks().size to localRepository.scanRoots()
        }
        localTrackCount = snapshot.first
        localScanRoots = snapshot.second
    }
    val localPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) scanLocalMusic() else localScanMessage = MeloXInlineMessage.error(
            resources.getString(R.string.provider_audio_permission),
        )
    }
    val localTreeLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val saved = runCatching {
            val flags = persistableTreeFlags(context, uri)
            localRepository.addScanRoot(LocalScanRoot(uri.toString(), flags))
        }.onFailure {
            localScanMessage = MeloXInlineMessage.error(
                it.meloXUserMessage(resources.getString(R.string.provider_folder_auth_failed)),
            )
        }
        if (saved.isSuccess) scanLocalMusic()
    }
    fun requestLocalScan() {
        if (Build.VERSION.SDK_INT >= 33) {
            localPermissionLauncher.launch(Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            localPermissionLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }
    val lxFileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val failures = mutableListOf<String>()
            var imported = 0
            uris.forEachIndexed { index, uri ->
                runCatching {
                    val script = withContext(Dispatchers.IO) {
                        // Check the declared size before reading anything,
                        // and bound the read itself in case the provider
                        // under-reports (or does not report) the size.
                        val declaredSize = runCatching {
                            context.contentResolver.query(
                                uri,
                                arrayOf(android.provider.OpenableColumns.SIZE),
                                null, null, null,
                            )?.use { cursor ->
                                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else -1L
                            } ?: -1L
                        }.getOrDefault(-1L)
                        require(declaredSize <= LxUserSourceStore.MaxScriptBytes) {
                            "音乐源脚本过大（最大 9 MB）"
                        }
                        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                            val out = java.io.ByteArrayOutputStream()
                            val buffer = ByteArray(8192)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                require(out.size() + count <= LxUserSourceStore.MaxScriptBytes) {
                                    "音乐源脚本过大（最大 9 MB）"
                                }
                                out.write(buffer, 0, count)
                            }
                            out.toByteArray()
                        } ?: error(resources.getString(R.string.provider_source_unreadable))
                        bytes.toString(Charsets.UTF_8)
                    }
                    withContext(Dispatchers.IO) { LxUserSourceStore.import(context, script) }
                }.onSuccess {
                    imported++
                }.onFailure {
                    failures += resources.getString(R.string.provider_file_import_failed, index + 1, it.meloXUserMessage(resources.getString(R.string.provider_import_generic_failed)))
                }
            }
            lxSources = LxUserSourceStore.list(context)
            lxImportMessage = when {
                failures.isEmpty() -> MeloXInlineMessage.success(
                    resources.getString(R.string.provider_imported_count, imported),
                )
                imported > 0 -> MeloXInlineMessage.error(
                    resources.getString(
                        R.string.provider_imported_partial,
                        imported,
                        failures.size,
                        failures.joinToString("\n"),
                    ),
                )
                else -> MeloXInlineMessage.error(failures.joinToString("\n"))
            }
            showLxImportDialog = true
        }
    }

    if (showQishuiLogin && currentSource == MusicSource.Qishui) {
        com.lladlam.melox.ui.account.QishuiLoginScreen(
            onDismiss = { showQishuiLogin = false },
            onLoggedIn = { showQishuiLogin = false; loginRevision++ },
        )
        return
    }
    if (showQQLogin && currentSource == MusicSource.QQMusic) {
        QQMusicLoginScreen(
            onDismiss = { showQQLogin = false },
            onLoggedIn = { showQQLogin = false; loginRevision++ },
        )
        return
    }
    if (showKugouLiteLogin && currentSource == MusicSource.KugouLite) {
        KugouLoginScreen(
            lite = true,
            onDismiss = { showKugouLiteLogin = false },
            onLoggedIn = { showKugouLiteLogin = false; loginRevision++ },
        )
        return
    }
    if (showKuwoLogin && currentSource == MusicSource.Kuwo) {
        KuwoLoginScreen(
            onDismiss = { showKuwoLogin = false },
            onLoggedIn = { showKuwoLogin = false; loginRevision++ },
        )
        return
    }
    if (showAppleMusicLogin && currentSource == MusicSource.AppleMusic) {
        AppleMusicLoginScreen(
            onDismiss = { showAppleMusicLogin = false },
            onLoggedIn = { showAppleMusicLogin = false; loginRevision++ },
        )
        return
    }
    if (showBilibiliLogin && currentSource == MusicSource.Bilibili) {
        BilibiliLoginScreen(
            onDismiss = { showBilibiliLogin = false },
            onLoggedIn = { showBilibiliLogin = false; loginRevision++ },
        )
        return
    }
    if (showSpotifyLogin && currentSource == MusicSource.Spotify) {
        SpotifyLoginScreen(
            onDismiss = { showSpotifyLogin = false },
            onLoggedIn = { showSpotifyLogin = false; loginRevision++ },
        )
        return
    }
    if (showYouTubeLogin && currentSource == MusicSource.YouTubeMusic) {
        YouTubeLoginScreen(
            onDismiss = { showYouTubeLogin = false },
            onLoggedIn = { showYouTubeLogin = false; loginRevision++ },
        )
        return
    }

    LaunchedEffect(loginRevision) {
        if (loginRevision > 0 &&
            accountManager.state(currentSource).loggedIn
        ) {
            SessionExpiry.clear(context, currentSource)
        }
    }
    val currentAccount = remember(loginRevision, currentSource, retainedRevision) {
        accountManager.state(currentSource)
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(top = 18.dp, bottom = MeloXBottomContentClearance),
    ) {
        MeloXIosTopBar(
            title = stringResource(R.string.provider_music_services),
            contentPadding = PaddingValues(horizontal = 0.dp),
            navigation = {
                Box(
                    Modifier
                        .size(44.dp)
                        .clickable(role = Role.Button, onClick = onBack),
                    contentAlignment = Alignment.Center,
                ) {
                    MeloXSymbolIcon(MeloXSymbol.ChevronLeft, Modifier.size(28.dp), MaterialTheme.colorScheme.onBackground, iconSize = 24.sp)
                }
            },
        )
        Spacer(Modifier.size(26.dp))

        ServicesSectionLabel(stringResource(R.string.provider_sources))
        MeloXIosGroupedList(surfaceColor = MaterialTheme.colorScheme.surface) {
            MusicProviderSelectionStore.visibleSources().forEachIndexed { index, source ->
                val account = accountManager.state(source)
                MeloXIosListRow(
                    title = source.displayName,
                    leading = {
                        MeloXSymbolIcon(
                            MeloXSymbol.MusicNote,
                            Modifier.size(25.dp),
                            if (source == selectedId.builtIn) com.lladlam.melox.ui.glass.MeloXBrandRed else MaterialTheme.colorScheme.onSurface.copy(alpha = .70f),
                        )
                    },
                    trailing = if (source == selectedId.builtIn) {
                        { MeloXSymbolIcon(MeloXSymbol.Check, Modifier.size(21.dp), com.lladlam.melox.ui.glass.MeloXBrandRed) }
                    } else null,
                    onClick = { onSourceSelected(source) },
                    showTopSeparator = index > 0,
                )
            }
        }

        Spacer(Modifier.size(24.dp))
        ServicesSectionLabel(stringResource(R.string.provider_current_account))
        PluginServiceSection()
        MeloXIosGroupedList(surfaceColor = MaterialTheme.colorScheme.surface) {
                MeloXIosListRow(
                    title = currentSource.displayName,
                    subtitle = when {
                        currentSource != MusicSource.Local &&
                            remember(currentSource, retainedRevision, loginRevision) {
                                SessionExpiry.isExpired(context, currentSource)
                            } -> SessionExpiry.message(currentSource)
                        currentSource == MusicSource.Local -> stringResource(R.string.provider_local_no_login)
                        currentAccount.unverified -> "Token 已保存但未验证，点按重新验证"
                        currentAccount.loggedIn && !currentAccount.accountId.isNullOrBlank() -> stringResource(R.string.provider_logged_in_id, currentAccount.accountId!!)
                    currentAccount.loggedIn -> stringResource(R.string.provider_logged_in)
                    else -> stringResource(R.string.provider_logged_out_tap)
                },
                leading = { MeloXSymbolIcon(MeloXSymbol.Person, Modifier.size(25.dp), com.lladlam.melox.ui.glass.MeloXBrandRed) },
                // Expired/unverified sessions stay clickable to re-login
                // even though a stored credential makes loggedIn true.
                onClick = if (currentAccount.loggedIn && !currentAccount.unverified &&
                    !SessionExpiry.isExpired(context, currentSource)
                ) null else {
                    {
                        when (currentSource) {
                            MusicSource.Netease -> onNeteaseLogin()
                            MusicSource.QQMusic -> showQQLogin = true
                            MusicSource.Qishui -> showQishuiLogin = true
                            MusicSource.Kugou -> Unit // Retired source; retained only for stored identities.
                            MusicSource.KugouLite -> showKugouLiteLogin = true
                            MusicSource.Kuwo -> showKuwoLogin = true
                            MusicSource.AppleMusic -> showAppleMusicLogin = true
                            MusicSource.Bilibili -> showBilibiliLogin = true
                            MusicSource.Spotify -> showSpotifyLogin = true
                            MusicSource.YouTubeMusic -> showYouTubeLogin = true
                            MusicSource.Jellyfin -> { jellyfinError = null; showJellyfinDialog = true }
                            MusicSource.Local -> Unit
                        }
                    }
                },
                showTopSeparator = false,
            )
            if (currentAccount.loggedIn) {
                MeloXIosListRow(
                    title = stringResource(R.string.provider_switch_account),
                    subtitle = stringResource(R.string.provider_switch_relogin_subtitle),
                    leading = { MeloXSymbolIcon(MeloXSymbol.Refresh, Modifier.size(24.dp), com.lladlam.melox.ui.glass.MeloXBrandRed) },
                    onClick = { pendingAction = currentSource to ServicesAccountAction.Switch },
                )
                MeloXIosListRow(
                    title = stringResource(R.string.provider_logout_title, currentSource.displayName),
                    subtitle = stringResource(R.string.provider_logout_this),
                    leading = { MeloXSymbolIcon(MeloXSymbol.Xmark, Modifier.size(24.dp), com.lladlam.melox.ui.glass.MeloXBrandRed) },
                    onClick = { pendingAction = currentSource to ServicesAccountAction.Logout },
                )
                if (MeloXAccountSessionActions.hasPlaybackAccount(context, currentSource)) {
                    MeloXIosListRow(
                        title = "仅退出播放账号",
                        subtitle = "主账号保持登录，只清除独立播放账号",
                        leading = { MeloXSymbolIcon(MeloXSymbol.Xmark, Modifier.size(24.dp), com.lladlam.melox.ui.glass.MeloXBrandRed) },
                        onClick = { pendingAction = currentSource to ServicesAccountAction.LogoutPlaybackOnly },
                    )
                    MeloXIosListRow(
                        title = "全部退出（主账号 + 播放账号）",
                        subtitle = "独立的播放账号也会一并退出，不再继续用于播放",
                        leading = { MeloXSymbolIcon(MeloXSymbol.Xmark, Modifier.size(24.dp), com.lladlam.melox.ui.glass.MeloXBrandRed) },
                        onClick = { pendingAction = currentSource to ServicesAccountAction.LogoutAll },
                    )
                }
            }
        }

        Spacer(Modifier.size(24.dp))
        if (currentSource == MusicSource.YouTubeMusic && currentAccount.loggedIn) {
            YouTubeAccountControls(onRelogin = { showYouTubeLogin = true })
            Spacer(Modifier.size(24.dp))
        }
        if (currentSource == MusicSource.Local) {
            ServicesSectionLabel(stringResource(R.string.provider_local_library))
            MeloXIosGroupedList(surfaceColor = MaterialTheme.colorScheme.surface) {
                MeloXIosListRow(
                    title = if (localScanBusy) stringResource(R.string.provider_scanning_local) else stringResource(R.string.provider_scan_device),
                    subtitle = stringResource(R.string.provider_scan_subtitle, localTrackCount),
                    leading = { MeloXSymbolIcon(MeloXSymbol.Search, Modifier.size(24.dp), com.lladlam.melox.ui.glass.MeloXBrandRed) },
                    onClick = { requestLocalScan() },
                    showTopSeparator = false,
                )
                MeloXIosListRow(
                    title = stringResource(R.string.provider_add_folder),
                    leading = { MeloXSymbolIcon(MeloXSymbol.Storage, Modifier.size(24.dp), com.lladlam.melox.ui.glass.MeloXBrandRed) },
                    onClick = { localTreeLauncher.launch(null) },
                    showTopSeparator = true,
                )
                localScanMessage?.let { message ->
                    MeloXInlineMessageText(
                        message,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }
                localScanRoots.forEach { root ->
                    MeloXIosListRow(
                        title = stringResource(R.string.provider_authorized_folder),
                        subtitle = root.uri,
                        leading = { Spacer(Modifier.width(25.dp)) },
                        detail = stringResource(R.string.provider_remove),
                        onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) { localRepository.removeScanRoot(root.uri) }
                                runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(root.uri), root.persistedFlags) }
                                localStateRevision++
                                scanLocalMusic()
                            }
                        },
                        showTopSeparator = true,
                    )
                }
            }
            Spacer(Modifier.size(24.dp))
        }
        ServicesSectionLabel(stringResource(R.string.provider_third_party))
        MeloXIosGroupedList(surfaceColor = MaterialTheme.colorScheme.surface) {
            MeloXIosListRow(
                title = "Jellyfin",
                subtitle = if (accountManager.state(MusicSource.Jellyfin).loggedIn) stringResource(R.string.provider_jellyfin_connected) else stringResource(R.string.provider_jellyfin_connect_hint),
                leading = { MeloXSymbolIcon(MeloXSymbol.Devices, Modifier.size(24.dp), com.lladlam.melox.ui.glass.MeloXBrandRed) },
                onClick = { jellyfinError = null; showJellyfinDialog = true },
                showTopSeparator = false,
            )
            MeloXIosListRow(
                title = stringResource(R.string.provider_enable_third_party),
                subtitle = stringResource(R.string.provider_third_party_consent_hint),
                leading = { MeloXSymbolIcon(MeloXSymbol.Info, Modifier.size(24.dp), com.lladlam.melox.ui.glass.MeloXBrandRed) },
                trailing = {
                    MeloXGlassToggle(
                        checked = thirdPartySourcesEnabled,
                        onCheckedChange = { applyThirdPartySourcesEnabled(it) },
                    )
                },
                onClick = { applyThirdPartySourcesEnabled(!thirdPartySourcesEnabled) },
                showTopSeparator = true,
            )
            if (thirdPartySourcesEnabled) {
                MeloXIosListRow(
                    title = stringResource(R.string.provider_membership_fallback),
                    subtitle = stringResource(R.string.provider_membership_fallback_subtitle),
                    leading = { Spacer(Modifier.width(25.dp)) },
                    trailing = {
                        MeloXGlassToggle(
                            checked = membershipFallbackOnly,
                            onCheckedChange = { applyMembershipFallbackOnly(it) },
                        )
                    },
                    onClick = { applyMembershipFallbackOnly(!membershipFallbackOnly) },
                    showTopSeparator = false,
                )
                ResolverSettingsRows()
                MeloXIosListRow(
                    title = stringResource(R.string.provider_view_third_party_terms),
                    subtitle = stringResource(R.string.provider_third_party_terms_subtitle),
                    // 与上方「Meting / CHKSZ / UNM」等无图标行同一左起点（说明文字
                    // 不需要为图标留缩进，否则看起来像多缩进了半格）。
                    onClick = { showThirdPartySourceAgreement = true },
                )
            }
        }

        if (thirdPartySourcesEnabled) {
            Spacer(Modifier.size(24.dp))
            ServicesSectionLabel(stringResource(R.string.provider_added_sources))
            MeloXIosGroupedList(surfaceColor = MaterialTheme.colorScheme.surface) {
                MeloXIosListRow(
                    title = stringResource(R.string.provider_add_source),
                    subtitle = stringResource(R.string.provider_add_source_subtitle),
                    leading = { MeloXSymbolIcon(MeloXSymbol.Plus, Modifier.size(24.dp), com.lladlam.melox.ui.glass.MeloXBrandRed) },
                    onClick = { showLxImportDialog = true; lxImportMessage = null },
                    showTopSeparator = false,
                )
                lxSources.forEach { source ->
                    MeloXIosListRow(
                        title = source.metadata.name ?: source.id,
                        subtitle = listOfNotNull(
                            source.metadata.version?.let { "v$it" },
                            source.metadata.author,
                            source.metadata.expirationTime?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.provider_expires, it) },
                        ).joinToString(" · "),
                        detail = stringResource(R.string.provider_delete),
                        leading = { Spacer(Modifier.width(25.dp)) },
                        onClick = { pendingLxDelete = source },
                    )
                }
            }
        }

        Spacer(Modifier.size(24.dp))
        ServicesSectionLabel(stringResource(R.string.provider_cross_search))
        MeloXIosGroupedList(surfaceColor = MaterialTheme.colorScheme.surface) {
            MeloXIosListRow(
                title = stringResource(R.string.provider_unified_title),
                subtitle = stringResource(R.string.provider_unified_subtitle),
                leading = { MeloXSymbolIcon(MeloXSymbol.Apps, Modifier.size(24.dp), com.lladlam.melox.ui.glass.MeloXBrandRed) },
                trailing = {
                    MeloXGlassToggle(
                        checked = unifiedEnabled,
                        onCheckedChange = { applyUnifiedEnabled(it) },
                    )
                },
                onClick = { applyUnifiedEnabled(!unifiedEnabled) },
                showTopSeparator = false,
            )
            if (unifiedEnabled) {
                MusicProviderSelectionStore.visibleSources().forEach { source ->
                    val account = accountManager.state(source)
                    MeloXIosListRow(
                        title = source.displayName,
                        subtitle = if (account.loggedIn) stringResource(R.string.provider_unified_participates) else stringResource(R.string.provider_unified_skipped),
                        detail = if (source in unifiedSources) stringResource(R.string.provider_enabled) else "",
                        leading = { Spacer(Modifier.width(25.dp)) },
                        onClick = {
                            unifiedSources = MusicProviderSelectionStore.setUnifiedSourceEnabled(
                                context, source, source !in unifiedSources,
                            )
                        },
                    )
                }
            }
        }
    }

    val lastPendingAction = rememberLastNonNull(pendingAction)
    MeloXGlassDialog(visible = pendingAction != null, onDismiss = { pendingAction = null }) {
        lastPendingAction?.let { (source, action) ->
        val isLogout = action != ServicesAccountAction.Switch
        val isLogoutAll = action == ServicesAccountAction.LogoutAll
        MeloXGlassDialogScaffold(
            title = if (isLogout) stringResource(R.string.provider_logout_confirm, source.displayName) else stringResource(R.string.provider_switch_confirm, source.displayName),
            body = if (isLogout) {
                MeloXAccountSessionActions.logoutCopy(context, source) +
                    if (isLogoutAll) "\n\n将同时退出主账号与播放账号。" else ""
            } else stringResource(R.string.provider_switch_short_body),
            cancelText = stringResource(R.string.action_cancel),
            onCancel = { pendingAction = null },
            confirmText = if (isLogoutAll) "全部退出" else if (isLogout) stringResource(R.string.provider_logout) else stringResource(R.string.provider_continue),
            confirmTier = if (isLogout) MeloXDialogButtonTier.Destructive else MeloXDialogButtonTier.BorderedProminent,
            onConfirm = {
                        when (action) {
                            ServicesAccountAction.Logout ->
                                MeloXAccountSessionActions.logoutMain(context, source, neteaseSession)
                            ServicesAccountAction.LogoutAll ->
                                MeloXAccountSessionActions.logoutAll(context, source, neteaseSession)
                            ServicesAccountAction.LogoutPlaybackOnly ->
                                MeloXAccountSessionActions.logoutPlaybackOnly(context, source)
                            ServicesAccountAction.Switch -> {
                                accountManager.prepareAccountSwitch(source)
                                SessionExpiry.clear(context, source)
                                RetainedInvalidation.bump()
                            }
                        }
                        loginRevision++
                        pendingAction = null
                        if (!isLogout) {
                            when (source) {
                                MusicSource.Netease -> onNeteaseLogin()
                                MusicSource.QQMusic -> showQQLogin = true
                                MusicSource.Qishui -> showQishuiLogin = true
                                MusicSource.Kugou -> Unit
                                MusicSource.KugouLite -> showKugouLiteLogin = true
                                MusicSource.Kuwo -> showKuwoLogin = true
                                MusicSource.AppleMusic -> showAppleMusicLogin = true
                                MusicSource.Bilibili -> showBilibiliLogin = true
                                MusicSource.Spotify -> showSpotifyLogin = true
                                MusicSource.YouTubeMusic -> showYouTubeLogin = true
                                MusicSource.Jellyfin -> {
                                    jellyfinError = null
                                    jellyfinPassword = ""
                                    showJellyfinDialog = true
                                }
                                MusicSource.Local -> Unit
                            }
                        }
                    },
        )
        }
    }

    run {
        MeloXThirdPartyMusicSourceConsentDialog(
            visible = showThirdPartySourceConsent,
            onReject = { showThirdPartySourceConsent = false },
            onAccept = {
                ThirdPartyMusicSourceConsentStore.accept(context)
                thirdPartySourcesEnabled = true
                showThirdPartySourceConsent = false
            },
        )
    }
    if (showThirdPartySourceAgreement) {
        MeloXLegalDocumentDialog(
            document = MeloXLegalDocument.ThirdPartyMusicSources,
            onDismiss = { showThirdPartySourceAgreement = false },
        )
    }
    fun importLxFromUrl() {
                        if (lxImportBusy) return
                        lxImportBusy = true
                        lxImportMessage = null
                        val url = lxImportUrl.trim()
                        scope.launch {
                            runCatching {
                                // Script import is code download: HTTPS only,
                                // never cleartext HTTP.
                                require(url.startsWith("https://", ignoreCase = true)) { resources.getString(R.string.provider_invalid_http) }
                                val script = withContext(Dispatchers.IO) {
                                    val request = okhttp3.Request.Builder().url(url).build()
                                    // Public-only DNS guard: an import URL must
                                    // not reach loopback/LAN/link-local hosts.
                                    val client = com.lladlam.melox.core.network.MeloXHttpClient.scriptHttp
                                        .newBuilder().callTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                                        // No https -> http downgrade redirect for
                                        // a code download.
                                        .followSslRedirects(false).build()
                                    client.newCall(request).execute().use { response ->
                                        if (!response.isSuccessful) error(resources.getString(R.string.provider_download_failed, response.code))
                                        require(response.body.contentLength() <= LxUserSourceStore.MaxScriptBytes &&
                                            !response.body.source().request(LxUserSourceStore.MaxScriptBytes + 1)) {
                                            "音乐源脚本过大（最大 9 MB）"
                                        }
                                        response.body.string()
                                    }
                                }
                                withContext(Dispatchers.IO) { LxUserSourceStore.import(context, script) }
                            }.onSuccess {
                                lxSources = LxUserSourceStore.list(context)
                                lxImportUrl = ""
                                lxImportBusy = false
                                showLxImportDialog = false
                            }.onFailure {
                                lxImportBusy = false
                                lxImportMessage = MeloXInlineMessage.error(
                                    it.meloXUserMessage(resources.getString(R.string.provider_import_failed)),
                                )
                            }
                        }
    }
    MeloXGlassDialog(
        visible = showLxImportDialog,
        onDismiss = { if (!lxImportBusy) showLxImportDialog = false },
        busy = lxImportBusy,
    ) {
        MeloXGlassDialogScaffold(
            title = stringResource(R.string.provider_import_lx),
            body = stringResource(R.string.provider_import_lx_hint),
            cancelText = stringResource(R.string.action_cancel),
            onCancel = { showLxImportDialog = false },
            confirmText = if (lxImportBusy) "导入中…" else stringResource(R.string.provider_import),
            busy = lxImportBusy,
            onConfirm = { importLxFromUrl() },
        ) {
            MeloXGlassButton(
                // Android file providers often label .js as application/javascript,
                // octet-stream, or provide no MIME type at all.
                onClick = { lxFileLauncher.launch(arrayOf("*/*")) },
                enabled = !lxImportBusy,
                modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
                style = MeloXGlassButtonStyle.BorderedProminent,
            ) { Text(stringResource(R.string.provider_import_local)) }
            MeloXGlassTextField(
                value = lxImportUrl,
                onValueChange = { lxImportUrl = it },
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                placeholder = { Text("https://.../source.js") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { importLxFromUrl() }),
            )
            lxImportMessage?.let {
                MeloXInlineMessageText(it, modifier = Modifier.padding(top = 7.dp), fontSizeSp = 12)
            }
        }
    }
    fun connectJellyfin() {
                        // Only one connection attempt at a time, and the
                        // credentials are captured here: editing the fields
                        // while the request runs must not change (or let an
                        // older response overwrite) the stored session.
                        if (jellyfinBusy) return
                        jellyfinBusy = true
                        val requestUrl = jellyfinServerUrl.trim()
                        val requestUser = jellyfinUsername.trim()
                        val requestPassword = jellyfinPassword
                        val requestTrust = jellyfinTrustServer
                        scope.launch {
                            runCatching {
                                require(requestUrl.startsWith("http://") || requestUrl.startsWith("https://")) { resources.getString(R.string.provider_invalid_server) }
                                require(requestUser.isNotBlank()) { resources.getString(R.string.provider_username_required) }
                                withContext(Dispatchers.IO) {
                                    JellyfinApiClient(
                                        com.lladlam.melox.core.network.MeloXHttpClient.shared,
                                        trustUserServer = requestTrust,
                                        deviceId = com.lladlam.melox.core.provider.jellyfin
                                            .JellyfinPreferences.deviceId(context),
                                    ).authenticate(requestUrl, requestUser, requestPassword)
                                        .also { JellyfinSessionStore.write(context, it) }
                                }
                            }.onSuccess { jellyfinPassword = ""; jellyfinBusy = false; loginRevision++; showJellyfinDialog = false }
                                .onFailure { jellyfinBusy = false; jellyfinError = it.meloXUserMessage(resources.getString(R.string.provider_jellyfin_failed)) }
                        }
    }
    MeloXGlassDialog(
        visible = showJellyfinDialog,
        onDismiss = { showJellyfinDialog = false },
        busy = jellyfinBusy,
    ) {
        MeloXGlassDialogScaffold(
            title = stringResource(R.string.provider_connect_jellyfin),
            body = stringResource(R.string.provider_jellyfin_hint),
            cancelText = stringResource(R.string.action_cancel),
            onCancel = { showJellyfinDialog = false },
            confirmText = if (jellyfinBusy) stringResource(R.string.provider_connecting) else stringResource(R.string.provider_connect),
            onConfirm = { connectJellyfin() },
            busy = jellyfinBusy,
        ) {
            MeloXGlassTextField(jellyfinServerUrl, { jellyfinServerUrl = it }, Modifier.fillMaxWidth().padding(top = 12.dp), placeholder = { Text("https://music.example.com") }, singleLine = true)
            MeloXGlassTextField(jellyfinUsername, { jellyfinUsername = it }, Modifier.fillMaxWidth().padding(top = 10.dp), placeholder = { Text(stringResource(R.string.provider_username)) }, singleLine = true)
            MeloXGlassTextField(jellyfinPassword, { jellyfinPassword = it }, Modifier.fillMaxWidth().padding(top = 10.dp), placeholder = { Text(stringResource(R.string.provider_password)) }, singleLine = true,
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { connectJellyfin() }))
            Row(
                Modifier.fillMaxWidth().padding(top = 10.dp).clickable { jellyfinTrustServer = !jellyfinTrustServer },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MeloXGlassToggle(checked = jellyfinTrustServer, onCheckedChange = { jellyfinTrustServer = it }, contentDescription = stringResource(R.string.provider_jellyfin_insecure))
                Text(
                    stringResource(R.string.provider_jellyfin_insecure),
                    modifier = Modifier.padding(start = 10.dp).weight(1f),
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = .72f),
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 10.dp).clickable {
                    jellyfinForceTranscode = !jellyfinForceTranscode
                    com.lladlam.melox.core.provider.jellyfin.JellyfinPreferences
                        .setForceTranscode(context, jellyfinForceTranscode)
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MeloXGlassToggle(
                    checked = jellyfinForceTranscode,
                    onCheckedChange = {
                        jellyfinForceTranscode = it
                        com.lladlam.melox.core.provider.jellyfin.JellyfinPreferences
                            .setForceTranscode(context, it)
                    },
                )
                Text(
                    "强制转码（ALAC/APE/DSD 等格式由服务器转成 MP3）",
                    modifier = Modifier.padding(start = 10.dp).weight(1f),
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = .72f),
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
            }
            jellyfinError?.let {
                MeloXInlineMessageText(
                    MeloXInlineMessage.error(it),
                    modifier = Modifier.padding(top = 7.dp),
                    fontSizeSp = 12,
                )
            }
            MeloXGlassButton(
                onClick = {
                    MeloXAccountSessionActions.logoutMain(context, MusicSource.Jellyfin, neteaseSession)
                    jellyfinPassword = ""
                    loginRevision++
                    showJellyfinDialog = false
                },
                enabled = !jellyfinBusy,
                modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
                style = MeloXGlassButtonStyle.Destructive,
            ) { Text(stringResource(R.string.provider_logout)) }
        }
    }

    val lastPendingLxDelete = rememberLastNonNull(pendingLxDelete)
    MeloXGlassDialog(visible = pendingLxDelete != null, onDismiss = { pendingLxDelete = null }) {
        lastPendingLxDelete?.let { source ->
            MeloXGlassDialogScaffold(
                title = "删除音乐源？",
                body = "将删除「${source.metadata.name ?: source.id}」的脚本，删除后需重新导入才能恢复。",
                cancelText = stringResource(R.string.action_cancel),
                onCancel = { pendingLxDelete = null },
                confirmText = stringResource(R.string.provider_delete),
                confirmTier = MeloXDialogButtonTier.Destructive,
                onConfirm = {
                    LxUserSourceStore.remove(context, source.id)
                    lxSources = LxUserSourceStore.list(context)
                    pendingLxDelete = null
                },
            )
        }
    }
}

private fun persistableTreeFlags(context: Context, uri: Uri): Int {
    val resolver = context.contentResolver
    val readWrite = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    val readOnly = Intent.FLAG_GRANT_READ_URI_PERMISSION
    return runCatching {
        resolver.takePersistableUriPermission(uri, readWrite)
        readWrite
    }.getOrElse {
        resolver.takePersistableUriPermission(uri, readOnly)
        readOnly
    }
}

@Composable
private fun ServicesSectionLabel(text: String) {
    Text(
        text,
        modifier = Modifier.padding(start = 8.dp, bottom = 8.dp),
        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.68f),
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
    )
}
