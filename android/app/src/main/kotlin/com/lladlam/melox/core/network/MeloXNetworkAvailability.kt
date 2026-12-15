package com.lladlam.melox.core.network

import android.content.Context
import com.lladlam.melox.core.download.OfflinePlayback

/**
 * Online/offline answer for playback paths. Delegates to [OfflinePlayback]
 * so there is exactly one definition: a connected-but-unvalidated network
 * (captive portal, VPN) is degraded-online, not offline — the old
 * VALIDATED-only check misjudged those as offline and truncated queues /
 * skipped to downloads unnecessarily.
 */
object MeloXNetworkAvailability {
    fun isOnline(context: Context): Boolean = OfflinePlayback.isOnline(context)
}
