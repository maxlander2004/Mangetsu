package eu.kanade.tachiyomi.network

import okhttp3.Dns
import java.net.InetAddress

/**
 * DNS resolver that puts IPv4 addresses first. Used by the "Prefer IPv4" toggle
 * so a source that only fails on IPv6 is retried on IPv4 automatically.
 */
class Ipv4FirstDns(
    private val delegate: Dns = Dns.SYSTEM,
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = delegate.lookup(hostname)
        return sortIpv4First(addresses)
    }

    companion object {
        /** Pure helper: IPv4 addresses first, then IPv6, preserving original order within each group. */
        fun sortIpv4First(addresses: List<InetAddress>): List<InetAddress> {
            val (v4, v6) = addresses.partition { it.address.size == 4 }
            return v4 + v6
        }

        fun isIpv4(address: InetAddress): Boolean = address.address.size == 4
    }
}
