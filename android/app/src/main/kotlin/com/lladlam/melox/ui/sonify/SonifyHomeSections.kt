/*
 * Data model for the migrated Sonify home feed (GPL-3.0).
 *
 * Sonify's Discovery.kt reads KugouRepository/DiscoveryObject directly. MeloX
 * builds the same visual sections from HomeBlock, so the UI receives a small
 * presentation model instead of importing the discovery data layer.
 */
package com.lladlam.melox.ui.sonify

import androidx.compose.ui.graphics.Color
import com.lladlam.melox.core.model.SearchSong
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.recommendation.MeloXHomeRecommendationPool
import com.lladlam.melox.ui.glass.MeloXSymbol

internal sealed interface SonifyHomeSection {
    data class Recommend(
        val title: String,
        val subtitle: String,
        val tracks: List<MusicTrack>,
        /**
         * 「为你推荐」横向卡片最前面的功能入口卡（雷达推荐 / 心动模式）。
         * 与 [tracks] 一起排进同一个 pager，入口卡占最前面的若干页。
         */
        val entrances: List<SonifyRecommendEntrance> = emptyList(),
        val onPlay: (MusicTrack, List<MusicTrack>) -> Unit,
    ) : SonifyHomeSection

    data class Songs(
        val title: String,
        val songs: List<SearchSong>,
        val onPlay: (Int) -> Unit,
    ) : SonifyHomeSection

    data class Collections(
        val title: String,
        val items: List<SonifyHomeCollection>,
    ) : SonifyHomeSection

    data class Podcasts(
        val title: String,
        val items: List<SonifyHomePodcast>,
    ) : SonifyHomeSection
}

internal data class SonifyHomeCollection(
    val key: String,
    val title: String,
    val subtitle: String,
    val artworkUrl: String?,
    val onClick: () -> Unit,
)

/** 「雷达推荐」三种口味模式的一段，value 为平台接口的模式值。 */
internal data class SonifyEntranceMode(
    val value: Int,
    val label: String,
)

/**
 * 「为你推荐」最前面的功能入口卡（雷达推荐 / 心动模式）。
 *
 * 卡片沿用 Sonify 推荐大卡的尺寸与圆角，只是内容换成品牌渐变 + 图标 + 标题，
 * 因此与右侧的歌曲封面卡在同一 pager 里看起来是一套设计。
 */
internal data class SonifyRecommendEntrance(
    val key: String,
    val title: String,
    val subtitle: String,
    val colors: List<Color>,
    val icon: MeloXSymbol,
    /** 非空时标题旁出现展开箭头，展开后显示分段选择器。 */
    val modes: List<SonifyEntranceMode> = emptyList(),
    val selectedModeIndex: Int = 0,
    val loading: Boolean = false,
    val onClick: () -> Unit,
    val onModeSelected: (Int) -> Unit = {},
)

internal data class SonifyHomePodcast(
    val key: String,
    val title: String,
    val artworkUrl: String?,
    val onClick: () -> Unit,
)

/**
 * Sonify keeps its Home recommendation list in ImageViewModel so the same five
 * shuffled library songs survive tab switches and recompositions. MeloX uses
 * this process-scoped store for the same behaviour.
 */
internal object SonifyHomeRecommendationStore {
    val tracks: List<MusicTrack> get() = MeloXHomeRecommendationPool.tracks

    fun ensure(source: String, candidates: List<MusicTrack>) {
        MeloXHomeRecommendationPool.ensureSource(source, candidates)
    }
}
