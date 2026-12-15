package com.lladlam.melox.core.audio

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * Optional network-aware playback quality. The user's explicit quality remains
 * the stored default; this policy only supplies the effective tier used while
 * enqueueing/resolving playback.
 */
object MeloXNetworkQualityPolicy {
    private const val PREFERENCES = "melox_network_quality"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_WIFI = "wifi_quality"
    private const val KEY_MOBILE = "mobile_quality"
    private const val APP_SETTINGS_PREFERENCES = "melox_app_settings"
    private const val KEY_ALLOW_METERED_PREFETCH = "playback_prefetch_metered"
    private const val KEY_ALLOW_METERED_PREFETCH_LEGACY = "prefetch_allow_metered"

    fun isEnabled(context: Context): Boolean = preferences(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        preferences(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun wifiQuality(context: Context): MusicQuality =
        quality(context, KEY_WIFI) ?: MusicQualityPreferences.read(context)

    fun mobileQuality(context: Context): MusicQuality =
        quality(context, KEY_MOBILE) ?: MusicQualityPreferences.read(context)

    fun setWifiQuality(context: Context, quality: MusicQuality) {
        preferences(context).edit().putString(KEY_WIFI, quality.apiLevel).apply()
    }

    fun setMobileQuality(context: Context, quality: MusicQuality) {
        preferences(context).edit().putString(KEY_MOBILE, quality.apiLevel).apply()
    }

    /** Effective playback tier; falls back to the user's explicit choice when disabled or offline. */
    fun effectiveQuality(context: Context): MusicQuality {
        return resolveEffectiveQuality(
            enabled = isEnabled(context),
            cellular = isCellular(context),
            wifi = wifiQuality(context),
            mobile = mobileQuality(context),
            fallback = MusicQualityPreferences.read(context),
        )
    }

    /**
     * True when the active network is metered — including metered Wi-Fi
     * (phone hotspots, capped guest networks), which Android reports via
     * [ConnectivityManager.isActiveNetworkMetered] / absence of
     * [NetworkCapabilities.NET_CAPABILITY_NOT_METERED]. Shared gate for
     * prefetch / auto-download / quality decisions; false when offline or
     * unclassifiable (no network, nothing to spend).
     */
    fun isMetered(context: Context): Boolean {
        val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java)
            ?: return false
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return manager.isActiveNetworkMetered ||
            !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /**
     * The one opt-in for optional network work (prefetch / background
     * analysis / auto-cache) on a metered network. Two legacy keys exist
     * (`playback_prefetch_metered` from settings, `prefetch_allow_metered`
     * from the cache layer); either opts in so no existing toggle silently
     * stops working. Default off: metered = no optional downloads.
     */
    fun allowMeteredOptionalWork(context: Context): Boolean = runCatching {
        val prefs = context.applicationContext
            .getSharedPreferences(APP_SETTINGS_PREFERENCES, Context.MODE_PRIVATE)
        prefs.getBoolean(KEY_ALLOW_METERED_PREFETCH, false) ||
            prefs.getBoolean(KEY_ALLOW_METERED_PREFETCH_LEGACY, false)
    }.getOrDefault(false)

    /**
     * Single gate for optional network work: true when it must be skipped
     * because the network is metered and the user has not opted in.
     * Prefetcher, background analysis and auto-cache all consult this
     * instead of re-deriving metered-ness themselves.
     */
    fun shouldSkipMeteredOptionalWork(context: Context): Boolean =
        isMetered(context) && !allowMeteredOptionalWork(context)

    /**
     * True when traffic should be treated as mobile-data-like: cellular, or
     * metered Wi-Fi/ethernet (hotspot). Null when the active transport cannot
     * be classified. [allowMeteredFallback] only controls the
     * unknown-transport case (e.g. VPN hiding the underlying transport);
     * a known metered Wi-Fi counts as mobile-like either way.
     */
    fun isCellular(context: Context, allowMeteredFallback: Boolean = true): Boolean? {
        val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return null
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return null
        val wifi = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        val metered = manager.isActiveNetworkMetered ||
            !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        return classifyTransport(
            wifi = wifi,
            cellular = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
            metered = metered,
            allowMeteredFallback = allowMeteredFallback,
        )
    }

    internal fun classifyTransport(
        wifi: Boolean,
        cellular: Boolean,
        metered: Boolean,
        allowMeteredFallback: Boolean = true,
    ): Boolean? {
        if (cellular) return true
        // Metered Wi-Fi (hotspot) is not free Wi-Fi: use the mobile tier.
        if (wifi) return metered
        // VPNs may hide the underlying transport; metered is the safest proxy.
        return if (metered && allowMeteredFallback) true else null
    }

    private fun quality(context: Context, key: String): MusicQuality? =
        MusicQuality.fromApiLevel(preferences(context).getString(key, null))

    internal fun resolveEffectiveQuality(
        enabled: Boolean,
        cellular: Boolean?,
        wifi: MusicQuality,
        mobile: MusicQuality,
        fallback: MusicQuality,
    ): MusicQuality = when {
        !enabled -> fallback
        cellular == true -> mobile
        cellular == false -> wifi
        else -> fallback
    }

    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
}
