package com.lladlam.melox.ui.settings

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.annotation.StringRes
import androidx.compose.ui.text.font.FontWeight
import com.lladlam.melox.R
import com.lladlam.melox.playback.MeloXPlaybackModePreferences
import com.lladlam.melox.ui.theme.MeloXFontPolicy

enum class MeloXThemeMode { System, Light, Dark }
/** Presentation style for the main Home, Library and Artist pages. */
enum class MeloXPageAppearance { MeloX, Sonify }
enum class MeloXSwipeFullAction { PlayNext, AddToQueue }
enum class MeloXLyricAnnotationDisplayMode { FocusedLine, AllLines }
enum class MeloXLyricsStyle { AppleMusic, SonifyAppleMusic, Eva, TextPV }
enum class MeloXLyricsRenderingQuality { Low, Balanced, High }
enum class MeloXPlayerBackgroundMode { FlowingLight, AppleLyrics, BlurredArtwork, CustomImage }

/** Only the two procedural modes use the flowing-light shader path. */
internal val MeloXPlayerBackgroundMode.usesFlowingBackdrop: Boolean
    get() = this != MeloXPlayerBackgroundMode.BlurredArtwork && this != MeloXPlayerBackgroundMode.CustomImage
enum class MeloXPlayerShell { AppleMusic, Classic }

/**
 * 鎾斁鍣ㄣ€屽睍寮€ / 鏀跺洖銆嶆椂闀跨殑**浜旀。**锛?026-10-29 閲嶅垝锛夈€?
 *
 * ### 鈿犫殸 涓轰粈涔堟妸銆屾绉掑€笺€嶅拰銆屾樉绀烘枃妗堛€嶇粦鍦?*鍚屼竴涓灇涓?*閲?
 *
 * 璁剧疆椤垫樉绀虹殑鏄?*鏂囧瓧妗ｄ綅**锛堜笉鍐嶆樉绀?ms 鏁板€硷級锛岃€岃繍琛屾椂娑堣垂鐨勬槸**姣鏁?*銆?
 * 杩欎袱鑰呬竴鏃﹀垎瀹讹紝灏变細澶嶇幇鏈枃浠跺巻鍙蹭笂鏈€鍏稿瀷鐨勯偅涓?bug锛?
 * **銆屼笉瑕佸疄闄呭彉锛岃缃樉绀烘病鍙樸€?*锛堟樉绀?360 / 瀹為檯 240锛夈€?
 * 鈬?妗ｄ綅鍊间笌妗ｄ綅鏂囨**蹇呴』鍚屾簮**锛氭湰鏋氫妇鏄敮涓€鐪熸簮锛?
 *   璁剧疆椤典笅鎷夛紙`SettingsScreen`锛変笌杩愯鏃惰縼绉伙紙`playerTransitionDurationMs`锛?
 *   閮戒粠杩欓噷鍙栵紝浠讳綍涓€妗ｆ敼鍔ㄩ兘涓嶄細鍑虹幇銆屾枃妗堜笌鏁板€奸敊浣嶃€嶃€?
 *
 * ### 鍒嗘。渚濇嵁
 *
 * 路 **460ms 灞呬腑涓恒€屾爣鍑嗐€嶆。**锛堢敤鎴?2026-10-29 鎷嶆澘锛氫互鏈€鏂扮増鐨?460ms 涓轰腑闂存爣鍑嗗€硷級銆?
 * 路 浜旀。鎸?*鈮?.3脳 绛夋瘮**鍚戜笅 / 鍚戜笂灞曞紑锛歚270 / 360 / 460 / 600 / 780`銆?
 *   绛夋瘮鑰岄潪绛夊樊锛屾槸鍥犱负浜哄**鏃堕暱**鐨勬劅鐭ユ槸瀵规暟鐨?鈥斺€?绛夊樊妗ｄ綅鍦ㄥ揩绔尋鎴愪竴鍥€?
 *   鎱㈢鍙堟媺寰楀お寮€锛涚瓑姣旀。浣嶇殑鎵嬫劅闂撮殧鎵嶅潎鍖€銆?
 * 路 `360` 淇濈暀涓恒€屽揩銆嶆。锛歚k=3.56 / 伪=0.39` 杩欐潯 AM 鐪熸満鎷熷悎鏇茬嚎涓?
 *   360ms 鐨?*瑙嗚瀹屾垚搴?*宸叉槑鏄鹃珮浜庢棫 `k=6 / 伪=0.15`锛堢敤鎴峰弽棣堟棫鐗?
 *   銆?60 鐗瑰埆蹇€嶆瀵瑰簲鏃ф洸绾匡細`k=6/伪=0.15` 涓?90% 瑙嗚瀹屾垚鍙湪鏍囩О 59.5% 澶勶級銆?
 *   鈬?360 鐜板湪鍙瘮 460 蹇竴妗ｏ紝涓嶅啀鏄€屽揩鍒板彉褰€嶃€?
 *
 * 鈿?椤哄簭鍗虫。浣嶉『搴忥紙**浠庡揩鍒版參**锛夆€斺€?璁剧疆椤典笅鎷夌洿鎺ユ寜鏈灇涓鹃『搴忔覆鏌撱€?
 */
enum class MeloXPlayerTransitionDurationTier(
    /** 璇ユ。鐨勫閽熸椂闀匡紙姣锛夈€傚凡鎶垫秷绯荤粺鍔ㄧ敾缂╂斁锛岀敱 [meloXPlayerTweenDurationMillis] 钀藉湴銆?*/
    val millis: Int,
    /** 璇ユ。鍦ㄨ缃〉鏄剧ず鐨勬枃瀛楋紙**涓嶅啀鏄剧ず ms 鏁板€?*锛夈€?*/
    @StringRes val labelRes: Int,
) {
    VeryFast(270, R.string.settings_transition_duration_very_fast),
    Fast(360, R.string.settings_transition_duration_fast),
    Standard(460, R.string.settings_transition_duration_standard),
    Slow(600, R.string.settings_transition_duration_slow),
    VerySlow(780, R.string.settings_transition_duration_very_slow),
    ;

    companion object {
        /** 榛樿妗?= 涓棿鐨勩€屾爣鍑嗐€嶆。锛?60ms锛夈€?*/
        val Default: MeloXPlayerTransitionDurationTier = Standard

        /** 鍏ㄩ儴妗ｄ綅鍊硷紙鍗囧簭锛夛紝渚涜缃〉涓嬫媺涓庤縼绉诲綊涓€浣跨敤銆?*/
        val allMillis: List<Int> = entries.map { it.millis }

        /**
         * 鎶婁换鎰忔绉掑€?*鍚搁檮**鍒版渶杩戠殑鍚堟硶妗ｄ綅銆?
         *
         * 鈿?鐢ㄤ簬銆岃鍒伴潪娉曞€笺€嶇殑鍏滃簳锛?*鏃ф。浣嶈〃**閲屽凡涓嶅瓨鍦ㄧ殑 `240` / `300`锛?
         *   鎴栫敤鎴锋墜鏀?prefs锛夛細涓嬫媺妗嗘寜**鍊?*鍖归厤閫変腑椤癸紙瑙?`MeloXSettingsDropdown`
         *   鐨?`items.firstOrNull { it.first == selected }`锛夛紝鍊间笉鍦ㄩ泦鍚堥噷
         *   鈬?閫変腑椤?*鍖归厤涓嶅埌 鈬?鏄剧ず绌虹櫧**銆傛墍浠ュ繀椤诲厛鍚搁檮鎴愬悎娉曟。浣嶃€?
         *
         * 鈿?鍚搁檮鏄?*灏辫繎**锛堜笉鏄悜涓嬪彇鏁达級锛氭棫琛ㄦ畫鐣欑殑 `240 鈫?270`锛堝樊 30锛夈€?
         *   `300 鈫?270`锛堝樊 30锛屾瘮鍒?`360` 鐨?60 鏇磋繎锛夆噿 淇濊瘉鑰佽澶囨畫鐣欏湪
         *   **鏁板€间笂**鏈€鎺ヨ繎鐨勬柊妗ｄ綅锛屼笉浼氬嚟绌烘帀涓€妗ｃ€?
         */
        fun snapToNearest(millis: Int): Int =
            entries.minBy { kotlin.math.abs(it.millis - millis) }.millis
    }
}
enum class MeloXTextPVStyle {
    BlueBold, KineticSplit, BluePlane, CyberGrunge, Geometric, RainCity,
    CyberpunkHUD, EmotionCinema, HystericNight, SpiderWeb, StaggeredText,
    CalmVillain, GirlyClouds, SweetPink, FlyMeToTheMoon, KawaiiPixel,
    CrimeScene, Haruhikage,
    /** Compatibility values kept for installs that used the early Android preview. */
    Dynamic, Minimal, Cyber,
}

val MeloXTextPVStyle.referenceAnimationSpeed: Float
    get() = when (this) {
        MeloXTextPVStyle.StaggeredText -> 3.4f
        MeloXTextPVStyle.GirlyClouds -> 1.5f
        MeloXTextPVStyle.SweetPink, MeloXTextPVStyle.KawaiiPixel -> 1f
        MeloXTextPVStyle.FlyMeToTheMoon -> 3.7f
        MeloXTextPVStyle.CrimeScene -> 2.5f
        MeloXTextPVStyle.Haruhikage -> .8f
        else -> 2f
    }
enum class MeloXVolumeControlMode { System, Player }
enum class MeloXSecondaryLyricMode { Auto, Translation, Romanization, NextLine, Hidden }
enum class MeloXSystemLyricTitleMode { LyricFirst, SongFirst }
enum class MeloXScreenAwakeMode { Disabled, Player, Lyrics, HiddenLyricsInterface }
enum class MeloXLyricsGroupingMode { Word, Character }
enum class MeloXLyricsFontWeight(val composeWeight: FontWeight) {
    Light(FontWeight.Light), Regular(FontWeight.Normal), Medium(FontWeight.Medium),
    SemiBold(FontWeight.SemiBold), Bold(FontWeight.Bold), Heavy(FontWeight.Black),
}

