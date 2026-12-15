package com.lladlam.melox.core.download

import android.content.Context
import com.lladlam.melox.core.audio.MusicQuality
import com.lladlam.melox.core.audio.MusicQualityPreferences
import com.lladlam.melox.core.music.model.AudioQualityTier
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient

/**
 * The user's chosen download quality, persisted independently of playback
 * quality. Batch sheet writes it; single-track downloads (search rows, song
 * menus) read it instead of always using Standard. Falls back to the current
 * playback quality the first time, before the user ever picks one.
 */
object DownloadQualityPreferences {
    private const val PREFERENCES_NAME = "melox_downloads"
    private const val KEY_QUALITY = "download_quality"

    fun read(context: Context): MusicQuality {
        val raw = context.applicationContext
            .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .getString(KEY_QUALITY, null)
        return MusicQuality.fromApiLevel(raw) ?: MusicQualityPreferences.read(context)
    }

    /**
     * [read] capped by the mobile tier when the network-aware quality policy
     * is on and the active network is metered — including metered Wi-Fi
     * (hotspot), via [com.lladlam.melox.core.audio.MeloXNetworkQualityPolicy.isMetered].
     * Used for implicit/default downloads; an explicit quality pick in the
     * batch sheet is the user's choice and is not overridden here.
     */
    fun readEffective(context: Context): MusicQuality {
        val chosen = read(context)
        val policy = com.lladlam.melox.core.audio.MeloXNetworkQualityPolicy
        if (!policy.isEnabled(context) || !policy.isMetered(context)) return chosen
        val mobile = policy.mobileQuality(context)
        return if (mobile.ordinal < chosen.ordinal) mobile else chosen
    }

    fun write(context: Context, quality: MusicQuality) {
        context.applicationContext
            .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_QUALITY, quality.apiLevel)
            .apply()
    }
}

fun MusicQuality.toProviderTier(): AudioQualityTier = when (this) {
    MusicQuality.Standard -> AudioQualityTier.Standard
    MusicQuality.High -> AudioQualityTier.High
    MusicQuality.Lossless -> AudioQualityTier.Lossless
    MusicQuality.HiResolution -> AudioQualityTier.HiResolution
    MusicQuality.HighDefinitionSurround, MusicQuality.ImmersiveSurround -> AudioQualityTier.Immersive
    MusicQuality.UltraClearMaster -> AudioQualityTier.Master
}

/**
 * HTTP client for audio file transfers. The shared client has a 20 s
 * callTimeout meant for API calls; applying it to downloads made large files
 * or slow networks fail and restart from zero. This client keeps the shared
 * pool/dispatcher/cache but drops the call timeout and allows a generous
 * read timeout (a stalled socket still fails instead of hanging forever).
 */
internal object DownloadHttpClient {
    /**
     * Public-only download client: resolved download URLs may come from
     * third-party/LX/plugin resolvers, so DNS answers with any non-public
     * address are rejected (incl. redirect hops), no account cookie jar /
     * shared cache / dynamic interceptors ride along, and credential
     * headers strip cross-host. User-configured LAN servers (Jellyfin)
     * use [lanClient] instead.
     */
    val client: OkHttpClient by lazy {
        com.lladlam.melox.core.network.MeloXHttpClient.publicOnlyMedia.newBuilder()
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    /** LAN-capable variant for user-configured servers only (Jellyfin). */
    val lanClient: OkHttpClient by lazy {
        com.lladlam.melox.core.network.MeloXHttpClient.thirdPartyAndMedia.newBuilder()
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }
}

/** True when a response body is clearly an HTML/JSON error page, not audio. */
internal fun isProbablyErrorPage(contentType: String?, firstBytes: ByteArray): Boolean {
    val type = contentType.orEmpty().lowercase()
    if (type.startsWith("text/html") || type.startsWith("application/xhtml")) return true
    val head = firstBytes.decodeToString().trimStart().lowercase()
    return head.startsWith("<!doctype") || head.startsWith("<html") ||
        (type.startsWith("application/json") && head.startsWith("{"))
}
