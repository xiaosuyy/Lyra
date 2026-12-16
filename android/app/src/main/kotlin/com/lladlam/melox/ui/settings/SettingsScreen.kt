package com.lladlam.melox.ui.settings

import com.lladlam.melox.ui.meloXUserMessage

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.app.Activity
import android.media.projection.MediaProjectionManager
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lladlam.melox.ui.animation.MeloXPageSpec
import com.lladlam.melox.ui.MeloXInterruptiblePage
import com.lladlam.melox.ui.meloXPageRecede
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationCompat
import com.lladlam.melox.ui.glass.MeloXAsyncImage
import com.lladlam.melox.R
import com.lladlam.melox.BuildConfig
import com.lladlam.melox.core.account.NeteaseSessionStore
import com.lladlam.melox.core.diagnostics.MeloXLogExporter
import com.lladlam.melox.core.diagnostics.MeloXLogDeviceInfo
import com.lladlam.melox.core.provider.bilibili.BilibiliPlaybackAssociationStore
import com.lladlam.melox.core.music.provider.PlaybackAccountSlot
import com.lladlam.melox.core.music.provider.PlaybackAccountStore
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicPlaylistSummary
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.provider.MeloXMusicProviders
import com.lladlam.melox.core.music.provider.MeloXUnifiedFavorites
import com.lladlam.melox.core.music.provider.MeloXFollowedArtistsStore
import com.lladlam.melox.core.provider.local.LocalMusicRepository
import com.lladlam.melox.playback.MeloXRecentPlayStore
import com.lladlam.melox.core.music.provider.ProviderAccountManager
import com.lladlam.melox.core.music.provider.UserLibraryCapability
import com.lladlam.melox.core.library.NeteaseLibraryClient
import com.lladlam.melox.core.sync.webdav.WebDavApiClient
import com.lladlam.melox.core.sync.webdav.WebDavAccountProfileStore
import com.lladlam.melox.core.sync.webdav.WebDavCloudPlaylistsStore
import com.lladlam.melox.core.sync.webdav.WebDavLyraCodec
import com.lladlam.melox.core.sync.webdav.WebDavAuthException
import com.lladlam.melox.core.sync.webdav.WebDavSyncInProgressException
import com.lladlam.melox.core.sync.webdav.WebDavSyncManager
import com.lladlam.melox.core.sync.webdav.WebDavSyncResult
import com.lladlam.melox.core.provider.qqmusic.QQMusicSessionStore
import com.lladlam.melox.core.provider.kugou.KugouSessionStore
import com.lladlam.melox.ui.account.MeloXAccountSessionActions
import com.lladlam.melox.ui.account.RetainedInvalidation
import com.lladlam.melox.ui.account.SessionExpiry
import com.lladlam.melox.ui.backup.MeloXLocalBackupSection
import com.lladlam.melox.ui.update.MeloXInAppUpdateSection
import com.lladlam.melox.ui.account.QQMusicLoginScreen
import com.lladlam.melox.ui.account.KugouLoginScreen
import com.lladlam.melox.ui.account.MeloXNeteaseLoginActivity
import com.lladlam.melox.playback.ProviderPlaybackQualityRuntime
import com.lladlam.melox.playback.PlaybackFallbackMode
import com.lladlam.melox.playback.PlaybackFallbackModeStore
import com.lladlam.melox.core.audio.MusicQuality
import com.lladlam.melox.core.audio.MusicQualityPreferences
import com.lladlam.melox.core.download.MeloXDownloadStore
import com.lladlam.melox.core.download.MeloXProviderDownloadStore
import com.lladlam.melox.core.network.MeloXMessageContact
import com.lladlam.melox.core.network.MeloXPrivateMessage
import com.lladlam.melox.core.network.NeteaseMusicOperationsClient
import com.lladlam.melox.core.network.NeteaseSearchClient
import com.lladlam.melox.core.network.MeloXHttpClient
import com.lladlam.melox.core.network.MeloXGitHubRouting
import com.lladlam.melox.core.network.MeloXGitHubSource
import com.lladlam.melox.core.network.parseNeteaseListenTogetherInvitation
import com.lladlam.melox.core.recommendation.LocalAnalysisStage
import com.lladlam.melox.core.recommendation.LocalRecommendationEngine
import com.lladlam.melox.core.recommendation.LocalRecommendationStore
import com.lladlam.melox.core.recognition.SongRecognitionClient
import com.lladlam.melox.core.recognition.SongRecognitionResult
import com.lladlam.melox.core.update.MeloXRelease
import com.lladlam.melox.core.update.MeloXDevCommit
import com.lladlam.melox.core.update.MeloXUpdateClient
import com.lladlam.melox.playback.PlaybackCommands
import com.lladlam.melox.playback.MeloXAutoMixFadeCurve
import com.lladlam.melox.playback.MeloXAutoMixDiagnostics
import com.lladlam.melox.playback.MeloXAutoMixFallback
import com.lladlam.melox.playback.MeloXAutoMixMode
import com.lladlam.melox.playback.MeloXAutoMixSettings
import com.lladlam.melox.playback.MeloXEqualizerController
import com.lladlam.melox.playback.MeloXPlaybackQueueStore
import com.lladlam.melox.playback.PlaybackReportingPreferences
import com.lladlam.melox.playback.MeloXPlaybackModePreferences
import com.lladlam.melox.playback.MeloXAudioAnalysisPreferences
import com.lladlam.melox.playback.MeloXPlaybackService
import com.lladlam.melox.playback.MeloXMediaCache
import com.lladlam.melox.playback.MeloXListenTogetherCoordinator
import com.lladlam.melox.platform.floating.MeloXFloatingLyricsService
import com.lladlam.melox.platform.xiaomi.HyperOsFocusBridge
import com.lladlam.melox.ui.MeloXBottomContentClearance
import com.lladlam.melox.ui.MeloXPinkCat
import com.lladlam.melox.ui.hotStringResource
import com.lladlam.melox.ui.hotText
import com.lladlam.melox.ui.glass.MeloXGlassTextField
import com.lladlam.melox.ui.glass.MeloXDialogButton
import com.lladlam.melox.ui.glass.MeloXDialogButtonTier
import com.lladlam.melox.ui.glass.MeloXGlassDialog
import com.lladlam.melox.ui.glass.MeloXGlassDialogScaffold
import com.lladlam.melox.ui.glass.MeloXInlineMessage
import com.lladlam.melox.ui.glass.MeloXInlineMessageText
import com.lladlam.melox.ui.glass.MeloXToast
import com.lladlam.melox.ui.glass.rememberLastNonNull
import com.lladlam.melox.ui.glass.MeloXGlassButton
import com.lladlam.melox.ui.glass.MeloXGlassButtonStyle
import com.lladlam.melox.ui.glass.MeloXGlassToggle
import com.lladlam.melox.ui.glass.MeloXLiquidSlider
import com.lladlam.melox.ui.glass.MeloXSettingsDropdown
import com.lladlam.melox.ui.glass.MeloXShapes
import com.lladlam.melox.ui.glass.MeloXTypography
import com.lladlam.melox.ui.glass.MeloXIosGroupedList
import com.lladlam.melox.ui.glass.MeloXIosListRow
import com.lladlam.melox.ui.glass.MeloXIosTopBar
import com.lladlam.melox.ui.glass.MeloXPinnedListPage
import com.lladlam.melox.ui.layout.rememberMeloXStableStatusBarHeight
import com.lladlam.melox.ui.glass.MeloXSymbol
import com.lladlam.melox.ui.glass.MeloXSymbolIcon
import com.lladlam.melox.ui.glass.MeloXSymbolVariant
import com.lladlam.melox.ui.glass.MeloXBrandRed
import com.lladlam.melox.ui.glass.MeloXDestructiveRed
import com.lladlam.melox.ui.glass.meloXContentSurface
import com.lladlam.melox.ui.glass.meloXLiquidButton
import com.lladlam.melox.ui.legal.MELOX_LEGAL_VERSION
import com.lladlam.melox.ui.legal.MeloXLegalDocument
import com.lladlam.melox.ui.legal.MeloXLegalDocumentDialog
import com.lladlam.melox.ui.legal.MeloXLegalLinks
import com.lladlam.melox.lan.MeloXLanPermissions
import com.lladlam.melox.lan.MeloXLanRuntime
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import com.lladlam.melox.ui.theme.MeloXOnDemandFont
import com.lladlam.melox.ui.theme.MeloXFontPolicy

// ⚠ 必须 public：`MeloXSettingsDetailActivity.launch(context, route, source)` 是 public 的
//   Activity 入口，签名里出现 internal 类型会直接编译不过（public 函数暴露 internal 类型）。
enum class SettingsRoute(private val fallbackTitle: String, private val titleRes: Int = 0) {
    Playback("播放", R.string.settings_route_playback),
    PlayerAppearance("外观", R.string.settings_route_appearance),
    Lyrics("歌词", R.string.settings_route_lyrics),
    SystemPlayback("系统歌词显示", R.string.settings_route_system_playback),
    SkylineLyrics("全屏天际歌词", R.string.settings_route_skyline),
    FloatingLyrics("悬浮窗歌词", R.string.settings_route_floating),
    Plugins("音乐源插件"),
    ContentFeatures("功能模块", R.string.settings_route_features),
    Recognition("听歌识曲", R.string.settings_route_recognition),
    Messages("私信与站内分享", R.string.settings_route_messages),
    ListenTogether("一起听", R.string.settings_route_listen_together),
    KugouLiteVip("签到领会员"),
    Content("内容", R.string.settings_route_content),
    Storage("存储管理", R.string.settings_route_storage),
    TabLayout("页面与标签栏", R.string.settings_route_tabs),
    WebDav("WebDAV 账号"),
    WebDavHistory("听歌历史"),
    WebDavCloudPlaylists("云端歌单"),
    WebDavArtists("关注艺人"),
    General("通用", R.string.settings_route_general),
    About("关于 Lyra", R.string.settings_route_about),
    Legal("隐私政策与免责声明", R.string.settings_route_legal),
    Privacy("隐私与本地算法", R.string.settings_route_privacy),
    Developer("开发者选项", R.string.settings_route_developer),
    Experimental("测试功能尝鲜", R.string.settings_route_experimental),
    DailyHistory("历史日推", R.string.settings_route_daily_history);

    val title: String
        @Composable get() = if (titleRes == 0) fallbackTitle else stringResource(titleRes)
}

private data class SettingsItem(
    val route: SettingsRoute,
    val subtitle: String,
    val symbol: MeloXSymbol,
    val keywords: String,
)

private data class SettingsSection(val title: String, val items: List<SettingsItem>)

private val SettingsSections = listOf(
    SettingsSection("应用", listOf(
        SettingsItem(SettingsRoute.General, "语言、主题、启动行为与链接处理", MeloXSymbol.Settings, "语言 language 歌词语言 lyrics language 简体 繁體 English 日本語 主题 浅色 深色 跟随系统 默认页面 剪贴板 分屏 split screen 双栏 底部栏 导航栏 字体 font 系统字体 MiSans 迷你播放器 miniplayer 左下 右下 左边 右边 左上 右上"),
        SettingsItem(SettingsRoute.PlayerAppearance, "背景、封面动画与屏幕常亮", MeloXSymbol.Sparkles, "模糊 色彩 饱和度 封面 自动锁屏"),
        SettingsItem(SettingsRoute.Content, "地区、歌单信息和发现内容", MeloXSymbol.Apps, "华语 欧美 韩国 日本 播放量 内容"),
        SettingsItem(SettingsRoute.Playback, "音质、播放行为与自动混音", MeloXSymbol.MusicNote, "高品质 无损 上一首 页面记忆 心动模式 交叉淡化 播放 听歌上报 上报 均衡器 EQ 保存队列"),
        SettingsItem(SettingsRoute.Lyrics, "翻译、罗马音、逐字与歌词交互", MeloXSymbol.Quote, "Apple Music EVA 文字PV 字体 YRC 翻译 罗马音 歌词 天际歌词 全屏歌词 skyline"),
        SettingsItem(SettingsRoute.SkylineLyrics, "全屏天际歌词的字体、氛围字与漂移", MeloXSymbol.Sparkles, "天际歌词 全屏歌词 skyline 氛围字 歌词"),
        SettingsItem(SettingsRoute.FloatingLyrics, "悬浮窗歌词、字号与副歌词", MeloXSymbol.List, "悬浮歌词 悬浮窗 floating lyrics 歌词"),
        SettingsItem(SettingsRoute.SystemPlayback, "系统歌词显示与局域网设备", MeloXSymbol.Message, "系统歌词 局域网 LAN PIN 投屏 附近设备 配对 trusted"),
    SettingsItem(SettingsRoute.Storage, "空间统计、下载与缓存清理", MeloXSymbol.Storage, "下载 存储 缓存 清理 数据库 备份 backup 导出 导入 本地备份"),
    )),
    SettingsSection("扩展", listOf(
        SettingsItem(SettingsRoute.Plugins, "导入和管理动态音乐源插件", MeloXSymbol.Apps, "插件 plugin 音源 导入 SDK"),
        SettingsItem(SettingsRoute.ContentFeatures, "播客、云盘、最近播放等模块", MeloXSymbol.List, "播客 广播 云盘 最近播放 下载"),
        SettingsItem(SettingsRoute.Recognition, "麦克风音频指纹与持续识别", MeloXSymbol.Microphone, "听歌识曲 麦克风 指纹 Shazam 持续识别"),
        SettingsItem(SettingsRoute.Messages, "联系人、会话历史与文字私信", MeloXSymbol.Mail, "私信 联系人 会话 分享 网易云"),
        SettingsItem(SettingsRoute.ListenTogether, "创建、加入和管理网易云一起听房间", MeloXSymbol.Message, "一起听 房间 邀请 同步"),
        SettingsItem(SettingsRoute.KugouLiteVip, "酷狗概念版每日签到与会员领取", MeloXSymbol.Sparkles, "酷狗 概念版 签到 领取 会员 VIP 畅听"),
        SettingsItem(SettingsRoute.TabLayout, "首页、标签栏与音乐库页面", MeloXSymbol.Apps, "首页 标签栏 排序 推荐 歌单 历史"),
    )),
    SettingsSection("历史", listOf(
        SettingsItem(SettingsRoute.DailyHistory, "自动归档每天查看的每日推荐，可按日期回看", MeloXSymbol.Clock, "历史 日推 每日推荐 归档 日历 回看 记录 history daily archive calendar"),
    )),
    SettingsSection("关于", listOf(
        SettingsItem(SettingsRoute.About, "版本、项目主页与开源信息", MeloXSymbol.Info, "GitHub 更新 开源 许可"),
        SettingsItem(SettingsRoute.Legal, "查看隐私政策、免责声明与同意版本", MeloXSymbol.PictureInPicture, "隐私 政策 免责声明 法律 条款 数据"),
        SettingsItem(SettingsRoute.Privacy, "本地算法、个性化同意与数据清除", MeloXSymbol.Info, "隐私 本地算法 个性化 同意 撤回 清除数据 屏蔽 推荐算法 privacy"),
        SettingsItem(SettingsRoute.Developer, "播放器诊断与迁移状态", MeloXSymbol.Bug, "BeatNet 节拍 调试 日志"),
        SettingsItem(SettingsRoute.Experimental, "预览尚未稳定的新功能", MeloXSymbol.Sparkles, "实验 测试 歌词 强绑定 MCP CLI 命令行 本地服务器 token 令牌"),
    )),
)

/**
 * 设置**主页**（列表 + 搜索）。
 *
 * ⚠⚠ 2026-10-02：详情页**不再**在这里以覆盖层形式推出，改成启动
 * [MeloXSettingsDetailActivity]（真实 Activity）⇒ 整页推入/退回的转场由平台负责。
 * 原先那套（`MeloXInterruptiblePage` + `AnimatedContent` 弹簧位移 + `meloXPageRecede`
 * 让列表页退让 + 自研 `PredictiveBackHandler` + 延后一帧可见）**整块删掉**，原因见
 * `ui/MeloXPageTransitions.kt` 里 `MeloXPageHost` 的说明：应用内重放系统已经做得更好的事，
 * 结果是转场被组合/绘制帧牵连，快速连续打断必然顿挫。
 *
 * ⚠ 深链（原来靠 `initialRouteRequest` 传进来的那些）现在同样直接启动
 * [MeloXSettingsDetailActivity]，见 `MeloXApp` 里 `settingsRouteRequest` 的两个调用点。
 */
@Composable
fun SettingsScreen(
    session: NeteaseSessionStore,
    source: MusicSource = MusicSource.Netease,
    onLogin: () -> Unit,
    onOpenAccount: (() -> Unit)? = null,
    onOpenServices: (() -> Unit)? = null,
    onOpenMessages: (() -> Unit)? = null,
    sourceId: com.lladlam.melox.core.music.model.SourceId = com.lladlam.melox.core.music.model.SourceId.fromBuiltIn(source),
) {
    val context = LocalContext.current
    var search by remember { mutableStateOf("") }
    // Section headers are tappable. Persist the collapsed titles in the saved
    // instance state so returning from a detail page does not expand everything.
    var collapsedSections by remember {
        mutableStateOf(MeloXSettingsPreferences.string(context, "settings_collapsed_sections", ""))
    }
    val collapsed = remember(collapsedSections) {
        collapsedSections.split('|').filter(String::isNotBlank).toSet()
    }
    // 设置主页的滚动位置：详情页现在是另一个 Activity，本组合在它盖住期间仍然存活，
    // 退回时列表位置自然保持（`rememberScrollState` 由 `rememberSaveable` 兜底）。
    val rootScrollState = rememberScrollState()

    LaunchedEffect(Unit) {
        MeloXSettingsPreferences.initialize(context)
        collapsedSections = MeloXSettingsPreferences.string(context, "settings_collapsed_sections", "")
    }
    LaunchedEffect(Unit) {
        if (LocalRecommendationStore.isAlgorithmEnabled(context) && LocalRecommendationStore.hasPersonalizationConsent(context)) {
            LocalRecommendationEngine.start(context)
        }
    }
    LaunchedEffect(session.cookie) {
        if (session.isLoggedIn) session.refreshProfile()
    }
    // 资料刷新以鉴权错误失败 = 登录已过期：标记后账号区给出重新登录提示，
    // 而不是各页只报通用加载失败。成功拿到 profile 时清除标记。
    LaunchedEffect(session.errorMessage, session.profile) {
        if (session.profile != null) {
            SessionExpiry.clear(context, MusicSource.Netease)
        } else if (session.isLoggedIn &&
            SessionExpiry.looksLikeAuthFailure(session.errorMessage?.let { Exception(it) })
        ) {
            SessionExpiry.markExpired(context, MusicSource.Netease)
        }
    }

    val normalized = search.trim().lowercase()
    val visibleSections = SettingsSections.mapNotNull { section ->
        val filtered = section.items.filter { item ->
            val supported = when (item.route) {
                SettingsRoute.Messages, SettingsRoute.ListenTogether -> sourceId.builtIn == MusicSource.Netease
                SettingsRoute.KugouLiteVip -> sourceId.builtIn == MusicSource.KugouLite
                // 开发者选项在正式版是空白页：release 直接不给入口。
                SettingsRoute.Developer -> BuildConfig.DEBUG
                else -> true
            }
            supported && (normalized.isBlank() || listOf(item.route.title, item.subtitle, item.keywords)
                .joinToString(" ").lowercase().contains(normalized))
        }
        filtered.takeIf { it.isNotEmpty() }?.let { SettingsSection(section.title, it) }
    }

    // ⚠ 2026-09-29：状态栏避让必须放在 `verticalScroll` **之后**（即滚动内容的内边距里）。
    //   原来 `.statusBarsPadding()` 打在 `verticalScroll` 之前 ⇒ 滚动视口被压到状态栏下缘
    //   (41dp)，滚上去的内容一律在 y=41dp 被裁掉、**永远进不了状态栏/挖孔区域**。
    //   改成内边距后静止态位置不变（18+41），滚动时头部从状态栏底下穿出。
    val statusBarTop = rememberMeloXStableStatusBarHeight()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rootScrollState)
            .padding(horizontal = 20.dp)
            .padding(top = 18.dp + statusBarTop, bottom = MeloXBottomContentClearance),
    ) {
        MeloXIosTopBar(
            title = stringResource(R.string.tab_settings),
            modifier = Modifier.padding(horizontal = 0.dp),
            contentPadding = PaddingValues(horizontal = 0.dp),
        )
        Spacer(Modifier.height(14.dp))
        SettingsSearchField(value = search, onValueChange = { search = it })
        Spacer(Modifier.height(20.dp))

        val accountCardMatches = normalized.isBlank() ||
            stringResource(R.string.settings_account_keywords).contains(normalized) ||
            listOf("webdav", "同步", "云端歌单", "云同步", "备份", "账号", "登录").any {
                it.contains(normalized) || normalized.contains(it)
            }
        if (accountCardMatches) {
            // Plugin main source must not hide the account card: WebDAV and
            // the music-services page (the only way back to a built-in
            // source) stay reachable, plugin accounts go below it.
            SettingsAccountCard(
                onOpenAccount = onOpenAccount,
                onOpenWebDavAccount = { MeloXSettingsDetailActivity.launch(context, SettingsRoute.WebDav, source) },
                onOpenServices = onOpenServices,
            )
            if (sourceId.builtIn == null) {
                Spacer(Modifier.height(16.dp))
                com.lladlam.melox.ui.provider.PluginServiceSection()
            }
            Spacer(Modifier.height(24.dp))
        }

        visibleSections.forEach { section ->
            val sectionTitle = stringResource(when (section.title) {
                "应用" -> R.string.settings_section_app
                "扩展" -> R.string.settings_section_more
                "历史" -> R.string.settings_section_history
                else -> R.string.settings_section_about
            })
            // Search results must stay visible even when their section is collapsed.
            val expanded = normalized.isNotBlank() || section.title !in collapsed
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        val next = if (section.title in collapsed) collapsed - section.title else collapsed + section.title
                        collapsedSections = next.joinToString("|")
                        MeloXSettingsPreferences.setString(context, "settings_collapsed_sections", collapsedSections)
                    }
                    .padding(start = 8.dp, end = 8.dp, bottom = 8.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SettingsGroupTitle(sectionTitle, Modifier.weight(1f))
                MeloXSymbolIcon(
                    symbol = MeloXSymbol.ChevronRight,
                    modifier = Modifier.size(18.dp).rotate(if (expanded) 90f else 0f),
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.38f),
                )
            }
            if (expanded) {
                SettingsSectionCard(section) { selected ->
                    if (selected == SettingsRoute.Messages && onOpenMessages != null) {
                        onOpenMessages()
                    } else {
                        // 详情页是**独立 Activity** ⇒ 整页推入转场由平台负责（可连续打断、
                        // 带系统屏幕圆角、支持预测式返回）。见 [MeloXSettingsDetailActivity]。
                        MeloXSettingsDetailActivity.launch(context, selected, source)
                    }
                }
                Spacer(Modifier.height(22.dp))
            }
        }

        if (visibleSections.isEmpty() && !accountCardMatches && normalized.isNotBlank()) {
            Text(
                stringResource(R.string.settings_search_empty),
                modifier = Modifier.padding(vertical = 36.dp),
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.48f),
            )
        }

        if (normalized.isBlank()) {
            SettingsResetCard()
            Spacer(Modifier.height(18.dp))
            if (session.isLoggedIn) {
                // Logout is destructive and was firing on a single tap here,
                // unlike every other logout entry which confirms first.
                var pendingLogoutAll by remember { mutableStateOf<Boolean?>(null) }
                val lastPendingLogoutAll = rememberLastNonNull(pendingLogoutAll)
                MeloXGlassDialog(visible = pendingLogoutAll != null, onDismiss = { pendingLogoutAll = null }) {
                    lastPendingLogoutAll?.let { all ->
                        MeloXGlassDialogScaffold(
                            title = if (all) "全部退出网易云？" else "退出网易云主账号？",
                            body = MeloXAccountSessionActions.logoutCopy(context, MusicSource.Netease) +
                                if (all) "\n\n将同时退出主账号与播放账号。" else "",
                            cancelText = stringResource(R.string.action_cancel),
                            onCancel = { pendingLogoutAll = null },
                            confirmText = if (all) "全部退出" else "退出登录",
                            confirmTier = MeloXDialogButtonTier.Destructive,
                            onConfirm = {
                                if (all) {
                                    MeloXAccountSessionActions.logoutAll(context, MusicSource.Netease, session)
                                } else {
                                    MeloXAccountSessionActions.logoutMain(context, MusicSource.Netease, session)
                                }
                                pendingLogoutAll = null
                            },
                        )
                    }
                }
                // RetainedInvalidation.version 让过期标记变化时本区重组。
                val expiryRevision = RetainedInvalidation.version
                if (remember(expiryRevision) {
                        SessionExpiry.isExpired(context, MusicSource.Netease)
                    }
                ) {
                    MeloXInlineMessageText(
                        MeloXInlineMessage.error(
                            SessionExpiry.message(MusicSource.Netease) + " 点此重新登录。",
                        ),
                        modifier = Modifier.padding(bottom = 10.dp)
                            .clickable { onLogin() },
                    )
                }
                if (MeloXAccountSessionActions.hasPlaybackAccount(context, MusicSource.Netease)) {
                    Text(
                        MeloXAccountSessionActions.logoutCopy(context, MusicSource.Netease),
                        modifier = Modifier.padding(bottom = 10.dp),
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = .58f),
                    )
                    SettingsDangerButton("退出主账号") { pendingLogoutAll = false }
                    Spacer(Modifier.height(10.dp))
                    SettingsDangerButton("全部退出（主账号 + 播放账号）") { pendingLogoutAll = true }
                } else {
                    SettingsDangerButton(stringResource(R.string.settings_sign_out)) {
                        pendingLogoutAll = false
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSearchField(value: String, onValueChange: (String) -> Unit) {
    MeloXGlassTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        leadingContent = {
            MeloXSymbolIcon(
                symbol = MeloXSymbol.Search,
                modifier = Modifier.size(20.dp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .55f),
            )
        },
        placeholder = { Text(stringResource(R.string.settings_search_placeholder), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .42f), fontSize = 16.sp) },
        textStyle = androidx.compose.ui.text.TextStyle(
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 16.sp,
            lineHeight = 21.sp,
        ),
    )
}

@Composable
private fun SettingsAccountCard(
    onOpenAccount: (() -> Unit)? = null,
    onOpenWebDavAccount: () -> Unit,
    onOpenServices: (() -> Unit)?,
) {
    val context = LocalContext.current
    val accent = MeloXBrandRed
    val storage = remember(context) { WebDavSyncManager.get(context).storage() }
    SettingsGroupTitle(stringResource(R.string.accessibility_account))
    MeloXIosGroupedList(surfaceColor = MaterialTheme.colorScheme.surface) {
        if (onOpenAccount != null) {
            MeloXIosListRow(
                title = "网易云账号",
                leading = { SettingsLeadingIcon(MeloXSymbol.Person, variant = MeloXSymbolVariant.Emphasized) },
                chevronTint = accent,
                onClick = onOpenAccount,
                showTopSeparator = false,
            )
        }
        if (storage.isConfigured()) {
            // WebDAV 账号行：profile 本体是 SharedPreferences 快照（非状态），
            // 必须显式订阅 [WebDavAccountProfileStore.revision] 才会在改名/换头像/
            // 同步合入远端资料后刷新。
            val profileRevision = WebDavAccountProfileStore.revision
            val username = storage.getUsername().orEmpty()
            val profile = remember(profileRevision, username) {
                WebDavAccountProfileStore.profile(context, username)
            }
            val displayName = profile.displayName.ifBlank { username }
            MeloXIosListRow(
                title = displayName,
                leading = {
                    val avatarPath = profile.avatarUri
                    if (avatarPath != null) {
                        MeloXAsyncImage(
                            model = File(avatarPath),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(30.dp).clip(CircleShape),
                        )
                    } else {
                        SettingsLeadingIcon(MeloXSymbol.Person, variant = MeloXSymbolVariant.Emphasized)
                    }
                },
                detail = "WebDAV",
                chevronTint = accent,
                onClick = onOpenWebDavAccount,
                showTopSeparator = onOpenAccount != null,
            )
        } else {
            MeloXIosListRow(
                title = "WebDAV 登录",
                leading = { SettingsLeadingIcon(MeloXSymbol.Person, variant = MeloXSymbolVariant.Emphasized) },
                chevronTint = accent,
                onClick = onOpenWebDavAccount,
                showTopSeparator = onOpenAccount != null,
            )
        }
        if (onOpenServices != null) {
            MeloXIosListRow(
                title = stringResource(R.string.tab_services),
                leading = { SettingsLeadingIcon(MeloXSymbol.MusicNote) },
                chevronTint = accent,
                onClick = onOpenServices,
                showTopSeparator = true,
            )
        }
    }
}

@Composable
private fun SettingsSectionCard(section: SettingsSection, onOpen: (SettingsRoute) -> Unit) {
    val accent = MeloXBrandRed
    MeloXIosGroupedList(surfaceColor = MaterialTheme.colorScheme.surface) {
        section.items.forEach { item ->
            MeloXIosListRow(
                title = item.route.title,
                leading = { SettingsLeadingGlyph(item.symbol) },
                chevronTint = accent,
                onClick = { onOpen(item.route) },
                showTopSeparator = item != section.items.first(),
            )
        }
    }
}

@Composable
internal fun SettingsDetailScreen(route: SettingsRoute, source: MusicSource, session: NeteaseSessionStore, onBack: () -> Unit) {
    val context = LocalContext.current
    // 历史日推需要在「日历页」与「全屏歌单详情页」之间整体切换形态；塞进下方
    // item { Column { ... } } 会让详情页的 fillMaxSize + 自带 LazyColumn 拿到无限
    // 高度约束并造成同向嵌套滚动异常，故在此提前分派，其余路由完全不受影响。
    if (route == SettingsRoute.DailyHistory) {
        DailyHistoryRoute(title = route.title, onBack = onBack)
        return
    }
    MeloXPinnedListPage(
        title = route.title,
        onNavigateBack = onBack,
        bottomPadding = MeloXBottomContentClearance,
    ) {
        item(key = "settings-detail:${route.name}") {
            Column {
                when (route) {
                    SettingsRoute.Playback -> PlaybackSettings(context)
                    SettingsRoute.PlayerAppearance -> PlayerAppearanceSettings(context)
                    SettingsRoute.Lyrics -> LyricsSettings(context, source)
                    SettingsRoute.SystemPlayback -> SystemPlaybackSettings(context)
                    SettingsRoute.FloatingLyrics -> FloatingLyricsSettings(context)
                    SettingsRoute.ContentFeatures -> ContentFeatureSettings(context)
                    SettingsRoute.Recognition -> MeloXRecognitionPanel(context)
                    SettingsRoute.Messages -> MessagesSettings(context)
                    SettingsRoute.ListenTogether -> ListenTogetherSettings(context)
                    SettingsRoute.KugouLiteVip -> {
                        if (source == MusicSource.KugouLite) {
                            KugouLiteVipSettings()
                        } else {
                            SettingsInfoCard("此页仅适用于酷狗概念版音源。请先在「音乐服务」中切换到酷狗概念版，再回来签到领取会员。")
                        }
                    }
                    SettingsRoute.Content -> ContentSettings(context)
                    SettingsRoute.Storage -> StorageSettings(context)
                    SettingsRoute.TabLayout -> TabLayoutSettings(context)
                    SettingsRoute.WebDav -> WebDavAccountSettings(context, source)
    SettingsRoute.WebDavHistory -> WebDavHistoryPage(context)
    SettingsRoute.WebDavCloudPlaylists -> WebDavCloudPlaylistsPage(context)
    SettingsRoute.WebDavArtists -> WebDavArtistsPage(context)
                    SettingsRoute.General -> GeneralSettings(context)
                    SettingsRoute.About -> AboutSettings(context)
                    SettingsRoute.Plugins -> PluginSettings()
                    SettingsRoute.Legal -> LegalSettings(context)
                    SettingsRoute.Privacy -> PrivacySettings(context)
                    SettingsRoute.SkylineLyrics -> SkylineLyricsSettings(context)
                    SettingsRoute.Developer -> if (BuildConfig.DEBUG) DeveloperSettings()
                    SettingsRoute.Experimental -> ExperimentalSettings(context, source, session)
                    else -> {}
                }
            }
        }
    }
}

@Composable
private fun LegalSettings(context: android.content.Context) {
    var selectedDocument by remember { mutableStateOf<MeloXLegalDocument?>(null) }
    val consentVersion = remember {
        MeloXSettingsPreferences.string(context, "legal_consent_version")
    }

    SettingsGlassGroup {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.settings_legal_documents), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Text(
                text = "当前文本版本：$MELOX_LEGAL_VERSION",
                modifier = Modifier.padding(top = 7.dp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .62f),
                fontSize = 13.sp,
                lineHeight = 19.sp,
            )
            Text(
                text = if (consentVersion.isBlank()) {
                    stringResource(R.string.settings_legal_no_consent)
                } else {
                    "已同意版本：$consentVersion"
                },
                modifier = Modifier.padding(top = 3.dp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .52f),
                fontSize = 12.sp,
                lineHeight = 18.sp,
            )
        }
    }
    Spacer(Modifier.height(10.dp))
    MeloXIosGroupedList(surfaceColor = MaterialTheme.colorScheme.surface) {
        MeloXIosListRow(
            title = stringResource(R.string.legal_privacy),
            leading = { SettingsLeadingIcon(MeloXSymbol.Info) },
            onClick = { selectedDocument = MeloXLegalDocument.PrivacyPolicy },
            showTopSeparator = false,
        )
        MeloXIosListRow(
            title = stringResource(R.string.settings_legal_disclaimer),
            leading = { SettingsLeadingIcon(MeloXSymbol.Book) },
            onClick = { selectedDocument = MeloXLegalDocument.Disclaimer },
            showTopSeparator = true,
        )
        MeloXIosListRow(
            title = stringResource(R.string.settings_legal_third_party),
            leading = { SettingsLeadingIcon(MeloXSymbol.Book) },
            onClick = { selectedDocument = MeloXLegalDocument.ThirdPartyMusicSources },
            showTopSeparator = true,
        )
    }

    selectedDocument?.let { document ->
        MeloXLegalDocumentDialog(
            document = document,
            onDismiss = { selectedDocument = null },
        )
    }
}