/** Process-visible settings used by UI paths that need immediate recomposition. */
object MeloXSettingsRuntime {
    var splitScreenEnabled by mutableStateOf(true)
        internal set
    var splitNavigationPosition by mutableStateOf(MeloXSplitChromePosition.BottomLeft)
        internal set
    var splitMiniPlayerPosition by mutableStateOf(MeloXSplitChromePosition.BottomLeft)
        internal set
    var performanceOverlayEnabled by mutableStateOf(false)
        internal set
    var themeMode by mutableStateOf(MeloXThemeMode.System)
        internal set
    var pageAppearance by mutableStateOf(MeloXPageAppearance.Sonify)
        internal set
    var podcastsEnabled by mutableStateOf(true)
        internal set
    var listeningHistoryEnabled by mutableStateOf(true)
        internal set
    var downloadsEnabled by mutableStateOf(true)
        internal set
    var cloudMusicEnabled by mutableStateOf(true)
        internal set
    var podcastsHomePlacement by mutableStateOf(true)
        internal set
    var podcastsTabPlacement by mutableStateOf(false)
        internal set
    var podcastsLibraryPlacement by mutableStateOf(true)
        internal set
    var downloadsHomePlacement by mutableStateOf(false)
        internal set
    var downloadsTabPlacement by mutableStateOf(false)
        internal set
    var downloadsLibraryPlacement by mutableStateOf(true)
        internal set
    var cloudHomePlacement by mutableStateOf(false)
        internal set
    var cloudTabPlacement by mutableStateOf(false)
        internal set
    var cloudLibraryPlacement by mutableStateOf(true)
        internal set
    var flowingLightSpeed by mutableStateOf(1f)
        internal set
    var flowingLightSaturation by mutableStateOf(1f)
        internal set
    var flowingLightBrightness by mutableStateOf(1f)
        internal set
    /**
     * AutoMix boost: while two covers are being cross-faded, ramp the flowing
     * background's saturation and speed up to their maximum (2.00x), then ease
     * them back down once the mix hands off.
     */
    var flowingLightMixBoostEnabled by mutableStateOf(false)
        internal set
    var playerBackgroundMode by mutableStateOf(MeloXPlayerBackgroundMode.FlowingLight)
        internal set
    /** Absolute path of the imported image used by [MeloXPlayerBackgroundMode.CustomImage]. */
    var customBackgroundPath by mutableStateOf<String?>(null)
        internal set
    var playerShell by mutableStateOf(MeloXPlayerShell.AppleMusic)
        internal set
    var artworkMotionEnabled by mutableStateOf(true)
        internal set
    var reduceMotion by mutableStateOf(false)
        internal set
    // 鈿犫殸鈿?2026-10-29锛氶粯璁ゅ€?**360 鈫?460**锛堢敤鎴锋媿鏉裤€屼互鏈€鏂扮増鐨?460ms 涓轰腑闂存爣鍑嗗€笺€嶏紝
    //   骞舵妸浜旀。閲嶅垝涓?`270/360/460/600/780`锛?60 灞呬腑涓恒€屾爣鍑嗐€嶆。锛夈€?
    //   鍘嗗彶锛?60 姝ｅ紡榛樿锛?026-10-06 璧凤紝v2 杩佺Щ鎶婅€佽澶囩殑 240 绾犳鍥?360锛夈€?
    //   鈿?鍏夋敼杩欎竴琛?*涓嶅**锛歚SharedPreferences` 鏄寔涔呭寲鐨勶紝璁惧閲屽瓨鐨勬棫鍊间細鐩栦綇榛樿鍊?
    //   鈬?蹇呴』閰嶅悎 `playerTransitionDurationMs(context)` 閲岀殑**涓€娆℃€?v3 杩佺Щ**
    //     锛?*鏃犳潯浠跺綊涓€涓?460**锛屽彧鍋氫竴娆★級锛屾墠鑳借銆岃缃〉鏄剧ず銆嶄笌銆屽疄闄呫€?*鍚屾椂**绔嬪埢鍙樻垚 460銆?
    var playerTransitionDurationMs by mutableStateOf(
        MeloXPlayerTransitionDurationTier.Default.millis,
    )
        internal set
    var playerBackgroundIsolationEnabled by mutableStateOf(true)
        internal set
    var frostedGlassEnabled by mutableStateOf(false)
        internal set
    /**
     * 娣辫壊妯″紡涓?*閿佹鏆楄壊搴曟爮**锛氬叧闂簳鏍忔寜鑳屽悗鍐呭鑷€傚簲缈绘垚娴呰壊鐨勯€昏緫銆?
     *
     * 鈿?鍙攣娣辫壊锛氭祬鑹叉ā寮忎笅鑷€傚簲锛堟殫鑳屾櫙鈫掓殫搴曟爮锛夌収甯革紝涓嶅湪姝ゅ紑鍏宠寖鍥村唴銆?
     * 榛樿寮€鍚?鈥斺€?鐢ㄦ埛鍙ｅ緞銆屾柊澧炴満鍒讹紝娣辫壊妯″紡搴曟爮涓嶈嚜閫傚簲鍙樿壊鍒版祬鑹插簳鏍忋€嶃€?
     */
    var bottomBarLockDarkInDarkMode by mutableStateOf(true)
        internal set
    var keepScreenOn by mutableStateOf(false)
        internal set
    var screenAwakeMode by mutableStateOf(MeloXScreenAwakeMode.Disabled)
        internal set
    var immersivePlaybackEnabled by mutableStateOf(false)
        internal set
    var showLyricTranslation by mutableStateOf(true)
        internal set
    var automaticLyricSelectionEnabled by mutableStateOf(true)
        internal set
    var lyricStrongBindingEnabled by mutableStateOf(false)
        internal set
    var showLyricRomanization by mutableStateOf(true)
        internal set
    var lyricWordByWordEnabled by mutableStateOf(true)
        internal set
    var lyricPseudoTimingEnabled by mutableStateOf(false)
    var qqBracketBackingVocals by mutableStateOf(false)
        internal set
    var lyricTapSeekEnabled by mutableStateOf(true)
        internal set
    var lyricLongPressShareEnabled by mutableStateOf(true)
        internal set
    var lyricInterludeCountdownEnabled by mutableStateOf(true)
        internal set
    var lyricAutoFollowEnabled by mutableStateOf(true)
        internal set
    var lyricReduceMotion by mutableStateOf(false)
        internal set
    var lyricAdvanceMs by mutableStateOf(0)
        internal set
    var lyricAdvanceAppliesToWordByWord by mutableStateOf(false)
        internal set
    var lyricRefreshRate by mutableStateOf(60)
        internal set
    var lyricBackgroundFrameRate by mutableStateOf(24)
        internal set
    var lyricRenderingQuality by mutableStateOf(MeloXLyricsRenderingQuality.High)
        internal set
    var lyricRomanizationDisplayMode by mutableStateOf(MeloXLyricAnnotationDisplayMode.FocusedLine)
        internal set
    var lyricTranslationDisplayMode by mutableStateOf(MeloXLyricAnnotationDisplayMode.AllLines)
        internal set
    var lyricFollowDelayMs by mutableStateOf(3_000)
        internal set
    var lyricFontScale by mutableStateOf(1f)
        internal set
    var lyricFocusPosition by mutableStateOf(.25f)
        internal set
    var lyricFontWeight by mutableStateOf(MeloXLyricsFontWeight.Heavy)
        internal set
    var lyricLiftMode by mutableStateOf(MeloXLyricsGroupingMode.Character)
        internal set
    var lyricLongToneDetectionMode by mutableStateOf(MeloXLyricsGroupingMode.Character)
        internal set
    var lyricGlowLongTonesOnly by mutableStateOf(true)
        internal set
    var lyricLongToneThresholdMs by mutableStateOf(950)
        internal set
    var lyricSpacingScale by mutableStateOf(1f)
        internal set
    var lyricBlurStrength by mutableStateOf(1f)
        internal set
    var lyricDistanceBlurScale by mutableStateOf(1.05f)
        internal set
    var lyricHiddenInterfaceBlurScale by mutableStateOf(.85f)
        internal set
    var lyricDimAmount by mutableStateOf(1f)
        internal set
    var lyricFocusScale by mutableStateOf(1.02f)
        internal set
    var lyricInactiveOpacity by mutableStateOf(.42f)
        internal set
    var lyricGlowStrength by mutableStateOf(1f)
        internal set
    var lyricGlowEnabled by mutableStateOf(true)
        internal set
    var lyricLongToneStrength by mutableStateOf(1f)
        internal set
    var lyricWordBounceEnabled by mutableStateOf(false)
        internal set
    var lyricHighlightGradientWidth by mutableStateOf(.7f)
        internal set
    var lyricHighlightGradientReduction by mutableStateOf(.65f)
        internal set
    var lyricRomanizationFontScale by mutableStateOf(.65f)
        internal set
    var lyricRomanizationOpacity by mutableStateOf(.9f)
        internal set
    var lyricTranslationFontScale by mutableStateOf(.65f)
        internal set
    var lyricTranslationOpacity by mutableStateOf(.9f)
        internal set
    var lyricInterfaceAutoHideDelayMs by mutableStateOf(5_000)
        internal set
    var lyricScrollHideThresholdDp by mutableStateOf(200)
        internal set
    var lyricCascadeDelayMs by mutableStateOf(21f)
        internal set
    var lyricCascadeDelayIncreaseMs by mutableStateOf(5f)
        internal set
    var lyricCascadeFollowingDelayMs by mutableStateOf(30f)
        internal set
    var lyricCascadeCatchUpRatio by mutableStateOf(.97f)
        internal set
    var lyricCascadeChaseSpeedGradient by mutableStateOf(.70f)
        internal set
    var lyricCascadeDurationMs by mutableStateOf(740f)
        internal set
    var lyricSnapThresholdMs by mutableStateOf(260f)
        internal set
    var lyricCascadeBounceEnabled by mutableStateOf(true)
        internal set
    var lyricCascadeBounce by mutableStateOf(.26f)
        internal set
    var lyricCascadeBounceGradient by mutableStateOf(.85f)
        internal set
    var lyricScaleBounceEnabled by mutableStateOf(true)
        internal set
    var lyricScaleBounce by mutableStateOf(.32f)
        internal set
    var lyricScaleBounceDurationMs by mutableStateOf(580)
        internal set
    var lyricFocusColorLeadMs by mutableStateOf(0)
        internal set
    var lyricsStyle by mutableStateOf(MeloXLyricsStyle.AppleMusic)
        internal set
    /** 姝岃瘝缈昏瘧璇█锛歚system` 鎴栧叿浣撹瑷€鏍囩锛坺h-Hans/zh-Hant/en/tr鈥︼級銆?*/
    var lyricLanguage by mutableStateOf("system")
        internal set
    var textPVStyle by mutableStateOf(MeloXTextPVStyle.BlueBold)
        internal set
    var textPVMotionIntensity by mutableStateOf(1f)
        internal set
    var textPVAnimationSpeed by mutableStateOf(2f)
        internal set
    var skylineEnabled by mutableStateOf(true)
        internal set
    var skylineShowSongInfo by mutableStateOf(true)
        internal set
    var skylineKeepsScreenAwake by mutableStateOf(true)
        internal set
    var skylineAmbientLines by mutableStateOf(2)
        internal set
    var skylineCurrentFontSize by mutableStateOf(54f)
        internal set
    var skylineCurrentMaximumScale by mutableStateOf(1.1f)
        internal set
    var skylineNextFontSize by mutableStateOf(24f)
        internal set
    var skylineCurrentSpacing by mutableStateOf(14f)
        internal set
    var skylineCurrentWidth by mutableStateOf(.64f)
        internal set
    var skylineNextOpacity by mutableStateOf(.48f)
        internal set
    var skylineAmbientFontSize by mutableStateOf(44f)
        internal set
    var skylineAmbientMaximumCharacters by mutableStateOf(4)
        internal set
    var skylineAmbientMaximumVisibleTexts by mutableStateOf(16)
        internal set
    var skylineAmbientOpacity by mutableStateOf(1f)
        internal set
    var skylineAmbientBlur by mutableStateOf(1f)
        internal set
    var skylineAmbientMaximumTilt by mutableStateOf(8f)
        internal set
    var skylineAmbientDrift by mutableStateOf(1f)
        internal set
    var systemLyricsEnabled by mutableStateOf(false)
        internal set
    var lyricNotificationsEnabled by mutableStateOf(false)
        internal set
    var systemLyricTitleMode by mutableStateOf(MeloXSystemLyricTitleMode.LyricFirst)
        internal set
    var lyricNotificationShowNextLine by mutableStateOf(false)
        internal set
    var lyricNotificationShowProgress by mutableStateOf(true)
        internal set
    var lyricNotificationShowArtwork by mutableStateOf(true)
        internal set
    var lyricNotificationBackgroundOnly by mutableStateOf(false)
        internal set
    var lyricNotificationDismissWhenPaused by mutableStateOf(true)
        internal set
    var lyricNotificationTitleTemplate by mutableStateOf("{lyric}")
        internal set
    var lyricNotificationSubtitleTemplate by mutableStateOf("{song} · {artist}")
        internal set
    var lyricNotificationFallback by mutableStateOf("{song} · {artist}")
        internal set
    var floatingLyricsEnabled by mutableStateOf(false)
        internal set
    var floatingSecondaryMode by mutableStateOf(MeloXSecondaryLyricMode.Auto)
        internal set
    var floatingFontSizeSp by mutableStateOf(18)
        internal set
    var floatingHighContrast by mutableStateOf(true)
        internal set
    /**
     * AutoSync: generate a real word-level timeline locally (ONNX) when a song
     * only has line-timed lyrics. Off by default 鈥?it is an experimental path
     * that spends CPU and battery on the current track.
     */
    var autoSyncWordLyricsEnabled by mutableStateOf(false)
        internal set
    var homeTabEnabled by mutableStateOf(true)
        internal set
    var homeQuickActionsEnabled by mutableStateOf(true)
        internal set
    var homePlaylistsEnabled by mutableStateOf(true)
        internal set
    var homeNewSongsEnabled by mutableStateOf(true)
        internal set
    var homeSectionOrder by mutableStateOf(listOf("QuickActions", "Playlists", "NewSongs"))
        internal set
    var exploreTabEnabled by mutableStateOf(true)
        internal set
    var libraryTabEnabled by mutableStateOf(true)
        internal set
    var rememberLastTab by mutableStateOf(true)
    var artworkTapLyrics by mutableStateOf(false)
    var artworkSwipeTracks by mutableStateOf(false)
        internal set
    var disableAutomaticTabBarShrink by mutableStateOf(false)
        internal set
    var tabOrder by mutableStateOf(listOf("Home", "Explore", "Library", "Podcasts", "Downloads", "Cloud", "Settings"))
        internal set
    var defaultTab by mutableStateOf("Home")
        internal set
    var rememberLibraryPage by mutableStateOf(true)
        internal set
    var defaultLibraryPage by mutableStateOf("Songs")
        internal set
    var downloadLyricsEnabled by mutableStateOf(true)
        internal set
    var musicArea by mutableStateOf("全部")
        internal set
    var showPlaylistPlayCount by mutableStateOf(true)
        internal set
    var showHighQualityPlaylists by mutableStateOf(true)
        internal set
    // Clipboard reading is opt-in: default OFF. A stored explicit `true`
    // (user turned it on in Settings) is still honoured on load below.
    var clipboardLinksEnabled by mutableStateOf(false)
        internal set
    var hapticFeedbackEnabled by mutableStateOf(true)
        internal set
    var swipeFullAction by mutableStateOf(MeloXSwipeFullAction.PlayNext)
        internal set
    var previousRestartsAfterFiveSeconds by mutableStateOf(true)
        internal set
    var startsHeartModeOnLaunch by mutableStateOf(false)
        internal set
    var volumeControlMode by mutableStateOf(MeloXVolumeControlMode.System)
        internal set
    var showVolumeSlider by mutableStateOf(true)
        internal set
    var showPlayerQualityTip by mutableStateOf(true)
        internal set
    var systemFontScope by mutableStateOf(MeloXFontPolicy.DEFAULT_SCOPE)
        internal set
    val systemFontEnabled: Boolean get() = MeloXFontPolicy.usesSystemUiFont(systemFontScope)
    val lyricSystemFontEnabled: Boolean get() = MeloXFontPolicy.usesSystemLyricFont(systemFontScope)
    var smartQueueEnabled by mutableStateOf(false)
        internal set
    var transitionUiEnabled by mutableStateOf(false)
        internal set
    var playlistSearchBarHidden by mutableStateOf(false)
        internal set
    var playlistShowArtwork by mutableStateOf(true)
        internal set

