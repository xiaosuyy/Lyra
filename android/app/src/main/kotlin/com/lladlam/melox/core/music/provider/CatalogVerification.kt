package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.MusicTrack

/**
 * 上游目录核对能力：拿平台条目的真实 id 再查一次目录，确认标题/时长确实是我们要的
 * 那一首，避免「跨源匹配把伴奏、别的歌、剪辑片段当成原曲」。
 *
 * 实现方应复用已有的目录接口（B 站 `view`、酷我/酷狗详情等）并走自己的缓存，
 * 这样同一投稿的二次校验是 0 网络请求。
 *
 * @return true = 确认匹配；false = 明确不符；null = 无法核对（调用方放行）。
 */
interface CatalogVerification {
    suspend fun verifyCatalogIdentity(
        track: MusicTrack,
        expectedTitle: String,
        expectedArtist: String,
        expectedDurationMs: Long?,
    ): Boolean?
}