@Composable
private fun PrivacySettings(context: android.content.Context) {
    var algorithmEnabled by remember { mutableStateOf(LocalRecommendationStore.isAlgorithmEnabled(context)) }
    var consent by remember { mutableStateOf(LocalRecommendationStore.hasPersonalizationConsent(context)) }
    var showPolicy by remember { mutableStateOf(false) }
    var showClearPersonalization by remember { mutableStateOf(false) }
    var secondsLeft by remember { mutableIntStateOf(10) }
    val progress by LocalRecommendationStore.progress

    LaunchedEffect(showPolicy) {
        if (!showPolicy) return@LaunchedEffect
        secondsLeft = 10
        while (secondsLeft > 0) { kotlinx.coroutines.delay(1_000L); secondsLeft-- }
    }

    SettingsGlassGroup {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.settings_privacy_data_title), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.settings_privacy_data_body), modifier = Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .62f), fontSize = 13.sp, lineHeight = 19.sp)
        }
    }
    Spacer(Modifier.height(10.dp))
    SettingsGlassGroup {
        SettingsExternalToggleRow(stringResource(R.string.settings_privacy_algorithm), algorithmEnabled, stringResource(R.string.settings_privacy_algorithm_note)) {
            algorithmEnabled = it
            LocalRecommendationStore.setAlgorithmEnabled(context, it)
            if (it && consent) LocalRecommendationEngine.start(context) else if (!it) LocalRecommendationEngine.stop()
        }
    }
    Spacer(Modifier.height(10.dp))
    SettingsGlassGroup {
        Text(stringResource(R.string.settings_privacy_personalization), modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Text(if (consent) stringResource(R.string.settings_privacy_consented) else stringResource(R.string.settings_privacy_not_consented), modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 10.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .58f))
        if (consent) {
            SettingsDangerButton(stringResource(R.string.settings_privacy_withdraw)) {
                showClearPersonalization = true
            }
        } else {
            SettingsActionButton(stringResource(R.string.settings_privacy_read_policy)) {
                showPolicy = true
            }
        }
        SettingsDangerButton(stringResource(R.string.settings_privacy_clear_all)) {
            showClearPersonalization = true
        }
    }
    Spacer(Modifier.height(10.dp))
    SettingsGlassGroup {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.settings_privacy_status), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Text(
                if (progress.isFullAnalysis) "后台全量分析：${progress.stage} · ${progress.processed}/${progress.total}"
                else "快速更新：${progress.stage}",
                modifier = Modifier.padding(top = 8.dp),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .62f),
            )
            Text("模型后端：${progress.modelBackend}", modifier = Modifier.padding(top = 4.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .52f))
            progress.message?.let { Text(it, modifier = Modifier.padding(top = 5.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .52f)) }
        }
    }
    var analysisMessage by remember { mutableStateOf<MeloXInlineMessage?>(null) }
    SettingsActionButton(stringResource(R.string.settings_privacy_start_full)) {
        analysisMessage = when {
            !algorithmEnabled -> MeloXInlineMessage.info("请先开启上方「本地算法」后再运行全量分析。")
            !consent -> MeloXInlineMessage.info("请先阅读并同意个性化推荐说明后再运行全量分析。")
            else -> {
                LocalRecommendationEngine.startFullAnalysis(context)
                MeloXInlineMessage.success("已开始后台全量分析，进度见上方状态。")
            }
        }
    }
    analysisMessage?.let {
        MeloXInlineMessageText(
            it,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            fontSizeSp = 12,
        )
    }
    MeloXGlassDialog(visible = showPolicy, onDismiss = { showPolicy = false }) {
        MeloXGlassDialogScaffold(
            title = stringResource(R.string.settings_privacy_policy_title),
            body = stringResource(R.string.settings_privacy_policy_body),
            cancelText = stringResource(R.string.action_cancel),
            onCancel = { showPolicy = false },
            confirmText = if (secondsLeft > 0) "请阅读后等待 ${secondsLeft} 秒" else stringResource(R.string.legal_agree_enable),
            confirmEnabled = secondsLeft == 0,
            onConfirm = {
                    consent = true; showPolicy = false
                    LocalRecommendationStore.setPersonalizationConsent(context, true)
                    LocalRecommendationStore.setConsentAt(context, System.currentTimeMillis())
                    if (algorithmEnabled) LocalRecommendationEngine.start(context)
            },
        ) {
            Text(
                if (secondsLeft > 0) {
                    "请阅读后等待 ${secondsLeft} 秒，同意按钮将自动可用；不同意可随时点「取消」关闭。"
                } else {
                    "阅读后点击同意继续；不同意可点「取消」关闭。"
                },
                modifier = Modifier.padding(top = 10.dp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .52f),
                fontSize = 12.sp,
                lineHeight = 17.sp,
            )
        }
    }
    MeloXGlassDialog(visible = showClearPersonalization, onDismiss = { showClearPersonalization = false }) {
        MeloXGlassDialogScaffold(
            title = stringResource(R.string.settings_privacy_clear_title),
            body = stringResource(R.string.settings_privacy_clear_body),
            cancelText = stringResource(R.string.action_cancel),
            onCancel = { showClearPersonalization = false },
            confirmText = stringResource(R.string.settings_privacy_clear_confirm),
            confirmTier = MeloXDialogButtonTier.Destructive,
            onConfirm = {
                    LocalRecommendationEngine.stop()
                    LocalRecommendationStore.clearPersonalization(context)
                    consent = false
                    showClearPersonalization = false
            },
        )
    }
}

@Composable
private fun WebDavAccountSettings(context: android.content.Context, source: MusicSource) {
    val manager = remember(context) { WebDavSyncManager.get(context) }
    val storage = remember(manager) { manager.storage() }
    val scope = rememberCoroutineScope()

    var configured by remember { mutableStateOf(storage.isConfigured()) }
    var lastSyncTime by remember { mutableLongStateOf(storage.getLastSyncTime()) }
    var busy by remember { mutableStateOf(false) }
    var pendingAccountSwitch by remember { mutableStateOf(false) }
    var showBackupConfirm by remember { mutableStateOf(false) }
    var showRestoreBackupConfirm by remember { mutableStateOf(false) }
    var showRestoreConfirm by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<MeloXInlineMessage?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    // Single source of truth for the self-signed-certificate opt-in, shared
    // by the login form and the logged-in view (previously two independent
    // remember states that could disagree across login/logout).
    var allowInsecureTls by remember { mutableStateOf(storage.isAllowInsecureTls()) }

    fun launchSync() {
        if (busy) return
        busy = true
        statusMessage = null
        errorMessage = null
        scope.launch {
            val result = runCatching { manager.performSync() }.getOrElse { Result.failure(it) }
            result.onSuccess { statusMessage = MeloXInlineMessage.success(it.message) }
                .onFailure { error ->
                    errorMessage = if (error is WebDavAuthException) "WebDAV 用户名或密码错误"
                    else error.meloXUserMessage("WebDAV 同步失败")
                    if (error is WebDavSyncInProgressException) {
                        statusMessage = error.message?.let { MeloXInlineMessage.info(it) }
                        errorMessage = null
                    }
                }
            lastSyncTime = storage.getLastSyncTime()
            busy = false
        }
    }

    if (!configured) {
        // —— 未登录：WebDAV 登录表单（服务器地址 / 用户名 / 密码 / 初始路径）——
        var url by remember { mutableStateOf(storage.getServerUrl().orEmpty()) }
        var basePath by remember { mutableStateOf(storage.getBasePath()) }
        var username by remember { mutableStateOf(storage.getUsername().orEmpty()) }
        var password by remember { mutableStateOf("") }
        var loggingIn by remember { mutableStateOf(false) }
        var loginError by remember { mutableStateOf<String?>(null) }

        SettingsGlassGroup {
            Column(Modifier.padding(16.dp)) {
                Text("WebDAV 账号", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "用你自己的 WebDAV 同步听歌历史、我喜欢、关注艺人与账号资料。注意：本机自建歌单只保存在本机、不会同步到 WebDAV；云端歌单来自 Lyra 同步数据，在本机为只读镜像。在线平台（网易云等）的歌单也不会进入 WebDAV。两台设备登录同一个 WebDAV 后会合并双方数据。自签名证书的服务器（NAS / 私人服务器）需在下方显式开启「允许自签名证书」，默认会严格校验服务器证书。",
                    modifier = Modifier.padding(top = 8.dp),
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = .62f),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        SettingsGlassGroup {
            Column(Modifier.padding(16.dp)) {
                Text("服务器 URL", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .6f))
                MeloXGlassTextField(
                    value = url,
                    onValueChange = { url = it },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    placeholder = { Text("https://example.com/dav", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .38f)) },
                )
                if (WebDavApiClient.isCleartextServer(url)) {
                    Text(
                        WebDavApiClient.CleartextWarning,
                        modifier = Modifier.padding(top = 6.dp),
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text("用户名", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .6f))
                MeloXGlassTextField(
                    value = username,
                    onValueChange = { username = it },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )
                Spacer(Modifier.height(10.dp))
                Text("密码", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .6f))
                MeloXGlassTextField(
                    value = password,
                    onValueChange = { password = it },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    visualTransformation = PasswordVisualTransformation(),
                )
                Spacer(Modifier.height(10.dp))
                Text("初始路径（可选）", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .6f))
                MeloXGlassTextField(
                    value = basePath,
                    onValueChange = { basePath = it },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    placeholder = { Text("backup/lyra", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .38f)) },
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        SettingsGlassGroup {
            SettingsExternalToggleRow(
                "允许自签名证书",
                allowInsecureTls,
                "仅当你的服务器使用自签名证书时开启；开启后不再校验服务器证书，中间人可窃取账号密码。",
            ) { allowInsecureTls = it }
        }
        loginError?.let {
            MeloXInlineMessageText(
                MeloXInlineMessage.error(it),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        SettingsActionButton(if (loggingIn) "登录中…" else "登录 WebDAV", enabled = !loggingIn) {
            if (loggingIn) return@SettingsActionButton
            if (url.isBlank() || username.isBlank() || password.isBlank()) {
                loginError = "请完整填写服务器 URL、用户名和密码"
                return@SettingsActionButton
            }
            loggingIn = true
            loginError = null
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    WebDavApiClient(context.applicationContext, username.trim(), password, allowInsecureTls = allowInsecureTls)
                        .validateConnection(url.trim(), basePath.trim())
                }
                result.onSuccess {
                    storage.saveConfiguration(url.trim(), username.trim(), password, basePath.trim())
                    storage.setAllowInsecureTls(allowInsecureTls)
                    WebDavAccountProfileStore.rememberActiveUsername(context, username.trim())
                    configured = true
                    // 本机已有同步数据时先让用户确认，避免旧账号数据被静默并入新账号。
                    val hasLocalData = withContext(Dispatchers.IO) {
                        MeloXUnifiedFavorites.tracks(context).isNotEmpty() ||
                            MeloXRecentPlayStore.entries(context).isNotEmpty() ||
                            MeloXFollowedArtistsStore.entries(context).isNotEmpty() ||
                            WebDavCloudPlaylistsStore.visibleCount(context) > 0
                    }
                    if (manager.isAccountChangePending()) {
                        // 换号三选一由应用级弹窗统一处理（合并/以远端为准/全新开始），
                        // 同步在此之前保持暂停；设置页不再叠加合并确认，避免双弹窗。
                        statusMessage = MeloXInlineMessage.info("检测到 WebDAV 账号变更，同步已暂停，请按弹窗提示选择处理方式。")
                    } else if (hasLocalData) {
                        pendingAccountSwitch = true
                    } else {
                        launchSync()
                    }
                }.onFailure { error ->
                    loginError = if (error is WebDavAuthException) error.message
                        ?: "WebDAV 用户名或密码错误"
                    else "WebDAV 登录失败：${error.meloXUserMessage("未知错误")}"
                }
                loggingIn = false
            }
        }
        return
    }

    // —— 已登录：资料 + 三组入口（听歌历史 / 云端歌单 / 关注艺人 收在二级页）——
    val username = storage.getUsername().orEmpty()
    // profile 快照必须挂到 revision 上：改名 / 换头像 / 远端资料合并后才刷新。
    val profileRevision = WebDavAccountProfileStore.revision
    val profile = remember(profileRevision, username) {
        WebDavAccountProfileStore.profile(context, username)
    }
    val displayName = profile.displayName.ifBlank { username }
    // 入口行上的数量徽标：挂 revision 与 lastSyncTime，同步 / 编辑后自动刷新。
    // 计数要在 IO 线程算：这些 store 读的是整表 JSON，组合期同步解析会卡首帧。
    val historyRevision = MeloXRecentPlayStore.revision
    val favoritesRevision = MeloXUnifiedFavorites.revision
    val playlistsRevision = WebDavCloudPlaylistsStore.revision
    val artistsRevision = MeloXFollowedArtistsStore.revision
    val historyCount by produceState(0, lastSyncTime, historyRevision) {
        value = withContext(Dispatchers.IO) { MeloXRecentPlayStore.entries(context).size }
    }
    val favoritesCount by produceState(0, lastSyncTime, favoritesRevision) {
        value = withContext(Dispatchers.IO) { MeloXUnifiedFavorites.tracks(context).size }
    }
    val playlistsCount by produceState(0, lastSyncTime, playlistsRevision) {
        value = withContext(Dispatchers.IO) { WebDavCloudPlaylistsStore.visibleCount(context) }
    }
    val artistsCount by produceState(0, lastSyncTime, artistsRevision) {
        value = withContext(Dispatchers.IO) { MeloXFollowedArtistsStore.entries(context).size }
    }
    val timeFormat = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    var showNameDialog by remember { mutableStateOf(false) }
    var draftName by remember(showNameDialog) { mutableStateOf(profile.displayName) }
    var showLogoutDialog by remember { mutableStateOf(false) }

    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            runCatching {
                val file = WebDavAccountProfileStore.avatarFile(context, username)
                file.parentFile?.mkdirs()
                context.contentResolver.openInputStream(uri)?.use { input ->
                    file.outputStream().use { output -> input.copyTo(output) }
                } ?: return@runCatching
                WebDavAccountProfileStore.setAvatarUri(context, username, file.absolutePath)
            }
        }
    }

    // 右上角退出登录小图标：与左上返回钮同款白圆底成对出现，红色图标提示危险。
    Row(
        Modifier.fillMaxWidth().padding(bottom = 10.dp),
        horizontalArrangement = Arrangement.End,
    ) {
        Box(
            Modifier
                .size(42.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surface.copy(alpha = .8f))
                .clickable { showLogoutDialog = true },
            contentAlignment = Alignment.Center,
        ) {
            MeloXSymbolIcon(
                symbol = MeloXSymbol.ArrowUp,
                modifier = Modifier.size(20.dp).rotate(90f),
                color = MeloXDestructiveRed,
            )
        }
    }
    SettingsGlassGroup {
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = .6f))
                    .clickable { avatarPicker.launch("image/*") },
                contentAlignment = Alignment.Center,
            ) {
                val avatarPath = profile.avatarUri
                if (avatarPath != null) {
                    MeloXAsyncImage(
                        model = File(avatarPath),
                        contentDescription = "账号头像",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().clip(CircleShape),
                    )
                } else {
                    MeloXSymbolIcon(MeloXSymbol.Person, Modifier.size(30.dp), MaterialTheme.colorScheme.onSurface.copy(alpha = .4f), MeloXSymbolVariant.Emphasized)
                }
            }
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text(
                    displayName,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable {
                        draftName = profile.displayName
                        showNameDialog = true
                    },
                )
                Text(
                    username,
                    modifier = Modifier.padding(top = 2.dp),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f),
                )
                Text(
                    "点头像可更换 · 点昵称可修改",
                    modifier = Modifier.padding(top = 2.dp),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = .42f),
                )
            }
        }
    }
    Spacer(Modifier.height(10.dp))
    SettingsGlassGroup {
        Column(Modifier.padding(16.dp)) {
            Text(
                "上次同步：" + if (lastSyncTime > 0L) timeFormat.format(Date(lastSyncTime)) else "尚未同步",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .62f),
            )
            statusMessage?.let {
                MeloXInlineMessageText(it, modifier = Modifier.padding(top = 6.dp))
            }
            errorMessage?.let {
                MeloXInlineMessageText(
                    MeloXInlineMessage.error(it),
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
    Spacer(Modifier.height(10.dp))
    SettingsActionButton(if (busy) "同步中…" else "立即同步", enabled = !busy) { launchSync() }
    errorMessage?.let { message ->
        if (message.contains("损坏") || message.contains("无效") || message.contains("为空") || message.contains(".bak")) {
            MeloXInlineMessageText(
                MeloXInlineMessage.error(
                    "远端同步文件可能已损坏或为空，自动同步会一直失败。可先尝试「从远端恢复」；若确认本地数据完整，也可用「备份到远端」覆盖远端文件。",
                ),
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
                fontSizeSp = 12,
            )
        }
    }
    Spacer(Modifier.height(10.dp))
    SettingsGlassGroup {
        var autoSync by remember { mutableStateOf(storage.isAutoSyncEnabled()) }
        SettingsExternalToggleRow(
            "自动同步",
            autoSync,
            "启动与收藏变化时自动与 WebDAV 同步。关闭后只能手动同步。",
            grouped = true,
        ) {
            autoSync = it
            storage.setAutoSyncEnabled(it)
        }
    }
    Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SettingsActionButton("从远端恢复", Modifier.weight(1f), enabled = !busy) {
            showRestoreConfirm = true
        }
        SettingsActionButton("备份到远端", Modifier.weight(1f), enabled = !busy) {
            showBackupConfirm = true
        }
    }
    Spacer(Modifier.height(10.dp))
    // .bak recovery entry: restoreFromBackup() existed in the sync manager
    // but had no UI, so a corrupt main remote file was unrecoverable from
    // the app even though a good backup sat next to it on the server.
    SettingsActionButton("从远端备份恢复（.bak）", Modifier.fillMaxWidth(), enabled = !busy) {
        if (busy) return@SettingsActionButton
        if (manager.isAccountChangePending()) {
            // Fingerprint guard: never restore into an unresolved account
            // change — the .bak belongs to the configured account, local
            // data may belong to the previous one.
            statusMessage = MeloXInlineMessage.info(
                "检测到 WebDAV 账号变更，同步已暂停；" + "请先按弹窗选择合并/替换/清空，再从远端备份恢复。"
                )
            errorMessage = null
        } else {
            showRestoreBackupConfirm = true
        }
    }
    Spacer(Modifier.height(10.dp))
    SettingsInfoCard(
        "数据范围：我喜欢、听歌历史、关注艺人与账号资料会与 WebDAV 同步；" +
            "本机自建歌单只在本机，不同步；云端歌单是 Lyra 同步数据的只读镜像；" +
            "在线平台的歌单、下载与设置不在同步范围内。",
    )
    Spacer(Modifier.height(10.dp))
    SettingsGlassGroup {
        SettingsExternalToggleRow(
            "允许自签名证书",
            allowInsecureTls,
            "仅当你的服务器使用自签名证书时开启；开启后不再校验服务器证书，中间人可窃取账号密码。",
        ) {
            allowInsecureTls = it
            storage.setAllowInsecureTls(it)
        }
    }
    Spacer(Modifier.height(14.dp))
    val accent = MeloXBrandRed
    MeloXIosGroupedList(surfaceColor = MaterialTheme.colorScheme.surface) {
        MeloXIosListRow(
            title = "听歌历史",
            subtitle = if (historyCount > 0) "$historyCount 条记录" else "还没有记录",
            leading = { SettingsLeadingIcon(MeloXSymbol.MusicNote) },
            chevronTint = accent,
            onClick = { MeloXSettingsDetailActivity.launch(context, SettingsRoute.WebDavHistory, source) },
            showTopSeparator = false,
        )
        MeloXIosListRow(
            title = "云端歌单",
            subtitle = "我喜欢 $favoritesCount 首 · 歌单 $playlistsCount 张",
            leading = { SettingsLeadingIcon(MeloXSymbol.HeartPulse) },
            chevronTint = accent,
            onClick = { MeloXSettingsDetailActivity.launch(context, SettingsRoute.WebDavCloudPlaylists, source) },
            showTopSeparator = true,
        )
        MeloXIosListRow(
            title = "关注艺人",
            subtitle = if (artistsCount > 0) "$artistsCount 位艺人" else "尚未添加",
            leading = { SettingsLeadingIcon(MeloXSymbol.Person, variant = MeloXSymbolVariant.Emphasized) },
            chevronTint = accent,
            onClick = { MeloXSettingsDetailActivity.launch(context, SettingsRoute.WebDavArtists, source) },
            showTopSeparator = true,
        )
    }
    MeloXGlassDialog(visible = showNameDialog, onDismiss = { showNameDialog = false }) {
        MeloXGlassDialogScaffold(
            title = "修改昵称",
            cancelText = "取消",
            onCancel = { showNameDialog = false },
            confirmText = "保存",
            onConfirm = {
                WebDavAccountProfileStore.setName(context, username, draftName)
                showNameDialog = false
            },
        ) {
            MeloXGlassTextField(
                value = draftName,
                onValueChange = { draftName = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("昵称") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = {
                    WebDavAccountProfileStore.setName(context, username, draftName)
                    showNameDialog = false
                }),
            )
        }
    }
    MeloXGlassDialog(visible = pendingAccountSwitch, onDismiss = { pendingAccountSwitch = false }) {
        MeloXGlassDialogScaffold(
            title = "本机已有同步数据",
            body = "本机已有我喜欢、历史或艺人等数据。立即同步会把这些数据合并进当前 WebDAV 账号并上传。" +
                "如果这是另一个账号，请先取消同步，确认无误后再手动同步，避免旧账号数据串入新账号。",
            cancelText = "暂不同步",
            onCancel = { pendingAccountSwitch = false },
            confirmText = "合并并同步",
            onConfirm = {
                pendingAccountSwitch = false
                launchSync()
            },
        )
    }
    MeloXGlassDialog(visible = showRestoreConfirm, onDismiss = { showRestoreConfirm = false }) {
        MeloXGlassDialogScaffold(
            title = "从远端恢复？",
            body = "将用远端同步文件覆盖本机的我喜欢、听歌历史、关注艺人与账号资料，本机独有且未同步的数据可能丢失。请确认远端数据完整后再继续。",
            cancelText = "取消",
            onCancel = { showRestoreConfirm = false },
            confirmText = "覆盖本机",
            confirmTier = MeloXDialogButtonTier.Destructive,
            onConfirm = {
                    showRestoreConfirm = false
                    if (!busy) {
                        busy = true
                        statusMessage = null
                        errorMessage = null
                        scope.launch {
                            manager.restoreNow()
                                .onSuccess { statusMessage = MeloXInlineMessage.success(it.message) }
                                .onFailure { errorMessage = it.meloXUserMessage("恢复失败") }
                            lastSyncTime = storage.getLastSyncTime()
                            busy = false
                        }
                    }
            },
        )
    }
    MeloXGlassDialog(visible = showBackupConfirm, onDismiss = { showBackupConfirm = false }) {
        MeloXGlassDialogScaffold(
            title = "备份到远端？",
            body = "将用本机数据覆盖远端同步文件。远端独有的数据可能丢失，请确认本机数据完整后再继续。",
            cancelText = "取消",
            onCancel = { showBackupConfirm = false },
            confirmText = "覆盖远端",
            confirmTier = MeloXDialogButtonTier.Destructive,
            onConfirm = {
                    showBackupConfirm = false
                    if (!busy) {
                        busy = true
                        statusMessage = null
                        errorMessage = null
                        scope.launch {
                            manager.backupNow()
                                .onSuccess { statusMessage = MeloXInlineMessage.success(it.message) }
                                .onFailure { errorMessage = it.meloXUserMessage("备份失败") }
                            lastSyncTime = storage.getLastSyncTime()
                            busy = false
                        }
                    }
            },
        )
    }
    MeloXGlassDialog(visible = showRestoreBackupConfirm, onDismiss = { showRestoreBackupConfirm = false }) {
        MeloXGlassDialogScaffold(
            title = "从远端备份恢复？",
            body = "将读取远端同步文件的备份（.bak）并与本机数据合并，再把合并结果写回远端主文件。" +
                "这是合并不是覆盖：恢复期间本机新产生的收藏/历史会保留并一并合并，不会被静默吞掉；" +
                "但已删除且墓碑已过期的内容可能重新出现。仅在远端主文件损坏、同步持续失败时使用。",
            cancelText = "取消",
            onCancel = { showRestoreBackupConfirm = false },
            confirmText = "合并恢复",
            confirmTier = MeloXDialogButtonTier.Destructive,
            onConfirm = {
                    showRestoreBackupConfirm = false
                    if (!busy) {
                        if (manager.isAccountChangePending()) {
                            statusMessage = MeloXInlineMessage.info(
                                "检测到 WebDAV 账号变更，同步已暂停；" + "请先处理账号变更再恢复。"
                                )
                            errorMessage = null
                            return@MeloXGlassDialogScaffold
                        }
                        busy = true
                        statusMessage = null
                        errorMessage = null
                        scope.launch {
                            manager.restoreFromBackup()
                                .onSuccess { statusMessage = MeloXInlineMessage.success(it.message) }
                                .onFailure { errorMessage = it.meloXUserMessage("从远端备份恢复失败") }
                            lastSyncTime = storage.getLastSyncTime()
                            busy = false
                        }
                    }
            },
        )
    }
    MeloXGlassDialog(visible = showLogoutDialog, onDismiss = { showLogoutDialog = false }) {
        MeloXGlassDialogScaffold(
            title = "退出 WebDAV 登录？",
            body = "只会清除本机保存的服务器地址、账号密码与账号资料；本机的收藏、歌单和听歌历史不会被删除。",
            cancelText = "取消",
            onCancel = { showLogoutDialog = false },
            confirmText = "退出登录",
            confirmTier = MeloXDialogButtonTier.Destructive,
            onConfirm = {
                storage.clearAll()
                allowInsecureTls = false
                WebDavAccountProfileStore.clearAll(context)
                statusMessage = null
                errorMessage = null
                lastSyncTime = 0L
                configured = false
                showLogoutDialog = false
            },
        )
    }
}

/** 二级页通用的封面缩略图：底色 + 图标占位，图片加载成功后覆盖，失败不露空白。 */
@Composable
private fun SettingsArtworkThumb(
    artwork: String?,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(6.dp),
    icon: MeloXSymbol = MeloXSymbol.MusicNote,
) {
    Box(
        modifier
            .size(36.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = .5f)),
        contentAlignment = Alignment.Center,
    ) {
        MeloXSymbolIcon(icon, Modifier.size(18.dp), MaterialTheme.colorScheme.onSurface.copy(alpha = .4f))
        if (!artwork.isNullOrBlank()) {
            MeloXAsyncImage(
                model = artwork,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(36.dp),
            )
        }
    }
}

/** 关注艺人列表的来源副标题（不裸露内部英文标识）。 */
private fun artistSourceLabel(sourceValue: String): String = when {
    sourceValue.equals("manual", ignoreCase = true) -> "手动添加"
    sourceValue.equals("neteaseArtist", ignoreCase = true) -> "网易云关注"
    sourceValue.equals("tencentArtist", ignoreCase = true) -> "QQ音乐关注"
    sourceValue.endsWith("Artist", ignoreCase = true) -> "云同步关注"
    else -> "云同步"
}