    private var initialized = false

    private fun loadSplitScreenSettings(context: Context) {
        splitScreenEnabled = MeloXSettingsPreferences.boolean(context, "general_split_screen", true)
        splitNavigationPosition = MeloXSplitChromePosition.fromPreference(
            MeloXSettingsPreferences.string(context, "general_split_navigation_position", "BottomLeft"),
        )
        splitMiniPlayerPosition = MeloXSplitChromePosition.fromPreference(
            MeloXSettingsPreferences.string(context, "general_split_mini_player_position", "BottomLeft"),
        )
    }

    /** Reads only state required to draw the first root frame. The remaining settings load after setContent. */
    fun initializeCritical(context: Context) {
        val app = context.applicationContext
        loadSplitScreenSettings(app)
        themeMode = runCatching {
            MeloXThemeMode.valueOf(MeloXSettingsPreferences.string(app, "theme_mode", MeloXThemeMode.System.name))
        }.getOrDefault(MeloXThemeMode.System)
        homeTabEnabled = MeloXSettingsPreferences.boolean(app, "tab_home", true)
        exploreTabEnabled = MeloXSettingsPreferences.boolean(app, "tab_explore", true)
        libraryTabEnabled = MeloXSettingsPreferences.boolean(app, "tab_library", true)
        podcastsTabPlacement = MeloXSettingsPreferences.boolean(app, "placement_podcasts_tab", false)
        downloadsTabPlacement = MeloXSettingsPreferences.boolean(app, "placement_downloads_tab", false)
        cloudTabPlacement = MeloXSettingsPreferences.boolean(app, "placement_cloud_tab", false)
        rememberLastTab = MeloXSettingsPreferences.boolean(app, "general_remember_tab", true)
        artworkTapLyrics = MeloXSettingsPreferences.boolean(app, "general_artwork_tap_lyrics", false)
        artworkSwipeTracks = MeloXSettingsPreferences.boolean(app, "general_artwork_swipe_tracks", false)
        disableAutomaticTabBarShrink = MeloXSettingsPreferences.boolean(app, "general_disable_auto_tabbar_shrink", false)
        tabOrder = MeloXSettingsPreferences.string(app, "tab_order", "Home,Explore,Library,Podcasts,Downloads,Cloud,Settings")
            .split(',').filter { it in setOf("Home", "Explore", "Library", "Podcasts", "Downloads", "Cloud", "Settings") }.distinct()
            .let { order -> (order + listOf("Home", "Explore", "Library", "Podcasts", "Downloads", "Cloud", "Settings")).distinct() }
        defaultTab = MeloXSettingsPreferences.string(app, "general_default_tab", "Home")
        rememberLibraryPage = MeloXSettingsPreferences.boolean(app, "library_remember_page", true)
        defaultLibraryPage = MeloXSettingsPreferences.string(app, "library_default_page", "Songs")
        clipboardLinksEnabled = MeloXSettingsPreferences.boolean(app, "general_clipboard_links", false)
        systemFontScope = MeloXFontPolicy.normalize(
            MeloXSettingsPreferences.string(app, "system_font_scope", MeloXFontPolicy.DEFAULT_SCOPE),
        )
    }

