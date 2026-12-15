package com.lladlam.melox.core.plugin

import java.net.InetAddress
import java.net.UnknownHostException
import okhttp3.Dns

/** The exact validated address list is returned to the socket layer; there is no second lookup.
 * Validate every answer on every lookup, including mixed A/AAAA and public-to-private changes.
 */
internal class PluginPublicDns(
    private val domains: Set<String>,
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    /**
     * Media clients only: redirect hops may land on signed-CDN hosts outside
     * [domains], but every hop still has to resolve to public addresses.
     * The initial media URL remains domain-pinned by the broker's
     * authorize() check before any request is made.
     */
    private val allowAnyPublicHost: Boolean = false,
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        require(allowAnyPublicHost || hostname in domains) { "PERMISSION_DENIED" }
        val addresses = resolve(hostname).toList()
        if (addresses.isEmpty() || addresses.any { !PluginHttpBroker.isPublicAddress(it) })
            throw UnknownHostException("PERMISSION_DENIED")
        return addresses
    }
}