/** WebDAV 账号页二级页：听歌历史（点击一条可删除，删除会同步到其它设备）。 */
@Composable
private fun WebDavHistoryPage(context: android.content.Context) {
    val timeFormat = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    val historyRevision = MeloXRecentPlayStore.revision
    val history by produceState(emptyList<MeloXRecentPlayStore.Entry>(), historyRevision) {
        value = withContext(Dispatchers.IO) { MeloXRecentPlayStore.entries(context) }
    }
    var historyToRemove by remember { mutableStateOf<MeloXRecentPlayStore.Entry?>(null) }

    SettingsInfoCard("跨设备合并的最近播放，同一首歌保留最近一次。点一条记录可删除。")
    if (history.isEmpty()) {
        Spacer(Modifier.height(10.dp))
        SettingsGlassGroup {
            Text(
                "还没有听歌记录",
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .45f),
            )
        }
        return
    }
    MeloXIosGroupedList(surfaceColor = MaterialTheme.colorScheme.surface) {
        history.forEachIndexed { index, entry ->
            MeloXIosListRow(
                title = entry.title.ifBlank { "未知歌曲" },
                subtitle = buildString {
                    append(entry.artist.ifBlank { "未知歌手" })
                    if (entry.playedAtMs > 0L) append(" · ").append(timeFormat.format(Date(entry.playedAtMs)))
                },
                leading = {
                    val artwork = entry.artworkUrl
                    SettingsArtworkThumb(artwork)
                },
                onClick = { historyToRemove = entry },
                showTopSeparator = index > 0,
            )
        }
    }
    val lastHistoryToRemove = rememberLastNonNull(historyToRemove)
    MeloXGlassDialog(visible = historyToRemove != null, onDismiss = { historyToRemove = null }) {
        lastHistoryToRemove?.let { entry ->
            MeloXGlassDialogScaffold(
                title = "删除听歌记录「${entry.title.ifBlank { "未知歌曲" }}」？",
                body = "会从本机与 WebDAV 备份的听歌历史里移除这条记录。",
                cancelText = "取消",
                onCancel = { historyToRemove = null },
                confirmText = "删除",
                confirmTier = MeloXDialogButtonTier.Destructive,
                onConfirm = {
                    MeloXRecentPlayStore.remove(context, entry)
                    historyToRemove = null
                },
            )
        }
    }
}

/** WebDAV 账号页二级页：云端歌单（同步来的 Lyra 自建歌单 + 我喜欢）。 */
@Composable
private fun WebDavCloudPlaylistsPage(context: android.content.Context) {
    val favoritesRevision2 = MeloXUnifiedFavorites.revision
    val favoritesCount by produceState(0, favoritesRevision2) {
        value = withContext(Dispatchers.IO) { MeloXUnifiedFavorites.tracks(context).size }
    }
    val cloudRevision2 = WebDavCloudPlaylistsStore.revision
    val cloudPlaylists by produceState(emptyList<WebDavCloudPlaylistsStore.CloudPlaylist>(), cloudRevision2) {
        value = withContext(Dispatchers.IO) {
        WebDavCloudPlaylistsStore.entries(context).filter { playlist ->
            playlist.id != WebDavLyraCodec.FAVORITES_PLAYLIST_ID &&
                playlist.id != WebDavCloudPlaylistsStore.LOCAL_FILES_PLAYLIST_ID &&
                !playlist.isDeleted
        }
        }
    }

    SettingsInfoCard("与 WebDAV 同步的歌单；歌单内容在「音乐库」里管理。")
    MeloXIosGroupedList(surfaceColor = MaterialTheme.colorScheme.surface) {
        MeloXIosListRow(
            title = "我喜欢",
            subtitle = "$favoritesCount 首歌曲",
            leading = {
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(MeloXBrandRed.copy(alpha = .12f)),
                    contentAlignment = Alignment.Center,
                ) {
                    MeloXSymbolIcon(MeloXSymbol.HeartPulse, Modifier.size(18.dp), MeloXBrandRed)
                }
            },
            onClick = null,
            showTopSeparator = false,
        )
        if (cloudPlaylists.isEmpty()) {
            MeloXIosListRow(
                title = "云端还没有自建歌单",
                subtitle = "Lyra 等端创建的歌单同步后会出现在这里",
                leading = {
                    Box(
                        Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = .5f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        MeloXSymbolIcon(MeloXSymbol.MusicNote, Modifier.size(18.dp), MaterialTheme.colorScheme.onSurface.copy(alpha = .4f))
                    }
                },
                onClick = null,
                showTopSeparator = true,
            )
        }
        cloudPlaylists.forEach { playlist ->
            MeloXIosListRow(
                title = playlist.name,
                subtitle = "${playlist.songs.length()} 首歌曲",
                leading = {
                    Box(
                        Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = .5f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        MeloXSymbolIcon(MeloXSymbol.MusicNote, Modifier.size(18.dp), MaterialTheme.colorScheme.onSurface.copy(alpha = .4f))
                    }
                },
                onClick = null,
                showTopSeparator = true,
            )
        }
    }
}

/** WebDAV 账号页二级页：关注艺人（可添加 / 取消关注，随账号同步）。 */
@Composable
private fun WebDavArtistsPage(context: android.content.Context) {
    val artistsRevision2 = MeloXFollowedArtistsStore.revision
    val artists by produceState(emptyList<MeloXFollowedArtistsStore.Entry>(), artistsRevision2) {
        value = withContext(Dispatchers.IO) { MeloXFollowedArtistsStore.entries(context) }
    }
    // 同名艺人只显示一条（平台来源的优先于手动添加）。
    val displayedArtists = remember(artists) {
        artists
            .groupBy { it.name.trim().lowercase() }
            .map { (_, group) ->
                group.firstOrNull { it.sourceValue.endsWith("Artist", ignoreCase = true) } ?: group.first()
            }
    }
    var showAddArtistDialog by remember { mutableStateOf(false) }
    var draftArtist by remember(showAddArtistDialog) { mutableStateOf("") }

    SettingsGlassGroup {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp).fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("关注艺人", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text(
                    "＋ 添加",
                    fontSize = 13.sp,
                    color = MeloXBrandRed,
                    modifier = Modifier.clickable { showAddArtistDialog = true },
                )
            }
            Text(
                "跨设备同步关注的艺人，点一条查看艺人页（在艺人页可取消关注）",
                modifier = Modifier.padding(top = 4.dp),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .55f),
            )
        }
    }
    if (displayedArtists.isEmpty()) {
        SettingsGlassGroup {
            Text(
                "点击右上「添加」加入关注的艺人",
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .45f),
            )
        }
    } else {
        MeloXIosGroupedList(surfaceColor = MaterialTheme.colorScheme.surface) {
            displayedArtists.forEachIndexed { index, artist ->
                MeloXIosListRow(
                    title = artist.name,
                    subtitle = artistSourceLabel(artist.sourceValue),
                    leading = {
                        SettingsArtworkThumb(
                            artist.artworkUrl,
                            shape = CircleShape,
                            icon = MeloXSymbol.Person,
                        )
                    },
                    onClick = {
                        // 点击进通用艺人详情（按来源音源跨平台匹配真实档案）；
                        // 取消关注在详情页的关注按钮里完成，同样随 WebDAV 同步。
                        com.lladlam.melox.ui.collection.MeloXGenericArtistActivity.launch(
                            context,
                            artist.name,
                            artist.sourceValue,
                            artist.artworkUrl,
                        )
                    },
                    showTopSeparator = index > 0,
                )
            }
        }
    }
    MeloXGlassDialog(visible = showAddArtistDialog, onDismiss = { showAddArtistDialog = false }) {
        MeloXGlassDialogScaffold(
            title = "添加关注的艺人",
            cancelText = "取消",
            onCancel = { showAddArtistDialog = false },
            confirmText = "添加",
            confirmEnabled = draftArtist.isNotBlank(),
            onConfirm = {
                if (MeloXFollowedArtistsStore.add(context, draftArtist)) {
                    showAddArtistDialog = false
                }
            },
        ) {
            MeloXGlassTextField(
                value = draftArtist,
                onValueChange = { draftArtist = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("艺人名字", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .38f)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = {
                    if (MeloXFollowedArtistsStore.add(context, draftArtist)) {
                        showAddArtistDialog = false
                    }
                }),
            )
        }
    }
}

@Composable
private fun SystemPlaybackSettings(context: android.content.Context) {
    var systemLyrics by remember { mutableStateOf(MeloXSettingsRuntime.systemLyricsEnabled) }
    var notifications by remember { mutableStateOf(MeloXSettingsRuntime.lyricNotificationsEnabled) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        notifications = granted
        MeloXSettingsPreferences.setBoolean(context, "lyrics_notifications_enabled", granted)
    }

    SettingsGlassGroup {
        SettingsExternalToggleRow(
            title = stringResource(R.string.settings_system_lyrics),
            value = systemLyrics,
            note = stringResource(R.string.settings_system_lyrics_note),
            grouped = true,
        ) {
            systemLyrics = it
            MeloXSettingsPreferences.setBoolean(context, "system_lyrics_enabled", it)
        }
        val protocol = remember { HyperOsFocusBridge.protocol(context) }
        MeloXSettingsDropdown(
            title = stringResource(R.string.settings_system_title_format),
            selected = MeloXSettingsRuntime.systemLyricTitleMode,
            items = listOf(
                MeloXSystemLyricTitleMode.LyricFirst to stringResource(R.string.settings_system_title_lyric),
                MeloXSystemLyricTitleMode.SongFirst to stringResource(R.string.settings_system_title_song),
            ),
            onSelected = { MeloXSettingsPreferences.setString(context, "system_lyrics_title_mode", it.name) },
            grouped = true,
        )
        SettingsExternalToggleRow(
            title = stringResource(R.string.settings_lyric_notification),
            value = notifications,
            note = stringResource(R.string.settings_lyric_notification_note),
            grouped = true,
        ) { enabled ->
            if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                notifications = enabled
                MeloXSettingsPreferences.setBoolean(context, "lyrics_notifications_enabled", enabled)
            }
        }
        val hyperIsland = remember { mutableStateOf(MeloXSettingsPreferences.boolean(context, "hyperos_super_island_enabled", false)) }
        SettingsExternalToggleRow(
            title = stringResource(R.string.settings_hyperos_island),
            value = hyperIsland.value,
            note = stringResource(R.string.settings_hyperos_island_note),
            grouped = true,
        ) { enabled ->
            hyperIsland.value = enabled
            MeloXSettingsPreferences.setBoolean(context, "hyperos_super_island_enabled", enabled)
            if (!enabled) {
                runCatching { HyperOsFocusBridge.clearSuperIsland(context) }
            }
        }
    }
    Spacer(Modifier.height(10.dp))
    SettingsGlassGroup {
        val notificationActions = listOf(
            com.lladlam.melox.playback.MeloXNotificationAction.PlayMode to stringResource(R.string.notification_mode_shuffle),
            com.lladlam.melox.playback.MeloXNotificationAction.Favorite to stringResource(R.string.notification_action_favorite),
            com.lladlam.melox.playback.MeloXNotificationAction.FloatingLyrics to stringResource(R.string.notification_action_floating_lyrics),
            com.lladlam.melox.playback.MeloXNotificationAction.None to stringResource(R.string.settings_notification_none),
        )
        var leftAction by remember {
            mutableStateOf(
                com.lladlam.melox.playback.MeloXNotificationAction.fromPreference(
                    MeloXSettingsPreferences.string(context, "notification_left_action", "").takeIf { it.isNotBlank() },
                    com.lladlam.melox.playback.MeloXNotificationAction.PlayMode,
                ),
            )
        }
        var rightAction by remember {
            mutableStateOf(
                com.lladlam.melox.playback.MeloXNotificationAction.fromPreference(
                    MeloXSettingsPreferences.string(context, "notification_right_action", "").takeIf { it.isNotBlank() },
                    com.lladlam.melox.playback.MeloXNotificationAction.Favorite,
                ),
            )
        }
        MeloXSettingsDropdown(
            title = stringResource(R.string.settings_notification_left_action),
            selected = leftAction,
            items = notificationActions,
            onSelected = {
                leftAction = it
                MeloXSettingsPreferences.setString(context, "notification_left_action", it.name)
            },
            grouped = true,
        )
        MeloXSettingsDropdown(
            title = stringResource(R.string.settings_notification_right_action),
            selected = rightAction,
            items = notificationActions,
            onSelected = {
                rightAction = it
                MeloXSettingsPreferences.setString(context, "notification_right_action", it.name)
            },
            grouped = true,
        )
    }
    Spacer(Modifier.height(10.dp))
    SettingsGlassGroup {
        SettingsToggleRow(context, stringResource(R.string.settings_notify_next_line), "lyrics_notification_next_line", false, grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_notify_progress), "lyrics_notification_progress", true, grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_notify_artwork), "lyrics_notification_artwork", true, grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_notify_background_only), "lyrics_notification_background_only", false, grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_notify_dismiss_paused), "lyrics_notification_dismiss_paused", true, grouped = true)
    }
    NotificationTemplateField(context, stringResource(R.string.settings_notify_title_template), "lyrics_notification_title_template", "{lyric}")
    NotificationTemplateField(context, stringResource(R.string.settings_notify_subtitle_template), "lyrics_notification_subtitle_template", "{song} · {artist}")
    NotificationTemplateField(context, stringResource(R.string.settings_notify_fallback), "lyrics_notification_fallback", "{song} · {artist}")
    Text(
        stringResource(R.string.settings_notify_variables),
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .46f),
        fontSize = 11.sp,
        modifier = Modifier.padding(bottom = 10.dp),
    )
    SettingsActionButton(stringResource(R.string.settings_notify_test)) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(NotificationChannel("melox_lyrics", context.getString(R.string.settings_notify_channel_lyrics), NotificationManager.IMPORTANCE_LOW))
        }
        manager.notify(
            10_043,
            NotificationCompat.Builder(context, "melox_lyrics")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("这是测试歌词")
                .setContentText("Lyra · 通知模板预览")
                .setStyle(NotificationCompat.BigTextStyle().bigText("这是测试歌词\n下一句歌词预览"))
                .setSilent(true)
                .build(),
        )
    }
    Spacer(Modifier.height(10.dp))
    LanSettings(context)
}

@Composable
private fun LanSettings(context: android.content.Context) {
    var enabled by remember { mutableStateOf(MeloXLanRuntime.isEnabled(context)) }
    var port by remember { mutableStateOf(MeloXLanRuntime.port(context)) }
    val lanPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            MeloXLanRuntime.setEnabled(context, true)
            enabled = MeloXLanRuntime.isServerRunning()
            if (!enabled) MeloXLanRuntime.setEnabled(context, false)
            port = MeloXLanRuntime.port(context)
        }
    }
    var pin by remember { mutableStateOf(MeloXLanRuntime.pin(context)) }
    var trusted by remember { mutableStateOf(MeloXLanRuntime.trustedDevices(context)) }
    var recent by remember { mutableStateOf(MeloXLanRuntime.recentPeers(context)) }
    var showPortDialog by remember { mutableStateOf(false) }
    var portText by remember { mutableStateOf(port.toString()) }
    var portError by remember { mutableStateOf<String?>(null) }
    var showPin by remember { mutableStateOf(false) }
    var revokeTrustedOnPinRefresh by remember { mutableStateOf(false) }
    var allowLegacyPin by remember { mutableStateOf(MeloXLanRuntime.allowLegacyPinAuth(context)) }
    var requireConfirmation by remember {
        mutableStateOf(MeloXLanRuntime.requireSensitiveConfirmation(context))
    }
    var lanStatus by remember { mutableStateOf<String?>(null) }
    // 已信任/最近设备会随新设备连入变化：页面可见时轮询刷新，避免退出重进。
    LaunchedEffect(Unit) {
        while (true) {
            delay(3_000)
            trusted = MeloXLanRuntime.trustedDevices(context)
            recent = MeloXLanRuntime.recentPeers(context)
            if (enabled) {
                enabled = MeloXLanRuntime.isServerRunning()
                port = MeloXLanRuntime.port(context)
            }
        }
    }
    SettingsGlassGroup {
        SettingsExternalToggleRow(
            title = stringResource(R.string.settings_lan),
            value = enabled,
            note = stringResource(R.string.settings_lan_note),
            grouped = true,
        ) { value ->
            if (value && !MeloXLanPermissions.has(context)) {
                enabled = false
                MeloXLanRuntime.setEnabled(context, false)
                lanPermissionLauncher.launch(MeloXLanPermissions.permission())
            } else {
                MeloXLanRuntime.setEnabled(context, value)
                // 以服务器实际运行状态为准：绑定失败时回滚开关与持久化标记，
                // 不能只看 enabled 偏好假装已开启。
                val running = MeloXLanRuntime.isServerRunning()
                if (value && !running) MeloXLanRuntime.setEnabled(context, false)
                enabled = value && running
                port = MeloXLanRuntime.port(context)
                lanStatus = if (value && !running) {
                    "局域网服务未能启动（端口可能被占用），已关闭开关，请更换端口后重试。"
                } else null
            }
        }
        lanStatus?.let { status ->
            MeloXInlineMessageText(
                MeloXInlineMessage.error(status),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                fontSizeSp = 12,
            )
        }
        MeloXIosListRow(
            title = stringResource(R.string.settings_lan_port),
            subtitle = port.toString(),
            onClick = {
                portText = port.toString()
                showPortDialog = true
            },
            showTopSeparator = true,
        )
        MeloXIosListRow(
            title = stringResource(R.string.settings_lan_pin),
            subtitle = if (showPin) pin else "••••••",
            trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(
                        if (showPin) "隐藏" else "显示",
                        color = MaterialTheme.colorScheme.primary,
                        fontSize = 12.sp,
                        modifier = Modifier.clickable { showPin = !showPin },
                    )
                    Text(
                        stringResource(R.string.settings_lan_pin_refresh),
                        color = MaterialTheme.colorScheme.primary,
                        fontSize = 12.sp,
                        modifier = Modifier.clickable {
                            pin = MeloXLanRuntime.regeneratePin(
                                context,
                                revokeTrustedSessions = revokeTrustedOnPinRefresh,
                            )
                            showPin = true
                            trusted = MeloXLanRuntime.trustedDevices(context)
                            recent = MeloXLanRuntime.recentPeers(context)
                        },
                    )
                }
            },
            showTopSeparator = true,
        )
        SettingsExternalToggleRow(
            title = "刷新 PIN 时撤销已信任设备",
            value = revokeTrustedOnPinRefresh,
            note = "刷新 PIN 始终会断开未信任会话并撤销全部音频中继令牌。开启此项还会移除全部已信任设备并断开其会话；关闭时已绑定密钥的信任设备可保持连接。",
            grouped = true,
        ) { revokeTrustedOnPinRefresh = it }
        SettingsExternalToggleRow(
            title = "兼容旧版明文 PIN",
            value = allowLegacyPin,
            note = "仅当旧版设备连不上时开启：开启后 PIN 会以明文在局域网传输，且本机也会接受旧版明文 PIN。用完请关闭。",
            grouped = true,
        ) {
            allowLegacyPin = it
            MeloXLanRuntime.setAllowLegacyPinAuth(context, it)
        }
        SettingsExternalToggleRow(
            title = "未信任设备操作需确认",
            value = requireConfirmation,
            note = "未信任设备投屏、切换队列或发起一起听时，先在本机弹窗确认。已信任设备凭绑定密钥免确认。",
            grouped = true,
        ) {
            requireConfirmation = it
            MeloXLanRuntime.setRequireSensitiveConfirmation(context, it)
        }
        if (trusted.isEmpty()) {
            MeloXIosListRow(
                title = stringResource(R.string.settings_lan_trusted),
                subtitle = stringResource(R.string.settings_lan_no_trusted),
                showTopSeparator = true,
            )
        } else {
            trusted.forEach { device ->
                val id = device.optString("deviceId")
                val name = device.optString("name").ifBlank { device.optString("platform") }
                val bound = device.optString("secret").isNotBlank()
                val pending = device.optBoolean("pendingTrust")
                MeloXIosListRow(
                    title = name.ifBlank { stringResource(R.string.settings_lan_trusted) },
                    subtitle = when {
                        bound -> "已绑定密钥 · 免确认"
                        pending -> "等待该设备下次连接时绑定密钥"
                        else -> "旧版信任记录，未绑定密钥：需在下方重新信任"
                    },
                    trailing = {
                        Text(
                            stringResource(R.string.settings_lan_remove_trusted),
                            color = MaterialTheme.colorScheme.error,
                            fontSize = 12.sp,
                            modifier = Modifier.clickable {
                                MeloXLanRuntime.removeTrusted(context, id)
                                trusted = MeloXLanRuntime.trustedDevices(context)
                            },
                        )
                    },
                    showTopSeparator = true,
                )
            }
        }
        val recentToAdd = recent.filter { peer ->
            trusted.none {
                it.optString("deviceId") == peer.optString("deviceId") &&
                    (it.optString("secret").isNotBlank() || it.optBoolean("pendingTrust"))
            }
        }
        if (recentToAdd.isNotEmpty()) {
            MeloXIosListRow(
                title = stringResource(R.string.settings_lan_recent),
                subtitle = null,
                showTopSeparator = true,
            )
            recentToAdd.forEach { peer ->
                val id = peer.optString("deviceId")
                val name = peer.optString("name").ifBlank { peer.optString("platform") }
                val platform = peer.optString("platform")
                MeloXIosListRow(
                    title = name.ifBlank { stringResource(R.string.settings_lan_recent) },
                    subtitle = platform,
                    trailing = {
                        Text(
                            stringResource(R.string.settings_lan_add_trusted),
                            color = MaterialTheme.colorScheme.primary,
                            fontSize = 12.sp,
                            modifier = Modifier.clickable {
                                MeloXLanRuntime.trustPeer(context, id, name, platform)
                                trusted = MeloXLanRuntime.trustedDevices(context)
                                recent = MeloXLanRuntime.recentPeers(context)
                            },
                        )
                    },
                    showTopSeparator = true,
                )
            }
        }
    }
    MeloXGlassDialog(visible = showPortDialog, onDismiss = { showPortDialog = false }) {
        MeloXGlassDialogScaffold(
            title = stringResource(R.string.settings_lan_port),
            body = stringResource(R.string.settings_lan_port_note),
            cancelText = stringResource(R.string.action_cancel),
            onCancel = {
                portError = null
                showPortDialog = false
            },
            confirmText = stringResource(R.string.action_done),
            onConfirm = {
                    val requested = portText.toIntOrNull()
                    if (requested != null && requested in 1024..65535) {
                        val previousPort = port
                        val wasEnabled = enabled
                        port = MeloXLanRuntime.setPort(context, requested)
                        if (wasEnabled && !MeloXLanRuntime.isServerRunning()) {
                            // Bind failed on the new port: revert to the old
                            // port and try to bring the server back there.
                            port = MeloXLanRuntime.setPort(context, previousPort)
                            enabled = MeloXLanRuntime.isServerRunning()
                            if (!enabled) MeloXLanRuntime.setEnabled(context, false)
                            portError = "端口 $requested 无法绑定（可能被占用），已恢复为 $previousPort" +
                                if (enabled) "。" else "，服务未能重新启动，开关已关闭。"
                        } else {
                            portError = null
                            showPortDialog = false
                        }
                    } else {
                        portError = "端口需为 1024–65535 之间的数字。"
                    }
            },
        ) {
            MeloXGlassTextField(
                value = portText,
                onValueChange = { value -> portText = value.filter(Char::isDigit).take(5); portError = null },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("47831") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = {
                    val requested = portText.toIntOrNull()
                    if (requested != null && requested in 1024..65535) {
                        val previousPort = port
                        val wasEnabled = enabled
                        port = MeloXLanRuntime.setPort(context, requested)
                        if (wasEnabled && !MeloXLanRuntime.isServerRunning()) {
                            // Bind failed on the new port: revert to the old
                            // port and try to bring the server back there.
                            port = MeloXLanRuntime.setPort(context, previousPort)
                            enabled = MeloXLanRuntime.isServerRunning()
                            if (!enabled) MeloXLanRuntime.setEnabled(context, false)
                            portError = "端口 $requested 无法绑定（可能被占用），已恢复为 $previousPort" +
                                if (enabled) "。" else "，服务未能重新启动，开关已关闭。"
                        } else {
                            portError = null
                            showPortDialog = false
                        }
                    } else {
                        portError = "端口需为 1024–65535 之间的数字。"
                    }
                }),
            )
            portError?.let { error ->
                MeloXInlineMessageText(
                    MeloXInlineMessage.error(error),
                    modifier = Modifier.padding(top = 8.dp),
                    fontSizeSp = 12,
                )
            }
        }
    }
}