    fun initialize(context: Context, force: Boolean = false) {
        if (initialized && !force) return
        initialized = true
        val app = context.applicationContext
        loadSplitScreenSettings(app)
        performanceOverlayEnabled = MeloXSettingsPreferences.boolean(app, "developer_performance_overlay", false)
        themeMode = runCatching {
            MeloXThemeMode.valueOf(MeloXSettingsPreferences.string(app, "theme_mode", MeloXThemeMode.System.name))
        }.getOrDefault(MeloXThemeMode.System)
        // Default-appearance migration: Sonify is the new-install default, but
        // an existing install that never chose an appearance was on the classic
        // MeloX look; silently flipping it is a surprise. Pin existing installs
        // (any prior settings present) to MeloX once; fresh installs get Sonify.
        if (!MeloXSettingsPreferences.contains(app, "page_appearance")) {
            val existingInstall = MeloXSettingsPreferences.hasAnySettings(app)
            MeloXSettingsPreferences.setString(
                app, "page_appearance",
                if (existingInstall) MeloXPageAppearance.MeloX.name else MeloXPageAppearance.Sonify.name,
            )
        }
        pageAppearance = runCatching {
            MeloXPageAppearance.valueOf(MeloXSettingsPreferences.string(app, "page_appearance", MeloXPageAppearance.Sonify.name))
        }.getOrDefault(MeloXPageAppearance.Sonify)
        podcastsEnabled = MeloXSettingsPreferences.boolean(app, "feature_podcasts", true)
        listeningHistoryEnabled = MeloXSettingsPreferences.boolean(app, "feature_history", true)
        downloadsEnabled = MeloXSettingsPreferences.boolean(app, "feature_downloads", true)
        cloudMusicEnabled = MeloXSettingsPreferences.boolean(app, "feature_cloud_music", true)
        podcastsHomePlacement = MeloXSettingsPreferences.boolean(app, "placement_podcasts_home", true)
        podcastsTabPlacement = MeloXSettingsPreferences.boolean(app, "placement_podcasts_tab", false)
        podcastsLibraryPlacement = MeloXSettingsPreferences.boolean(app, "placement_podcasts_library", true)
        downloadsHomePlacement = MeloXSettingsPreferences.boolean(app, "placement_downloads_home", false)
        downloadsTabPlacement = MeloXSettingsPreferences.boolean(app, "placement_downloads_tab", false)
        downloadsLibraryPlacement = MeloXSettingsPreferences.boolean(app, "placement_downloads_library", true)
        cloudHomePlacement = MeloXSettingsPreferences.boolean(app, "placement_cloud_home", false)
        cloudTabPlacement = MeloXSettingsPreferences.boolean(app, "placement_cloud_tab", false)
        cloudLibraryPlacement = MeloXSettingsPreferences.boolean(app, "placement_cloud_library", true)
        val legacyFlowingBackdropEnabled = MeloXSettingsPreferences.boolean(app, "player_flowing_backdrop", true)
        playerBackgroundMode = MeloXSettingsPreferences.string(app, "player_background_mode", "")
            .takeIf { it.isNotBlank() }
            ?.let { value -> runCatching { MeloXPlayerBackgroundMode.valueOf(value) }.getOrNull() }
            ?: if (legacyFlowingBackdropEnabled) {
                MeloXPlayerBackgroundMode.FlowingLight
            } else {
                MeloXPlayerBackgroundMode.BlurredArtwork
            }
        flowingLightSpeed = MeloXSettingsPreferences.float(app, "player_flowing_speed", 1f).coerceIn(.25f, 2f)
        flowingLightSaturation = MeloXSettingsPreferences.float(app, "player_flowing_saturation", 1f).coerceIn(0f, 2f)
        flowingLightBrightness = MeloXSettingsPreferences.float(app, "player_flowing_brightness", 1f).coerceIn(.4f, 1.6f)
        flowingLightMixBoostEnabled = MeloXSettingsPreferences.boolean(app, "player_flowing_mix_boost", false)
        customBackgroundPath = MeloXSettingsPreferences.string(app, "player_custom_background_path", "")
            .takeIf { it.isNotBlank() && java.io.File(it).isFile }
        // Interrupted imports can leave orphan files behind; neither of them is
        // referenced by preferences anymore, so clean them once at startup.
        runCatching { MeloXCustomBackgroundStore.prune(app, customBackgroundPath) }
        playerShell = runCatching {
            MeloXPlayerShell.valueOf(MeloXSettingsPreferences.string(app, "player_shell", MeloXPlayerShell.AppleMusic.name))
        }.getOrDefault(MeloXPlayerShell.AppleMusic)
        artworkMotionEnabled = MeloXSettingsPreferences.boolean(app, "player_artwork_motion", true)
        reduceMotion = MeloXSettingsPreferences.boolean(app, "reduce_motion", false)
        // 鈿犫殸 2026-10-29锛?*姝ｅ紡榛樿 = 460**锛堟。浣嶈〃閲嶅垝涓?270/360/460/600/780锛?
        //   460 灞呬腑涓恒€屾爣鍑嗐€嶆。锛?60 鏄?2026-10-06~10-29 鐨勬寮忛粯璁わ紝
        //   240 鍒欐槸 2026-10-03~10-06 鐨勬祴璇曟湡鍙ｅ緞锛夈€?
        // 鈿犫殸鈿?榛樿鍊艰縼绉伙紙v1 鐨?360鈫?40銆乿2 鐨?240鈫?60銆乿3 鐨?360鈫?60锛?*閮戒笉鍦ㄨ繖閲屽仛** 鈥斺€?
        //   鏈嚱鏁板彧琚?`MeloXSettingsRuntime` 璇伙紝鑰岃缃〉璧?
        //   `MeloXSettingsPreferences.playerTransitionDurationMs(...)`锛?
        //   涓ゆ潯璺緞涓嶅悓婧?鈬?杩佺Щ鏀捐繖閲屼細瀵艰嚧銆屾樉绀?/ 瀹為檯銆嶄笉涓€鑷淬€?
        //   缁熶竴璧?[playerTransitionDurationMs]锛堣 + 杩佺Щ + 鍐欏洖鍚屼竴澶勶級銆?
        // 鈿犫殸鈿?蹇呴』甯?`MeloXSettingsPreferences.` 鍓嶇紑锛氭湰鍑芥暟鍦?`MeloXSettingsRuntime`
        //   鍐呴儴锛岃€?`MeloXSettingsRuntime` 涔熸湁鍚屽悕灞炴€?`playerTransitionDurationMs`
        //   鈬?瑁稿啓浼氳瑙ｆ瀽鎴?*灞炴€ц嚜璧嬪€?*锛岀紪璇戞姤 `Unresolved reference`銆?
        playerTransitionDurationMs =
            MeloXSettingsPreferences.playerTransitionDurationMs(app)
        playerBackgroundIsolationEnabled = MeloXSettingsPreferences.boolean(app, "player_background_isolation", true)
        frostedGlassEnabled = MeloXSettingsPreferences.boolean(app, "player_frosted_glass", false)
        bottomBarLockDarkInDarkMode = MeloXSettingsPreferences.boolean(app, "bottom_bar_lock_dark_in_dark_mode", true)
        keepScreenOn = MeloXSettingsPreferences.boolean(app, "player_keep_screen_on", false)
        screenAwakeMode = runCatching {
            MeloXScreenAwakeMode.valueOf(
                MeloXSettingsPreferences.string(
                    app,
                    "player_screen_awake_mode",
                    if (keepScreenOn) MeloXScreenAwakeMode.Player.name else MeloXScreenAwakeMode.Disabled.name,
                ),
            )
        }.getOrDefault(MeloXScreenAwakeMode.Disabled)
        immersivePlaybackEnabled = MeloXSettingsPreferences.boolean(app, "immersive_playback", false)
        showPlayerQualityTip = MeloXSettingsPreferences.boolean(app, "player_show_quality_tip", true)
        systemFontScope = MeloXFontPolicy.normalize(
            MeloXSettingsPreferences.string(app, "system_font_scope", MeloXFontPolicy.DEFAULT_SCOPE),
        )
        smartQueueEnabled = MeloXPlaybackModePreferences.smartQueue(app)
        transitionUiEnabled = MeloXSettingsPreferences.boolean(app, "transition_ui_enabled", false)
        playlistSearchBarHidden = MeloXSettingsPreferences.boolean(app, "library_playlist_search_hidden", false)
        // Default ON (playlists showed artwork before this toggle existed);
        // persist the migrated value so the settings toggle agrees.
        if (!MeloXSettingsPreferences.contains(app, "library_playlist_show_artwork")) {
            MeloXSettingsPreferences.setBoolean(app, "library_playlist_show_artwork", true)
        }
        playlistShowArtwork = MeloXSettingsPreferences.boolean(app, "library_playlist_show_artwork", true)
        showLyricTranslation = MeloXSettingsPreferences.boolean(app, "lyrics_translation", true)
        automaticLyricSelectionEnabled = MeloXSettingsPreferences.boolean(app, "lyrics_auto_select", true)
        lyricStrongBindingEnabled = MeloXSettingsPreferences.boolean(app, "experimental_lyric_strong_binding", false)
        showLyricRomanization = MeloXSettingsPreferences.boolean(app, "lyrics_romanization", false)
        lyricWordByWordEnabled = MeloXSettingsPreferences.boolean(app, "lyrics_word_by_word", true)
        lyricPseudoTimingEnabled = MeloXSettingsPreferences.boolean(app, "lyrics_pseudo_timing", false)
        qqBracketBackingVocals = MeloXSettingsPreferences.boolean(app, "lyrics_qq_bracket_backing", false)
        lyricTapSeekEnabled = MeloXSettingsPreferences.boolean(app, "lyrics_tap_seek", true)
        lyricLongPressShareEnabled = MeloXSettingsPreferences.boolean(app, "lyrics_long_press_share", true)
        lyricInterludeCountdownEnabled = MeloXSettingsPreferences.boolean(app, "lyrics_interlude_countdown", true)
        lyricAutoFollowEnabled = MeloXSettingsPreferences.boolean(app, "lyrics_auto_follow", true)
        lyricReduceMotion = MeloXSettingsPreferences.boolean(app, "lyrics_reduce_motion", false)
        lyricAdvanceMs = MeloXSettingsPreferences.int(app, "lyrics_advance_ms", 0).coerceIn(-5_000, 5_000)
        lyricAdvanceAppliesToWordByWord = MeloXSettingsPreferences.boolean(app, "lyrics_advance_word_by_word", false)
        lyricLanguage = MeloXSettingsPreferences.string(app, "lyric_language", "system")
        lyricRefreshRate = MeloXSettingsPreferences.int(app, "lyrics_refresh_rate", 60)
            .takeIf { it in setOf(30, 60, 90, 120) } ?: 60
        lyricBackgroundFrameRate = MeloXSettingsPreferences.int(app, "lyrics_background_frame_rate", 60)
            .takeIf { it in setOf(15, 24, 30, 45, 60) } ?: 60
        lyricRenderingQuality = runCatching {
            MeloXLyricsRenderingQuality.valueOf(
                MeloXSettingsPreferences.string(
                    app,
                    "lyrics_rendering_quality",
                    MeloXLyricsRenderingQuality.High.name,
                ),
            )
        }.getOrDefault(MeloXLyricsRenderingQuality.High)
        lyricRomanizationDisplayMode = annotationMode(app, "lyrics_romanization_display_mode", MeloXLyricAnnotationDisplayMode.FocusedLine)
        lyricTranslationDisplayMode = annotationMode(app, "lyrics_translation_display_mode", MeloXLyricAnnotationDisplayMode.AllLines)
        lyricFollowDelayMs = MeloXSettingsPreferences.int(app, "lyrics_follow_delay_ms", 3_000).coerceIn(1_000, 8_000)
        lyricFontScale = MeloXSettingsPreferences.float(app, "lyrics_font_scale", 1f).coerceIn(.8f, 1.25f)
        lyricFocusPosition = MeloXSettingsPreferences.float(app, "lyrics_focus_position", .25f).coerceIn(.05f, .8f)
        lyricFontWeight = runCatching {
            MeloXLyricsFontWeight.valueOf(MeloXSettingsPreferences.string(app, "lyrics_font_weight", MeloXLyricsFontWeight.Heavy.name))
        }.getOrDefault(MeloXLyricsFontWeight.Heavy)
        lyricLiftMode = runCatching {
            MeloXLyricsGroupingMode.valueOf(MeloXSettingsPreferences.string(app, "lyrics_lift_mode", MeloXLyricsGroupingMode.Character.name))
        }.getOrDefault(MeloXLyricsGroupingMode.Character)
        lyricLongToneDetectionMode = runCatching {
            MeloXLyricsGroupingMode.valueOf(MeloXSettingsPreferences.string(app, "lyrics_long_tone_detection", MeloXLyricsGroupingMode.Character.name))
        }.getOrDefault(MeloXLyricsGroupingMode.Character)
        lyricGlowLongTonesOnly = MeloXSettingsPreferences.boolean(app, "lyrics_glow_long_tones_only", true)
        lyricLongToneThresholdMs = MeloXSettingsPreferences.int(app, "lyrics_long_tone_threshold_ms", 950).coerceIn(300, 1_500)
        lyricSpacingScale = MeloXSettingsPreferences.float(app, "lyrics_spacing_scale", 1f).coerceIn(.7f, 1.5f)
        lyricBlurStrength = MeloXSettingsPreferences.float(app, "lyrics_blur_strength", 1f).coerceIn(0f, 1.5f)
        lyricDistanceBlurScale = MeloXSettingsPreferences.float(app, "lyrics_distance_blur_scale", 1.05f).coerceIn(0f, 1.5f)
        lyricHiddenInterfaceBlurScale = MeloXSettingsPreferences.float(app, "lyrics_hidden_blur_scale", .85f).coerceIn(0f, 1.5f)
        lyricDimAmount = MeloXSettingsPreferences.float(app, "lyrics_dim_amount", 1f).coerceIn(0f, 1f)
        lyricFocusScale = MeloXSettingsPreferences.float(app, "lyrics_focus_scale", 1.02f).coerceIn(1f, 1.08f)
        lyricInactiveOpacity = MeloXSettingsPreferences.float(app, "lyrics_inactive_opacity", .42f).coerceIn(.15f, .65f)
        lyricGlowStrength = MeloXSettingsPreferences.float(app, "lyrics_glow_strength", 1f).coerceIn(0f, 1.5f)
        lyricGlowEnabled = MeloXSettingsPreferences.boolean(app, "lyrics_glow_enabled", true)
        lyricLongToneStrength = MeloXSettingsPreferences.float(app, "lyrics_long_tone_strength", 1f).coerceIn(0f, 1.5f)
        lyricWordBounceEnabled = MeloXSettingsPreferences.boolean(app, "lyrics_word_bounce_enabled", false)
        lyricHighlightGradientWidth = MeloXSettingsPreferences.float(app, "lyrics_highlight_gradient_width", .7f).coerceIn(.4f, 3f)
        lyricHighlightGradientReduction = MeloXSettingsPreferences.float(app, "lyrics_highlight_gradient_reduction", .65f).coerceIn(0f, 1f)
        lyricRomanizationFontScale = MeloXSettingsPreferences.float(app, "lyrics_romanization_font_scale", .65f).coerceIn(.5f, .8f)
        lyricRomanizationOpacity = MeloXSettingsPreferences.float(app, "lyrics_romanization_opacity", .9f).coerceIn(.4f, .9f)
        lyricTranslationFontScale = MeloXSettingsPreferences.float(app, "lyrics_translation_font_scale", .65f).coerceIn(.5f, .8f)
        lyricTranslationOpacity = MeloXSettingsPreferences.float(app, "lyrics_translation_opacity", .9f).coerceIn(.4f, .9f)
        lyricInterfaceAutoHideDelayMs = MeloXSettingsPreferences.int(app, "lyrics_interface_auto_hide_ms", 5_000).coerceIn(3_000, 15_000)
        lyricScrollHideThresholdDp = MeloXSettingsPreferences.int(app, "lyrics_scroll_hide_threshold_dp", 200).coerceIn(40, 240)
        lyricCascadeDelayMs = MeloXSettingsPreferences.float(app, "lyrics_cascade_delay_ms", 21f).coerceIn(0f, 100f)
        lyricCascadeDelayIncreaseMs = MeloXSettingsPreferences.float(app, "lyrics_cascade_delay_increase_ms", 5f).coerceIn(0f, 100f)
        lyricCascadeFollowingDelayMs = MeloXSettingsPreferences.float(app, "lyrics_cascade_following_delay_ms", 30f).coerceIn(0f, 200f)
        lyricCascadeCatchUpRatio = MeloXSettingsPreferences.float(app, "lyrics_cascade_catch_up_ratio", .97f).coerceIn(.5f, 1f)
        lyricCascadeChaseSpeedGradient = MeloXSettingsPreferences.float(app, "lyrics_cascade_chase_gradient", .70f).coerceIn(0f, 1f)
        lyricCascadeDurationMs = MeloXSettingsPreferences.float(app, "lyrics_cascade_duration_ms", 740f).coerceIn(200f, 1_200f)
        lyricSnapThresholdMs = MeloXSettingsPreferences.float(app, "lyrics_snap_threshold_ms", 260f).coerceIn(50f, 500f)
        lyricCascadeBounceEnabled = MeloXSettingsPreferences.boolean(app, "lyrics_cascade_bounce_enabled", true)
        lyricCascadeBounce = MeloXSettingsPreferences.float(app, "lyrics_cascade_bounce", .26f).coerceIn(0f, .8f)
        lyricCascadeBounceGradient = MeloXSettingsPreferences.float(app, "lyrics_cascade_bounce_gradient", .85f).coerceIn(0f, 1f)
        lyricScaleBounceEnabled = MeloXSettingsPreferences.boolean(app, "lyrics_scale_bounce_enabled", true)
        lyricScaleBounce = MeloXSettingsPreferences.float(app, "lyrics_scale_bounce", .32f).coerceIn(0f, .5f)
        lyricScaleBounceDurationMs = MeloXSettingsPreferences.int(app, "lyrics_scale_bounce_duration_ms", 580).coerceIn(150, 800)
        lyricFocusColorLeadMs = MeloXSettingsPreferences.int(app, "lyrics_focus_color_lead_ms", 0).coerceIn(-300, 300)
        lyricsStyle = runCatching {
            MeloXLyricsStyle.valueOf(MeloXSettingsPreferences.string(app, "lyrics_style", MeloXLyricsStyle.AppleMusic.name))
        }.getOrDefault(MeloXLyricsStyle.AppleMusic)
        textPVStyle = runCatching {
            MeloXTextPVStyle.valueOf(MeloXSettingsPreferences.string(app, "lyrics_text_pv_style", MeloXTextPVStyle.BlueBold.name))
        }.getOrDefault(MeloXTextPVStyle.BlueBold)
        textPVMotionIntensity = MeloXSettingsPreferences.float(app, "lyrics_text_pv_motion_intensity", 1f)
            .coerceIn(0f, 2f)
        textPVAnimationSpeed = MeloXSettingsPreferences.float(
            app,
            "lyrics_text_pv_animation_speed",
            textPVStyle.referenceAnimationSpeed,
        ).coerceIn(0f, 4f)
        skylineEnabled = MeloXSettingsPreferences.boolean(app, "lyrics_skyline_enabled", true)
        skylineShowSongInfo = MeloXSettingsPreferences.boolean(app, "lyrics_skyline_song_info", true)
        skylineKeepsScreenAwake = MeloXSettingsPreferences.boolean(app, "lyrics_skyline_keep_awake", true)
        skylineAmbientLines = MeloXSettingsPreferences.int(app, "lyrics_skyline_ambient_lines", 2).coerceIn(0, 4)
        skylineCurrentFontSize = MeloXSettingsPreferences.float(app, "lyrics_skyline_current_font_size", 54f).coerceIn(36f, 84f)
        skylineCurrentMaximumScale = MeloXSettingsPreferences.float(app, "lyrics_skyline_current_max_scale", 1.1f).coerceIn(1f, 1.2f)
        skylineNextFontSize = MeloXSettingsPreferences.float(app, "lyrics_skyline_next_font_size", 24f).coerceIn(14f, 44f)
        skylineCurrentSpacing = MeloXSettingsPreferences.float(app, "lyrics_skyline_current_spacing", 14f).coerceIn(4f, 36f)
        skylineCurrentWidth = MeloXSettingsPreferences.float(app, "lyrics_skyline_current_width", .64f).coerceIn(.4f, .82f)
        skylineNextOpacity = MeloXSettingsPreferences.float(app, "lyrics_skyline_next_opacity", .48f).coerceIn(.2f, .8f)
        skylineAmbientFontSize = MeloXSettingsPreferences.float(app, "lyrics_skyline_ambient_font_size", 44f).coerceIn(24f, 72f)
        skylineAmbientMaximumCharacters = MeloXSettingsPreferences.int(app, "lyrics_skyline_ambient_max_characters", 4).coerceIn(1, 4)
        skylineAmbientMaximumVisibleTexts = MeloXSettingsPreferences.int(app, "lyrics_skyline_ambient_max_visible", 16).coerceIn(4, 24)
        skylineAmbientOpacity = MeloXSettingsPreferences.float(app, "lyrics_skyline_ambient_opacity", 1f).coerceIn(.4f, 1.8f)
        skylineAmbientBlur = MeloXSettingsPreferences.float(app, "lyrics_skyline_ambient_blur", 1f).coerceIn(0f, 2f)
        skylineAmbientMaximumTilt = MeloXSettingsPreferences.float(app, "lyrics_skyline_ambient_max_tilt", 8f).coerceIn(0f, 20f)
        skylineAmbientDrift = MeloXSettingsPreferences.float(app, "lyrics_skyline_ambient_drift", 1f).coerceIn(0f, 2f)
        systemLyricsEnabled = MeloXSettingsPreferences.boolean(app, "system_lyrics_enabled", false)
        lyricNotificationsEnabled = MeloXSettingsPreferences.boolean(app, "lyrics_notifications_enabled", false)
        systemLyricTitleMode = runCatching {
            MeloXSystemLyricTitleMode.valueOf(
                MeloXSettingsPreferences.string(app, "system_lyrics_title_mode", MeloXSystemLyricTitleMode.LyricFirst.name),
            )
        }.getOrDefault(MeloXSystemLyricTitleMode.LyricFirst)
        lyricNotificationShowNextLine = MeloXSettingsPreferences.boolean(app, "lyrics_notification_next_line", false)
        lyricNotificationShowProgress = MeloXSettingsPreferences.boolean(app, "lyrics_notification_progress", true)
        lyricNotificationShowArtwork = MeloXSettingsPreferences.boolean(app, "lyrics_notification_artwork", true)
        lyricNotificationBackgroundOnly = MeloXSettingsPreferences.boolean(app, "lyrics_notification_background_only", false)
        lyricNotificationDismissWhenPaused = MeloXSettingsPreferences.boolean(app, "lyrics_notification_dismiss_paused", true)
        lyricNotificationTitleTemplate = MeloXSettingsPreferences.string(app, "lyrics_notification_title_template", "{lyric}")
        lyricNotificationSubtitleTemplate = MeloXSettingsPreferences.string(app, "lyrics_notification_subtitle_template", "{song} · {artist}")
        lyricNotificationFallback = MeloXSettingsPreferences.string(app, "lyrics_notification_fallback", "{song} · {artist}")
        floatingLyricsEnabled = MeloXSettingsPreferences.boolean(app, "floating_lyrics_enabled", false)
        floatingSecondaryMode = runCatching {
            MeloXSecondaryLyricMode.valueOf(
                MeloXSettingsPreferences.string(app, "floating_lyrics_secondary_mode", MeloXSecondaryLyricMode.Auto.name),
            )
        }.getOrDefault(MeloXSecondaryLyricMode.Auto)
        floatingFontSizeSp = MeloXSettingsPreferences.int(app, "floating_lyrics_font_size", 18).coerceIn(14, 28)
        floatingHighContrast = MeloXSettingsPreferences.boolean(app, "floating_lyrics_high_contrast", true)
        autoSyncWordLyricsEnabled = MeloXSettingsPreferences.boolean(app, "autosync_word_lyrics_enabled", false)
        homeTabEnabled = MeloXSettingsPreferences.boolean(app, "tab_home", true)
        homeQuickActionsEnabled = MeloXSettingsPreferences.boolean(app, "home_quick_actions", true)
        homePlaylistsEnabled = MeloXSettingsPreferences.boolean(app, "home_playlists", true)
        homeNewSongsEnabled = MeloXSettingsPreferences.boolean(app, "home_new_songs", true)
        homeSectionOrder = MeloXSettingsPreferences.string(app, "home_section_order", "QuickActions,Playlists,NewSongs")
            .split(',').filter { it in setOf("QuickActions", "Playlists", "NewSongs") }.distinct()
            .let { order -> (order + listOf("QuickActions", "Playlists", "NewSongs")).distinct() }
        exploreTabEnabled = MeloXSettingsPreferences.boolean(app, "tab_explore", true)
        libraryTabEnabled = MeloXSettingsPreferences.boolean(app, "tab_library", true)
        rememberLastTab = MeloXSettingsPreferences.boolean(app, "general_remember_tab", true)
        artworkTapLyrics = MeloXSettingsPreferences.boolean(app, "general_artwork_tap_lyrics", false)
        artworkSwipeTracks = MeloXSettingsPreferences.boolean(app, "general_artwork_swipe_tracks", false)
        disableAutomaticTabBarShrink = MeloXSettingsPreferences.boolean(app, "general_disable_auto_tabbar_shrink", false)
        tabOrder = MeloXSettingsPreferences.string(app, "tab_order", "Home,Explore,Library,Podcasts,Downloads,Cloud,Settings")
            .split(',').filter { it in setOf("Home", "Explore", "Library", "Podcasts", "Downloads", "Cloud", "Settings") }.distinct()
            .let { order -> (order + listOf("Home", "Explore", "Library", "Podcasts", "Downloads", "Cloud", "Settings")).distinct() }
        defaultTab = MeloXSettingsPreferences.string(app, "general_default_tab", "Home")
        rememberLibraryPage = MeloXSettingsPreferences.boolean(app, "library_remember_page", true)
        defaultLibraryPage = MeloXSettingsPreferences.string(app, "library_default_page", "Songs")
        downloadLyricsEnabled = MeloXSettingsPreferences.boolean(app, "download_lyrics", true)
        musicArea = MeloXSettingsPreferences.string(app, "music_area", "全部")
            .let { if (it == "鍏ㄩ儴") "全部" else it }
        showPlaylistPlayCount = MeloXSettingsPreferences.boolean(app, "content_playlist_play_count", true)
        showHighQualityPlaylists = MeloXSettingsPreferences.boolean(app, "content_high_quality_playlist", true)
        clipboardLinksEnabled = MeloXSettingsPreferences.boolean(app, "general_clipboard_links", false)
        hapticFeedbackEnabled = MeloXSettingsPreferences.boolean(app, "general_haptic_feedback", true)
        swipeFullAction = runCatching {
            MeloXSwipeFullAction.valueOf(
                MeloXSettingsPreferences.string(app, "general_swipe_full_action", MeloXSwipeFullAction.PlayNext.name),
            )
        }.getOrDefault(MeloXSwipeFullAction.PlayNext)
        previousRestartsAfterFiveSeconds = MeloXSettingsPreferences.boolean(app, "playback_previous_restarts", true)
        startsHeartModeOnLaunch = MeloXSettingsPreferences.boolean(app, "playback_heart_mode_on_launch", false)
        volumeControlMode = runCatching {
            MeloXVolumeControlMode.valueOf(MeloXSettingsPreferences.string(app, "playback_volume_mode", MeloXVolumeControlMode.System.name))
        }.getOrDefault(MeloXVolumeControlMode.System)
        showVolumeSlider = MeloXSettingsPreferences.boolean(app, "playback_show_volume_slider", true)
    }

