package com.atvremote.app.airplay

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

interface LanAddressResolver {
    fun resolveLanIpv4(): String?
}

class AndroidLanAddressResolver(
    context: Context,
) : LanAddressResolver {

    private val appContext = context.applicationContext

    override fun resolveLanIpv4(): String? {
        resolveFromConnectivityManager()?.let { return it }
        return resolveFromNetworkInterfaces()
    }

    private fun resolveFromConnectivityManager(): String? {
        return try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return null

            val active = cm.activeNetwork
            val networks = buildList<Network> {
                if (active != null) add(active)
                @Suppress("DEPRECATION")
                val all = cm.allNetworks
                for (network in all) {
                    if (network != active) add(network)
                }
            }

            // Prefer Wi-Fi first.
            for (network in networks) {
                val caps = cm.getNetworkCapabilities(network) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    extractIpv4(cm.getLinkProperties(network))?.let { return it }
                }
            }

            // Fall back to Ethernet.
            for (network in networks) {
                val caps = cm.getNetworkCapabilities(network) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                    extractIpv4(cm.getLinkProperties(network))?.let { return it }
                }
            }

            null
        } catch (_: SecurityException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun extractIpv4(linkProperties: LinkProperties?): String? {
        val addresses = linkProperties?.linkAddresses?.mapNotNull { it.address } ?: return null
        val ipv4Candidates = addresses
            .filterIsInstance<Inet4Address>()
            .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress && !it.isAnyLocalAddress }
        val preferred = ipv4Candidates.firstOrNull { it.isSiteLocalAddress }
            ?: ipv4Candidates.firstOrNull()
        return preferred?.hostAddress?.takeIf { it.isNotBlank() }
    }

    private fun resolveFromNetworkInterfaces(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            val allInterfaces = Collections.list(interfaces)
            val candidates = mutableListOf<Inet4Address>()

            for (iface in allInterfaces) {
                val usable = try {
                    iface.isUp && !iface.isLoopback
                } catch (_: Exception) {
                    false
                }
                if (!usable) continue

                val addresses = Collections.list(iface.inetAddresses)
                for (addr in addresses) {
                    if (
                        addr is Inet4Address &&
                        !addr.isLoopbackAddress &&
                        !addr.isLinkLocalAddress &&
                        !addr.isAnyLocalAddress
                    ) {
                        candidates += addr
                    }
                }
            }

            val preferred = candidates.firstOrNull { it.isSiteLocalAddress }
                ?: candidates.firstOrNull()
            preferred?.hostAddress?.takeIf { it.isNotBlank() }
        } catch (_: SecurityException) {
            null
        } catch (_: Exception) {
            null
        }
    }
}