@Composable
private fun ExperimentalSettings(context: android.content.Context, source: MusicSource, session: NeteaseSessionStore) {
    var cliEnabled by remember { mutableStateOf(MeloXSettingsPreferences.boolean(context, "experimental_cli_enabled", false)) }
    SettingsGlassGroup {
        SettingsExternalToggleRow(
            title = stringResource(R.string.settings_cli_title),
            value = cliEnabled,
            note = stringResource(R.string.settings_cli_note),
            grouped = true,
        ) { enabled ->
            cliEnabled = enabled
            MeloXSettingsPreferences.setBoolean(context, "experimental_cli_enabled", enabled)
        }
    }
    if (cliEnabled) {
        SettingsInfoCard(stringResource(R.string.settings_cli_usage))
    }
    Spacer(Modifier.height(10.dp))
    var mcpEnabled by remember { mutableStateOf(com.lladlam.melox.platform.mcp.MeloXMcpRuntime.isEnabled(context)) }
    var mcpError by remember { mutableStateOf<String?>(null) }
    var mcpCopied by remember { mutableStateOf(false) }
    SettingsGlassGroup {
        SettingsExternalToggleRow(
            title = stringResource(R.string.settings_mcp_title),
            value = mcpEnabled,
            note = stringResource(R.string.settings_mcp_note),
            grouped = true,
        ) { enabled ->
            mcpCopied = false
            mcpError = com.lladlam.melox.platform.mcp.MeloXMcpRuntime.setEnabled(context, enabled)
            // Roll the switch back to actual server state on bind failure.
            mcpEnabled = com.lladlam.melox.platform.mcp.MeloXMcpRuntime.isEnabled(context)
        }
    }
    if (mcpEnabled) {
        // Displayed endpoint must never embed the token (screenshot leak);
        // the full token-bearing endpoint is only copied after confirmation.
        val endpoint = com.lladlam.melox.platform.mcp.MeloXMcpRuntime.displayEndpoint(context)
        var confirmCopyMcpEndpoint by remember { mutableStateOf(false) }
        var token by remember { mutableStateOf(com.lladlam.melox.platform.mcp.MeloXMcpRuntime.token(context)) }
        var showMcpToken by remember { mutableStateOf(false) }
        var confirmCopyMcpToken by remember { mutableStateOf(false) }
        var confirmResetMcpToken by remember { mutableStateOf(false) }
        var mcpResetDone by remember { mutableStateOf(false) }
        val maskedToken = com.lladlam.melox.platform.mcp.MeloXMcpRuntime.maskedToken(context)
        SettingsInfoCard(
            stringResource(R.string.settings_mcp_endpoint, endpoint) + "\n" +
                stringResource(R.string.settings_mcp_token, if (showMcpToken) token else maskedToken),
        )
        SettingsActionButton(
            stringResource(if (showMcpToken) R.string.settings_mcp_hide_token else R.string.settings_mcp_show_token),
        ) { showMcpToken = !showMcpToken }
        Spacer(Modifier.height(10.dp))
        SettingsActionButton(stringResource(R.string.settings_mcp_copy_token)) { confirmCopyMcpToken = true }
        Spacer(Modifier.height(10.dp))
        SettingsActionButton("复制完整 Endpoint（含 Token）") { confirmCopyMcpEndpoint = true }
        MeloXGlassDialog(visible = confirmCopyMcpEndpoint, onDismiss = { confirmCopyMcpEndpoint = false }) {
            MeloXGlassDialogScaffold(
                title = "复制完整 Endpoint？",
                body = "完整 Endpoint 内含 Token，可控制本地播放与搜索。不要公开分享或出现在截图中。",
                cancelText = stringResource(R.string.action_cancel),
                onCancel = { confirmCopyMcpEndpoint = false },
                confirmText = stringResource(R.string.action_copy),
                onConfirm = {
                        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(
                            android.content.ClipData.newPlainText(
                                "Lyra MCP endpoint",
                                com.lladlam.melox.platform.mcp.MeloXMcpRuntime.endpoint(context),
                            ),
                        )
                        mcpCopied = true
                        confirmCopyMcpEndpoint = false
                },
            )
        }
        Spacer(Modifier.height(10.dp))
        SettingsDangerButton(stringResource(R.string.settings_mcp_reset_token)) { confirmResetMcpToken = true }
        MeloXGlassDialog(visible = confirmResetMcpToken, onDismiss = { confirmResetMcpToken = false }) {
            MeloXGlassDialogScaffold(
                title = stringResource(R.string.settings_mcp_reset_title),
                body = stringResource(R.string.settings_mcp_reset_body),
                cancelText = stringResource(R.string.action_cancel),
                onCancel = { confirmResetMcpToken = false },
                confirmText = stringResource(R.string.settings_mcp_reset_token),
            confirmTier = MeloXDialogButtonTier.Destructive,
                onConfirm = {
                        token = com.lladlam.melox.platform.mcp.MeloXMcpRuntime.resetToken(context)
                        showMcpToken = false
                        mcpCopied = false
                        mcpResetDone = true
                        confirmResetMcpToken = false
                },
            )
        }
        if (mcpResetDone) {
            MeloXInlineMessageText(
                MeloXInlineMessage.success(stringResource(R.string.settings_mcp_reset_done)),
                modifier = Modifier.padding(start = 8.dp, top = 4.dp),
                fontSizeSp = 12,
            )
        }
        MeloXGlassDialog(visible = confirmCopyMcpToken, onDismiss = { confirmCopyMcpToken = false }) {
            MeloXGlassDialogScaffold(
                title = stringResource(R.string.settings_mcp_copy_title),
                body = stringResource(R.string.settings_mcp_copy_body),
                cancelText = stringResource(R.string.action_cancel),
                onCancel = { confirmCopyMcpToken = false },
                confirmText = stringResource(R.string.action_copy),
                onConfirm = {
                        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(
                            android.content.ClipData.newPlainText("Lyra MCP token", token),
                        )
                        mcpCopied = true
                        confirmCopyMcpToken = false
                },
            )
        }
        if (mcpCopied) {
            MeloXInlineMessageText(
                MeloXInlineMessage.success(stringResource(R.string.settings_mcp_copied)),
                modifier = Modifier.padding(start = 8.dp, top = 4.dp),
                fontSizeSp = 12,
            )
        }
    }
    // Outside the mcpEnabled block: a bind failure leaves the toggle off,
    // and the error is the only explanation for it flipping back.
    mcpError?.let {
        MeloXInlineMessageText(
            MeloXInlineMessage.error(stringResource(R.string.settings_mcp_failed, it)),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            fontSizeSp = 12,
        )
    }
    Spacer(Modifier.height(10.dp))
    var playbackEnabled by remember { mutableStateOf(PlaybackAccountStore.isEnabled(context)) }
    var showQQLogin by remember { mutableStateOf(false) }
    var showClearPlaybackConfirmation by remember { mutableStateOf(false) }
    var showClearLyricBindingsConfirmation by remember { mutableStateOf(false) }
    var showClearBilibiliAssociationsConfirmation by remember { mutableStateOf(false) }
    var bilibiliLyricAlignment by remember(source) {
        mutableStateOf(MeloXSettingsPreferences.boolean(context, "bilibili_lyric_audio_alignment", false))
    }
    var bilibiliDirectedTraffic by remember(source) {
        mutableStateOf(
            com.lladlam.melox.core.provider.bilibili.BilibiliDirectedTrafficPolicy.isEnabled(context),
        )
    }
    var refreshRevision by remember { mutableIntStateOf(0) }
    var autoSyncEnabled by remember(source) {
        mutableStateOf(MeloXSettingsRuntime.autoSyncWordLyricsEnabled)
    }
    SettingsGlassGroup {
        SettingsExternalToggleRow(
            title = hotStringResource(R.string.settings_autosync_word),
            value = autoSyncEnabled,
            note = hotStringResource(R.string.settings_autosync_word_note),
            grouped = true,
        ) { enabled ->
            autoSyncEnabled = enabled
            MeloXSettingsPreferences.setBoolean(context, "autosync_word_lyrics_enabled", enabled)
        }
    }
    Spacer(Modifier.height(10.dp))
    if (autoSyncEnabled) {
        SettingsGlassGroup { AutoSyncModelPanel(context) }
        Spacer(Modifier.height(10.dp))
    }

    val neteaseLoginLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) refreshRevision++
    }

    if (source == MusicSource.Bilibili) {
        SettingsGlassGroup {
            SettingsExternalToggleRow(
                title = stringResource(R.string.settings_bilibili_align),
                value = bilibiliLyricAlignment,
                grouped = true,
            ) { enabled ->
                bilibiliLyricAlignment = enabled
                MeloXSettingsPreferences.setBoolean(context, "bilibili_lyric_audio_alignment", enabled)
            }
        }
        SettingsInfoCard(stringResource(R.string.settings_bilibili_align_warning))
        Spacer(Modifier.height(10.dp))
        SettingsGlassGroup {
            SettingsExternalToggleRow(
                title = stringResource(R.string.settings_bilibili_directed_traffic),
                value = bilibiliDirectedTraffic,
                note = stringResource(R.string.settings_bilibili_directed_traffic_note),
                grouped = true,
            ) { enabled ->
                bilibiliDirectedTraffic = enabled
                com.lladlam.melox.core.provider.bilibili.BilibiliDirectedTrafficPolicy
                    .setEnabled(context, enabled)
            }
        }
        SettingsInfoCard(stringResource(R.string.settings_bilibili_directed_traffic_warning))
        Spacer(Modifier.height(10.dp))
        SettingsDangerButton(stringResource(R.string.settings_bilibili_clear)) { showClearBilibiliAssociationsConfirmation = true }
        Spacer(Modifier.height(10.dp))
    }

    MeloXGlassDialog(
        visible = showClearBilibiliAssociationsConfirmation,
        onDismiss = { showClearBilibiliAssociationsConfirmation = false },
    ) {
        MeloXGlassDialogScaffold(
            title = stringResource(R.string.settings_bilibili_clear_title),
            body = stringResource(R.string.settings_bilibili_clear_body),
            cancelText = stringResource(R.string.action_cancel),
            onCancel = { showClearBilibiliAssociationsConfirmation = false },
            confirmText = stringResource(R.string.provider_clear),
            confirmTier = MeloXDialogButtonTier.Destructive,
            onConfirm = {
                BilibiliPlaybackAssociationStore.clear(context)
                showClearBilibiliAssociationsConfirmation = false
            },
        )
    }

    if (showQQLogin) {
        Dialog(
            onDismissRequest = { showQQLogin = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            QQMusicLoginScreen(
                onDismiss = { showQQLogin = false },
                onLoggedIn = { showQQLogin = false; refreshRevision++ },
                targetSlot = PlaybackAccountSlot.Playback,
            )
        }
    }

    SettingsGlassGroup {
        SettingsExternalToggleRow(
            title = stringResource(R.string.settings_playback_second_account),
            value = playbackEnabled,
            grouped = true,
        ) { enabled ->
            playbackEnabled = enabled
            PlaybackAccountStore.setEnabled(context, enabled)
            if (!enabled) ProviderPlaybackQualityRuntime.clear()
        }
    }
    if (playbackEnabled) {
        Spacer(Modifier.height(10.dp))
        SettingsGlassGroup {
            SettingsInfoCard(stringResource(R.string.settings_playback_second_account_note))
        }
        Spacer(Modifier.height(10.dp))

        val neteaseCookie = remember(refreshRevision) { NeteaseSessionStore.readPlaybackCookie(context) }
        val qqLoggedIn = remember(refreshRevision) { QQMusicSessionStore.read(context, playback = true).isLoggedIn }

        SettingsGlassGroup {
            MeloXIosListRow(
                title = stringResource(R.string.account_netease),
                subtitle = if (NeteaseSessionStore.containsMusicU(neteaseCookie)) stringResource(R.string.provider_logged_in) else stringResource(R.string.provider_not_signed_in),
                leading = { SettingsLeadingIcon(MeloXSymbol.MusicNote, tint = MaterialTheme.colorScheme.primary) },
                onClick = { neteaseLoginLauncher.launch(MeloXNeteaseLoginActivity.createIntent(context, PlaybackAccountSlot.Playback)) },
                showTopSeparator = false,
            )
            MeloXIosListRow(
                title = stringResource(R.string.settings_qq_music),
                subtitle = if (qqLoggedIn) stringResource(R.string.provider_logged_in) else stringResource(R.string.provider_not_signed_in),
                leading = { SettingsLeadingIcon(MeloXSymbol.MusicNote, tint = MaterialTheme.colorScheme.primary) },
                onClick = { showQQLogin = true },
            )
            MeloXIosListRow(
                title = stringResource(R.string.settings_apple_music),
                // Apple Music has no separate playback-account slot: its
                // token is a single main-account credential, so this row
                // is explanatory only, not a dead tap target.
                subtitle = "不支持独立播放账号，Apple Music 仅使用主账号 Token",
                leading = { SettingsLeadingIcon(MeloXSymbol.MusicNote, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)) },
                onClick = null,
            )
        }
        Spacer(Modifier.height(10.dp))
        SettingsDangerButton(stringResource(R.string.settings_clear_second_accounts)) { showClearPlaybackConfirmation = true }
        MeloXGlassDialog(
            visible = showClearPlaybackConfirmation,
            onDismiss = { showClearPlaybackConfirmation = false },
        ) {
            MeloXGlassDialogScaffold(
                title = stringResource(R.string.settings_clear_second_accounts_title),
                body = stringResource(R.string.settings_clear_second_accounts_body),
                cancelText = stringResource(R.string.action_cancel),
                onCancel = { showClearPlaybackConfirmation = false },
                confirmText = stringResource(R.string.provider_clear),
                confirmTier = MeloXDialogButtonTier.Destructive,
                onConfirm = {
                    PlaybackAccountStore.clear(context)
                    ProviderPlaybackQualityRuntime.clear()
                    refreshRevision++
                    showClearPlaybackConfirmation = false
                },
            )
        }
    }
    Spacer(Modifier.height(10.dp))
    if (!MeloXSettingsRuntime.automaticLyricSelectionEnabled) {
        SettingsInfoCard(stringResource(R.string.settings_auto_lyrics_required))
        return
    }
    var enabled by remember {
        mutableStateOf(MeloXSettingsPreferences.boolean(context, "experimental_lyric_strong_binding", false))
    }
    SettingsGlassGroup {
        SettingsExternalToggleRow(
            title = stringResource(R.string.settings_lyric_binding),
            value = enabled,
            grouped = true,
        ) { value ->
            enabled = value
            MeloXSettingsPreferences.setBoolean(context, "experimental_lyric_strong_binding", value)
            if (!value) com.lladlam.melox.core.lyrics.LyricBindingStore.clear(context)
        }
    }
    Spacer(Modifier.height(10.dp))
    SettingsDangerButton(stringResource(R.string.settings_clear_lyric_bindings)) {
        showClearLyricBindingsConfirmation = true
    }
    MeloXGlassDialog(
        visible = showClearLyricBindingsConfirmation,
        onDismiss = { showClearLyricBindingsConfirmation = false },
    ) {
        MeloXGlassDialogScaffold(
            title = stringResource(R.string.settings_clear_lyric_bindings_title),
            body = stringResource(R.string.settings_clear_lyric_bindings_body),
            cancelText = stringResource(R.string.action_cancel),
            onCancel = { showClearLyricBindingsConfirmation = false },
            confirmText = stringResource(R.string.provider_clear),
            confirmTier = MeloXDialogButtonTier.Destructive,
            onConfirm = {
                // Both stores: a recognition identity left behind would
                // re-apply the same wrong lyrics the user just cleared.
                // Generation bumps invalidate the loader's cached documents.
                com.lladlam.melox.core.lyrics.LyricBindingStore.clear(context)
                com.lladlam.melox.core.lyrics.LyricRecognitionStore.clear(context)
                showClearLyricBindingsConfirmation = false
            },
        )
    }
}

@Composable
private fun NotificationTemplateField(
    context: android.content.Context,
    title: String,
    key: String,
    default: String,
) {
    var value by remember(key) { mutableStateOf(MeloXSettingsPreferences.string(context, key, default)) }
    SettingsGroupTitle(title, Modifier.padding(top = 8.dp, bottom = 6.dp))
    MeloXGlassTextField(
        value = value,
        onValueChange = {
            value = it.take(80)
            MeloXSettingsPreferences.setString(context, key, value)
        },
        modifier = Modifier.fillMaxWidth(),
        textStyle = androidx.compose.ui.text.TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp),
    )
    Spacer(Modifier.height(6.dp))
}


@Composable
private fun SkylineLyricsSettings(context: android.content.Context) {
    SettingsGlassGroup {
        SettingsToggleRow(context, stringResource(R.string.settings_skyline_auto), "lyrics_skyline_enabled", true, stringResource(R.string.settings_skyline_auto_note), grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_skyline_song_info), "lyrics_skyline_song_info", true, grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_skyline_keep_awake), "lyrics_skyline_keep_awake", true, stringResource(R.string.settings_skyline_keep_awake_note), grouped = true)
    }
    Spacer(Modifier.height(10.dp))
    SettingsGlassGroup {
        val skylineOff = stringResource(R.string.settings_skyline_off)
        LyricsChoiceSetting(context, stringResource(R.string.settings_skyline_ambient_count), "lyrics_skyline_ambient_lines", 2, listOf(0, 1, 2, 3, 4), grouped = true) { if (it == 0) skylineOff else context.getString(R.string.settings_skyline_lines, it) }
        LyricsChoiceSetting(context, stringResource(R.string.settings_skyline_max_chars), "lyrics_skyline_ambient_max_characters", 4, listOf(1, 2, 3, 4), grouped = true) { context.getString(R.string.settings_skyline_chars, it) }
        LyricsChoiceSetting(context, stringResource(R.string.settings_skyline_max_visible), "lyrics_skyline_ambient_max_visible", 16, listOf(4, 8, 12, 16, 20, 24), grouped = true) { context.getString(R.string.settings_skyline_groups, it) }
    }
    Spacer(Modifier.height(10.dp))
    PreferenceFloatSlider(context, stringResource(R.string.settings_skyline_current_size), "lyrics_skyline_current_font_size", 54f, 36f..84f, 47) { "${it.toInt()} sp" }
    PreferenceFloatSlider(context, stringResource(R.string.settings_skyline_word_scale), "lyrics_skyline_current_max_scale", 1.1f, 1f..1.2f, 19) { "${(it * 100).toInt()}%" }
    PreferenceFloatSlider(context, stringResource(R.string.settings_skyline_next_size), "lyrics_skyline_next_font_size", 24f, 14f..44f, 29) { "${it.toInt()} sp" }
    PreferenceFloatSlider(context, stringResource(R.string.settings_skyline_center_spacing), "lyrics_skyline_current_spacing", 14f, 4f..36f, 31) { "${it.toInt()} dp" }
    PreferenceFloatSlider(context, stringResource(R.string.settings_skyline_center_width), "lyrics_skyline_current_width", .64f, .4f..82f / 100f, 41) { "${(it * 100).toInt()}%" }
    PreferenceFloatSlider(context, stringResource(R.string.settings_skyline_next_brightness), "lyrics_skyline_next_opacity", .48f, .2f..8f / 10f, 29) { "${(it * 100).toInt()}%" }
    PreferenceFloatSlider(context, stringResource(R.string.settings_skyline_bg_size), "lyrics_skyline_ambient_font_size", 44f, 24f..72f, 47) { "${it.toInt()} sp" }
    PreferenceFloatSlider(context, stringResource(R.string.settings_skyline_bg_brightness), "lyrics_skyline_ambient_opacity", 1f, .4f..1.8f, 69) { "${(it * 100).toInt()}%" }
    PreferenceFloatSlider(context, stringResource(R.string.settings_skyline_bg_blur), "lyrics_skyline_ambient_blur", 1f, 0f..2f, 39) { "${(it * 100).toInt()}%" }
    PreferenceFloatSlider(context, stringResource(R.string.settings_skyline_max_tilt), "lyrics_skyline_ambient_max_tilt", 8f, 0f..20f, 39) { "${it.toInt()}°" }
    PreferenceFloatSlider(context, stringResource(R.string.settings_skyline_drift), "lyrics_skyline_ambient_drift", 1f, 0f..2f, 39) { "${(it * 100).toInt()}%" }
}

@Composable
private fun FloatingLyricsSettings(context: android.content.Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
        Text(
            text = stringResource(R.string.settings_floating_requires_android_8),
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = .62f),
            fontSize = 14.sp,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp),
        )
        return
    }
    var enabled by remember { mutableStateOf(MeloXSettingsRuntime.floatingLyricsEnabled) }
    var mode by remember {
        mutableStateOf(MeloXSettingsPreferences.string(context, "floating_lyrics_mode", "overlay"))
    }
    var permissionGranted by remember { mutableStateOf(AndroidSettings.canDrawOverlays(context)) }
    // Process-death honesty: the persisted toggle can say ON while the
    // overlay service is dead. Re-start it when this page opens (overlay
    // mode + permission), so ON always means actually running.
    LaunchedEffect(Unit) {
        if (enabled && mode != "pip" && AndroidSettings.canDrawOverlays(context)) {
            runCatching {
                ContextCompat.startForegroundService(
                    context, Intent(context, MeloXFloatingLyricsService::class.java),
                )
            }
        }
    }

    fun startFloatingLyrics() {
        MeloXSettingsPreferences.setBoolean(context, "floating_lyrics_enabled", true)
        enabled = true
        ContextCompat.startForegroundService(context, Intent(context, MeloXFloatingLyricsService::class.java))
    }

    val overlayPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        permissionGranted = AndroidSettings.canDrawOverlays(context)
        if (permissionGranted) startFloatingLyrics()
    }

    SettingsGlassGroup {
        SettingsExternalToggleRow(
            title = stringResource(R.string.settings_floating_show),
            value = enabled,
            note = stringResource(R.string.settings_floating_show_note),
            grouped = true,
        ) { shouldEnable ->
            if (!shouldEnable) {
                enabled = false
                MeloXSettingsPreferences.setBoolean(context, "floating_lyrics_enabled", false)
                context.stopService(Intent(context, MeloXFloatingLyricsService::class.java))
            } else if (mode == "pip") {
                // PiP needs no overlay permission and no service; the
                // activity enters PiP on leave while this stays enabled.
                enabled = true
                MeloXSettingsPreferences.setBoolean(context, "floating_lyrics_enabled", true)
            } else if (AndroidSettings.canDrawOverlays(context)) {
                permissionGranted = true
                startFloatingLyrics()
            } else {
                overlayPermissionLauncher.launch(
                    Intent(
                        AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}"),
                    ),
                )
            }
        }
        MeloXSettingsDropdown(
            title = stringResource(R.string.settings_floating_mode),
            selected = mode,
            items = listOf(
                "overlay" to stringResource(R.string.settings_floating_mode_overlay),
                "pip" to stringResource(R.string.settings_floating_mode_pip),
            ),
            onSelected = { selectedMode ->
                mode = selectedMode
                MeloXSettingsPreferences.setString(context, "floating_lyrics_mode", selectedMode)
                if (selectedMode == "pip") {
                    // Never stack overlay + PiP.
                    context.stopService(Intent(context, MeloXFloatingLyricsService::class.java))
                } else if (enabled && AndroidSettings.canDrawOverlays(context)) {
                    startFloatingLyrics()
                } else if (enabled) {
                    // PiP -> overlay without permission: prompt instead of
                    // leaving the toggle on with nothing running.
                    overlayPermissionLauncher.launch(
                        Intent(
                            AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:${context.packageName}"),
                        ),
                    )
                }
            },
            grouped = true,
        )
        MeloXSettingsDropdown(
            title = stringResource(R.string.settings_floating_secondary),
            selected = MeloXSettingsRuntime.floatingSecondaryMode,
            items = listOf(
                MeloXSecondaryLyricMode.Auto to stringResource(R.string.settings_floating_secondary_auto),
                MeloXSecondaryLyricMode.Translation to stringResource(R.string.settings_floating_translation),
                MeloXSecondaryLyricMode.Romanization to stringResource(R.string.settings_floating_romanization),
                MeloXSecondaryLyricMode.NextLine to stringResource(R.string.settings_floating_next_line),
                MeloXSecondaryLyricMode.Hidden to stringResource(R.string.settings_floating_hidden),
            ),
            onSelected = { MeloXSettingsPreferences.setString(context, "floating_lyrics_secondary_mode", it.name) },
            grouped = true,
        )
        LyricsChoiceSetting(
            context,
            stringResource(R.string.settings_floating_font_size),
            "floating_lyrics_font_size",
            18,
            listOf(14, 16, 18, 20, 24, 28),
            grouped = true,
        ) { "$it sp" }
        SettingsToggleRow(context, stringResource(R.string.settings_floating_contrast), "floating_lyrics_high_contrast", true, stringResource(R.string.settings_floating_contrast_note), grouped = true)
    }
}

@Composable
private fun PlaybackSettings(context: android.content.Context) {
    var quality by remember { mutableStateOf(MusicQualityPreferences.read(context)) }
    var volumeMode by remember { mutableStateOf(MeloXSettingsRuntime.volumeControlMode) }
    SettingsGlassGroup {
        MeloXSettingsDropdown(
            title = stringResource(R.string.settings_playback_quality),
            selected = quality,
            items = MusicQuality.entries.map { it to it.title },
            onSelected = { quality = it; PlaybackCommands.changeQuality(context, it) },
            grouped = true,
        )
        var networkQualityEnabled by remember {
            mutableStateOf(com.lladlam.melox.core.audio.MeloXNetworkQualityPolicy.isEnabled(context))
        }
        var wifiQuality by remember {
            mutableStateOf(com.lladlam.melox.core.audio.MeloXNetworkQualityPolicy.wifiQuality(context))
        }
        var mobileQuality by remember {
            mutableStateOf(com.lladlam.melox.core.audio.MeloXNetworkQualityPolicy.mobileQuality(context))
        }
        SettingsExternalToggleRow(
            title = stringResource(R.string.settings_network_quality_auto),
            value = networkQualityEnabled,
            note = stringResource(R.string.settings_network_quality_auto_note),
            grouped = true,
        ) { enabled ->
            networkQualityEnabled = enabled
            com.lladlam.melox.core.audio.MeloXNetworkQualityPolicy.setEnabled(context, enabled)
            com.lladlam.melox.playback.MeloXNetworkQualityMonitor.refresh(context)
        }
        if (networkQualityEnabled) {
            MeloXSettingsDropdown(
                title = stringResource(R.string.settings_network_quality_wifi),
                selected = wifiQuality,
                items = MusicQuality.entries.map { it to it.title },
                onSelected = {
                    wifiQuality = it
                    com.lladlam.melox.core.audio.MeloXNetworkQualityPolicy.setWifiQuality(context, it)
                    com.lladlam.melox.playback.MeloXNetworkQualityMonitor.refresh(context)
                },
                grouped = true,
            )
            MeloXSettingsDropdown(
                title = stringResource(R.string.settings_network_quality_mobile),
                selected = mobileQuality,
                items = MusicQuality.entries.map { it to it.title },
                onSelected = {
                    mobileQuality = it
                    com.lladlam.melox.core.audio.MeloXNetworkQualityPolicy.setMobileQuality(context, it)
                    com.lladlam.melox.playback.MeloXNetworkQualityMonitor.refresh(context)
                },
                grouped = true,
            )
        }
        MeloXSettingsDropdown(
            title = stringResource(R.string.settings_volume_slider),
            selected = volumeMode,
            items = listOf(
                MeloXVolumeControlMode.System to stringResource(R.string.settings_volume_system),
                MeloXVolumeControlMode.Player to stringResource(R.string.settings_volume_player),
            ),
            onSelected = { volumeMode = it; MeloXSettingsPreferences.setString(context, "playback_volume_mode", it.name) },
            grouped = true,
        )
        SettingsToggleRow(
            context,
            stringResource(R.string.settings_show_volume_slider),
            "playback_show_volume_slider",
            true,
            stringResource(R.string.settings_show_volume_slider_note),
            grouped = true,
        )
        SettingsToggleRow(
            context,
            stringResource(R.string.settings_allow_other_apps),
            "playback_allow_other_apps",
            false,
            stringResource(R.string.settings_allow_other_apps_note),
            grouped = true,
        )
        SettingsToggleRow(context, stringResource(R.string.settings_remember_player_page), "playback_remember_page", true, grouped = true)
        SettingsToggleRow(
            context,
            stringResource(R.string.settings_save_queue_on_exit),
            "playback_save_queue",
            true,
            stringResource(R.string.settings_save_queue_on_exit_note),
            grouped = true,
            onValueChange = { enabled ->
                // Turning save-queue off wipes the saved archive immediately,
                // not just stops future writes.
                MeloXPlaybackQueueStore.onSaveQueueSettingChanged(context, enabled)
            },
        )
        SettingsToggleRow(context, stringResource(R.string.settings_heart_mode_on_launch), "playback_heart_mode_on_launch", false, grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_previous_restarts), "playback_previous_restarts", true, grouped = true)
        SettingsToggleRow(
            context,
            stringResource(R.string.settings_cloud_shuffle),
            "playback_cloud_shuffle",
            true,
            stringResource(R.string.settings_cloud_shuffle_note),
            grouped = true,
        )
        SettingsToggleRow(
            context,
            stringResource(R.string.settings_skip_unavailable),
            "playback_skip_unavailable",
            true,
            stringResource(R.string.settings_skip_unavailable_note),
            grouped = true,
        )
        var reportingEnabled by remember {
            mutableStateOf(PlaybackReportingPreferences.isEnabled(context))
        }
        SettingsExternalToggleRow(
            title = "听歌上报",
            value = reportingEnabled,
            note = "向网易云上报听歌记录（播放满 30 秒或半首后计入）。关闭后不再上报，本地播放统计不受影响。",
            grouped = true,
        ) { enabled ->
            reportingEnabled = enabled
            PlaybackReportingPreferences.setEnabled(context, enabled)
        }
        SettingsToggleRow(
            context,
            stringResource(R.string.settings_show_quality_tip),
            "player_show_quality_tip",
            true,
            stringResource(R.string.settings_show_quality_tip_note),
            grouped = true,
        )
    }
    Spacer(Modifier.height(10.dp))
    EqualizerSettings(context)
    Spacer(Modifier.height(10.dp))
    AutoMixSettings(context)
    Spacer(Modifier.height(10.dp))
    AnalysisCacheSettings(context)
}

@Composable
private fun EqualizerSettings(context: android.content.Context) {
    var enabled by remember { mutableStateOf(MeloXSettingsPreferences.boolean(context, "equalizer_enabled", false)) }
    var preset by remember { mutableStateOf(MeloXSettingsPreferences.string(context, "equalizer_preset", "Flat")) }
    var preamp by remember { mutableStateOf(MeloXSettingsPreferences.number(context, "equalizer_preamp_db", 0f)) }
    SettingsExternalToggleRow(stringResource(R.string.settings_equalizer), enabled, stringResource(R.string.settings_equalizer_note)) {
        enabled = it
        MeloXSettingsPreferences.setBoolean(context, "equalizer_enabled", it)
    }
    if (!enabled) return
    if (MeloXEqualizerController.isFailedState) {
        MeloXInlineMessageText(
            MeloXInlineMessage.error(
                "均衡器在当前设备上创建失败，播放将不带均衡效果；切换歌曲或重新开关均衡器后会自动重试。",
            ),
            modifier = Modifier.padding(vertical = 6.dp),
            fontSizeSp = 12,
        )
    }
    Text(stringResource(R.string.settings_eq_presets), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .68f))
    Spacer(Modifier.height(8.dp))
    SettingsGlassGroup {
        MeloXEqualizerController.PRESETS.keys.forEach { value ->
            val label = mapOf(
                "Flat" to stringResource(R.string.settings_eq_flat), "Bass" to stringResource(R.string.settings_eq_bass), "Vocal" to stringResource(R.string.settings_eq_vocal), "Treble" to stringResource(R.string.settings_eq_treble),
                "Electronic" to stringResource(R.string.settings_eq_electronic), "Rock" to stringResource(R.string.settings_eq_rock), "Classical" to stringResource(R.string.settings_eq_classical), "Custom" to stringResource(R.string.settings_eq_custom),
            ).getValue(value)
            SettingsChoiceRow(label, preset == value) {
                preset = value
                MeloXSettingsPreferences.setString(context, "equalizer_preset", value)
            }
        }
    }
    if (preset == "Custom") {
        Spacer(Modifier.height(12.dp))
        listOf("31 Hz", "62 Hz", "125 Hz", "250 Hz", "500 Hz", "1 kHz", "2 kHz", "4 kHz", "8 kHz", "16 kHz")
            .forEachIndexed { index, label ->
                var gain by remember(index) {
                    mutableStateOf(MeloXSettingsPreferences.number(context, "equalizer_custom_band_$index", 0f))
                }
                SettingsFloatSlider(label, gain, -12f..12f, 47, { value ->
                    val rounded = kotlin.math.round(value * 2f) / 2f
                    if (rounded > 0f) "+%.1f dB".format(rounded) else "%.1f dB".format(rounded)
                }) { value ->
                    gain = kotlin.math.round(value * 2f) / 2f
                    MeloXSettingsPreferences.setFloat(context, "equalizer_custom_band_$index", gain)
                }
        }
    }
    Spacer(Modifier.height(12.dp))
    Text(stringResource(R.string.settings_eq_preamp), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .68f))
    Spacer(Modifier.height(8.dp))
    SettingsFloatSlider(stringResource(R.string.settings_eq_input_gain), preamp, -12f..12f, 47, { value ->
        val rounded = kotlin.math.round(value * 2f) / 2f
        if (rounded > 0f) "+%.1f dB".format(rounded) else "%.1f dB".format(rounded)
    }) { value ->
        preamp = kotlin.math.round(value * 2f) / 2f
        MeloXSettingsPreferences.setFloat(context, "equalizer_preamp_db", preamp)
    }
}