    private fun annotationMode(
        context: Context,
        key: String,
        default: MeloXLyricAnnotationDisplayMode,
    ): MeloXLyricAnnotationDisplayMode = runCatching {
        MeloXLyricAnnotationDisplayMode.valueOf(
            MeloXSettingsPreferences.string(context, key, default.name),
        )
    }.getOrDefault(default)
}

object MeloXSettingsPreferences {
    private const val NAME = "melox_app_settings"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun initialize(context: Context) = MeloXSettingsRuntime.initialize(context)

    fun initializeCritical(context: Context) = MeloXSettingsRuntime.initializeCritical(context)

    fun boolean(context: Context, key: String, default: Boolean = false): Boolean =
        prefs(context).getBoolean(key, default)

    fun contains(context: Context, key: String): Boolean = prefs(context).contains(key)

    /** True when this install already has any persisted settings (not fresh). */
    fun hasAnySettings(context: Context): Boolean = prefs(context).all.isNotEmpty()

    fun string(context: Context, key: String, default: String = ""): String =
        prefs(context).getString(key, default) ?: default

    fun int(context: Context, key: String, default: Int = 0): Int =
        prefs(context).getInt(key, default)

    /**
     * 璇诲彇 `player_transition_duration_ms`锛屽苟鍋?*涓€娆℃€?*鐨勬棫榛樿杩佺Щ銆?
     *
     * ### 鈿犫殸 杩佺Щ鍙诧紙涓夋**鏂瑰悜鐩稿弽**锛屽埆鎼炴贩锛?
     * 路 **v1**锛?026-10-03锛?*宸插簾寮?*锛夛細榛樿 `360 鈫?240`锛屼竴娆℃€ф爣璁伴敭
     *   `..._migrated_v1`銆傚綋鏃跺彛寰勬槸銆屽榻?Apple Music 鍙傝€?~200ms銆嶃€?
     * 路 **v2**锛?026-10-06锛?*宸插簾寮?*锛夛細纭 **240 鍙槸娴嬭瘯鏈熷彛寰?*锛屾寮忛粯璁ゅ洖鍒?**360**
     *   鈫?鎶婅€佽澶囬噷娈嬬暀鐨?240 绾犳鍥?360锛屾爣璁伴敭 `..._migrated_v2`銆?
     * 路 **v3**锛?026-10-29锛?*褰撳墠**锛夛細鐢ㄦ埛鎷嶆澘銆屼互**鏈€鏂扮増**鐨?**460ms** 涓?*涓棿鏍囧噯鍊?*锛?
     *   閲嶆柊鍒掑垎浜斾釜妗ｄ綅銆嶁噿 妗ｄ綅琛ㄩ噸鍒掍负 `270/360/460/600/780`锛?60 灞呬腑锛夛紝
     *   姝ｅ紡榛樿 `360 鈫?460`锛屾爣璁伴敭 `..._migrated_v3`銆?
     *   鈿犫殸 **蹇呴』鐢ㄦ柊閿?*锛氳€佽澶囩殑 v1 / v2 鏍囪閮藉凡鏄?`true`锛屽鐢ㄦ棫閿細璁╃籂姝?*姘镐笉鎵ц**
     *     锛堟鏄€屾敼浜嗛粯璁ゅ€间絾璁惧涓婃病鍙樸€嶇殑缁忓吀鍧戯級銆?
     *
     * 鈿犫殸鈿?涓轰粈涔堣縼绉诲繀椤昏惤鍦?*杩欎釜琚袱杈瑰叡鐢ㄧ殑璇诲彇鍑芥暟**涓婏細
     *   璁剧疆椤甸偅椤硅蛋 `selectedProvider = { playerTransitionDurationMs(context) }`
     *   锛堣 `SettingsScreen` 鐨勩€屾挱鏀惧櫒灞曞紑/鏀跺洖鏃堕暱銆嶏級锛岃€岃繍琛屾椂
     *   `MeloXSettingsRuntime.load()` 涔熻皟鏈嚱鏁?鈬?鍙湁鍦ㄨ繖閲岃縼绉伙紝
     *   銆?*鏄剧ず == 瀹為檯**銆嶆墠鎴愮珛銆傚彧鍦?`load()` 閲岃縼 鈬?璁剧疆椤典粛鏄剧ず鏃у€?
     *   锛堝巻鍙叉姤闅滃師鏂囷細銆?*涓嶈瀹為檯鍙橈紝璁剧疆鏄剧ず娌″彉**銆嶏級銆?
     *
     * 鈿?v3 杩佺Щ鏄?*鏃犳潯浠跺綊涓€涓?460**锛堜笉鏄€屽彧鎶婃煇涓棫鍊兼敼鎴?460銆嶏級锛氱敤鎴疯鐨勬槸
     *   銆岄粯璁ゅ€?*鍜岃缃樉绀?*閮藉洖鍒?460銆嶏紝鑰屾寔涔呭寲鍊间細鐩栦綇榛樿鍊硷紝璁惧涓婅繕鍙兘娈嬬暀
     *   鏃ф。浣嶈〃閲岀殑 `240/300/360/600` 鈬?鍙湁鏃犳潯浠跺綊涓€鎵嶈兘璁╄缃〉**绔嬪埢**鏄剧ず 460銆?
     *   **鍙仛涓€娆?*锛屼箣鍚?`270/360/460/600/780` 浜旀。鍏ㄩ儴鑷敱鍙皟銆佹甯告寔涔呭寲銆?
     *
     * 鈿犫殸 **杩斿洖鍊间竴寰嬪惛闄勫埌鍚堟硶妗ｄ綅**锛坄snapToNearest`锛夛細涓嬫媺妗嗘寜**鍊?*鍖归厤閫変腑椤癸紝
     *   鍊间笉鍦ㄦ。浣嶉泦鍚堥噷 鈬?閫変腑椤瑰尮閰嶄笉鍒?鈬?**鏄剧ず绌虹櫧**銆傛墍浠ヨ€佽澶囨畫鐣欑殑
     *   `240/300/600` 蹇呴』鍏堝惛闄勬垚 `270/360/600` 涔嬩竴鍐嶈繑鍥炪€?
     */
    fun playerTransitionDurationMs(context: Context): Int {
        val store = prefs(context)
        val migrated = store.getBoolean(KEY_PLAYER_TRANSITION_DURATION_MIGRATED_V3, false)
        if (!migrated) {
            // 鈿犫殸 2026-10-29锛堢敤鎴峰彛寰勶細銆屼互**鏈€鏂扮増**鐨?**460ms** 涓?*涓棿鏍囧噯鍊?*锛?
            //   閲嶆柊鍒掑垎浜斾釜妗ｄ綅銆嶏級锛?
            //   杩欐槸**妗ｄ綅琛ㄩ噸鍒?*锛堜笉鍙槸榛樿鍊肩籂姝ｏ級锛屾墍浠ヨ繖閲?*鏃犳潯浠?*褰掍竴鍒?
            //   鏂伴粯璁ゆ。 460锛? `MeloXPlayerTransitionDurationTier.Default.millis`锛夛紝
            //   鑰屼笉鏄€屽彧鎶婃煇涓棫鍊兼敼鎴?460銆嶁€斺€?
            //   路 鐢ㄦ埛瑕佺殑鏄€?*璁剧疆鏄剧ず**涔熺珛鍒绘槸 460銆嶏紝鍙敼榛樿鍊?/ 鍙寫鏌愪釜鏃у€兼敼
            //     閮界洊涓嶄綇鎸佷箙鍖栧€硷紙璁惧涓婂彲鑳芥畫鐣欐棫妗ｄ綅琛ㄧ殑 240/300/360/600锛夛紱
            //   路 **鍙仛涓€娆?*锛坴3 鏍囪锛夛紝姝ゅ悗 270/360/460/600/780 浜旀。鍏ㄩ儴鑷敱鍙皟銆?
            //     姝ｅ父鎸佷箙鍖栵紝鐢ㄦ埛閫変粈涔堝氨鏄粈涔堛€?
            //   鈿?鏃犲瓨鍌ㄥ€肩殑鏂拌璁惧璧板悓涓€涓垎鏀?鈬?鍚屾牱寰楀埌 460锛堟寮忛粯璁わ級銆?
            val defaultMillis = MeloXPlayerTransitionDurationTier.Default.millis
            store.edit()
                .putInt(KEY_PLAYER_TRANSITION_DURATION_MS, defaultMillis)
                .putBoolean(KEY_PLAYER_TRANSITION_DURATION_MIGRATED_V3, true)
                .apply()
            return defaultMillis
        }
        val stored = store.getInt(
            KEY_PLAYER_TRANSITION_DURATION_MS,
            MeloXPlayerTransitionDurationTier.Default.millis,
        )
        // 鈿?鍏滃簳锛氭棫妗ｄ綅琛ㄧ殑 240/300 鍦ㄦ柊琛ㄩ噷**涓嶅瓨鍦?* 鈬?蹇呴』鍚搁檮锛屽惁鍒欒缃〉鏄剧ず绌虹櫧銆?
        return MeloXPlayerTransitionDurationTier.snapToNearest(stored)
    }

