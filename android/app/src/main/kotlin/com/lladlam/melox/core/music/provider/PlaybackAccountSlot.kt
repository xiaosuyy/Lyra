package com.lladlam.melox.core.music.provider

/**
 * Optional account used only while resolving playback URLs.
 *
 * [Playback] exists for NetEase / QQ / Kugou / KugouLite （酷狗概念版） / Kuwo
 * and is selected through [PlaybackAccountStore], which falls back to [Main]
 * when the playback slot is disabled, logged out, or has failed auth (see
 * [PlaybackAccountStore.markPlaybackSlotAuthFailure]). Sources without a
 * playback slot always resolve as [Main]; UI must not offer a playback-slot
 * login for them.
 */
enum class PlaybackAccountSlot { Main, Playback }