@Composable
private fun AutoMixSettings(context: android.content.Context) {
    var settings by remember { mutableStateOf(MeloXAutoMixSettings.read(context)) }
    fun refresh() { settings = MeloXAutoMixSettings.read(context) }
    var showSmartQueueIntro by remember { mutableStateOf(false) }

    val legacyAutoMix = remember { MeloXSettingsPreferences.boolean(context, "playback_auto_mix", false) }
    var autoMixEnabled by remember {
        mutableStateOf(MeloXPlaybackModePreferences.autoMix(context) || legacyAutoMix)
    }
    LaunchedEffect(legacyAutoMix) {
        if (legacyAutoMix) {
            MeloXPlaybackModePreferences.setAutoMix(context, true)
            MeloXSettingsPreferences.setBoolean(context, "playback_auto_mix", false)
        }
    }
    SettingsGlassGroup {
        SettingsExternalToggleRow(
            title = stringResource(R.string.settings_automix),
            value = autoMixEnabled,
            note = stringResource(R.string.settings_automix_note),
            grouped = true,
        ) {
            autoMixEnabled = it
            MeloXPlaybackModePreferences.setAutoMix(context, it)
        }
        SettingsExternalToggleRow(
            title = stringResource(R.string.settings_transition_animation),
            value = MeloXSettingsRuntime.transitionUiEnabled,
            grouped = true,
        ) { enabled ->
            MeloXSettingsPreferences.setBoolean(context, "transition_ui_enabled", enabled)
            MeloXSettingsRuntime.transitionUiEnabled = enabled
        }
    }
    if (autoMixEnabled) {
        Spacer(Modifier.height(10.dp))
        if (settings.mode == MeloXAutoMixMode.Smart) SettingsGlassGroup {
            SettingsExternalToggleRow(
                title = stringResource(R.string.settings_smart_queue),
                value = MeloXSettingsRuntime.smartQueueEnabled,
                grouped = true,
            ) { enabled ->
                if (enabled && !MeloXSettingsPreferences.boolean(context, "smart_queue_intro_shown", false)) {
                    showSmartQueueIntro = true
                } else {
                    MeloXPlaybackModePreferences.setSmartQueue(context, enabled)
                    MeloXSettingsRuntime.smartQueueEnabled = enabled
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        SettingsGlassGroup {
            MeloXSettingsDropdown(
            title = stringResource(R.string.settings_automix_mode),
            selected = settings.mode,
            items = listOf(MeloXAutoMixMode.Smart to stringResource(R.string.settings_automix_smart), MeloXAutoMixMode.Fixed to stringResource(R.string.settings_automix_fixed)),
            onSelected = { MeloXPlaybackModePreferences.setAutoMixString(context, "automix_mode", it.name); refresh() },
            grouped = true,
        )
        if (settings.mode == MeloXAutoMixMode.Smart) {
            SettingsExternalToggleRow(stringResource(R.string.settings_skip_quiet_opening), settings.skipQuietOpening, stringResource(R.string.settings_skip_quiet_opening_note), grouped = true) {
                MeloXPlaybackModePreferences.setAutoMixBoolean(context, "automix_skip_quiet_opening", it)
                refresh()
            }
            val limitOptions = listOf(
                -1 to "不限",
                20 to "前 20 首",
                40 to "前 40 首",
                60 to "前 60 首",
                100 to "前 100 首",
            )
            MeloXSettingsDropdown(
                title = "队列分析上限",
                selected = limitOptions.minByOrNull {
                    kotlin.math.abs(settings.smartQueueAnalysisLimit - it.first)
                }?.first ?: 60,
                items = limitOptions,
                onSelected = { MeloXPlaybackModePreferences.setAutoMixInt(context, "automix_smart_queue_analysis_limit", it); refresh() },
                grouped = true,
            )
            SettingsExternalToggleRow(stringResource(R.string.settings_analyze_streaming), settings.analyzeStreaming, stringResource(R.string.settings_analyze_streaming_note), grouped = true) {
                MeloXPlaybackModePreferences.setAutoMixBoolean(context, "automix_analyze_streaming", it)
                refresh()
            }
            MeloXSettingsDropdown(
                title = stringResource(R.string.settings_smart_transition_length),
                selected = settings.transitionBars,
                items = listOf(4, 8, 16).map { it to "$it 小节" },
                onSelected = { MeloXPlaybackModePreferences.setAutoMixInt(context, "automix_transition_bars", it); refresh() },
                grouped = true,
            )
            MeloXSettingsDropdown(
                title = stringResource(R.string.settings_tail_cut),
                selected = settings.tailCutBars,
                items = listOf(0 to stringResource(R.string.settings_tail_keep), 2 to "提前 2 小节", 4 to "提前 4 小节", 8 to "提前 8 小节"),
                onSelected = { MeloXPlaybackModePreferences.setAutoMixInt(context, "automix_tail_cut_bars", it); refresh() },
                grouped = true,
            )
            val confidenceOptions = listOf(.30f, .42f, .55f, .70f)
            MeloXSettingsDropdown(
                title = stringResource(R.string.settings_min_confidence),
                selected = confidenceOptions.minByOrNull { kotlin.math.abs(settings.minimumConfidence - it) } ?: .42f,
                items = confidenceOptions.map { it to "${(it * 100).toInt()}%" },
                onSelected = { MeloXPlaybackModePreferences.setAutoMixFloat(context, "automix_minimum_confidence", it); refresh() },
                grouped = true,
            )
        }
        val durationOptions = listOf(3_000L, 6_000L, 8_000L, 12_000L, 16_000L, 20_000L)
        MeloXSettingsDropdown(
            title = stringResource(R.string.settings_crossfade_duration),
            selected = durationOptions.minByOrNull { kotlin.math.abs(settings.fixedDurationMs - it) } ?: 6_000L,
            items = durationOptions.map { it to "${it / 1_000} 秒" },
            onSelected = { MeloXPlaybackModePreferences.setAutoMixLong(context, "automix_fixed_duration_ms", it); refresh() },
            grouped = true,
        )
        val preloadOptions = listOf(30_000L, 60_000L, 90_000L, 120_000L, 180_000L)
        MeloXSettingsDropdown(
            title = stringResource(R.string.settings_preload_lead),
            selected = preloadOptions.minByOrNull { kotlin.math.abs(settings.preloadLeadMs - it) } ?: 60_000L,
            items = preloadOptions.map { it to "${it / 1_000} 秒" },
            onSelected = { MeloXPlaybackModePreferences.setAutoMixLong(context, "automix_preload_lead_ms", it); refresh() },
            grouped = true,
        )
        MeloXSettingsDropdown(
            title = stringResource(R.string.settings_fade_curve),
            selected = settings.fadeCurve,
            items = listOf(
                MeloXAutoMixFadeCurve.EqualPower to stringResource(R.string.settings_fade_equal_power),
                MeloXAutoMixFadeCurve.Smooth to stringResource(R.string.settings_fade_smooth),
                MeloXAutoMixFadeCurve.Linear to stringResource(R.string.settings_fade_linear),
            ),
            onSelected = { MeloXPlaybackModePreferences.setAutoMixString(context, "automix_fade_curve", it.name); refresh() },
            grouped = true,
        )
        MeloXSettingsDropdown(
            title = stringResource(R.string.settings_analysis_fallback),
            selected = settings.fallback,
            items = listOf(
                MeloXAutoMixFallback.Crossfade to stringResource(R.string.settings_fallback_selected_duration),
                MeloXAutoMixFallback.ShortCrossfade to stringResource(R.string.settings_fallback_short_crossfade),
                MeloXAutoMixFallback.Normal to stringResource(R.string.settings_fallback_normal),
            ),
            onSelected = { MeloXPlaybackModePreferences.setAutoMixString(context, "automix_fallback", it.name); refresh() },
            grouped = true,
        )
        SettingsExternalToggleRow(stringResource(R.string.settings_tempo_matching), settings.tempoMatching, stringResource(R.string.settings_tempo_matching_note), grouped = true) {
            MeloXPlaybackModePreferences.setAutoMixBoolean(context, "automix_tempo_matching", it)
            refresh()
        }
        if (settings.tempoMatching) {
            val adjustmentOptions = listOf(.02f, .05f, .08f, .10f)
            MeloXSettingsDropdown(
                title = stringResource(R.string.settings_max_tempo_adjustment),
                selected = adjustmentOptions.minByOrNull { kotlin.math.abs(settings.maxTempoAdjustment - it) } ?: .05f,
                items = adjustmentOptions.map { it to "${(it * 100).toInt()}%" },
                onSelected = { MeloXPlaybackModePreferences.setAutoMixFloat(context, "automix_max_tempo_adjustment", it); refresh() },
                grouped = true,
            )
        }
    }
    }
    MeloXGlassDialog(visible = showSmartQueueIntro, onDismiss = { showSmartQueueIntro = false }) {
        MeloXGlassDialogScaffold(
            title = stringResource(R.string.settings_smart_queue),
            body = stringResource(R.string.settings_smart_queue_intro),
            cancelText = stringResource(R.string.action_cancel),
            onCancel = { showSmartQueueIntro = false },
            confirmText = stringResource(R.string.settings_action_enable),
            onConfirm = {
                MeloXPlaybackModePreferences.setSmartQueue(context, true)
                MeloXSettingsRuntime.smartQueueEnabled = true
                MeloXSettingsPreferences.setBoolean(context, "smart_queue_intro_shown", true)
                showSmartQueueIntro = false
            },
        ) {
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.settings_smart_queue_rules), fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.settings_smart_queue_rule_closest))
            Text(stringResource(R.string.settings_smart_queue_rule_unique))
            Text(stringResource(R.string.settings_smart_queue_rule_background))
        }
    }
}

@Composable
private fun AnalysisCacheSettings(context: android.content.Context) {
    var showClearConfirmation by remember { mutableStateOf(false) }
    SettingsGlassGroup {
        SettingsActionButton(stringResource(R.string.settings_clear_analysis_cache)) {
            showClearConfirmation = true
        }
    }
    MeloXGlassDialog(visible = showClearConfirmation, onDismiss = { showClearConfirmation = false }) {
        MeloXGlassDialogScaffold(
            title = stringResource(R.string.settings_clear_analysis_cache_confirm),
            cancelText = stringResource(R.string.action_cancel),
            onCancel = { showClearConfirmation = false },
            confirmText = stringResource(R.string.settings_privacy_clear_confirm),
            confirmTier = MeloXDialogButtonTier.Destructive,
            onConfirm = {
                MeloXAudioAnalysisPreferences.clearAll(context)
                showClearConfirmation = false
            },
        )
    }
}

@Composable
private fun PlayerAppearanceSettings(context: android.content.Context) {
    val scope = rememberCoroutineScope()
    // Selecting "custom image" must not persist until an image actually
    // imports; otherwise cancelling the picker leaves an image-less mode.
    val restoreArtworkModeIfCustomImageEmpty: () -> Unit = {
        if (MeloXSettingsRuntime.playerBackgroundMode == MeloXPlayerBackgroundMode.CustomImage &&
            MeloXSettingsRuntime.customBackgroundPath == null
        ) {
            MeloXSettingsPreferences.setString(
                context,
                "player_background_mode",
                MeloXPlayerBackgroundMode.BlurredArtwork.name,
            )
        }
    }
    val pickCustomBackground = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri == null) {
            restoreArtworkModeIfCustomImageEmpty()
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val imported = withContext(Dispatchers.IO) {
                MeloXCustomBackgroundStore.import(context, uri)
            }
            if (imported == null) {
                MeloXToast.show(context, R.string.settings_custom_background_failed)
                restoreArtworkModeIfCustomImageEmpty()
            } else {
                MeloXSettingsPreferences.setString(context, "player_custom_background_path", imported)
                MeloXSettingsPreferences.setString(
                    context,
                    "player_background_mode",
                    MeloXPlayerBackgroundMode.CustomImage.name,
                )
            }
        }
    }
    val pickCustomBackgroundImage: () -> Unit = {
        pickCustomBackground.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
        )
    }
    SettingsGroupTitle(stringResource(R.string.settings_page_appearance))
    SettingsGlassGroup {
        MeloXSettingsDropdown(
            title = stringResource(R.string.settings_page_appearance),
            selected = MeloXSettingsRuntime.pageAppearance,
            items = listOf(
                MeloXPageAppearance.MeloX to stringResource(R.string.settings_page_appearance_melox),
                MeloXPageAppearance.Sonify to stringResource(R.string.settings_page_appearance_sonify),
            ),
            onSelected = {
                MeloXSettingsPreferences.setString(context, "page_appearance", it.name)
            },
            grouped = true,
        )
    }
    Spacer(Modifier.height(18.dp))
    LyricsStringChoiceSetting(
        context,
        stringResource(R.string.settings_player_shell),
        "player_shell",
        MeloXSettingsRuntime.playerShell.name,
        com.lladlam.melox.ui.settings.MeloXPlayerShell.entries.map { it.name },
    ) {
        when (com.lladlam.melox.ui.settings.MeloXPlayerShell.valueOf(it)) {
            com.lladlam.melox.ui.settings.MeloXPlayerShell.AppleMusic -> "Apple Music"
            com.lladlam.melox.ui.settings.MeloXPlayerShell.Classic -> "经典播放器（手机 / 平板 / 横屏）"
        }
    }
    Spacer(Modifier.height(10.dp))
    SettingsToggleRow(
        context,
        stringResource(R.string.settings_frosted_glass),
        "player_frosted_glass",
        false,
        stringResource(R.string.settings_frosted_glass_note),
    )
    Spacer(Modifier.height(18.dp))
    // 独立的「展开 / 收起动画」分类：与背景、玻璃等外观项并列，
    // 不再混在「播放」页里。
    SettingsGroupTitle(stringResource(R.string.settings_section_transition))
    SettingsGlassGroup {
        // ⚠ 档位值与文案都取自 `MeloXPlayerTransitionDurationTier`（单一真源），
        //   标签必须先在 Composable 作用域取好（label 是普通 (Int) -> String）。
        val transitionDurationLabels = meloXTransitionDurationLabels()
        LyricsChoiceSetting(
            context,
            stringResource(R.string.settings_player_transition_duration),
            // ⚠ 不能直接用裸 getInt：运行时的旧默认迁移在
            //   `playerTransitionDurationMs()` 里，两条路径不同源会导致
            //   「设置显示没变、实际已变」。
            key = MeloXSettingsPreferences.KEY_PLAYER_TRANSITION_DURATION_MS,
            selectedProvider = { MeloXSettingsPreferences.playerTransitionDurationMs(context) },
            values = MeloXPlayerTransitionDurationTier.allMillis,
            grouped = true,
        ) { ms -> transitionDurationLabels[ms] ?: ms.toString() }
    }
    Spacer(Modifier.height(10.dp))
    SettingsGlassGroup {
        MeloXSettingsDropdown(
            title = stringResource(R.string.settings_player_background),
            selected = MeloXSettingsRuntime.playerBackgroundMode,
            items = listOf(
                MeloXPlayerBackgroundMode.FlowingLight to stringResource(R.string.settings_bg_flowing_light),
                MeloXPlayerBackgroundMode.AppleLyrics to stringResource(R.string.settings_bg_apple_lyrics),
                MeloXPlayerBackgroundMode.BlurredArtwork to stringResource(R.string.settings_bg_blurred_artwork),
                MeloXPlayerBackgroundMode.CustomImage to stringResource(R.string.settings_bg_custom_image),
            ),
            onSelected = { mode ->
                if (mode == MeloXPlayerBackgroundMode.CustomImage &&
                    MeloXSettingsRuntime.customBackgroundPath == null
                ) {
                    // Persist the mode only after import succeeds (in the
                    // picker callback); cancelling keeps the old background.
                    pickCustomBackgroundImage()
                } else {
                    MeloXSettingsPreferences.setString(context, "player_background_mode", mode.name)
                }
            },
            grouped = true,
        )
        if (MeloXSettingsRuntime.playerBackgroundMode == MeloXPlayerBackgroundMode.CustomImage) {
            val customBackgroundPath = MeloXSettingsRuntime.customBackgroundPath
            MeloXIosListRow(
                title = stringResource(
                    if (customBackgroundPath == null) {
                        R.string.settings_custom_background_pick
                    } else {
                        R.string.settings_custom_background_change
                    },
                ),
                leading = {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = .08f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (customBackgroundPath == null) {
                            MeloXSymbolIcon(
                                MeloXSymbol.Plus,
                                Modifier.size(18.dp),
                                MaterialTheme.colorScheme.onSurface.copy(alpha = .55f),
                            )
                        } else {
                            MeloXAsyncImage(
                                model = File(customBackgroundPath),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                },
                onClick = pickCustomBackgroundImage,
            )
            if (customBackgroundPath != null) {
                MeloXIosListRow(
                    title = stringResource(R.string.settings_custom_background_remove),
                    onClick = {
                        MeloXCustomBackgroundStore.delete(context, customBackgroundPath)
                        MeloXSettingsPreferences.setString(context, "player_custom_background_path", "")
                        MeloXSettingsPreferences.setString(
                            context,
                            "player_background_mode",
                            MeloXPlayerBackgroundMode.BlurredArtwork.name,
                        )
                    },
                )
            }
        }
        // 流光背景专属调参：只在「取色流动光影」模式下出现（上游 0.6.2 d9b0714，
        // 标签按本地惯例写死中文，不走 stringResource）。
        if (MeloXSettingsRuntime.playerBackgroundMode == MeloXPlayerBackgroundMode.FlowingLight) {
            PreferenceFloatSlider(
                context,
                stringResource(R.string.settings_flowing_speed),
                "player_flowing_speed",
                1f,
                .25f..2f,
                6,
            ) { "%.2fx".format(it) }
            PreferenceFloatSlider(
                context,
                stringResource(R.string.settings_flowing_saturation),
                "player_flowing_saturation",
                1f,
                0f..2f,
                19,
            ) { "${(it * 100).toInt()}%" }
            PreferenceFloatSlider(
                context,
                stringResource(R.string.settings_flowing_brightness),
                "player_flowing_brightness",
                1f,
                .4f..1.6f,
                11,
            ) { "${(it * 100).toInt()}%" }
            // 自动混音时把饱和度与速度平滑推到 2.00x，混音结束再缓回。
            SettingsToggleRow(
                context,
                stringResource(R.string.settings_flowing_mix_boost),
                "player_flowing_mix_boost",
                false,
                grouped = true,
            )
        }
        SettingsToggleRow(context, stringResource(R.string.settings_background_isolation), "player_background_isolation", true, stringResource(R.string.settings_background_isolation_note), grouped = true)
        LyricsChoiceSetting(context, stringResource(R.string.settings_background_fps), "lyrics_background_frame_rate", 60, listOf(15, 24, 30, 45, 60), grouped = true) { value ->
            when (value) {
                15 -> "15 FPS · 省电"
                24 -> "24 FPS · 省电"
                30 -> "30 FPS · 均衡"
                else -> "$value FPS · 推荐"
            }
        }
    }
    Spacer(Modifier.height(10.dp))
    SettingsGlassGroup {
        SettingsToggleRow(context, stringResource(R.string.settings_reduce_motion), "reduce_motion", false, stringResource(R.string.settings_reduce_motion_note), grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_artwork_motion), "player_artwork_motion", true, grouped = true)
        MeloXSettingsDropdown(
            title = stringResource(R.string.settings_screen_awake_scope),
            selected = MeloXSettingsRuntime.screenAwakeMode,
            items = listOf(
                MeloXScreenAwakeMode.Disabled to stringResource(R.string.settings_skyline_off),
                MeloXScreenAwakeMode.Player to stringResource(R.string.settings_awake_player),
                MeloXScreenAwakeMode.Lyrics to stringResource(R.string.settings_awake_lyrics),
                MeloXScreenAwakeMode.HiddenLyricsInterface to stringResource(R.string.settings_awake_hidden_lyrics),
            ),
            onSelected = { MeloXSettingsPreferences.setString(context, "player_screen_awake_mode", it.name) },
            grouped = true,
        )
    }
    Spacer(Modifier.height(10.dp))
    SettingsGlassGroup {
        SettingsToggleRow(
            context,
            stringResource(R.string.settings_immersive_playback),
            "immersive_playback",
            false,
            stringResource(R.string.settings_immersive_playback_note),
            grouped = true,
        )
    }
    Spacer(Modifier.height(10.dp))
    SettingsGlassGroup {
        SettingsToggleRow(
            context,
            stringResource(R.string.settings_bottom_bar_lock_dark),
            "bottom_bar_lock_dark_in_dark_mode",
            true,
            stringResource(R.string.settings_bottom_bar_lock_dark_note),
            grouped = true,
        )
    }
    Spacer(Modifier.height(10.dp))
    SettingsGlassGroup {
        SettingsToggleRow(
            context,
            stringResource(R.string.settings_library_playlist_search_hidden),
            "library_playlist_search_hidden",
            false,
            stringResource(R.string.settings_library_playlist_search_hidden_note),
            grouped = true,
        )
        SettingsToggleRow(
            context,
            stringResource(R.string.settings_library_playlist_show_artwork),
            "library_playlist_show_artwork",
            true,
            stringResource(R.string.settings_library_playlist_show_artwork_note),
            grouped = true,
        )
    }
}

@Composable
private fun LyricsSettings(context: android.content.Context, source: MusicSource) {
    var lyricsStyle by remember { mutableStateOf(MeloXSettingsRuntime.lyricsStyle) }
    // Eva/TextPV are kept in the codebase for compatibility, but the visible
    // appearance picker exposes the MeloX and Sonify Apple Music renderers.
    LaunchedEffect(Unit) {
        if (lyricsStyle !in setOf(MeloXLyricsStyle.AppleMusic, MeloXLyricsStyle.SonifyAppleMusic)) {
            lyricsStyle = MeloXLyricsStyle.AppleMusic
            MeloXSettingsPreferences.setString(context, "lyrics_style", MeloXLyricsStyle.AppleMusic.name)
        }
    }
    // Group 1: 歌词样式-歌词渲染质量-逐字歌词-普通LRC-点击跳转-长按分享-间奏倒计时-自动跟随-手动滚动恢复-减弱动画
    SettingsGlassGroup {
        MeloXSettingsDropdown(
            title = stringResource(R.string.settings_lyrics_appearance),
            selected = lyricsStyle,
            items = listOf(
                MeloXLyricsStyle.AppleMusic to stringResource(R.string.settings_lyrics_appearance_melox),
                MeloXLyricsStyle.SonifyAppleMusic to stringResource(R.string.settings_lyrics_appearance_apple_music),
            ),
            onSelected = { lyricsStyle = it; MeloXSettingsPreferences.setString(context, "lyrics_style", it.name) },
            grouped = true,
        )
        MeloXSettingsDropdown(
            title = stringResource(R.string.settings_lyrics_rendering),
            selected = MeloXSettingsRuntime.lyricRenderingQuality,
            items = listOf(
                MeloXLyricsRenderingQuality.Low to stringResource(R.string.settings_lyrics_quality_low),
                MeloXLyricsRenderingQuality.Balanced to stringResource(R.string.settings_lyrics_quality_balanced),
                MeloXLyricsRenderingQuality.High to stringResource(R.string.settings_lyrics_quality_high),
            ),
            onSelected = { MeloXSettingsPreferences.setString(context, "lyrics_rendering_quality", it.name) },
            grouped = true,
        )
        SettingsToggleRow(context, stringResource(R.string.settings_lyrics_auto_select), "lyrics_auto_select", true, grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_lyrics_word_by_word), "lyrics_word_by_word", true, grouped = true)
        SettingsToggleRow(
            context,
            stringResource(R.string.settings_lyrics_recognition_fallback),
            "lyrics_recognition_fallback",
            false,
            stringResource(R.string.settings_lyrics_recognition_fallback_note),
            grouped = true,
        )
        SettingsToggleRow(context, stringResource(R.string.settings_lyrics_pseudo_timing), "lyrics_pseudo_timing", false, stringResource(R.string.settings_lyrics_pseudo_timing_note), grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_lyrics_qq_bracket_backing), "lyrics_qq_bracket_backing", false, stringResource(R.string.settings_lyrics_qq_bracket_backing_note), grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_lyrics_tap_seek), "lyrics_tap_seek", true, grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_lyrics_long_press_share), "lyrics_long_press_share", true, grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_lyrics_interlude), "lyrics_interlude_countdown", true, stringResource(R.string.settings_lyrics_interlude_note), grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_lyrics_auto_follow), "lyrics_auto_follow", true, grouped = true)
        LyricsChoiceSetting(context, stringResource(R.string.settings_lyrics_follow_delay), "lyrics_follow_delay_ms", 3_000, listOf(1_500, 3_000, 5_000, 8_000), grouped = true) { "${it / 1_000f} 秒" }
        SettingsToggleRow(context, stringResource(R.string.settings_lyrics_reduce_motion), "lyrics_reduce_motion", false, stringResource(R.string.settings_lyrics_reduce_motion_note), grouped = true)
    }
    if (lyricsStyle == MeloXLyricsStyle.TextPV) {
        var pvStyle by remember { mutableStateOf(MeloXSettingsRuntime.textPVStyle) }
        var pvMotionIntensity by remember { mutableStateOf(MeloXSettingsRuntime.textPVMotionIntensity) }
        var pvAnimationSpeed by remember { mutableStateOf(MeloXSettingsRuntime.textPVAnimationSpeed) }
        Spacer(Modifier.height(10.dp))
        SettingsGlassGroup {
            SettingsGroupTitle(stringResource(R.string.settings_text_pv_style), Modifier.padding(horizontal = 18.dp, vertical = 4.dp))
            listOf(
                MeloXTextPVStyle.BlueBold to stringResource(R.string.settings_pv_blue_bold),
                MeloXTextPVStyle.KineticSplit to stringResource(R.string.settings_pv_kinetic_split),
                MeloXTextPVStyle.BluePlane to stringResource(R.string.settings_pv_blue_plane),
                MeloXTextPVStyle.CyberGrunge to stringResource(R.string.settings_pv_cyber_grunge),
                MeloXTextPVStyle.Geometric to stringResource(R.string.settings_pv_geometric),
                MeloXTextPVStyle.RainCity to stringResource(R.string.settings_pv_rain_city),
                MeloXTextPVStyle.CyberpunkHUD to stringResource(R.string.settings_pv_cyberpunk_hud),
                MeloXTextPVStyle.EmotionCinema to stringResource(R.string.settings_pv_emotion_cinema),
                MeloXTextPVStyle.HystericNight to stringResource(R.string.settings_pv_hysteric_night),
                MeloXTextPVStyle.SpiderWeb to stringResource(R.string.settings_pv_spider_web),
                MeloXTextPVStyle.StaggeredText to stringResource(R.string.settings_pv_staggered),
                MeloXTextPVStyle.CalmVillain to stringResource(R.string.settings_pv_calm_villain),
                MeloXTextPVStyle.GirlyClouds to stringResource(R.string.settings_pv_girly_clouds),
                MeloXTextPVStyle.SweetPink to stringResource(R.string.settings_pv_sweet_pink),
                MeloXTextPVStyle.FlyMeToTheMoon to "Fly Me to the Moon",
                MeloXTextPVStyle.KawaiiPixel to stringResource(R.string.settings_pv_kawaii_pixel),
                MeloXTextPVStyle.CrimeScene to stringResource(R.string.settings_pv_crime_scene),
                MeloXTextPVStyle.Haruhikage to stringResource(R.string.settings_pv_haruhikage),
            ).forEach { (style, title) ->
                SettingsChoiceRow(title, pvStyle == style) {
                    MeloXSettingsPreferences.setString(context, "lyrics_text_pv_style", style.name)
                    pvStyle = style
                    pvAnimationSpeed = style.referenceAnimationSpeed
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        SettingsFloatSlider(stringResource(R.string.settings_pv_motion_intensity), pvMotionIntensity, 0f..2f, 19) {
            pvMotionIntensity = it; MeloXSettingsPreferences.setFloat(context, "lyrics_text_pv_motion_intensity", it)
        }
        SettingsFloatSlider(stringResource(R.string.settings_pv_animation_speed), pvAnimationSpeed, 0f..4f, 39) {
            pvAnimationSpeed = it; MeloXSettingsPreferences.setFloat(context, "lyrics_text_pv_animation_speed", it)
        }
        Spacer(Modifier.height(10.dp))
        SettingsActionButton(stringResource(R.string.settings_pv_reset)) {
            MeloXSettingsPreferences.setString(context, "lyrics_text_pv_style", MeloXTextPVStyle.BlueBold.name)
            MeloXSettingsPreferences.setFloat(context, "lyrics_text_pv_motion_intensity", 1f)
            MeloXSettingsPreferences.setFloat(context, "lyrics_text_pv_animation_speed", 2f)
            pvStyle = MeloXTextPVStyle.BlueBold; pvMotionIntensity = 1f; pvAnimationSpeed = 2f
        }
    }

    // Group 2: 显示翻译-翻译歌词大小-翻译歌词亮度
    Spacer(Modifier.height(10.dp))
    SettingsGlassGroup {
        SettingsToggleRow(context, stringResource(R.string.settings_show_translation), "lyrics_translation", true, grouped = true)
        LyricsFloatChoiceSetting(context, stringResource(R.string.settings_translation_size), "lyrics_translation_font_scale", .65f, listOf(.5f, .55f, .6f, .65f, .7f, .75f, .8f), grouped = true) { "${(it * 100).toInt()}%" }
        LyricsFloatChoiceSetting(context, stringResource(R.string.settings_translation_brightness), "lyrics_translation_opacity", .9f, listOf(.4f, .5f, .6f, .7f, .8f, .9f), grouped = true) { "${(it * 100).toInt()}%" }
        LyricsStringChoiceSetting(
            context, stringResource(R.string.settings_translation_scope), "lyrics_translation_display_mode",
            MeloXLyricAnnotationDisplayMode.AllLines.name, MeloXLyricAnnotationDisplayMode.entries.map { it.name }, grouped = true,
        ) { if (it == MeloXLyricAnnotationDisplayMode.FocusedLine.name) "仅当前播放行" else "全部歌词行" }
        SettingsToggleRow(context, stringResource(R.string.settings_show_romanization), "lyrics_romanization", false, grouped = true)
        LyricsStringChoiceSetting(
            context, stringResource(R.string.settings_romanization_scope), "lyrics_romanization_display_mode",
            MeloXLyricAnnotationDisplayMode.FocusedLine.name, MeloXLyricAnnotationDisplayMode.entries.map { it.name }, grouped = true,
        ) { if (it == MeloXLyricAnnotationDisplayMode.FocusedLine.name) "仅当前播放行" else "全部歌词行" }
        LyricsFloatChoiceSetting(context, stringResource(R.string.settings_romanization_size), "lyrics_romanization_font_scale", .65f, listOf(.5f, .55f, .6f, .65f, .7f, .75f, .8f), grouped = true) { "${(it * 100).toInt()}%" }
        LyricsFloatChoiceSetting(context, stringResource(R.string.settings_romanization_brightness), "lyrics_romanization_opacity", .9f, listOf(.4f, .5f, .6f, .7f, .8f, .9f), grouped = true) { "${(it * 100).toInt()}%" }
    }

    // Group 3: 歌词提前量-提前量同时应用于逐字高亮-歌词刷新率-歌词字号-歌词字重-抬升方式
    Spacer(Modifier.height(10.dp))
    SettingsGlassGroup {
        LyricsChoiceSetting(context, stringResource(R.string.settings_lyrics_advance), "lyrics_advance_ms", 0, listOf(-1_000, -500, -200, 0, 200, 500, 1_000, 2_000, 5_000), grouped = true) { value ->
            if (value == 0) "同步" else if (value > 0) "提前 ${value}ms" else "延后 ${-value}ms"
        }
        SettingsToggleRow(context, stringResource(R.string.settings_lyrics_advance_words), "lyrics_advance_word_by_word", false, grouped = true)
        LyricsChoiceSetting(context, stringResource(R.string.settings_lyrics_refresh_rate), "lyrics_refresh_rate", 60, listOf(30, 60, 90, 120), grouped = true) { "$it FPS" }
        LyricsFloatChoiceSetting(context, stringResource(R.string.settings_lyrics_font_size), "lyrics_font_scale", 1f, listOf(.85f, 1f, 1.12f, 1.25f), grouped = true) { "${(it * 100).toInt()}%" }
        LyricsStringChoiceSetting(
            context, stringResource(R.string.settings_lyrics_font_weight), "lyrics_font_weight", MeloXLyricsFontWeight.Heavy.name,
            MeloXLyricsFontWeight.entries.map { it.name }, grouped = true,
        ) { value ->
            when (MeloXLyricsFontWeight.valueOf(value)) {
                MeloXLyricsFontWeight.Light -> "细体"
                MeloXLyricsFontWeight.Regular -> "常规"
                MeloXLyricsFontWeight.Medium -> "中等"
                MeloXLyricsFontWeight.SemiBold -> "半粗体"
                MeloXLyricsFontWeight.Bold -> "粗体"
                MeloXLyricsFontWeight.Heavy -> "特粗体"
            }
        }
        LyricsStringChoiceSetting(
            context, stringResource(R.string.settings_lyrics_lift), "lyrics_lift_mode", MeloXLyricsGroupingMode.Character.name,
            MeloXLyricsGroupingMode.entries.map { it.name }, grouped = true,
        ) { if (it == MeloXLyricsGroupingMode.Word.name) "按词抬升" else "按字抬升" }
    }

    // Group 4: 长音识别方式-逐字歌词光效-仅长音显示光晕-逐字光晕-长音延展-长音判定时长-行间距-远近模糊
    Spacer(Modifier.height(10.dp))
    SettingsGlassGroup {
        LyricsStringChoiceSetting(
            context, stringResource(R.string.settings_long_tone_detection), "lyrics_long_tone_detection", MeloXLyricsGroupingMode.Character.name,
            MeloXLyricsGroupingMode.entries.map { it.name }, grouped = true,
        ) { if (it == MeloXLyricsGroupingMode.Word.name) "按词识别" else "按字识别" }
        SettingsToggleRow(context, stringResource(R.string.settings_lyrics_glow), "lyrics_glow_enabled", true, grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_glow_long_tones_only), "lyrics_glow_long_tones_only", true, grouped = true)
        LyricsFloatChoiceSetting(context, "逐字光晕", "lyrics_glow_strength", 1f, listOf(0f, .6f, 1f, 1.4f), grouped = true) { if (it == 0f) "关闭" else "${(it * 100).toInt()}%" }
        LyricsFloatChoiceSetting(context, "长音延展", "lyrics_long_tone_strength", 1f, listOf(0f, .6f, 1f, 1.4f), grouped = true) { if (it == 0f) "关闭" else "${(it * 100).toInt()}%" }
        LyricsChoiceSetting(context, stringResource(R.string.settings_long_tone_threshold), "lyrics_long_tone_threshold_ms", 950, listOf(300, 500, 700, 950, 1_200, 1_500), grouped = true) { "${it / 1000f} 秒" }
        LyricsFloatChoiceSetting(context, stringResource(R.string.settings_line_spacing), "lyrics_spacing_scale", 1f, listOf(.8f, 1f, 1.2f, 1.4f), grouped = true) { "${(it * 100).toInt()}%" }
        LyricsFloatChoiceSetting(context, "远近模糊", "lyrics_blur_strength", 1f, listOf(0f, .5f, .8f, 1f), grouped = true) { if (it == 0f) "关闭" else "${(it * 100).toInt()}%" }
    }

    // Group 5: 当前行放大-未播放文字亮度-控制栏自动隐藏-滚动隐藏UI阈值
    Spacer(Modifier.height(10.dp))
    SettingsGlassGroup {
        LyricsFloatChoiceSetting(context, stringResource(R.string.settings_focus_scale), "lyrics_focus_scale", 1.02f, listOf(1f, 1.02f, 1.04f, 1.08f), grouped = true) { "${(it * 100).toInt()}%" }
        LyricsFloatChoiceSetting(context, stringResource(R.string.settings_inactive_opacity), "lyrics_inactive_opacity", .42f, listOf(.3f, .42f, .5f, .6f), grouped = true) { "${(it * 100).toInt()}%" }
        LyricsChoiceSetting(context, stringResource(R.string.settings_controls_auto_hide), "lyrics_interface_auto_hide_ms", 5_000, (3..15).map { it * 1_000 }, grouped = true) { "${it / 1_000} 秒" }
        LyricsChoiceSetting(context, stringResource(R.string.settings_scroll_hide_threshold), "lyrics_scroll_hide_threshold_dp", 200, listOf(40, 80, 120, 160, 200, 240), grouped = true) { "$it dp" }
    }

    // Group 6: 启用位移回弹-启用升格回弹-升格回弹时长-焦点回弹时长
    Spacer(Modifier.height(10.dp))
    SettingsGlassGroup {
        SettingsToggleRow(context, stringResource(R.string.settings_cascade_bounce_enabled), "lyrics_cascade_bounce_enabled", true, grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_scale_bounce_enabled), "lyrics_scale_bounce_enabled", true, grouped = true)
        LyricsChoiceSetting(context, stringResource(R.string.settings_scale_bounce_duration), "lyrics_scale_bounce_duration_ms", 580, listOf(150, 250, 350, 450, 580, 700, 800), grouped = true) { "${it}ms" }
        LyricsChoiceSetting(context, "焦点回弹时长", "lyrics_focus_color_lead_ms", 0, listOf(-300, -200, -100, -50, 0, 50, 100, 200, 300), grouped = true) { if (it == 0) "同步" else "${it}ms" }
    }

    // Group 7: 最大回弹弹性-回弹强度梯度-升格回弹弹性
    Spacer(Modifier.height(10.dp))
    PreferenceFloatSlider(context, stringResource(R.string.settings_max_cascade_bounce), "lyrics_cascade_bounce", .26f, 0f..8f / 10f, 79) { "${(it * 100).toInt()}%" }
    PreferenceFloatSlider(context, stringResource(R.string.settings_bounce_gradient), "lyrics_cascade_bounce_gradient", .85f, 0f..1f, 99) { "${(it * 100).toInt()}%" }
    PreferenceFloatSlider(context, stringResource(R.string.settings_scale_bounce_amount), "lyrics_scale_bounce", .32f, 0f..5f / 10f, 49) { "${(it * 100).toInt()}%" }

    // Group 8: 高光渐变宽度-渐变削减程度
    Spacer(Modifier.height(10.dp))
    PreferenceFloatSlider(context, stringResource(R.string.settings_highlight_width), "lyrics_highlight_gradient_width", .7f, .4f..3f, 25) { "%.1f 字宽".format(it) }
    PreferenceFloatSlider(context, stringResource(R.string.settings_gradient_reduction), "lyrics_highlight_gradient_reduction", .65f, 0f..1f, 19) { "${(it * 100).toInt()}%" }

    // Group 9: 焦点垂直位置-默认逐句模糊加强-隐藏UI逐句模糊加强-非焦点歌词变暗
    Spacer(Modifier.height(10.dp))
    PreferenceFloatSlider(context, stringResource(R.string.settings_focus_position), "lyrics_focus_position", .25f, .05f..8f / 10f, 74) { "距顶部 ${(it * 100).toInt()}%" }
    PreferenceFloatSlider(context, stringResource(R.string.settings_distance_blur), "lyrics_distance_blur_scale", 1.05f, 0f..1.5f, 29) { "${(it * 100).toInt()}%" }
    PreferenceFloatSlider(context, stringResource(R.string.settings_hidden_blur), "lyrics_hidden_blur_scale", .85f, 0f..1.5f, 29) { "${(it * 100).toInt()}%" }
    PreferenceFloatSlider(context, stringResource(R.string.settings_dim_amount), "lyrics_dim_amount", 1f, 0f..1f, 49) { "${(it * 100).toInt()}%" }

    // Group 10: 基础拖尾延迟-逐句拖尾增量-后续歌词启动延迟-拖尾追赶节奏-追赶速度梯度-位移收束时长
    Spacer(Modifier.height(10.dp))
    PreferenceFloatSlider(context, stringResource(R.string.settings_cascade_delay), "lyrics_cascade_delay_ms", 21f, 0f..100f, 99) { "${it.toInt()} ms" }
    PreferenceFloatSlider(context, stringResource(R.string.settings_cascade_delay_increase), "lyrics_cascade_delay_increase_ms", 5f, 0f..100f, 99) { "${it.toInt()} ms/句" }
    PreferenceFloatSlider(context, stringResource(R.string.settings_following_delay), "lyrics_cascade_following_delay_ms", 30f, 0f..200f, 199) { "${it.toInt()} ms" }
    PreferenceFloatSlider(context, stringResource(R.string.settings_catch_up_ratio), "lyrics_cascade_catch_up_ratio", .97f, .5f..1f, 49) { "${(it * 100).toInt()}%" }
    PreferenceFloatSlider(context, stringResource(R.string.settings_chase_gradient), "lyrics_cascade_chase_gradient", .70f, 0f..1f, 99) { "${(it * 100).toInt()}%" }
    PreferenceFloatSlider(context, stringResource(R.string.settings_cascade_duration), "lyrics_cascade_duration_ms", 740f, 200f..1_200f, 99) { "%.2f 秒".format(it / 1_000f) }

    // Group 11: 瞬移阈值
    Spacer(Modifier.height(10.dp))
    PreferenceFloatSlider(context, stringResource(R.string.settings_snap_threshold), "lyrics_snap_threshold_ms", 260f, 50f..500f, 89) { "${it.toInt()} ms" }

    // Group 12: 系统歌词显示、悬浮窗歌词入口
    Spacer(Modifier.height(10.dp))
    MeloXIosGroupedList(surfaceColor = MaterialTheme.colorScheme.surface) {
        MeloXIosListRow(
            title = stringResource(R.string.settings_route_system_playback),
            chevronTint = MeloXBrandRed,
            onClick = { MeloXSettingsDetailActivity.launch(context, SettingsRoute.SystemPlayback, source) },
            showTopSeparator = false,
        )
        MeloXIosListRow(
            title = stringResource(R.string.settings_route_floating),
            chevronTint = MeloXBrandRed,
            onClick = { MeloXSettingsDetailActivity.launch(context, SettingsRoute.FloatingLyrics, source) },
            showTopSeparator = true,
        )
    }
}