    const val KEY_PLAYER_TRANSITION_DURATION_MS = "player_transition_duration_ms"

    /**
     * v3 涓€娆℃€ф爣璁帮細銆屾。浣嶈〃閲嶅垝锛?40/300/360/460/600 鈫?270/360/460/600/780锛夈€?
     * 姝ｅ紡榛樿 `360 鈫?460`銆?
     *
     * 鈿?鐢?*鐙珛閿?*锛堜笉澶嶇敤 v1 / v2 鐨?`..._migrated_v1` / `_v2`锛夆€斺€?鑰佽澶囬偅浜涙爣璁?
     *   宸蹭负 true锛屽鐢ㄤ細瀵艰嚧绾犳姘镐笉鎵ц銆?
     * 鈿?涔熶笉鑳界敤銆屽€肩瓑浜庢煇涓棫妗ｅ氨绠楁病閫夎繃銆嶇殑鍒ゆ嵁鍗曠嫭鍋氾細閭ｄ細璁?*鐢ㄦ埛鎵嬪姩閫夌殑閭ｄ釜妗?*
     *   姣忔璇诲彇閮借鎷夊洖 460锛堣妗ｄ綅涓嶅彲鎸佷箙鍖栵級銆傛墍浠ョ収鏍峰彧鍦ㄩ璇绘椂鍋氫竴娆°€?
     */
    private const val KEY_PLAYER_TRANSITION_DURATION_MIGRATED_V3 =
        "player_transition_duration_ms__migrated_v3"

    fun float(context: Context, key: String, default: Float = 0f): Float =
        prefs(context).getFloat(key, default)

    fun number(context: Context, key: String, default: Float = 0f): Float =
        when (val value = prefs(context).all[key]) {
            is Float -> value
            is Int -> value.toFloat()
            is Long -> value.toFloat()
            is Double -> value.toFloat()
            else -> default
        }

    fun long(context: Context, key: String, default: Long = 0L): Long =
        prefs(context).getLong(key, default)

    fun setLong(context: Context, key: String, value: Long) {
        prefs(context).edit().putLong(key, value).apply()
    }

    fun setBoolean(context: Context, key: String, value: Boolean) {
        prefs(context).edit().putBoolean(key, value).apply()
        if (key == "lyrics_auto_select" && !value) {
            prefs(context).edit().putBoolean("experimental_lyric_strong_binding", false).apply()
            MeloXSettingsRuntime.lyricStrongBindingEnabled = false
            com.lladlam.melox.core.lyrics.LyricBindingStore.clear(context)
        }
        if (key == "experimental_lyric_strong_binding" && !value) {
            com.lladlam.melox.core.lyrics.LyricBindingStore.clear(context)
        }
        when (key) {
            "general_split_screen" -> MeloXSettingsRuntime.splitScreenEnabled = value
            "developer_performance_overlay" -> MeloXSettingsRuntime.performanceOverlayEnabled = value
            "feature_podcasts" -> MeloXSettingsRuntime.podcastsEnabled = value
            "feature_history" -> MeloXSettingsRuntime.listeningHistoryEnabled = value
            "feature_downloads" -> MeloXSettingsRuntime.downloadsEnabled = value
            "feature_cloud_music" -> MeloXSettingsRuntime.cloudMusicEnabled = value
            "placement_podcasts_home" -> MeloXSettingsRuntime.podcastsHomePlacement = value
            "placement_podcasts_tab" -> MeloXSettingsRuntime.podcastsTabPlacement = value
            "placement_podcasts_library" -> MeloXSettingsRuntime.podcastsLibraryPlacement = value
            "placement_downloads_home" -> MeloXSettingsRuntime.downloadsHomePlacement = value
            "placement_downloads_tab" -> MeloXSettingsRuntime.downloadsTabPlacement = value
            "placement_downloads_library" -> MeloXSettingsRuntime.downloadsLibraryPlacement = value
            "placement_cloud_home" -> MeloXSettingsRuntime.cloudHomePlacement = value
            "placement_cloud_tab" -> MeloXSettingsRuntime.cloudTabPlacement = value
            "placement_cloud_library" -> MeloXSettingsRuntime.cloudLibraryPlacement = value
            "player_artwork_motion" -> MeloXSettingsRuntime.artworkMotionEnabled = value
            "player_flowing_mix_boost" -> MeloXSettingsRuntime.flowingLightMixBoostEnabled = value
            "reduce_motion" -> MeloXSettingsRuntime.reduceMotion = value
            "player_background_isolation" -> MeloXSettingsRuntime.playerBackgroundIsolationEnabled = value
            "player_frosted_glass" -> MeloXSettingsRuntime.frostedGlassEnabled = value
            "bottom_bar_lock_dark_in_dark_mode" -> MeloXSettingsRuntime.bottomBarLockDarkInDarkMode = value
            "player_keep_screen_on" -> MeloXSettingsRuntime.keepScreenOn = value
            "lyrics_translation" -> MeloXSettingsRuntime.showLyricTranslation = value
            "lyrics_auto_select" -> MeloXSettingsRuntime.automaticLyricSelectionEnabled = value
            "experimental_lyric_strong_binding" -> MeloXSettingsRuntime.lyricStrongBindingEnabled = value
            "lyrics_romanization" -> MeloXSettingsRuntime.showLyricRomanization = value
            "lyrics_word_by_word" -> MeloXSettingsRuntime.lyricWordByWordEnabled = value
            "lyrics_pseudo_timing" -> MeloXSettingsRuntime.lyricPseudoTimingEnabled = value
            "lyrics_qq_bracket_backing" -> MeloXSettingsRuntime.qqBracketBackingVocals = value
            "lyrics_tap_seek" -> MeloXSettingsRuntime.lyricTapSeekEnabled = value
            "lyrics_long_press_share" -> MeloXSettingsRuntime.lyricLongPressShareEnabled = value
            "lyrics_interlude_countdown" -> MeloXSettingsRuntime.lyricInterludeCountdownEnabled = value
            "lyrics_auto_follow" -> MeloXSettingsRuntime.lyricAutoFollowEnabled = value
            "lyrics_reduce_motion" -> MeloXSettingsRuntime.lyricReduceMotion = value
            "lyrics_glow_long_tones_only" -> MeloXSettingsRuntime.lyricGlowLongTonesOnly = value
            "lyrics_glow_enabled" -> MeloXSettingsRuntime.lyricGlowEnabled = value
            "lyrics_word_bounce_enabled" -> MeloXSettingsRuntime.lyricWordBounceEnabled = value
            "lyrics_cascade_bounce_enabled" -> MeloXSettingsRuntime.lyricCascadeBounceEnabled = value
            "lyrics_scale_bounce_enabled" -> MeloXSettingsRuntime.lyricScaleBounceEnabled = value
            "lyrics_advance_word_by_word" -> MeloXSettingsRuntime.lyricAdvanceAppliesToWordByWord = value
            "lyrics_skyline_enabled" -> MeloXSettingsRuntime.skylineEnabled = value
            "lyrics_skyline_song_info" -> MeloXSettingsRuntime.skylineShowSongInfo = value
            "lyrics_skyline_keep_awake" -> MeloXSettingsRuntime.skylineKeepsScreenAwake = value
            "system_lyrics_enabled" -> MeloXSettingsRuntime.systemLyricsEnabled = value
            "lyrics_notifications_enabled" -> MeloXSettingsRuntime.lyricNotificationsEnabled = value
            "lyrics_notification_next_line" -> MeloXSettingsRuntime.lyricNotificationShowNextLine = value
            "lyrics_notification_progress" -> MeloXSettingsRuntime.lyricNotificationShowProgress = value
            "lyrics_notification_artwork" -> MeloXSettingsRuntime.lyricNotificationShowArtwork = value
            "lyrics_notification_background_only" -> MeloXSettingsRuntime.lyricNotificationBackgroundOnly = value
            "lyrics_notification_dismiss_paused" -> MeloXSettingsRuntime.lyricNotificationDismissWhenPaused = value
            "floating_lyrics_enabled" -> MeloXSettingsRuntime.floatingLyricsEnabled = value
            "floating_lyrics_high_contrast" -> MeloXSettingsRuntime.floatingHighContrast = value
            "autosync_word_lyrics_enabled" -> MeloXSettingsRuntime.autoSyncWordLyricsEnabled = value
            "tab_home" -> MeloXSettingsRuntime.homeTabEnabled = value
            "home_quick_actions" -> MeloXSettingsRuntime.homeQuickActionsEnabled = value
            "home_playlists" -> MeloXSettingsRuntime.homePlaylistsEnabled = value
            "home_new_songs" -> MeloXSettingsRuntime.homeNewSongsEnabled = value
            "tab_explore" -> MeloXSettingsRuntime.exploreTabEnabled = value
            "tab_library" -> MeloXSettingsRuntime.libraryTabEnabled = value
            "general_remember_tab" -> MeloXSettingsRuntime.rememberLastTab = value
            "general_artwork_tap_lyrics" -> MeloXSettingsRuntime.artworkTapLyrics = value
            "general_artwork_swipe_tracks" -> MeloXSettingsRuntime.artworkSwipeTracks = value
            "general_disable_auto_tabbar_shrink" -> MeloXSettingsRuntime.disableAutomaticTabBarShrink = value
            "library_remember_page" -> MeloXSettingsRuntime.rememberLibraryPage = value
            "download_lyrics" -> MeloXSettingsRuntime.downloadLyricsEnabled = value
            "content_playlist_play_count" -> MeloXSettingsRuntime.showPlaylistPlayCount = value
            "content_high_quality_playlist" -> MeloXSettingsRuntime.showHighQualityPlaylists = value
            "general_clipboard_links" -> MeloXSettingsRuntime.clipboardLinksEnabled = value
            "general_haptic_feedback" -> MeloXSettingsRuntime.hapticFeedbackEnabled = value
            "playback_previous_restarts" -> MeloXSettingsRuntime.previousRestartsAfterFiveSeconds = value
            "playback_heart_mode_on_launch" -> MeloXSettingsRuntime.startsHeartModeOnLaunch = value
            "immersive_playback" -> MeloXSettingsRuntime.immersivePlaybackEnabled = value
            "player_show_quality_tip" -> MeloXSettingsRuntime.showPlayerQualityTip = value
            "playback_show_volume_slider" -> MeloXSettingsRuntime.showVolumeSlider = value
            "library_playlist_search_hidden" -> MeloXSettingsRuntime.playlistSearchBarHidden = value
            "library_playlist_show_artwork" -> MeloXSettingsRuntime.playlistShowArtwork = value

        }
    }

    fun setInt(context: Context, key: String, value: Int) {
        // 鈿?鏃堕暱妗ｄ綅锛氬啓鐩樺墠灏?*鍚搁檮鍒板悎娉曟。浣?*锛堣€岄潪鍐欏師鍊笺€佸彧鍦ㄨ繍琛屾椂鍚搁檮锛夆€斺€?
        //   鍚﹀垯銆屾寔涔呭寲鍊笺€嶄笌銆岃繍琛屾椂鍊笺€嶄細涓嶄竴鑷达紝涓嬩竴娆″喎鍚姩璇诲彇鏃跺張浼氳鍚搁檮
        //   锛堝€艰櫧鐒朵竴鏍凤紝浣嗗啓鐩樺€奸潪娉?鈬?璁剧疆椤典笅鎷夊尮閰嶄笉鍒?鈬?鏄剧ず绌虹櫧锛夈€?
        val effective = if (key == KEY_PLAYER_TRANSITION_DURATION_MS) {
            MeloXPlayerTransitionDurationTier.snapToNearest(value)
        } else {
            value
        }
        prefs(context).edit().putInt(key, effective).apply()
        when (key) {
            "lyrics_advance_ms" -> MeloXSettingsRuntime.lyricAdvanceMs = value.coerceIn(-5_000, 5_000)
            "lyrics_follow_delay_ms" -> MeloXSettingsRuntime.lyricFollowDelayMs = value.coerceIn(1_000, 8_000)
            "lyrics_refresh_rate" -> MeloXSettingsRuntime.lyricRefreshRate =
                value.takeIf { it in setOf(30, 60, 90, 120) } ?: 60
            "lyrics_background_frame_rate" -> MeloXSettingsRuntime.lyricBackgroundFrameRate =
                value.takeIf { it in setOf(15, 24, 30, 45, 60) } ?: 24
            // 鈿?鍐欑洏鍊煎凡鍦?`setInt` 鍏ュ彛**鍚搁檮鍒板悎娉曟。浣?*锛堣€岄潪 `coerceIn`锛夛細
            //   闈炴硶鍊?鈬?璁剧疆椤典笅鎷夊尮閰嶄笉鍒伴€変腑椤?鈬?鏄剧ず**绌虹櫧**銆?
            "player_transition_duration_ms" -> MeloXSettingsRuntime.playerTransitionDurationMs =
                effective
            "lyrics_long_tone_threshold_ms" -> MeloXSettingsRuntime.lyricLongToneThresholdMs = value.coerceIn(300, 1_500)
            "lyrics_interface_auto_hide_ms" -> MeloXSettingsRuntime.lyricInterfaceAutoHideDelayMs = value.coerceIn(3_000, 15_000)
            "lyrics_scroll_hide_threshold_dp" -> MeloXSettingsRuntime.lyricScrollHideThresholdDp = value.coerceIn(40, 240)
            "lyrics_scale_bounce_duration_ms" -> MeloXSettingsRuntime.lyricScaleBounceDurationMs = value.coerceIn(150, 800)
            "lyrics_focus_color_lead_ms" -> MeloXSettingsRuntime.lyricFocusColorLeadMs = value.coerceIn(-300, 300)
            "lyrics_skyline_ambient_lines" -> MeloXSettingsRuntime.skylineAmbientLines = value.coerceIn(0, 4)
            "lyrics_skyline_ambient_max_characters" -> MeloXSettingsRuntime.skylineAmbientMaximumCharacters = value.coerceIn(1, 4)
            "lyrics_skyline_ambient_max_visible" -> MeloXSettingsRuntime.skylineAmbientMaximumVisibleTexts = value.coerceIn(4, 24)
            "floating_lyrics_font_size" -> MeloXSettingsRuntime.floatingFontSizeSp = value.coerceIn(14, 28)
        }
    }

    fun setFloat(context: Context, key: String, value: Float) {
        prefs(context).edit().putFloat(key, value).apply()
        when (key) {
            "lyrics_font_scale" -> MeloXSettingsRuntime.lyricFontScale = value.coerceIn(.8f, 1.25f)
            "lyrics_focus_position" -> MeloXSettingsRuntime.lyricFocusPosition = value.coerceIn(.05f, .8f)
            "lyrics_spacing_scale" -> MeloXSettingsRuntime.lyricSpacingScale = value.coerceIn(.7f, 1.5f)
            "lyrics_blur_strength" -> MeloXSettingsRuntime.lyricBlurStrength = value.coerceIn(0f, 1.5f)
            "lyrics_distance_blur_scale" -> MeloXSettingsRuntime.lyricDistanceBlurScale = value.coerceIn(0f, 1.5f)
            "lyrics_hidden_blur_scale" -> MeloXSettingsRuntime.lyricHiddenInterfaceBlurScale = value.coerceIn(0f, 1.5f)
            "lyrics_dim_amount" -> MeloXSettingsRuntime.lyricDimAmount = value.coerceIn(0f, 1f)
            "lyrics_focus_scale" -> MeloXSettingsRuntime.lyricFocusScale = value.coerceIn(1f, 1.08f)
            "lyrics_inactive_opacity" -> MeloXSettingsRuntime.lyricInactiveOpacity = value.coerceIn(.15f, .65f)
            "lyrics_glow_strength" -> MeloXSettingsRuntime.lyricGlowStrength = value.coerceIn(0f, 1.5f)
            "lyrics_long_tone_strength" -> MeloXSettingsRuntime.lyricLongToneStrength = value.coerceIn(0f, 1.5f)
            "lyrics_highlight_gradient_width" -> MeloXSettingsRuntime.lyricHighlightGradientWidth = value.coerceIn(.4f, 3f)
            "lyrics_highlight_gradient_reduction" -> MeloXSettingsRuntime.lyricHighlightGradientReduction = value.coerceIn(0f, 1f)
            "lyrics_romanization_font_scale" -> MeloXSettingsRuntime.lyricRomanizationFontScale = value.coerceIn(.5f, .8f)
            "lyrics_romanization_opacity" -> MeloXSettingsRuntime.lyricRomanizationOpacity = value.coerceIn(.4f, .9f)
            "lyrics_translation_font_scale" -> MeloXSettingsRuntime.lyricTranslationFontScale = value.coerceIn(.5f, .8f)
            "lyrics_translation_opacity" -> MeloXSettingsRuntime.lyricTranslationOpacity = value.coerceIn(.4f, .9f)
            "lyrics_cascade_delay_ms" -> MeloXSettingsRuntime.lyricCascadeDelayMs = value.coerceIn(0f, 100f)
            "lyrics_cascade_delay_increase_ms" -> MeloXSettingsRuntime.lyricCascadeDelayIncreaseMs = value.coerceIn(0f, 100f)
            "lyrics_cascade_following_delay_ms" -> MeloXSettingsRuntime.lyricCascadeFollowingDelayMs = value.coerceIn(0f, 200f)
            "lyrics_cascade_catch_up_ratio" -> MeloXSettingsRuntime.lyricCascadeCatchUpRatio = value.coerceIn(.5f, 1f)
            "lyrics_cascade_chase_gradient" -> MeloXSettingsRuntime.lyricCascadeChaseSpeedGradient = value.coerceIn(0f, 1f)
            "lyrics_cascade_duration_ms" -> MeloXSettingsRuntime.lyricCascadeDurationMs = value.coerceIn(200f, 1_200f)
            "lyrics_snap_threshold_ms" -> MeloXSettingsRuntime.lyricSnapThresholdMs = value.coerceIn(50f, 500f)
            "lyrics_cascade_bounce" -> MeloXSettingsRuntime.lyricCascadeBounce = value.coerceIn(0f, .8f)
            "lyrics_cascade_bounce_gradient" -> MeloXSettingsRuntime.lyricCascadeBounceGradient = value.coerceIn(0f, 1f)
            "lyrics_scale_bounce" -> MeloXSettingsRuntime.lyricScaleBounce = value.coerceIn(0f, .5f)
            "lyrics_skyline_current_font_size" -> MeloXSettingsRuntime.skylineCurrentFontSize = value.coerceIn(36f, 84f)
            "lyrics_skyline_current_max_scale" -> MeloXSettingsRuntime.skylineCurrentMaximumScale = value.coerceIn(1f, 1.2f)
            "lyrics_skyline_next_font_size" -> MeloXSettingsRuntime.skylineNextFontSize = value.coerceIn(14f, 44f)
            "lyrics_skyline_current_spacing" -> MeloXSettingsRuntime.skylineCurrentSpacing = value.coerceIn(4f, 36f)
            "lyrics_skyline_current_width" -> MeloXSettingsRuntime.skylineCurrentWidth = value.coerceIn(.4f, .82f)
            "lyrics_skyline_next_opacity" -> MeloXSettingsRuntime.skylineNextOpacity = value.coerceIn(.2f, .8f)
            "lyrics_skyline_ambient_font_size" -> MeloXSettingsRuntime.skylineAmbientFontSize = value.coerceIn(24f, 72f)
            "lyrics_skyline_ambient_opacity" -> MeloXSettingsRuntime.skylineAmbientOpacity = value.coerceIn(.4f, 1.8f)
            "lyrics_skyline_ambient_blur" -> MeloXSettingsRuntime.skylineAmbientBlur = value.coerceIn(0f, 2f)
            "lyrics_skyline_ambient_max_tilt" -> MeloXSettingsRuntime.skylineAmbientMaximumTilt = value.coerceIn(0f, 20f)
            "lyrics_skyline_ambient_drift" -> MeloXSettingsRuntime.skylineAmbientDrift = value.coerceIn(0f, 2f)
            "lyrics_text_pv_motion_intensity" -> MeloXSettingsRuntime.textPVMotionIntensity = value.coerceIn(0f, 2f)
            "lyrics_text_pv_animation_speed" -> MeloXSettingsRuntime.textPVAnimationSpeed = value.coerceIn(0f, 4f)
            "player_flowing_speed" -> MeloXSettingsRuntime.flowingLightSpeed = value.coerceIn(.25f, 2f)
            "player_flowing_saturation" -> MeloXSettingsRuntime.flowingLightSaturation = value.coerceIn(0f, 2f)
            "player_flowing_brightness" -> MeloXSettingsRuntime.flowingLightBrightness = value.coerceIn(.4f, 1.6f)
        }
    }