@Composable
private fun LyricsStringChoiceSetting(
    context: android.content.Context,
    title: String,
    key: String,
    default: String,
    values: List<String>,
    grouped: Boolean = false,
    label: (String) -> String,
) {
    val groupRowIndex = LocalSettingsGroupRowIndex.current
    val showSep = remember(grouped) { if (grouped) groupRowIndex.intValue++.let { it > 0 } else false }
    var selected by remember(key) { mutableStateOf(MeloXSettingsPreferences.string(context, key, default)) }
    MeloXSettingsDropdown(
        title = title,
        selected = selected,
        items = values.map { it to label(it) },
        onSelected = {
            selected = it
            MeloXSettingsPreferences.setString(context, key, it)
        },
        grouped = grouped,
        showTopSeparator = showSep,
    )
    if (!grouped) Spacer(Modifier.height(10.dp))
}

@Composable
private fun LyricsChoiceSetting(
    context: android.content.Context,
    title: String,
    key: String,
    default: Int,
    values: List<Int>,
    grouped: Boolean = false,
    label: (Int) -> String,
) = LyricsChoiceSetting(
    context = context,
    title = title,
    key = key,
    selectedProvider = { MeloXSettingsPreferences.int(context, key, default) },
    values = values,
    grouped = grouped,
    label = label,
)

/**
 * 播放器时长的**文字档位表**：`millis → 显示文案`。
 *
 * ⚠⚠ 2026-10-29：设置页**不再显示 ms 数值**，改用文字档位
 *   （Very fast / Fast / Standard / Slow / Very slow）。
 *
 * ### 为什么单独抽一个函数
 * `stringResource` 是 `@Composable`，**只能在 Composable 作用域里调用**；
 * 而 `LyricsChoiceSetting` 的 `label` 是普通函数类型 `(Int) -> String` ⇒
 * 不能在里面现取文案，必须**先在 Composable 里解析好**再传进去。
 *
 * ### 为什么文案跟着枚举走
 * 档位**数值**与档位**文案**必须同源（同一个 `MeloXPlayerTransitionDurationTier`），
 * 否则就会出现老 bug：「**不要实际变，设置显示没变**」——
 * 数值改了文案没改（或反之）⇒ 显示与实际对不上。
 */
@Composable
private fun meloXTransitionDurationLabels(): Map<Int, String> {
    val labels = LinkedHashMap<Int, String>(MeloXPlayerTransitionDurationTier.entries.size)
    for (tier in MeloXPlayerTransitionDurationTier.entries) {
        labels[tier.millis] = stringResource(tier.labelRes)
    }
    return labels
}

/**
 * `selectedProvider` 重载（2026-10-03）。
 *
 * ⚠ 为什么要它：原先本函数内部固定用 `MeloXSettingsPreferences.int(context, key, default)`
 *   读取选中项，而 `int()` 是**裸 `getInt`、不做任何迁移**。
 *   当某项setting 的默认值需要跨版本迁移时（`player_transition_duration_ms`
 *   默认经历过 `360 → 240`（v1，已废弃）与 `240 → 360`（v2，当前）两轮），
 *   运行时的迁移在别处、设置页这条路径不迁移 ⇒
 *   **「实际时长已变、设置显示没变」**（用户报障原话）。
 *   ⇒ 让调用方注入 `selectedProvider`，把「读到的值」与「显示的值」**锁成同一个来源**。
 */
@Composable
private fun LyricsChoiceSetting(
    context: android.content.Context,
    title: String,
    key: String,
    selectedProvider: () -> Int,
    values: List<Int>,
    grouped: Boolean = false,
    label: (Int) -> String,
) {
    val groupRowIndex = LocalSettingsGroupRowIndex.current
    val effectiveShowTopSeparator = remember(grouped) { if (grouped) groupRowIndex.intValue++.let { it > 0 } else false }
    // ⚠ 不用 remember 缓存：`selectedProvider` 可能每次读取都做一次迁移+写回
    //   （那正是我们要的：进设置页即完成迁移，显示立刻是新值）。
    var selected by remember(key) { mutableStateOf(selectedProvider()) }
    MeloXSettingsDropdown(
        title = title,
        selected = selected,
        items = values.map { it to label(it) },
        onSelected = {
            selected = it
            MeloXSettingsPreferences.setInt(context, key, it)
        },
        grouped = grouped,
        showTopSeparator = effectiveShowTopSeparator,
    )
    if (!grouped) Spacer(Modifier.height(10.dp))
}

@Composable
private fun LyricsFloatChoiceSetting(
    context: android.content.Context,
    title: String,
    key: String,
    default: Float,
    values: List<Float>,
    grouped: Boolean = false,
    label: (Float) -> String,
) {
    val groupRowIndex = LocalSettingsGroupRowIndex.current
    val effectiveShowTopSeparator = remember(grouped) { if (grouped) groupRowIndex.intValue++.let { it > 0 } else false }
    var selected by remember(key) { mutableStateOf(MeloXSettingsPreferences.float(context, key, default)) }
    val selectedValue = values.minByOrNull { kotlin.math.abs(selected - it) } ?: default
    MeloXSettingsDropdown(
        title = title,
        selected = selectedValue,
        items = values.map { it to label(it) },
        onSelected = {
            selected = it
            MeloXSettingsPreferences.setFloat(context, key, it)
        },
        grouped = grouped,
        showTopSeparator = effectiveShowTopSeparator,
    )
    if (!grouped) Spacer(Modifier.height(10.dp))
}

@Composable
private fun SettingsFloatSlider(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    label: (Float) -> String = { "${(it * 100).toInt()}%" },
    onValueChange: (Float) -> Unit,
) {
    // Show the value the finger is currently on while dragging; the setting is
    // still only committed once the drag ends.
    var draggingValue by remember { mutableStateOf<Float?>(null) }
    val shownValue = draggingValue ?: value
    Row(
        // Match MeloXIosListRow's 16dp gutter so the label lines up with the
        // neighbouring setting titles.
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        SettingsGroupTitle(title, Modifier)
        Text(label(shownValue), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .58f))
    }
    MeloXLiquidSlider(
        value = value,
        onValueChange = onValueChange,
        onTransientValueChange = { draggingValue = it },
        onValueChangeFinished = { draggingValue = null },
        valueRange = range,
        stepSize = if (steps > 0) (range.endInclusive - range.start) / (steps + 1) else 0f,
        visibilityThreshold = 0.001f,
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp),
    )
}

@Composable
private fun PreferenceFloatSlider(
    context: android.content.Context,
    title: String,
    key: String,
    default: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    label: (Float) -> String,
) {
    var value by remember(key) { mutableStateOf(MeloXSettingsPreferences.float(context, key, default)) }
    SettingsFloatSlider(title, value, range, steps, label) {
        value = it
        MeloXSettingsPreferences.setFloat(context, key, it)
    }
}

@Composable
private fun ContentFeatureSettings(context: android.content.Context) {
    SettingsGlassGroup {
        SettingsToggleRow(context, stringResource(R.string.settings_tabs_podcasts), "feature_podcasts", true, grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_feature_history), "feature_history", true, grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_tabs_downloads), "feature_downloads", true, stringResource(R.string.settings_feature_downloads_note), grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_feature_cloud), "feature_cloud_music", true, stringResource(R.string.settings_feature_cloud_note), grouped = true)
    }
}

@Composable
private fun MessagesSettings(context: android.content.Context) {
    val ops = remember(context) {
        NeteaseMusicOperationsClient(cookieProvider = { NeteaseSessionStore.readCookie(context) })
    }
    val account = remember(context) {
        NeteaseSearchClient(cookieProvider = { NeteaseSessionStore.readCookie(context) })
    }
    val scope = rememberCoroutineScope()
    var contacts by remember { mutableStateOf<List<MeloXMessageContact>>(emptyList()) }
    var selected by remember { mutableStateOf<MeloXMessageContact?>(null) }
    var messages by remember { mutableStateOf<List<MeloXPrivateMessage>>(emptyList()) }
    var currentUserId by remember { mutableStateOf(0L) }
    var draft by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }

    LaunchedEffect(selected?.id, reload) {
        busy = true
        error = null
        runCatching {
            val profile = account.accountProfile()
            currentUserId = profile.userId
            val contact = selected
            if (contact == null) {
                val recent = ops.privateMessageConversations(profile.userId)
                val follows = ops.messageContacts(profile.userId)
                contacts = (recent + follows).filter { it.id != profile.userId }.distinctBy(MeloXMessageContact::id)
            } else {
                messages = ops.privateMessageHistory(contact.id)
            }
        }.onFailure { error = it.meloXUserMessage("私信读取失败") }
        busy = false
    }

    if (selected == null) {
        SettingsGroupTitle(stringResource(R.string.settings_messages_contacts), Modifier)
        Spacer(Modifier.height(8.dp))
        if (busy) Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Spacer(Modifier.size(10.dp))
            Text(stringResource(R.string.settings_messages_loading), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .55f))
        }
        error?.let { MeloXInlineMessageText(MeloXInlineMessage.error(it), modifier = Modifier.padding(vertical = 8.dp)) }
        LazyColumn(Modifier.fillMaxWidth().height(440.dp)) {
            itemsIndexed(contacts.take(100), key = { index, contact -> "contact-$index-${contact.id}" }) { _, contact ->
                Row(
                    Modifier.fillMaxWidth().clickable { selected = contact }.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MeloXAsyncImage(contact.avatarUrl, null, Modifier.size(42.dp).clip(CircleShape), contentScale = ContentScale.Fit)
                    Spacer(Modifier.size(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(contact.name, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        if (contact.signature.isNotBlank()) Text(contact.signature, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .45f))
                    }
                    MeloXSymbolIcon(MeloXSymbol.ChevronRight, Modifier.size(18.dp), MaterialTheme.colorScheme.onSurface.copy(alpha = .3f))
                }
            }
        }
        return
    }

    val contact = selected!!
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        SettingsRoundButton(MeloXSymbol.ChevronLeft) { selected = null; messages = emptyList(); draft = "" }
        Spacer(Modifier.size(12.dp))
        MeloXAsyncImage(contact.avatarUrl, null, Modifier.size(38.dp).clip(CircleShape), contentScale = ContentScale.Fit)
        Spacer(Modifier.size(10.dp))
        Text(contact.name, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.weight(1f))
        Text(stringResource(R.string.settings_messages_refresh), Modifier.clickable { reload++ }.padding(8.dp), color = MaterialTheme.colorScheme.primary)
    }
    Spacer(Modifier.height(14.dp))
    if (busy && messages.isEmpty()) CircularProgressIndicator(Modifier.size(24.dp))
    error?.let { MeloXInlineMessageText(MeloXInlineMessage.error(it), modifier = Modifier.padding(vertical = 8.dp)) }
    LazyColumn(Modifier.fillMaxWidth().height(420.dp)) {
        itemsIndexed(messages.takeLast(60), key = { index, message -> "private-message-$index-${message.id}" }) { _, message ->
            val outgoing = message.fromUserId == currentUserId
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                if (outgoing) Spacer(Modifier.weight(.2f))
                Text(
                    message.text,
                    modifier = Modifier.background(
                        if (outgoing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground.copy(alpha = .08f),
                        RoundedCornerShape(16.dp),
                    ).padding(horizontal = 12.dp, vertical = 9.dp).weight(.8f, fill = false),
                    color = if (outgoing) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onBackground,
                    fontSize = 14.sp,
                )
                if (!outgoing) Spacer(Modifier.weight(.2f))
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.onBackground.copy(alpha = .06f), RoundedCornerShape(22.dp)).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = draft,
            onValueChange = { draft = it },
            textStyle = androidx.compose.ui.text.TextStyle(color = MaterialTheme.colorScheme.onBackground, fontSize = 15.sp),
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            decorationBox = { inner ->
                Box {
                    if (draft.isBlank()) Text(stringResource(R.string.settings_messages_compose), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .38f))
                    inner()
                }
            },
        )
        Text(
            if (busy) "…" else stringResource(R.string.settings_messages_send),
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.clickable(enabled = !busy && draft.isNotBlank()) {
                val text = draft.trim()
                busy = true
                scope.launch {
                    runCatching { ops.sendPrivateText(text, contact.id) }
                        .onSuccess { draft = ""; messages = ops.privateMessageHistory(contact.id) }
                        .onFailure { error = it.meloXUserMessage("发送失败") }
                    busy = false
                }
            }.padding(horizontal = 10.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun ContentSettings(context: android.content.Context) {
    var area by remember { mutableStateOf(MeloXSettingsRuntime.musicArea) }
    var fallbackMode by remember { mutableStateOf(PlaybackFallbackModeStore.read(context)) }
    var pendingFallbackMode by remember { mutableStateOf<PlaybackFallbackMode?>(null) }
    var showCrossProviderFallbackNotice by remember { mutableStateOf(false) }
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    val accountManager = remember(app) { ProviderAccountManager(app) }
    val providers = remember(app) { MeloXMusicProviders.create(app) }
    val migrationCandidates = remember(app) {
        accountManager.allStates().filter { state ->
            state.loggedIn &&
                state.source != MusicSource.Bilibili &&
                state.source != MusicSource.Jellyfin && (
                state.source == MusicSource.Netease ||
                    state.source == MusicSource.Local ||
                    providers[state.source] is UserLibraryCapability
                )
        }
    }
    var unifiedFavoritesEnabled by remember { mutableStateOf(MeloXUnifiedFavorites.enabled(app)) }
    var showUnifiedFavoritesSetup by remember { mutableStateOf(false) }
    var unifiedFavoritesBusy by remember { mutableStateOf(false) }
    var unifiedFavoritesNotice by remember { mutableStateOf<MeloXInlineMessage?>(null) }
    var selectedMigrationSources by remember { mutableStateOf<Set<MusicSource>>(emptySet()) }
    val unifiedFavoritesRevision = MeloXUnifiedFavorites.revision
    val unifiedFavoritesCount by produceState(0, unifiedFavoritesEnabled, unifiedFavoritesRevision) {
        value = if (unifiedFavoritesEnabled) {
            withContext(Dispatchers.IO) { MeloXUnifiedFavorites.tracks(app).size }
        } else {
            0
        }
    }
    SettingsGlassGroup {
        MeloXSettingsDropdown(
            title = stringResource(R.string.settings_content_area),
            selected = area,
            items = listOf("全部" to "全部", "华语" to "华语", "欧美" to "欧美", "日本" to "日本", "韩国" to "韩国"),
            onSelected = { area = it; MeloXSettingsPreferences.setString(context, "music_area", it) },
            grouped = true,
        )
        SettingsToggleRow(context, stringResource(R.string.settings_content_hq_playlists), "content_high_quality_playlist", true, grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_content_play_count), "content_playlist_play_count", true, grouped = true)
        // 失败时自动换源：三档（关闭 / 仅失败兜底 / 智能）。
        MeloXSettingsDropdown(
            title = stringResource(R.string.settings_content_cross_provider),
            selected = fallbackMode,
            items = PlaybackFallbackMode.entries.map { it to it.label },
            onSelected = { mode ->
                if (mode == PlaybackFallbackMode.Off) {
                    fallbackMode = mode
                    PlaybackFallbackModeStore.write(context, mode)
                } else {
                    pendingFallbackMode = mode
                    showCrossProviderFallbackNotice = true
                }
            },
            grouped = true,
        )
        SettingsExternalToggleRow(
            title = stringResource(R.string.settings_unified_favorites),
            value = unifiedFavoritesEnabled,
            note = stringResource(R.string.settings_unified_favorites_note),
            grouped = true,
        ) { enabled ->
            when {
                !enabled -> {
                    unifiedFavoritesEnabled = false
                    MeloXUnifiedFavorites.setEnabled(app, false)
                }
                MeloXUnifiedFavorites.initialized(app) -> {
                    unifiedFavoritesEnabled = true
                    MeloXUnifiedFavorites.setEnabled(app, true)
                }
                else -> {
                    selectedMigrationSources = migrationCandidates.map { it.source }.toSet()
                    unifiedFavoritesNotice = null
                    showUnifiedFavoritesSetup = true
                }
            }
        }
    }
    if (unifiedFavoritesEnabled) {
        Spacer(Modifier.height(10.dp))
        SettingsInfoCard("Lyra「我喜欢」已启用 · $unifiedFavoritesCount 首。所有音源的爱心操作都会写入这个本地歌单。")
    }
    unifiedFavoritesNotice?.let { notice ->
        Spacer(Modifier.height(10.dp))
        SettingsGlassGroup {
            MeloXInlineMessageText(notice, modifier = Modifier.padding(16.dp))
        }
    }
    if (fallbackMode != PlaybackFallbackMode.Off) {
        Spacer(Modifier.height(10.dp))
        SettingsInfoCard(
            "失败时自动换源：${fallbackMode.label}。" +
                if (fallbackMode == PlaybackFallbackMode.MembershipOnly) {
                    "仅当官方提示会员/版权/地区限制时才启用兜底。"
                } else {
                    "官方解析失败（含暂无音源）时会自动尝试第三方解析与跨平台匹配。"
                },
        )
    }
    MeloXGlassDialog(
        visible = showCrossProviderFallbackNotice,
        onDismiss = { showCrossProviderFallbackNotice = false },
    ) {
        MeloXGlassDialogScaffold(
            title = stringResource(R.string.settings_content_cross_provider_title),
            body = stringResource(R.string.settings_content_cross_provider_body),
            cancelText = stringResource(R.string.action_cancel),
            onCancel = { showCrossProviderFallbackNotice = false },
            confirmText = stringResource(R.string.settings_content_cross_provider_enable),
            onConfirm = {
                val mode = pendingFallbackMode ?: PlaybackFallbackMode.Smart
                fallbackMode = mode
                PlaybackFallbackModeStore.write(context, mode)
                pendingFallbackMode = null
                showCrossProviderFallbackNotice = false
            },
        ) {
            Text(
                text = stringResource(R.string.settings_content_cross_provider_match),
                modifier = Modifier.padding(top = 8.dp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .72f),
                fontSize = 13.sp,
                lineHeight = 19.sp,
            )
            Text(
                text = stringResource(R.string.settings_content_cross_provider_terms),
                modifier = Modifier.padding(top = 8.dp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .56f),
                fontSize = 12.sp,
                lineHeight = 18.sp,
            )
            MeloXLegalLinks(modifier = Modifier.padding(top = 6.dp))
        }
    }
    MeloXGlassDialog(
        visible = showUnifiedFavoritesSetup,
        onDismiss = { showUnifiedFavoritesSetup = false },
        busy = unifiedFavoritesBusy,
    ) {
        MeloXGlassDialogScaffold(
            title = "创建Lyra「我喜欢」",
            body = "选择要迁移收藏的音乐源。创建后会得到一个只存在于Lyra内的「我喜欢」歌单；之后任意音源的歌曲都可以在本地收藏到这里。",
            // Migration cannot be cancelled once started: the cancel
            // button disables and says so instead of silently no-oping.
            cancelText = if (unifiedFavoritesBusy) {
                "迁移中不可取消"
            } else {
                stringResource(R.string.action_cancel)
            },
            onCancel = { showUnifiedFavoritesSetup = false },
            confirmText = if (unifiedFavoritesBusy) "迁移中…" else "创建并迁移",
            busy = unifiedFavoritesBusy,
            onConfirm = {
                    if (unifiedFavoritesBusy) return@MeloXGlassDialogScaffold
                    unifiedFavoritesBusy = true
                    scope.launch {
                        runCatching {
                            MeloXUnifiedFavorites.initialize(app, selectedMigrationSources)
                        }.onSuccess { report ->
                            unifiedFavoritesEnabled = true
                            showUnifiedFavoritesSetup = false
                            val noticeText = buildString {
                                append("已创建「我喜欢」，共 ${report.total} 首")
                                if (report.failures.isNotEmpty()) {
                                    append("。未迁移：")
                                    append(report.failures.joinToString("；") { failure ->
                                        "${failure.source.displayName}：${failure.message}"
                                    })
                                }
                            }
                            unifiedFavoritesNotice = if (report.failures.isEmpty()) {
                                MeloXInlineMessage.success(noticeText)
                            } else {
                                MeloXInlineMessage.error(noticeText)
                            }
                        }.onFailure { failure ->
                            showUnifiedFavoritesSetup = false
                            unifiedFavoritesNotice = MeloXInlineMessage.error(
                                failure.meloXUserMessage("创建「我喜欢」失败"),
                            )
                        }
                        unifiedFavoritesBusy = false
                    }
            },
        ) {
            Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                if (migrationCandidates.isEmpty()) {
                    Text(
                        "当前没有已登录且可读取收藏的音乐源；也可以先创建空歌单，之后手动收藏。",
                        modifier = Modifier.padding(vertical = 12.dp),
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .58f),
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                    )
                }
                migrationCandidates.forEach { state ->
                    SettingsChoiceRow(
                        title = state.source.displayName,
                        selected = state.source in selectedMigrationSources,
                        onClick = {
                            if (unifiedFavoritesBusy) return@SettingsChoiceRow
                            selectedMigrationSources = if (state.source in selectedMigrationSources) {
                                selectedMigrationSources - state.source
                            } else {
                                selectedMigrationSources + state.source
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ListenTogetherSettings(context: android.content.Context) {
    val app = context.applicationContext
    val state by MeloXListenTogetherCoordinator.state(app).collectAsStateWithLifecycle()
    val room = state.room
    val scope = rememberCoroutineScope()
    val ops = remember(app) {
        NeteaseMusicOperationsClient(cookieProvider = { NeteaseSessionStore.readCookie(app) })
    }
    var invitation by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    SettingsInfoCard(stringResource(R.string.settings_listen_info))
    Spacer(Modifier.height(12.dp))
    if (room == null) {
        SettingsActionButton(stringResource(R.string.settings_listen_start), enabled = !busy) {
            if (!busy) {
                busy = true
                message = null
                scope.launch {
                    runCatching { ops.createListenTogetherRoom() }
                        .onSuccess { MeloXListenTogetherCoordinator.adoptRoom(app, it) }
                        .onFailure { message = it.meloXUserMessage("创建房间失败") }
                    busy = false
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        MeloXGlassTextField(
            value = invitation,
            onValueChange = { invitation = it },
            placeholder = { Text(stringResource(R.string.settings_listen_paste), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .4f)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        SettingsActionButton(stringResource(R.string.settings_listen_join), enabled = !busy) {
            val parsed = parseNeteaseListenTogetherInvitation(invitation)
            if (parsed == null) {
                message = "邀请链接缺少房间或邀请人信息"
            } else if (!busy) {
                busy = true
                message = null
                scope.launch {
                    runCatching { ops.joinListenTogetherRoom(parsed.roomId, parsed.inviterId) }
                        .onSuccess { MeloXListenTogetherCoordinator.adoptRoom(app, it) }
                        .onFailure { message = it.meloXUserMessage("加入房间失败") }
                    busy = false
                }
            }
        }
    } else {
        SettingsGlassGroup {
            MeloXIosListRow(stringResource(R.string.settings_listen_room), detail = room.id, showTopSeparator = false)
            MeloXIosListRow(stringResource(R.string.settings_listen_members), detail = "${room.users.size.coerceAtLeast(1)} 人")
            room.users.forEach { user -> MeloXIosListRow(user.name) }
            MeloXIosListRow(
                stringResource(R.string.settings_listen_connection),
                detail = when (state.phase) {
                    MeloXListenTogetherCoordinator.Phase.Connected -> stringResource(R.string.settings_listen_synced)
                    MeloXListenTogetherCoordinator.Phase.Reconnecting -> stringResource(R.string.settings_listen_reconnecting)
                    MeloXListenTogetherCoordinator.Phase.Idle -> stringResource(R.string.settings_listen_resuming)
                },
            )
            // Whole row toggles; guard switch+row double-fire.
            var lastSoloToggleAt by remember { mutableStateOf(0L) }
            fun applySolo(newValue: Boolean) {
                val now = System.currentTimeMillis()
                if (now - lastSoloToggleAt < 400L) return
                lastSoloToggleAt = now
                MeloXListenTogetherCoordinator.setSolo(app, newValue)
            }
            MeloXIosListRow(
                title = stringResource(R.string.settings_listen_solo),
                leading = { SettingsLeadingIcon(MeloXSymbol.Person) },
                trailing = {
                    MeloXGlassToggle(
                        checked = state.solo,
                        onCheckedChange = { applySolo(it) },
                    )
                },
                onClick = { applySolo(!state.solo) },
            )
        }
        Spacer(Modifier.height(10.dp))
        SettingsActionButton(stringResource(R.string.settings_listen_share)) {
            val inviter = room.users.firstOrNull()?.id ?: room.creatorId
            val url = "https://music.163.com/listen-together/share/?roomId=${room.id}&inviterId=$inviter"
            context.startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url),
                    "分享一起听邀请",
                ),
            )
        }
        Spacer(Modifier.height(10.dp))
        SettingsDangerButton(stringResource(R.string.settings_listen_end), enabled = !busy) {
            if (!busy) {
                busy = true
                scope.launch {
                    runCatching { ops.endListenTogetherRoom(room.id) }
                        .onSuccess { MeloXListenTogetherCoordinator.clearRoom(app) }
                        .onFailure { message = it.meloXUserMessage("退出房间失败") }
                    busy = false
                }
            }
        }
    }
    if (busy) {
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.Center) {
            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
        }
    }
    (message ?: state.lastError)?.let {
        MeloXInlineMessageText(
            MeloXInlineMessage.error(it),
            modifier = Modifier.padding(top = 10.dp),
            fontSizeSp = 12,
        )
    }
}

@Composable
private fun StorageSettings(context: android.content.Context) {
    var usage by remember { mutableStateOf(MeloXStorageUsage()) }
    var loading by remember { mutableStateOf(true) }
    var maintenanceMessage by remember { mutableStateOf<MeloXInlineMessage?>(null) }
    var confirmation by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val downloads = remember(context) { MeloXDownloadStore.get(context) }
    val providerDownloads = remember(context) { MeloXProviderDownloadStore.get(context) }
    suspend fun refresh() {
        loading = true
        usage = withContext(Dispatchers.IO) {
            val stats = StatFs(context.filesDir.path)
            MeloXStorageUsage(
                downloads = downloads.totalByteCount +
                    context.filesDir.resolve("melox_provider_downloads").treeByteCount(),
                networkCache = listOf("melox_http", "image_cache", "coil3_disk_cache")
                    .sumOf { context.cacheDir.resolve(it).treeByteCount() },
                playbackCache = context.cacheDir.resolve("melox_media").treeByteCount(),
                temporary = context.cacheDir.resolve("automix_analysis").treeByteCount(),
                localData = listOf(
                    context.filesDir.resolve("automix_analysis_index.json"),
                    context.filesDir.resolve("automix_analysis"),
                    context.filesDir.resolve("netease_library_cache"),
                ).sumOf { it.treeByteCount() },
                deviceTotal = stats.totalBytes,
                deviceAvailable = stats.availableBytes,
            )
        }
        loading = false
    }
    LaunchedEffect(Unit) { refresh() }

    var autoCache by remember { mutableStateOf(MeloXSettingsPreferences.boolean(context, "downloads_auto_cache", false)) }

    val deviceUsed = (usage.deviceTotal - usage.deviceAvailable).coerceAtLeast(0L)
    val deviceFraction = if (usage.deviceTotal > 0L) deviceUsed.toFloat() / usage.deviceTotal else 0f
    Box(Modifier.fillMaxWidth().meloXContentSurface(MeloXShapes.largeCard).padding(20.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            MeloXSymbolIcon(MeloXSymbol.Storage, Modifier.size(30.dp), MaterialTheme.colorScheme.onSurface)
            Text(stringResource(R.string.settings_storage_managed), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .55f))
            Text(if (loading) stringResource(R.string.settings_storage_calculating) else formatBytes(usage.managed), fontSize = 34.sp, fontWeight = FontWeight.Bold)
            LinearProgressIndicator(
                progress = { deviceFraction.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
            )
            Text(
                stringResource(R.string.settings_storage_device, formatBytes(deviceUsed), formatBytes(usage.deviceAvailable)),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .50f),
            )
            Text(
                stringResource(R.string.settings_storage_reclaimable, formatBytes(usage.reclaimable)),
                fontSize = 12.sp,
            )
        }
    }
    Spacer(Modifier.height(18.dp))
    SettingsGroupTitle(stringResource(R.string.settings_storage_items), Modifier)
    Spacer(Modifier.height(8.dp))
    SettingsGlassGroup {
        StorageUsageRow(MeloXSymbol.Download, stringResource(R.string.settings_storage_downloads), usage.downloads, false)
        StorageUsageRow(MeloXSymbol.Apps, stringResource(R.string.settings_storage_network), usage.networkCache, true)
        StorageUsageRow(MeloXSymbol.AutoMix, stringResource(R.string.settings_storage_playback), usage.playbackCache, true)
        StorageUsageRow(MeloXSymbol.RadioWaves, stringResource(R.string.settings_storage_temporary), usage.temporary, true)
        StorageUsageRow(MeloXSymbol.Storage, stringResource(R.string.settings_storage_local), usage.localData, true)
    }
    Spacer(Modifier.height(14.dp))
    var playbackCacheLimit by remember {
        mutableStateOf(MeloXMediaCache.limitBytes(context))
    }
    SettingsGroupTitle(stringResource(R.string.settings_storage_playback_limit), Modifier)
    Spacer(Modifier.height(8.dp))
    SettingsGlassGroup {
        listOf(256L, 512L, 1024L, 2048L).forEach { megabytes ->
            val bytes = megabytes * 1024L * 1024L
            val label = if (megabytes >= 1024L) "${megabytes / 1024L} GB" else "$megabytes MB"
            SettingsChoiceRow(label, playbackCacheLimit == bytes) {
                playbackCacheLimit = bytes
                MeloXSettingsPreferences.setLong(context, "playback_cache_limit_bytes", bytes)
                maintenanceMessage = MeloXInlineMessage.success("播放缓存上限已设为 $label，下次启动生效")
            }
        }
    }
    Text(
        stringResource(R.string.settings_storage_playback_limit_note),
        modifier = Modifier.padding(top = 6.dp),
        fontSize = 12.sp,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .50f),
    )
    Spacer(Modifier.height(18.dp))
    SettingsGroupTitle(stringResource(R.string.settings_storage_cleanup), Modifier)
    Spacer(Modifier.height(8.dp))
    SettingsGlassGroup {
        StorageActionRow(MeloXSymbol.Trash, stringResource(R.string.settings_storage_clear_all), false) { confirmation = "all_cache" }
        StorageActionRow(MeloXSymbol.Apps, stringResource(R.string.settings_storage_clear_network), true) { confirmation = "network_cache" }
        StorageActionRow(MeloXSymbol.AutoMix, stringResource(R.string.settings_storage_clear_playback), true) { confirmation = "playback_cache" }
    }
    Spacer(Modifier.height(18.dp))
    MeloXLocalBackupSection()
    Spacer(Modifier.height(18.dp))

    SettingsGlassGroup {
        SettingsToggleRow(context, stringResource(R.string.settings_storage_download_lyrics), "download_lyrics", true, stringResource(R.string.settings_storage_download_lyrics_note), grouped = true)
        SettingsExternalToggleRow(stringResource(R.string.settings_storage_auto_cache), autoCache, stringResource(R.string.settings_storage_auto_cache_note), grouped = true) {
            autoCache = it
            MeloXSettingsPreferences.setBoolean(context, "downloads_auto_cache", it)
        }
    }
    if (autoCache) {
        LyricsChoiceSetting(context, stringResource(R.string.settings_storage_threshold), "downloads_auto_cache_threshold", 3, listOf(2, 3, 5, 8, 10)) { "$it 次" }
        var cacheQuality by remember { mutableStateOf(MeloXSettingsPreferences.string(context, "downloads_auto_cache_quality", MusicQuality.Standard.name)) }
        SettingsGroupTitle(stringResource(R.string.settings_storage_auto_quality), Modifier)
        Spacer(Modifier.height(8.dp))
        SettingsGlassGroup {
            MusicQuality.entries.forEach { value ->
                SettingsChoiceRow(value.title, cacheQuality == value.name) {
                    cacheQuality = value.name
                    MeloXSettingsPreferences.setString(context, "downloads_auto_cache_quality", value.name)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        SettingsActionButton(stringResource(R.string.settings_storage_reset_stats)) {
            downloads.resetAutomaticCacheHistory()
            maintenanceMessage = MeloXInlineMessage.success("自动缓存统计已重置")
        }
    }
    Spacer(Modifier.height(10.dp))

    if (downloads.activeDownloads.isNotEmpty() || downloads.pausedDownloads.isNotEmpty()) {
        Text(stringResource(R.string.settings_storage_downloading), modifier = Modifier.padding(top=10.dp,bottom=8.dp), fontWeight=FontWeight.SemiBold)
        SettingsGlassGroup {
            downloads.activeDownloads.values.forEach { active ->
                Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(active.song.name, maxLines=1, overflow=TextOverflow.Ellipsis)
                        Text(active.fractionCompleted?.let { "${(it*100).toInt()}% · ${active.quality.title}" } ?: active.quality.title, color=MaterialTheme.colorScheme.onSurface.copy(alpha=.5f), fontSize=11.sp)
                    }
                    Text(stringResource(R.string.action_pause), color=MaterialTheme.colorScheme.primary, modifier=Modifier.clickable { downloads.pause(active.song.id) }.padding(8.dp))
                    Text(stringResource(R.string.action_cancel), color=MaterialTheme.colorScheme.error, modifier=Modifier.clickable { downloads.cancel(active.song.id) }.padding(8.dp))
                }
            }
            downloads.pausedDownloads.values.forEach { paused ->
                Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(paused.song.name, maxLines=1, overflow=TextOverflow.Ellipsis)
                        Text("${paused.fractionCompleted?.let { "${(it*100).toInt()}%" } ?: ""} · ${paused.quality.title}".trim(), color=MaterialTheme.colorScheme.onSurface.copy(alpha=.5f), fontSize=11.sp)
                    }
                    Text(stringResource(R.string.action_resume), color=MaterialTheme.colorScheme.primary, modifier=Modifier.clickable { downloads.resume(paused.song.id) }.padding(8.dp))
                    Text(stringResource(R.string.action_cancel), color=MaterialTheme.colorScheme.error, modifier=Modifier.clickable { downloads.cancel(paused.song.id) }.padding(8.dp))
                }
            }
        }
    }

    if (downloads.downloads.isNotEmpty() || providerDownloads.downloads.isNotEmpty() ||
        downloads.activeDownloads.isNotEmpty() || downloads.pausedDownloads.isNotEmpty() ||
        providerDownloads.attempts.isNotEmpty()
    ) {
        Spacer(Modifier.height(12.dp))
        SettingsDangerButton(stringResource(R.string.settings_storage_delete_all)) { confirmation = "delete_downloads" }
    }
    downloads.errorMessage?.let { MeloXInlineMessageText(MeloXInlineMessage.error(it), modifier = Modifier.padding(top = 10.dp), fontSizeSp = 12) }
    maintenanceMessage?.let { MeloXInlineMessageText(it, modifier = Modifier.padding(top = 10.dp), fontSizeSp = 12) }
    Spacer(Modifier.height(14.dp))
    SettingsActionButton(stringResource(R.string.settings_storage_repair)) {
        downloads.repairStorage { result ->
            maintenanceMessage = result.fold(
                onSuccess = {
                    MeloXInlineMessage.success(
                        "已移除 ${it.missingRecordsRemoved} 条缺失记录、${it.orphanFilesRemoved} 个孤立文件，回收 ${formatBytes(it.recoveredBytes)}；索引已压缩。",
                    )
                },
                onFailure = { MeloXInlineMessage.error(it.meloXUserMessage("修复失败")) },
            )
        }
    }
    Spacer(Modifier.height(10.dp))
    SettingsDangerButton(stringResource(R.string.settings_storage_clear_temp)) {
        confirmation = "temporary"
    }
    val lastConfirmation = rememberLastNonNull(confirmation)
    MeloXGlassDialog(visible = confirmation != null, onDismiss = { confirmation = null }) {
        lastConfirmation?.let { action ->
        val (title, message) = when (action) {
            "all_cache" -> stringResource(R.string.settings_storage_confirm_all_title) to stringResource(R.string.settings_storage_confirm_all_body)
            "network_cache" -> stringResource(R.string.settings_storage_confirm_network_title) to stringResource(R.string.settings_storage_confirm_network_body)
            "playback_cache" -> stringResource(R.string.settings_storage_confirm_playback_title) to stringResource(R.string.settings_storage_confirm_playback_body)
            "delete_downloads" -> "删除全部下载？" to "将删除全部已下载歌曲（包括其他音源的下载），此操作不可撤销。本地音乐文件与收藏记录不受影响。"
            else -> stringResource(R.string.settings_storage_confirm_temp_title) to stringResource(R.string.settings_storage_confirm_temp_body)
        }
        MeloXGlassDialogScaffold(
            title = title,
            body = message,
            cancelText = stringResource(R.string.action_cancel),
            onCancel = { confirmation = null },
            confirmText = if (action == "delete_downloads") "删除" else stringResource(R.string.settings_storage_clear),
            confirmTier = MeloXDialogButtonTier.Destructive,
            onConfirm = {
                    confirmation = null
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            when (action) {
                                // 统计口径含图片缓存，清理必须同口径，否则清完数字不归零。
                                "all_cache" -> {
                                    MeloXHttpClient.clearCache()
                                    MeloXMediaCache.clear(context)
                                    listOf("image_cache", "coil3_disk_cache", "automix_analysis").forEach {
                                        context.cacheDir.resolve(it).deleteRecursively()
                                    }
                                }
                                "network_cache" -> {
                                    MeloXHttpClient.clearCache()
                                    listOf("image_cache", "coil3_disk_cache").forEach {
                                        context.cacheDir.resolve(it).deleteRecursively()
                                    }
                                }
                                "playback_cache" -> MeloXMediaCache.clear(context)
                                "delete_downloads" -> {
                                    downloads.removeAll()
                                    // Cancel in-progress provider downloads too,
                                    // not just completed records, or they finish
                                    // after "delete all" and reappear.
                                    providerDownloads.attempts.values.toList().forEach { attempt ->
                                        providerDownloads.cancel(attempt.track.id)
                                        providerDownloads.dismissError(attempt.track.id)
                                    }
                                    providerDownloads.downloads.toList().forEach { record ->
                                        providerDownloads.remove(record.track.id)
                                    }
                                }
                                else -> context.cacheDir.resolve("automix_analysis").deleteRecursively()
                            }
                        }
                        maintenanceMessage = MeloXInlineMessage.success(
                            if (action == "delete_downloads") "已删除全部下载" else "清理完成",
                        )
                        refresh()
                        // Provider/file deletion finishes asynchronously; a
                        // second delayed refresh keeps the stats honest.
                        kotlinx.coroutines.delay(900L)
                        refresh()
                    }
            },
        )
        }
    }
}

private data class MeloXStorageUsage(
    val downloads: Long = 0L,
    val networkCache: Long = 0L,
    val playbackCache: Long = 0L,
    val temporary: Long = 0L,
    val localData: Long = 0L,
    val deviceTotal: Long = 0L,
    val deviceAvailable: Long = 0L,
) {
    val managed: Long get() = downloads + networkCache + playbackCache + temporary + localData
    val reclaimable: Long get() = networkCache + playbackCache + temporary
}

@Composable
private fun StorageUsageRow(symbol: MeloXSymbol, title: String, bytes: Long, showSeparator: Boolean) {
    MeloXIosListRow(
        title = title,
        detail = formatBytes(bytes),
        leading = { SettingsLeadingIcon(symbol) },
        showTopSeparator = showSeparator,
    )
}

@Composable
private fun StorageActionRow(symbol: MeloXSymbol, title: String, showSeparator: Boolean, onClick: () -> Unit) {
    MeloXIosListRow(
        title = title,
        leading = { SettingsLeadingIcon(symbol) },
        onClick = onClick,
        showTopSeparator = showSeparator,
    )
}

private fun java.io.File.treeByteCount(): Long = when {
    isFile -> length()
    isDirectory -> listFiles()?.sumOf { it.treeByteCount() } ?: 0L
    else -> 0L
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> "%.2f GB".format(bytes / 1024.0 / 1024.0 / 1024.0)
    bytes >= 1024L * 1024L -> "%.1f MB".format(bytes / 1024.0 / 1024.0)
    bytes >= 1024L -> "%.1f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

@Composable
private fun SettingsOrderButton(symbol: MeloXSymbol, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(40.dp)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        MeloXSymbolIcon(
            symbol,
            Modifier.size(18.dp),
            MaterialTheme.colorScheme.primary.copy(alpha = if (enabled) 1f else .25f),
        )
    }
}

@Composable
private fun TabLayoutSettings(context: android.content.Context) {
    SettingsGlassGroup {
        SettingsToggleRow(context, stringResource(R.string.settings_tabs_home), "tab_home", true, grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_tabs_explore), "tab_explore", true, grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_tabs_library), "tab_library", true, grouped = true)
    }
    listOf(
        Triple(stringResource(R.string.settings_tabs_podcasts), "podcasts", MeloXSettingsRuntime.podcastsEnabled),
        Triple(stringResource(R.string.settings_tabs_downloads), "downloads", MeloXSettingsRuntime.downloadsEnabled),
        Triple(stringResource(R.string.settings_tabs_cloud), "cloud", MeloXSettingsRuntime.cloudMusicEnabled),
    ).forEach { (title, key, enabled) ->
        Spacer(Modifier.height(10.dp))
        SettingsGlassGroup {
            SettingsGroupTitle(title, Modifier.padding(horizontal = 18.dp, vertical = 4.dp))
            SettingsToggleRow(context, stringResource(R.string.settings_tabs_home_shortcut), "placement_${key}_home", key == "podcasts", if (enabled) null else stringResource(R.string.settings_tabs_enable_first, title), grouped = true)
            SettingsToggleRow(context, stringResource(R.string.settings_tabs_library_page), "placement_${key}_library", true, grouped = true)
            SettingsToggleRow(context, stringResource(R.string.settings_tabs_own_tab), "placement_${key}_tab", false, grouped = true)
        }
    }
    Spacer(Modifier.height(10.dp))
    var order by remember { mutableStateOf(MeloXSettingsRuntime.tabOrder) }
    SettingsGlassGroup {
        SettingsGroupTitle(stringResource(R.string.settings_tabs_order), Modifier.padding(horizontal = 18.dp, vertical = 4.dp))
        order.forEachIndexed { index, page ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(when (page) { "Home" -> stringResource(R.string.settings_tabs_home); "Explore" -> stringResource(R.string.settings_tabs_explore); "Library" -> stringResource(R.string.settings_tabs_library); "Podcasts" -> stringResource(R.string.settings_tabs_podcasts); "Downloads" -> stringResource(R.string.settings_tabs_downloads); "Cloud" -> stringResource(R.string.settings_tabs_cloud); else -> stringResource(R.string.settings_tabs_settings) }, Modifier.weight(1f))
                SettingsOrderButton(MeloXSymbol.ArrowUp, index > 0) {
                    order = order.toMutableList().apply { add(index - 1, removeAt(index)) }
                    MeloXSettingsPreferences.setString(context, "tab_order", order.joinToString(","))
                }
                SettingsOrderButton(MeloXSymbol.Download, index < order.lastIndex) {
                    order = order.toMutableList().apply { add(index + 1, removeAt(index)) }
                    MeloXSettingsPreferences.setString(context, "tab_order", order.joinToString(","))
                }
            }
        }
    }
    Spacer(Modifier.height(10.dp))
    var homeOrder by remember { mutableStateOf(MeloXSettingsRuntime.homeSectionOrder) }
    SettingsGlassGroup {
        SettingsGroupTitle(stringResource(R.string.settings_tabs_home_sections), Modifier.padding(horizontal = 18.dp, vertical = 4.dp))
        SettingsToggleRow(context, stringResource(R.string.settings_tabs_shortcuts), "home_quick_actions", true, grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_tabs_playlists), "home_playlists", true, grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_tabs_new_songs), "home_new_songs", true, grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_tabs_remember_library), "library_remember_page", true, grouped = true)
        homeOrder.forEachIndexed { index, section ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(when (section) { "QuickActions" -> stringResource(R.string.settings_tabs_shortcuts); "Playlists" -> stringResource(R.string.settings_tabs_playlists); else -> stringResource(R.string.settings_tabs_new_songs) }, Modifier.weight(1f))
                SettingsOrderButton(MeloXSymbol.ArrowUp, index > 0) {
                    homeOrder = homeOrder.toMutableList().apply { add(index - 1, removeAt(index)) }
                    MeloXSettingsPreferences.setString(context, "home_section_order", homeOrder.joinToString(","))
                }
                SettingsOrderButton(MeloXSymbol.Download, index < homeOrder.lastIndex) {
                    homeOrder = homeOrder.toMutableList().apply { add(index + 1, removeAt(index)) }
                    MeloXSettingsPreferences.setString(context, "home_section_order", homeOrder.joinToString(","))
                }
            }
        }
    }
    Spacer(Modifier.height(10.dp))
    var libraryPage by remember { mutableStateOf(MeloXSettingsRuntime.defaultLibraryPage) }
    SettingsGlassGroup {
        MeloXSettingsDropdown(
            title = stringResource(R.string.settings_tabs_default_library),
            selected = libraryPage,
            items = listOf("Songs" to stringResource(R.string.settings_tabs_songs), "Playlists" to stringResource(R.string.settings_tabs_playlist_page), "Podcasts" to stringResource(R.string.settings_tabs_podcasts), "Cloud" to stringResource(R.string.settings_tabs_cloud), "History" to stringResource(R.string.settings_feature_history), "Downloads" to stringResource(R.string.settings_tabs_downloads))
                .filter { (value, _) ->
                    (value != "Podcasts" || MeloXSettingsRuntime.podcastsEnabled) &&
                        (value != "Podcasts" || MeloXSettingsRuntime.podcastsLibraryPlacement) &&
                        (value != "Cloud" || MeloXSettingsRuntime.cloudMusicEnabled) &&
                        (value != "Cloud" || MeloXSettingsRuntime.cloudLibraryPlacement) &&
                        (value != "History" || MeloXSettingsRuntime.listeningHistoryEnabled) &&
                        (value != "Downloads" || MeloXSettingsRuntime.downloadsEnabled) &&
                        (value != "Downloads" || MeloXSettingsRuntime.downloadsLibraryPlacement)
                },
            onSelected = { libraryPage = it; MeloXSettingsPreferences.setString(context, "library_default_page", it) },
            grouped = true,
        )
        Text(
            "默认页在未开启「记住上次页面」时生效；开启后以上次离开的页面为准，默认页只在首次进入或上次页面不可用时使用。Sonify 外观下播客/云盘无对应页，会回到音乐库主页。",
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp), fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = .46f),
        )
    }
}

@Composable
private fun GeneralSettings(context: android.content.Context) {
    var theme by remember { mutableStateOf(MeloXSettingsRuntime.themeMode) }
    var swipeFullAction by remember { mutableStateOf(MeloXSettingsRuntime.swipeFullAction) }
    var fontScope by remember { mutableStateOf(MeloXSettingsRuntime.systemFontScope) }
    var lyricLanguage by remember { mutableStateOf(MeloXSettingsRuntime.lyricLanguage) }
    var miSansInstalled by remember { mutableStateOf(MeloXOnDemandFont.fontFile(context) != null) }
    var miSansDownloading by remember { mutableStateOf(false) }
    var miSansError by remember { mutableStateOf<String?>(null) }
    val miSansProgress = remember { MutableStateFlow(0L) }
    val miSansProgressBytes by miSansProgress.collectAsStateWithLifecycle()
    val settingsScope = rememberCoroutineScope()

    fun startMiSansDownload() {
        if (miSansDownloading) return
        miSansDownloading = true
        miSansError = null
        miSansProgress.value = 0L
        settingsScope.launch {
            val result = MeloXOnDemandFont.ensureDownloaded(context) { done, _ ->
                miSansProgress.value = done
            }
            result.onSuccess { miSansInstalled = true }
                .onFailure { error -> miSansError = error.meloXUserMessage("字体下载失败") }
            miSansDownloading = false
        }
    }
    SettingsGlassGroup {
        if (Build.VERSION.SDK_INT >= 33) {
            val localeManager = context.getSystemService(android.app.LocaleManager::class.java)
            val selectedLanguage = localeManager.applicationLocales.toLanguageTags()
            MeloXSettingsDropdown(
                title = stringResource(R.string.settings_general_language),
                selected = selectedLanguage,
                items = listOf(
                    "" to stringResource(R.string.settings_general_language_system),
                    "zh-Hans" to "简体中文",
                    "zh-Hant" to "繁體中文",
                    "en" to "English",
                    "ja" to "日本語",
                    // Türkçe 翻译完成度过低（约 1/5），补齐前不提供入口，避免半成品界面。
                ),
                onSelected = { localeManager.applicationLocales = android.os.LocaleList.forLanguageTags(it) },
                grouped = true,
            )
        } else {
            MeloXIosListRow(
                title = stringResource(R.string.settings_general_language),
                subtitle = stringResource(R.string.settings_general_language_legacy),
                onClick = { context.startActivity(Intent(AndroidSettings.ACTION_LOCALE_SETTINGS)) },
                showTopSeparator = false,
            )
        }
        MeloXSettingsDropdown(
            title = stringResource(R.string.settings_lyrics_language),
            selected = lyricLanguage,
            items = listOf(
                "system" to stringResource(R.string.settings_lyrics_language_system),
                "zh-Hans" to stringResource(R.string.settings_lyrics_language_zh_hans),
                "zh-Hant" to stringResource(R.string.settings_lyrics_language_zh_hant),
                "en" to stringResource(R.string.settings_lyrics_language_en),
                "ja" to stringResource(R.string.settings_lyrics_language_ja),
                "ko" to stringResource(R.string.settings_lyrics_language_ko),
                "tr" to stringResource(R.string.settings_lyrics_language_tr),
            ),
            onSelected = {
                lyricLanguage = it
                MeloXSettingsPreferences.setString(context, "lyric_language", it)
            },
            grouped = true,
        )
        MeloXSettingsDropdown(
            title = stringResource(R.string.settings_general_theme),
            selected = theme,
            items = listOf(
                MeloXThemeMode.System to stringResource(R.string.settings_general_theme_system),
                MeloXThemeMode.Light to stringResource(R.string.settings_general_theme_light),
                MeloXThemeMode.Dark to stringResource(R.string.settings_general_theme_dark),
            ),
            onSelected = { theme = it; MeloXSettingsPreferences.setString(context, "theme_mode", it.name) },
            grouped = true,
        )
        SettingsToggleRow(
            context,
            stringResource(R.string.settings_split_screen),
            "general_split_screen",
            true,
            stringResource(R.string.settings_split_screen_hint),
            grouped = true,
        )
        if (MeloXSettingsRuntime.splitScreenEnabled) {
            val positions = listOf(
                MeloXSplitChromePosition.BottomLeft to stringResource(R.string.settings_position_bottom_left),
                MeloXSplitChromePosition.BottomRight to stringResource(R.string.settings_position_bottom_right),
                MeloXSplitChromePosition.Left to stringResource(R.string.settings_position_left),
                MeloXSplitChromePosition.Right to stringResource(R.string.settings_position_right),
                MeloXSplitChromePosition.TopLeft to stringResource(R.string.settings_position_top_left),
                MeloXSplitChromePosition.TopRight to stringResource(R.string.settings_position_top_right),
            )
            MeloXSettingsDropdown(
                title = stringResource(R.string.settings_split_navigation_position),
                selected = MeloXSettingsRuntime.splitNavigationPosition,
                items = positions,
                onSelected = { MeloXSettingsPreferences.setString(context, "general_split_navigation_position", it.name) },
                grouped = true,
            )
            MeloXSettingsDropdown(
                title = stringResource(R.string.settings_split_mini_player_position),
                selected = MeloXSettingsRuntime.splitMiniPlayerPosition,
                items = positions,
                onSelected = { MeloXSettingsPreferences.setString(context, "general_split_mini_player_position", it.name) },
                grouped = true,
            )
        }
        var defaultTab by remember { mutableStateOf(MeloXSettingsRuntime.defaultTab) }
        MeloXSettingsDropdown(
            title = stringResource(R.string.settings_general_launch),
            selected = defaultTab,
            items = listOf(
                "Home" to stringResource(R.string.settings_tabs_home),
                "Explore" to stringResource(R.string.settings_tabs_explore),
                "Library" to stringResource(R.string.settings_tabs_library),
                "Settings" to stringResource(R.string.settings_tabs_settings),
            ),
            onSelected = {
                defaultTab = it
                MeloXSettingsPreferences.setString(context, "general_default_tab", it)
            },
            grouped = true,
        )
        SettingsToggleRow(context, stringResource(R.string.settings_general_remember_tab), "general_remember_tab", true, grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_artwork_tap_lyrics), "general_artwork_tap_lyrics", false, grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_artwork_swipe_tracks), "general_artwork_swipe_tracks", false, grouped = true)
        MeloXSettingsDropdown(
            title = stringResource(R.string.settings_general_swipe),
            selected = swipeFullAction,
            items = listOf(
                MeloXSwipeFullAction.PlayNext to stringResource(R.string.settings_general_play_next),
                MeloXSwipeFullAction.AddToQueue to stringResource(R.string.settings_general_add_queue),
            ),
            onSelected = {
                swipeFullAction = it
                MeloXSettingsPreferences.setString(context, "general_swipe_full_action", it.name)
            },
            grouped = true,
        )
        SettingsToggleRow(context, stringResource(R.string.settings_general_clipboard), "general_clipboard_links", false, stringResource(R.string.settings_general_clipboard_note), grouped = true)
        SettingsToggleRow(context, stringResource(R.string.settings_general_haptics), "general_haptic_feedback", true, grouped = true)
        MeloXSettingsDropdown(
            title = stringResource(R.string.settings_general_system_font),
            selected = fontScope,
            items = listOf(
                MeloXFontPolicy.SCOPE_MI_SANS to stringResource(R.string.settings_general_system_font_off),
                MeloXFontPolicy.SCOPE_SYSTEM_EXCEPT_LYRICS to stringResource(R.string.settings_general_system_font_non_lyrics),
                MeloXFontPolicy.SCOPE_SYSTEM to stringResource(R.string.settings_general_system_font_all),
            ),
            onSelected = {
                fontScope = it
                MeloXSettingsPreferences.setString(context, "system_font_scope", it)
                if (MeloXFontPolicy.requiresMiSans(it) && !miSansInstalled) startMiSansDownload()
            },
            grouped = true,
        )
        if (MeloXFontPolicy.requiresMiSans(fontScope)) {
            Text(
                stringResource(R.string.settings_general_system_font_note),
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .46f),
            )
            if (miSansInstalled) {
                Text(
                    stringResource(R.string.settings_general_system_font_installed),
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 2.dp),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = .46f),
                )
                SettingsDangerButton(stringResource(R.string.settings_general_system_font_remove)) {
                    MeloXOnDemandFont.delete(context)
                    miSansInstalled = false
                }
            } else {
                SettingsActionButton(
                    if (miSansDownloading) {
                        stringResource(R.string.settings_general_system_font_downloading)
                    } else {
                        stringResource(R.string.settings_general_system_font_download)
                    },
                    enabled = !miSansDownloading,
                ) { startMiSansDownload() }
            }
            if (miSansDownloading) {
                val percent = ((miSansProgressBytes * 100L) / MeloXOnDemandFont.DownloadBytes).coerceIn(0L, 100L)
                Text(
                    "$percent%",
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 2.dp),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = .46f),
                )
            }
            miSansError?.let { error ->
                MeloXInlineMessageText(
                    MeloXInlineMessage.error(error),
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 2.dp),
                    fontSizeSp = 12,
                )
            }
        }
        SettingsToggleRow(
            context,
            stringResource(R.string.settings_general_tabbar),
            "general_disable_auto_tabbar_shrink",
            false,
            stringResource(R.string.settings_general_tabbar_note),
            grouped = true,
        )
    }
}