    fun setString(context: Context, key: String, value: String) {
        prefs(context).edit().putString(key, value).apply()
        when (key) {
            "general_split_navigation_position" -> MeloXSettingsRuntime.splitNavigationPosition = MeloXSplitChromePosition.fromPreference(value)
            "general_split_mini_player_position" -> MeloXSettingsRuntime.splitMiniPlayerPosition = MeloXSplitChromePosition.fromPreference(value)
            "theme_mode" -> MeloXSettingsRuntime.themeMode = runCatching {
                MeloXThemeMode.valueOf(value)
            }.getOrDefault(MeloXThemeMode.System)
            "page_appearance" -> MeloXSettingsRuntime.pageAppearance = runCatching {
                MeloXPageAppearance.valueOf(value)
            }.getOrDefault(MeloXPageAppearance.Sonify)
            "music_area" -> MeloXSettingsRuntime.musicArea = value
            "tab_order" -> MeloXSettingsRuntime.tabOrder = value.split(',')
                .filter { it in setOf("Home", "Explore", "Library", "Podcasts", "Downloads", "Cloud", "Settings") }.distinct()
                .let { order -> (order + listOf("Home", "Explore", "Library", "Podcasts", "Downloads", "Cloud", "Settings")).distinct() }
            "home_section_order" -> MeloXSettingsRuntime.homeSectionOrder = value.split(',')
                .filter { it in setOf("QuickActions", "Playlists", "NewSongs") }.distinct()
                .let { order -> (order + listOf("QuickActions", "Playlists", "NewSongs")).distinct() }
            "general_default_tab" -> MeloXSettingsRuntime.defaultTab = value
            "system_font_scope" -> MeloXSettingsRuntime.systemFontScope = value
            "general_swipe_full_action" -> MeloXSettingsRuntime.swipeFullAction = runCatching {
                MeloXSwipeFullAction.valueOf(value)
            }.getOrDefault(MeloXSwipeFullAction.PlayNext)
            "library_default_page" -> MeloXSettingsRuntime.defaultLibraryPage = value
            "lyrics_romanization_display_mode" -> MeloXSettingsRuntime.lyricRomanizationDisplayMode = runCatching {
                MeloXLyricAnnotationDisplayMode.valueOf(value)
            }.getOrDefault(MeloXLyricAnnotationDisplayMode.FocusedLine)
            "lyrics_translation_display_mode" -> MeloXSettingsRuntime.lyricTranslationDisplayMode = runCatching {
                MeloXLyricAnnotationDisplayMode.valueOf(value)
            }.getOrDefault(MeloXLyricAnnotationDisplayMode.AllLines)
            "lyrics_rendering_quality" -> MeloXSettingsRuntime.lyricRenderingQuality = runCatching {
                MeloXLyricsRenderingQuality.valueOf(value)
            }.getOrDefault(MeloXLyricsRenderingQuality.High)
            "lyrics_style" -> MeloXSettingsRuntime.lyricsStyle = runCatching {
                MeloXLyricsStyle.valueOf(value)
            }.getOrDefault(MeloXLyricsStyle.AppleMusic)
            "lyric_language" -> MeloXSettingsRuntime.lyricLanguage = value
            "player_background_mode" -> MeloXSettingsRuntime.playerBackgroundMode = runCatching {
                MeloXPlayerBackgroundMode.valueOf(value)
            }.getOrDefault(MeloXPlayerBackgroundMode.FlowingLight)
            "player_custom_background_path" -> MeloXSettingsRuntime.customBackgroundPath =
                value.takeIf { it.isNotBlank() }
            "player_shell" -> MeloXSettingsRuntime.playerShell = runCatching {
                MeloXPlayerShell.valueOf(value)
            }.getOrDefault(MeloXPlayerShell.AppleMusic)
            "lyrics_text_pv_style" -> {
                MeloXSettingsRuntime.textPVStyle = runCatching {
                    MeloXTextPVStyle.valueOf(value)
                }.getOrDefault(MeloXTextPVStyle.BlueBold)
                setFloat(
                    context,
                    "lyrics_text_pv_animation_speed",
                    MeloXSettingsRuntime.textPVStyle.referenceAnimationSpeed,
                )
            }
            "lyrics_font_weight" -> MeloXSettingsRuntime.lyricFontWeight = runCatching {
                MeloXLyricsFontWeight.valueOf(value)
            }.getOrDefault(MeloXLyricsFontWeight.Heavy)
            "lyrics_lift_mode" -> MeloXSettingsRuntime.lyricLiftMode = runCatching {
                MeloXLyricsGroupingMode.valueOf(value)
            }.getOrDefault(MeloXLyricsGroupingMode.Character)
            "lyrics_long_tone_detection" -> MeloXSettingsRuntime.lyricLongToneDetectionMode = runCatching {
                MeloXLyricsGroupingMode.valueOf(value)
            }.getOrDefault(MeloXLyricsGroupingMode.Character)
            "system_lyrics_title_mode" -> MeloXSettingsRuntime.systemLyricTitleMode = runCatching {
                MeloXSystemLyricTitleMode.valueOf(value)
            }.getOrDefault(MeloXSystemLyricTitleMode.LyricFirst)
            "lyrics_notification_title_template" -> MeloXSettingsRuntime.lyricNotificationTitleTemplate = value
            "lyrics_notification_subtitle_template" -> MeloXSettingsRuntime.lyricNotificationSubtitleTemplate = value
            "lyrics_notification_fallback" -> MeloXSettingsRuntime.lyricNotificationFallback = value
            "floating_lyrics_secondary_mode" -> MeloXSettingsRuntime.floatingSecondaryMode = runCatching {
                MeloXSecondaryLyricMode.valueOf(value)
            }.getOrDefault(MeloXSecondaryLyricMode.Auto)
            "playback_volume_mode" -> MeloXSettingsRuntime.volumeControlMode = runCatching {
                MeloXVolumeControlMode.valueOf(value)
            }.getOrDefault(MeloXVolumeControlMode.System)
            "player_screen_awake_mode" -> MeloXSettingsRuntime.screenAwakeMode = runCatching {
                MeloXScreenAwakeMode.valueOf(value)
            }.getOrDefault(MeloXScreenAwakeMode.Disabled)
        }
    }

    fun reset(context: Context) {
        prefs(context).edit().clear().apply()
        MeloXSettingsRuntime.initialize(context, force = true)
    }

    fun resetRecommendedPlayerSettings(context: Context) {
        // Explicit key list (no prefix sweep): a prefix sweep deleted the
        // custom-background path (orphaning/deleting the imported image on
        // next prune), page appearance, the playback cache cap and the sleep
        // timer, none of which the confirmation copy promised. Deliberately
        // NOT reset: player_custom_background_path (file kept, re-selectable),
        // page_appearance, playback_cache_limit_bytes, playback_sleep_timer_*,
        // playback_reporting_enabled, accounts/downloads/legal consent.
        // Equalizer custom bands are equalizer_custom_band_<index> (bounded).
        val keys = listOf(
            "automix_analyze_streaming",
            "automix_fade_curve",
            "automix_fallback",
            "automix_fixed_duration_ms",
            "automix_max_tempo_adjustment",
            "automix_minimum_confidence",
            "automix_mode",
            "automix_preload_lead_ms",
            "automix_skip_quiet_opening",
            "automix_smart_queue_analysis_limit",
            "automix_tail_cut_bars",
            "automix_tempo_matching",
            "automix_transition_bars",
            "equalizer_enabled",
            "equalizer_preamp_db",
            "equalizer_preset",
            "floating_lyrics_enabled",
            "floating_lyrics_font_size",
            "floating_lyrics_high_contrast",
            "floating_lyrics_mode",
            "floating_lyrics_secondary_mode",
            "immersive_playback",
            "lyric_language",
            "lyrics_advance_ms",
            "lyrics_advance_word_by_word",
            "lyrics_auto_follow",
            "lyrics_auto_select",
            "lyrics_background_frame_rate",
            "lyrics_blur_strength",
            "lyrics_cascade_bounce",
            "lyrics_cascade_bounce_enabled",
            "lyrics_cascade_bounce_gradient",
            "lyrics_cascade_catch_up_ratio",
            "lyrics_cascade_chase_gradient",
            "lyrics_cascade_delay_increase_ms",
            "lyrics_cascade_delay_ms",
            "lyrics_cascade_duration_ms",
            "lyrics_cascade_following_delay_ms",
            "lyrics_dim_amount",
            "lyrics_distance_blur_scale",
            "lyrics_focus_color_lead_ms",
            "lyrics_focus_position",
            "lyrics_focus_scale",
            "lyrics_follow_delay_ms",
            "lyrics_font_scale",
            "lyrics_font_weight",
            "lyrics_glow_enabled",
            "lyrics_glow_long_tones_only",
            "lyrics_glow_strength",
            "lyrics_hidden_blur_scale",
            "lyrics_highlight_gradient_reduction",
            "lyrics_highlight_gradient_width",
            "lyrics_inactive_opacity",
            "lyrics_interface_auto_hide_ms",
            "lyrics_interlude_countdown",
            "lyrics_lift_mode",
            "lyrics_long_press_share",
            "lyrics_long_tone_detection",
            "lyrics_long_tone_strength",
            "lyrics_long_tone_threshold_ms",
            "lyrics_notification_artwork",
            "lyrics_notification_background_only",
            "lyrics_notification_dismiss_paused",
            "lyrics_notification_fallback",
            "lyrics_notification_next_line",
            "lyrics_notification_progress",
            "lyrics_notification_subtitle_template",
            "lyrics_notification_title_template",
            "lyrics_notifications_enabled",
            "lyrics_pseudo_timing",
            "lyrics_qq_bracket_backing",
            "lyrics_recognition_fallback",
            "lyrics_reduce_motion",
            "lyrics_refresh_rate",
            "lyrics_rendering_quality",
            "lyrics_romanization",
            "lyrics_romanization_display_mode",
            "lyrics_romanization_font_scale",
            "lyrics_romanization_opacity",
            "lyrics_scale_bounce",
            "lyrics_scale_bounce_duration_ms",
            "lyrics_scale_bounce_enabled",
            "lyrics_scroll_hide_threshold_dp",
            "lyrics_skyline_ambient_blur",
            "lyrics_skyline_ambient_drift",
            "lyrics_skyline_ambient_font_size",
            "lyrics_skyline_ambient_lines",
            "lyrics_skyline_ambient_max_characters",
            "lyrics_skyline_ambient_max_tilt",
            "lyrics_skyline_ambient_max_visible",
            "lyrics_skyline_ambient_opacity",
            "lyrics_skyline_current_font_size",
            "lyrics_skyline_current_max_scale",
            "lyrics_skyline_current_spacing",
            "lyrics_skyline_current_width",
            "lyrics_skyline_enabled",
            "lyrics_skyline_keep_awake",
            "lyrics_skyline_next_font_size",
            "lyrics_skyline_next_opacity",
            "lyrics_skyline_song_info",
            "lyrics_snap_threshold_ms",
            "lyrics_spacing_scale",
            "lyrics_style",
            "lyrics_tap_seek",
            "lyrics_text_pv_animation_speed",
            "lyrics_text_pv_motion_intensity",
            "lyrics_text_pv_style",
            "lyrics_translation",
            "lyrics_translation_display_mode",
            "lyrics_translation_font_scale",
            "lyrics_translation_opacity",
            "lyrics_word_bounce_enabled",
            "lyrics_word_by_word",
            "notification_focus_protocol",
            "notification_left_action",
            "notification_right_action",
            "playback_allow_other_apps",
            "playback_auto_mix",
            "playback_cloud_shuffle",
            "playback_heart_mode_on_launch",
            "playback_pause_on_noisy",
            "playback_prefetch_metered",
            "playback_prefetch_next",
            "playback_previous_restarts",
            "playback_save_queue",
            "playback_show_volume_slider",
            "playback_skip_unavailable",
            "playback_volume_mode",
            "player_artwork_motion",
            "player_background_isolation",
            "player_background_mode",
            "player_flowing_backdrop",
            "player_flowing_brightness",
            "player_flowing_mix_boost",
            "player_flowing_saturation",
            "player_flowing_speed",
            "player_frosted_glass",
            "player_keep_screen_on",
            "player_screen_awake_mode",
            "player_shell",
            "player_show_quality_tip",
            "reduce_motion",
            "system_lyrics_enabled",
            "system_lyrics_title_mode",
        )
        val editor = prefs(context).edit()
        keys.forEach { editor.remove(it) }
        for (index in 0 until 32) editor.remove("equalizer_custom_band_$index")
        editor
            .remove(KEY_PLAYER_TRANSITION_DURATION_MS)
            .remove(KEY_PLAYER_TRANSITION_DURATION_MIGRATED_V3)
            .apply()
        // Floating lyrics default to off: stop the overlay service too, or it
        // keeps showing with the toggle already reset.
        runCatching {
            context.applicationContext.stopService(
                android.content.Intent(
                    context.applicationContext,
                    com.lladlam.melox.platform.floating.MeloXFloatingLyricsService::class.java,
                ),
            )
        }
        MeloXPlaybackModePreferences.reset(context)
        MeloXSettingsRuntime.initialize(context.applicationContext, force = true)

    }
}