@Composable
fun MeloXRecognitionPanel(context: android.content.Context, onCloseAfterPlay: (() -> Unit)? = null) {
    val client = remember(context) { SongRecognitionClient(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var duration by remember {
        mutableStateOf(MeloXSettingsPreferences.string(context, "recognition_duration", "6").toIntOrNull() ?: 6)
    }
    var working by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf(context.getString(R.string.settings_recognition_ready)) }
    var error by remember { mutableStateOf<String?>(null) }
    var micDenied by remember { mutableStateOf(false) }
    var actionMessage by remember { mutableStateOf<MeloXInlineMessage?>(null) }
    var playlistTarget by remember { mutableStateOf<SongRecognitionResult?>(null) }
    var favoriteRevision by remember { mutableIntStateOf(0) }
    var results by remember { mutableStateOf<List<SongRecognitionResult>>(emptyList()) }
    var recognitionJob by remember { mutableStateOf<Job?>(null) }
    DisposableEffect(client) {
        onDispose {
            recognitionJob?.cancel()
            client.close()
        }
    }

    fun startCapture() {
        recognitionJob?.cancel()
        recognitionJob = scope.launch {
            working = true
            error = null
            micDenied = false
            if (duration != 0) results = emptyList()
            try {
                if (duration == 0) {
                    status = context.getString(R.string.settings_recognition_continuous)
                    client.recognizeContinuous(
                        durationSeconds = 9,
                        onResults = { found ->
                            if (found.isNotEmpty()) {
                                results = (found + results).distinctBy { it.song.id }.take(100)
                            }
                        },
                        onError = { failure ->
                            error = failure.message
                                ?: context.getString(R.string.settings_recognition_failed)
                        },
                    )
                } else {
                    status = context.getString(R.string.settings_recognition_listening, duration)
                    val found = client.recognize(duration)
                    results = found
                    status = context.getString(
                        if (found.isEmpty()) R.string.settings_recognition_none
                        else R.string.settings_recognition_done,
                    )
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                status = context.getString(
                    if (results.isEmpty()) R.string.settings_recognition_stopped
                    else R.string.settings_recognition_stopped_kept,
                )
            } catch (failure: Throwable) {
                error = failure.meloXUserMessage(context.getString(R.string.settings_recognition_failed))
                status = context.getString(R.string.settings_recognition_incomplete)
            } finally {
                working = false
            }
        }
    }

    var pendingProjection by remember { mutableStateOf(false) }
    fun startSystemCapture(resultCode: Int, data: android.content.Intent) {
        recognitionJob?.cancel()
        recognitionJob = scope.launch {
            working = true
            error = null
            results = emptyList()
            status = context.getString(R.string.settings_recognition_capturing_system)
            try {
                val found = client.recognizePlayback(resultCode, data, duration)
                results = found
                status = context.getString(if (found.isEmpty()) R.string.settings_recognition_none_retry else R.string.settings_recognition_done)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                status = context.getString(R.string.settings_recognition_stopped)
            } catch (failure: Throwable) {
                error = failure.meloXUserMessage(context.getString(R.string.settings_recognition_failed))
                status = context.getString(R.string.settings_recognition_incomplete)
            } finally {
                working = false
            }
        }
    }
    val projectionManager = remember(context) {
        context.getSystemService(MediaProjectionManager::class.java)
    }
    val projectionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            startSystemCapture(result.resultCode, data)
        } else {
            error = context.getString(R.string.settings_recognition_system_audio_denied)
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) {
            error = context.getString(R.string.settings_recognition_mic_denied)
            micDenied = true
            pendingProjection = false
        } else if (pendingProjection) {
            pendingProjection = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && projectionManager != null) {
                projectionLauncher.launch(projectionManager.createScreenCaptureIntent())
            } else {
                error = context.getString(R.string.settings_recognition_system_audio_requires)
            }
        } else {
            startCapture()
        }
    }

    Spacer(Modifier.height(14.dp))
    SettingsGlassGroup {
        listOf(3 to stringResource(R.string.settings_recognition_seconds_fast), 6 to stringResource(R.string.settings_recognition_seconds_recommended), 9 to stringResource(R.string.settings_recognition_seconds_noisy), 0 to stringResource(R.string.settings_recognition_continuous_option)).forEach { (value, title) ->
            SettingsChoiceRow(title, duration == value) {
                if (!working) {
                    duration = value
                    MeloXSettingsPreferences.setString(context, "recognition_duration", value.toString())
                }
            }
        }
    }
    Spacer(Modifier.height(14.dp))
    SettingsActionButton(if (working) stringResource(R.string.settings_recognition_stop) else stringResource(R.string.settings_recognition_start)) {
        if (working) {
            recognitionJob?.cancel()
        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startCapture()
        } else {
            pendingProjection = false
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    Spacer(Modifier.height(8.dp))
    SettingsActionButton(stringResource(R.string.settings_recognition_system_audio)) {
        if (working) {
            recognitionJob?.cancel()
        } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || projectionManager == null) {
            error = context.getString(R.string.settings_recognition_system_audio_requires)
        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            projectionLauncher.launch(projectionManager.createScreenCaptureIntent())
        } else {
            pendingProjection = true
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    Text(
        stringResource(R.string.settings_recognition_system_audio_note),
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .68f),
        fontSize = 12.sp,
    )
    Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        if (working) {
            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            Spacer(Modifier.size(10.dp))
        }
        Text(status, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .62f), fontSize = 13.sp)
    }
    error?.let { message ->
        MeloXInlineMessageText(MeloXInlineMessage.error(message))
        Spacer(Modifier.height(12.dp))
    }
    if (micDenied) {
        SettingsActionButton(stringResource(R.string.settings_recognition_open_settings)) {
            runCatching { context.startActivity(SongRecognitionClient.appSettingsIntent(context)) }
        }
        Spacer(Modifier.height(12.dp))
    }
    actionMessage?.let { message ->
        MeloXInlineMessageText(message)
        Spacer(Modifier.height(12.dp))
    }
    if (results.isNotEmpty()) {
        Text(stringResource(R.string.settings_recognition_results), fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        SettingsGlassGroup {
            Column {
                results.forEach { result ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Row(
                            Modifier.fillMaxWidth().clickable(role = androidx.compose.ui.semantics.Role.Button) {
                                PlaybackCommands.playQueue(
                                    context = context,
                                    songs = results.map { it.song },
                                    selectedSongId = result.song.id,
                                    startPositionMs = result.startTimeMs,
                                )
                                onCloseAfterPlay?.invoke()
                            }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            MeloXAsyncImage(
                                result.song.artworkUrl,
                                null,
                                modifier = Modifier.size(48.dp).clip(RoundedCornerShape(9.dp)),
                            )
                            Spacer(Modifier.size(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(result.song.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                                Text(result.song.artists, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .68f))
                            }
                            if (result.startTimeMs > 0L) Text("${result.startTimeMs / 1000}s", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .68f))
                        }
                        val track = remember(result.song.id) { MeloXUnifiedFavorites.fromNetease(result.song) }
                        val isFavorite = remember(result.song.id, favoriteRevision) {
                            MeloXUnifiedFavorites.contains(context, track)
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(top = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            MeloXSymbolIcon(
                                MeloXSymbol.Heart,
                                Modifier.size(40.dp).clickable(role = androidx.compose.ui.semantics.Role.Button) {
                                    val nowFavorite = MeloXUnifiedFavorites.toggle(context, track)
                                    favoriteRevision++
                                    actionMessage = MeloXInlineMessage.success(
                                        context.getString(
                                            if (nowFavorite) R.string.settings_recognition_favorite_added
                                            else R.string.settings_recognition_favorite_removed,
                                        ),
                                    )
                                }.padding(8.dp),
                                if (isFavorite) MeloXBrandRed else MaterialTheme.colorScheme.onSurface,
                                variant = if (isFavorite) MeloXSymbolVariant.Emphasized else MeloXSymbolVariant.Regular,
                            )
                            MeloXSymbolIcon(
                                MeloXSymbol.Plus,
                                Modifier.size(40.dp).clickable(role = androidx.compose.ui.semantics.Role.Button) {
                                    playlistTarget = result
                                }.padding(8.dp),
                                MaterialTheme.colorScheme.onSurface,
                                contentDescription = stringResource(R.string.settings_recognition_add_playlist),
                            )
                            MeloXSymbolIcon(
                                MeloXSymbol.Share,
                                Modifier.size(40.dp).clickable(role = androidx.compose.ui.semantics.Role.Button) {
                                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(
                                            android.content.Intent.EXTRA_TEXT,
                                            SongRecognitionClient.shareText(result),
                                        )
                                    }
                                    runCatching {
                                        context.startActivity(
                                            android.content.Intent.createChooser(
                                                send,
                                                context.getString(R.string.settings_recognition_share),
                                            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                                        )
                                    }
                                }.padding(8.dp),
                                MaterialTheme.colorScheme.onSurface,
                                contentDescription = stringResource(R.string.settings_recognition_share),
                            )
                            MeloXSymbolIcon(
                                MeloXSymbol.List,
                                Modifier.size(40.dp).clickable(role = androidx.compose.ui.semantics.Role.Button) {
                                    val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                                    clipboard?.setPrimaryClip(
                                        android.content.ClipData.newPlainText(
                                            result.song.name,
                                            SongRecognitionClient.shareText(result),
                                        ),
                                    )
                                    actionMessage = MeloXInlineMessage.success(
                                            context.getString(R.string.settings_recognition_copied),
                                        )
                                }.padding(8.dp),
                                MaterialTheme.colorScheme.onSurface,
                                contentDescription = stringResource(R.string.action_copy),
                            )
                        }
                    }
                }
            }
        }
    }
    val lastPlaylistTarget = rememberLastNonNull(playlistTarget)
    MeloXGlassDialog(visible = playlistTarget != null, onDismiss = { playlistTarget = null }) {
        lastPlaylistTarget?.let { target ->
        val playlists = remember(target.song.id) { LocalMusicRepository(context).playlists() }
        MeloXGlassDialogScaffold(
            title = stringResource(R.string.settings_recognition_add_playlist),
            cancelText = stringResource(R.string.action_cancel),
            onCancel = { playlistTarget = null },
        ) {
            if (playlists.isEmpty()) {
                Text(
                    stringResource(R.string.settings_recognition_no_playlists),
                    modifier = Modifier.padding(top = 10.dp),
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                )
            } else {
                Column(Modifier.padding(top = 8.dp)) {
                    playlists.forEach { playlist ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable(role = androidx.compose.ui.semantics.Role.Button) {
                                    val added = LocalMusicRepository(context).addTrackToPlaylist(
                                        playlist.id,
                                        MeloXUnifiedFavorites.fromNetease(target.song),
                                    )
                                    actionMessage = if (added) {
                                        MeloXInlineMessage.success(
                                            context.getString(
                                                R.string.settings_recognition_added_playlist,
                                                playlist.name,
                                            ),
                                        )
                                    } else {
                                        MeloXInlineMessage.info("未添加，可能已在该歌单中")
                                    }
                                    playlistTarget = null
                                }
                                .padding(vertical = 12.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                playlist.name,
                                Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "${playlist.trackKeys.size}",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .68f),
                            )
                        }
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun SettingsValueRow(title: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .62f))
        Text(value, modifier = Modifier.weight(1.4f), textAlign = TextAlign.End, fontSize = 13.sp)
    }
}

private fun formatBuildTime(value: Long): String = if (value <= 0L) {
    "未知"
} else {
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(value))
}

@Composable
private fun AboutSettings(context: android.content.Context) {
    val githubRouting = remember { MeloXGitHubRouting(context) }
    val updateClient = remember { MeloXUpdateClient(context, routing = githubRouting) }
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var release by remember { mutableStateOf<MeloXRelease?>(null) }
    var updateStatus by remember { mutableStateOf<MeloXInlineMessage?>(null) }
    var downloadSource by remember { mutableStateOf(githubRouting.selectedSource()) }
    var exportingLogs by remember { mutableStateOf(false) }
    var exportLogsStatus by remember { mutableStateOf<MeloXInlineMessage?>(null) }
    var logPreview by remember { mutableStateOf<String?>(null) }
    val exportLogsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        val content = logPreview
        if (uri != null && content != null) scope.launch {
            exportingLogs = true
            runCatching {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { output ->
                        output.write(content.toByteArray(Charsets.UTF_8))
                    } ?: error("无法打开导出文件")
                    content.count { it == '\n' } + 1
                }
            }
                .onSuccess { exportLogsStatus = MeloXInlineMessage.success(context.getString(R.string.settings_about_exported, it)) }
                .onFailure { exportLogsStatus = MeloXInlineMessage.error(context.getString(R.string.settings_about_export_failed)) }
            exportingLogs = false
            logPreview = null
        }
    }

    SettingsGlassGroup {
        Column(Modifier.padding(18.dp)) {
            Text("Lyra", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text(
                "Lyra · GPLv3 · 由你可爱地驱动",
                modifier = Modifier.padding(top = 10.dp),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .46f),
            )
        }
    }
    Spacer(Modifier.height(10.dp))
    SettingsGlassGroup {
        Column {
            SettingsValueRow("版本", BuildConfig.VERSION_NAME)
            SettingsValueRow("编译时间", formatBuildTime(BuildConfig.BUILD_TIMESTAMP))
            val commit = BuildConfig.GIT_SHA.take(7)
            if (commit.isNotBlank()) SettingsValueRow("构建 commit", commit)
        }
    }
    Spacer(Modifier.height(10.dp))
    SettingsActionButton(
        if (exportingLogs) stringResource(R.string.settings_about_exporting) else stringResource(R.string.settings_about_export),
        enabled = !exportingLogs,
    ) {
        if (!exportingLogs) {
            // 先生成脱敏预览，用户确认内容后再选保存位置。
            exportingLogs = true
            scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        redactSensitiveLogText(
                            MeloXLogExporter.previewRecentLogs(context, maxLogLines = 20_000),
                        )
                    }
                }.onSuccess { logPreview = it }
                    .onFailure { exportLogsStatus = MeloXInlineMessage.error(context.getString(R.string.settings_about_export_failed)) }
                exportingLogs = false
            }
        }
    }
    val lastLogPreview = rememberLastNonNull(logPreview)
    MeloXGlassDialog(visible = logPreview != null, onDismiss = { logPreview = null }) {
        lastLogPreview?.let { preview ->
            Text("导出日志预览（已脱敏）", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "Token、Cookie、带签名的链接与 WebDAV 凭据已被打码。请确认内容无误后再保存。",
                modifier = Modifier.padding(top = 8.dp),
                fontSize = 14.sp,
                lineHeight = 20.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .72f),
            )
            // Full redacted text, scrollable end to end (no 6000-char blind
            // confirm): lines are lazy so a 20k-line export stays cheap.
            val previewLines = remember(preview) { preview.lines() }
            Text(
                "共 ${previewLines.size} 行 / ${preview.length} 字符，以下为将保存的全部内容，可滚动查看。",
                modifier = Modifier.padding(top = 8.dp),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .62f),
            )
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .padding(top = 10.dp),
            ) {
                items(previewLines) { line ->
                    Text(line.ifEmpty { " " }, fontSize = 11.sp, lineHeight = 15.sp)
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MeloXDialogButton(stringResource(R.string.action_cancel), onClick = { logPreview = null }, modifier = Modifier.weight(1f))
                MeloXDialogButton("保存日志", modifier = Modifier.weight(1f), tier = MeloXDialogButtonTier.BorderedProminent, onClick = {
                    val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
                    exportLogsLauncher.launch("Lyra-logs-${BuildConfig.VERSION_NAME}-$stamp.txt")
                })
            }
        }
    }
    exportLogsStatus?.let { message ->
        Spacer(Modifier.height(10.dp))
        MeloXInlineMessageText(message)
    }
    Spacer(Modifier.height(14.dp))
    SettingsToggleRow(context, stringResource(R.string.settings_about_auto_update), "update_auto_check", true, stringResource(R.string.settings_about_auto_update_note))
    Spacer(Modifier.height(10.dp))
    MeloXSettingsDropdown(
        title = stringResource(R.string.settings_about_github_source),
        selected = downloadSource,
        items = listOf(
            MeloXGitHubSource.Auto to stringResource(R.string.settings_about_source_auto),
            MeloXGitHubSource.GitHubDoh to stringResource(R.string.settings_about_source_doh),
            MeloXGitHubSource.GhFast to stringResource(R.string.settings_about_source_ghfast),
            MeloXGitHubSource.GhProxy to stringResource(R.string.settings_about_source_ghproxy),
            MeloXGitHubSource.GhProxyOrg to stringResource(R.string.settings_about_source_ghproxy_org),
        ),
        onSelected = {
            downloadSource = it
            githubRouting.selectSource(it)
        },
    )
    Text(
        githubRouting.effectiveRoute()?.takeIf { downloadSource == MeloXGitHubSource.Auto }?.let {
            "自动测速当前选择 ${it.source.label}（${it.latencyMs}ms）；更新检查与 APK 下载共用此源。"
        } ?: stringResource(R.string.settings_about_source_auto_note),
        modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
        fontSize = 12.sp,
        lineHeight = 17.sp,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f),
    )
    SettingsActionButton(if (checking) stringResource(R.string.settings_about_checking) else stringResource(R.string.settings_about_check_update), enabled = !checking) {
        if (!checking) scope.launch {
            checking = true
            runCatching { updateClient.latestStableRelease(forceSourceBenchmark = true) }
                .onSuccess {
                    release = it
                    updateStatus = if (updateClient.isNewer(it.version, BuildConfig.VERSION_NAME)) {
                        MeloXInlineMessage.info("发现新版本 ${it.version}：${it.name}")
                    } else {
                        MeloXInlineMessage.success("当前已是最新版本（${BuildConfig.VERSION_NAME}）")
                    }
                }
                .onFailure { updateStatus = MeloXInlineMessage.error(it.meloXUserMessage("更新检查失败")) }
            checking = false
        }
    }
    updateStatus?.let { message ->
        Spacer(Modifier.height(10.dp))
        MeloXInlineMessageText(message)
    }
    release?.takeIf { updateClient.isNewer(it.version, BuildConfig.VERSION_NAME) }?.let { available ->
        Spacer(Modifier.height(10.dp))
        // 应用内下载+校验+安装，与启动弹窗同一条路径，不再跳浏览器。
        MeloXInAppUpdateSection(available)
        if (available.notes.isNotBlank()) {
            Text(available.notes.take(700), modifier = Modifier.padding(top = 10.dp), fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .58f))
        }
    }
}

@Composable
private fun DeveloperSettings() {
    val context = LocalContext.current
    var diagnosticsVisible by remember {
        mutableStateOf(BuildConfig.DEBUG && MeloXSettingsPreferences.boolean(context, "developer_automix_diagnostics", false))
    }
    var diagnostics by remember { mutableStateOf(MeloXAutoMixDiagnostics.snapshot()) }
    if (BuildConfig.DEBUG) {
        SettingsToggleRow(
            context = context,
            title = stringResource(R.string.settings_dev_overlay),
            key = "developer_performance_overlay",
            default = false,
            note = stringResource(R.string.settings_dev_overlay_note),
        )
        SettingsExternalToggleRow(
            title = stringResource(R.string.settings_dev_automix),
            value = diagnosticsVisible,
            note = stringResource(R.string.settings_dev_automix_note),
        ) {
            diagnosticsVisible = it
            MeloXSettingsPreferences.setBoolean(context, "developer_automix_diagnostics", it)
        }
        if (diagnosticsVisible) {
            Spacer(Modifier.height(8.dp))
            SettingsInfoCard(
                "进行中 ${diagnostics.activeAnalyses} · 已完成 ${diagnostics.completedAnalyses} · " +
                    "失败 ${diagnostics.failedAnalyses} · 内存缓存 ${diagnostics.memoryCacheEntries} 条\n" +
                    diagnostics.lastStatus,
            )
            Spacer(Modifier.height(8.dp))
            SettingsActionButton(stringResource(R.string.settings_dev_refresh)) { diagnostics = MeloXAutoMixDiagnostics.snapshot() }
            Spacer(Modifier.height(10.dp))
        }
    }
    Spacer(Modifier.height(10.dp))
}

private val LocalSettingsGroupedRows = staticCompositionLocalOf { false }
internal val LocalSettingsGroupRowIndex = staticCompositionLocalOf { mutableIntStateOf(0) }

/**
 * One leading-icon treatment for every settings row: 30dp container, 24dp
 * glyph, brand-red tint. (Artwork/avatar thumbs keep their own geometry;
 * disabled-state rows pass a muted [tint] but share the container.)
 */
@Composable
private fun SettingsLeadingIcon(
    symbol: MeloXSymbol,
    tint: Color = MeloXBrandRed,
    variant: MeloXSymbolVariant = MeloXSymbolVariant.Regular,
) {
    Box(Modifier.size(30.dp), contentAlignment = Alignment.Center) {
        MeloXSymbolIcon(symbol, Modifier.size(24.dp), tint, variant)
    }
}

/** Same container/tint for the text-glyph symbols used by section items. */
@Composable
private fun SettingsLeadingGlyph(symbol: MeloXSymbol) {
    Box(Modifier.size(30.dp), contentAlignment = Alignment.Center) {
        MeloXSymbolIcon(symbol, Modifier.size(22.dp), MeloXBrandRed)
    }
}

/** One group/section title style: 13sp medium, secondary ink. */
@Composable
private fun SettingsGroupTitle(
    text: String,
    modifier: Modifier = Modifier.padding(start = 8.dp, bottom = 8.dp),
) {
    Text(
        text,
        modifier = modifier,
        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.48f),
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
    )
}

@Composable
private fun SettingsToggleRow(
    context: android.content.Context,
    title: String,
    key: String,
    default: Boolean,
    note: String? = null,
    grouped: Boolean = false,
    showTopSeparator: Boolean = false,
    onValueChange: ((Boolean) -> Unit)? = null,
) {
    var value by remember(key) { mutableStateOf(MeloXSettingsPreferences.boolean(context, key, default)) }
    val groupRowIndex = LocalSettingsGroupRowIndex.current
    val effectiveShowTopSeparator = remember(grouped, showTopSeparator) {
        when {
            showTopSeparator -> true
            grouped -> groupRowIndex.intValue++.let { it > 0 }
            else -> false
        }
    }
    // Whole row toggles. The switch's drag gesture does not consume the
    // tap, so a tap on the switch itself would fire both the switch and
    // the row; the timestamp guard makes the second fire a no-op.
    var lastToggleAt by remember(key) { mutableStateOf(0L) }
    fun applyToggle(newValue: Boolean) {
        val now = System.currentTimeMillis()
        if (now - lastToggleAt < 400L) return
        lastToggleAt = now
        value = newValue
        MeloXSettingsPreferences.setBoolean(context, key, newValue)
        onValueChange?.invoke(newValue)
    }
    @Composable fun row() {
        MeloXIosListRow(
            title = title,
            subtitle = note,
            subtitleMaxLines = 6,
            trailing = {
                MeloXGlassToggle(checked = value, onCheckedChange = { applyToggle(it) })
            },
            onClick = { applyToggle(!value) },
            showTopSeparator = effectiveShowTopSeparator,
        )
    }
    if (grouped || LocalSettingsGroupedRows.current) row() else {
        SettingsGlassGroup { row() }
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun SettingsExternalToggleRow(
    title: String,
    value: Boolean,
    note: String? = null,
    grouped: Boolean = false,
    onValueChange: (Boolean) -> Unit,
) {
    val groupRowIndex = LocalSettingsGroupRowIndex.current
    val effectiveShowTopSeparator = remember(grouped) { if (grouped) groupRowIndex.intValue++.let { it > 0 } else false }
    // Whole row toggles; guard against switch+row double-fire (see
    // SettingsToggleRow).
    var lastToggleAt by remember(title) { mutableStateOf(0L) }
    fun applyToggle(newValue: Boolean) {
        val now = System.currentTimeMillis()
        if (now - lastToggleAt < 400L) return
        lastToggleAt = now
        onValueChange(newValue)
    }
    val row = @Composable {
        MeloXIosListRow(
            title = title,
            subtitle = note,
            subtitleMaxLines = 6,
            trailing = { MeloXGlassToggle(checked = value, onCheckedChange = { applyToggle(it) }) },
            onClick = { applyToggle(!value) },
            showTopSeparator = effectiveShowTopSeparator,
        )
    }
    if (grouped) {
        row()
    } else {
        SettingsGlassGroup { row() }
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun SettingsChoiceRow(title: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), fontSize = 16.sp)
        if (selected) MeloXSymbolIcon(MeloXSymbol.Check, Modifier.size(20.dp), MeloXBrandRed)
    }
}

@Composable
private fun SettingsGlassGroup(content: @Composable ColumnScope.() -> Unit) {
    val rowIndex = remember { mutableIntStateOf(0) }
    rowIndex.intValue = 0
    CompositionLocalProvider(LocalSettingsGroupRowIndex provides rowIndex) {
        MeloXIosGroupedList(surfaceColor = MaterialTheme.colorScheme.surface, content = content)
    }
}

@Composable
private fun SettingsInfoCard(value: String) {
    SettingsGlassGroup {
        Text(
            value,
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = .52f),
        )
    }
}

@Composable
private fun SettingsActionButton(
    title: String,
    modifier: Modifier = Modifier,
    prominent: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier.fillMaxWidth().height(50.dp).meloXLiquidButton(
            shape = RoundedCornerShape(25.dp),
            enabled = enabled,
            tint = if (prominent) MaterialTheme.colorScheme.primary else Color.Unspecified,
            surfaceColor = if (prominent) {
                MaterialTheme.colorScheme.primary.copy(alpha = .92f)
            } else {
                MaterialTheme.colorScheme.onBackground.copy(alpha = .06f)
            },
        ).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            title,
            color = when {
                !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = .38f)
                prominent -> MaterialTheme.colorScheme.onPrimary
                else -> MaterialTheme.colorScheme.onSurface
            },
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun SettingsRoundButton(symbol: MeloXSymbol, onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).meloXLiquidButton(shape = CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { MeloXSymbolIcon(symbol, Modifier.size(20.dp), MaterialTheme.colorScheme.onSurface) }
}

@Composable
private fun SettingsResetCard() {
    val context = LocalContext.current
    var showConfirmation by remember { mutableStateOf(false) }
    SettingsDangerButton(stringResource(R.string.settings_reset_player)) { showConfirmation = true }
    MeloXGlassDialog(visible = showConfirmation, onDismiss = { showConfirmation = false }) {
        MeloXGlassDialogScaffold(
            title = stringResource(R.string.settings_reset_player_confirm_title),
            body = stringResource(R.string.settings_reset_player_confirm_body),
            cancelText = stringResource(R.string.action_cancel),
            onCancel = { showConfirmation = false },
            confirmText = stringResource(R.string.settings_reset_player_confirm_action),
            confirmTier = MeloXDialogButtonTier.Destructive,
            onConfirm = {
                    // Only player/lyrics/AutoMix preferences are reset. Accounts,
                    // downloads, legal consent and saved app-wide settings stay.
                    MeloXSettingsPreferences.resetRecommendedPlayerSettings(context)
                    MeloXPlaybackModePreferences.reset(context)
                    PlaybackCommands.changeQuality(context, MusicQuality.Standard)
                    showConfirmation = false
            },
        )
    }
}

@Composable
private fun SettingsDangerButton(
    title: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        // Same 50dp height as SettingsActionButton: a cancel/danger pair
        // must never mismatch by 4dp.
        modifier.fillMaxWidth().height(50.dp).meloXLiquidButton(
            shape = RoundedCornerShape(25.dp),
            enabled = enabled,
            tint = MeloXDestructiveRed.copy(alpha = .25f),
            surfaceColor = MeloXDestructiveRed.copy(alpha = .20f),
        ).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 18.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            title,
            color = MaterialTheme.colorScheme.error.copy(alpha = if (enabled) 1f else .38f),
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/**
 * 日志导出脱敏：打码 Token / Cookie / Authorization、URL 查询串中的签名参数，
 * 以及 URL 中内嵌的账号密码。宁可多打码，不可漏。
 */
private fun redactSensitiveLogText(raw: String): String {
    var text = raw
    // key=value / key: value 形式的凭据
    text = Regex(
        "(?i)(token|cookie|authorization|password|passwd|secret|api[_-]?key|access[_-]?key|session|music_u|csrf)(\\s*[:=]\\s*)([^\\s,;\"']+)",
    ).replace(text) { match -> match.groupValues[1] + match.groupValues[2] + "<redacted>" }
    // Bearer xxx
    text = Regex("(?i)Bearer\\s+[A-Za-z0-9._~+/=-]+").replace(text, "Bearer <redacted>")
    // URL 内嵌凭据 scheme://user:pass@host
    text = Regex("(https?://)[^/@\\s:]+:[^/@\\s]+@").replace(text, "$1<redacted>@")
    // URL 查询串整体打码（签名/临时授权多在此处），保留路径便于定位问题
    text = Regex("(https?://[^\\s\"')]+)\\?[^\\s\"')]+").replace(text, "$1?<redacted>")
    // WebDAV 服务器地址行
    text = Regex("(?i)(webdav[^\\n]*?(url|server|host|地址)\\s*[:=]\\s*)\\S+")
        .replace(text) { match -> match.groupValues[1] + "<redacted>" }
    return text
}
